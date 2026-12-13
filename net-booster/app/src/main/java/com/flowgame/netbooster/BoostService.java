package com.flowgame.netbooster;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * خدمة خلفية: VPN محلي يمرر فيه طلبات DNS فقط.
 * باقي البيانات تمشي في الشبكة عادي، وما في أي سيرفر وسيط.
 */
public class BoostService extends VpnService {
    static final String ACTION_STOP = "com.flowgame.netbooster.STOP";
    static final String ACTION_RETEST = "com.flowgame.netbooster.RETEST";
    static final String ACTION_RESTART = "com.flowgame.netbooster.RESTART";
    private static final int NOTIFICATION_ID = 1;
    private static final long STALE_MS = 30 * 60 * 1000L;

    static volatile boolean running;
    static volatile String runningMode = "normal";
    static volatile List<DnsCore.Result> results = new ArrayList<>();
    static volatile String server = "";
    static volatile int lastLatency = -1;
    static volatile boolean linkDown;
    static volatile int disconnects;
    static volatile NetStats session = new NetStats();
    static volatile String problem = "";
    static final AtomicInteger queries = new AtomicInteger();
    static final AtomicInteger cacheHits = new AtomicInteger();
    static final AtomicInteger failures = new AtomicInteger();

    private final DnsCore.Cache cache = new DnsCore.Cache();
    private volatile List<InetAddress> upstream = new ArrayList<>();
    private volatile boolean active;
    private ParcelFileDescriptor tun;
    private Thread reader;
    private ThreadPoolExecutor workers;
    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> pendingTest;
    private ConnectivityManager.NetworkCallback networkCallback;
    private Network currentNetwork;
    private long startedAt;
    private int missed;

    /** التطبيقات البتفضل شغالة في وضع الألعاب. */
    private static final String[] GAME_APPS = {
            "com.dts.freefireth",
            "com.dts.freefiremax",
            "com.tencent.ig",
            "com.pubg.imobile",
            "com.pubg.krmobile",
            "com.vng.pubgmobile",
            "com.rekoo.pubgm",
            "com.activision.callofduty.shooter",
            "com.mobile.legends",
            "com.supercell.clashofclans",
            "com.supercell.clashroyale",
            "com.roblox.client",
            "com.google.android.play.games",
            "com.google.android.gms"};

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_RESTART.equals(action)) shutdown();
        showForeground();
        if (!active) {
            start();
        } else if (ACTION_RETEST.equals(action)) {
            cache.clear();
            upstream = Servers.start(this);
            server = Servers.name(upstream.get(0));
            scheduleTest(0);
        }
        return START_STICKY;
    }

    /** normal أو social أو games. */
    private String mode() {
        return Servers.prefs(this).getString("mode", "normal");
    }

    private void start() {
        String mode = mode();
        problem = "";
        try {
            Builder builder = new Builder()
                    .setSession("تسريع الشبكة")
                    .addAddress("10.111.222.1", 32)
                    .addDnsServer(Servers.VIRTUAL_DNS)
                    .setMtu(4096);
            builder.addDisallowedApplication(getPackageName());
            if (!mode.equals("normal")) {
                Set<String> apps = Apps.selected(this, mode);
                if (apps.isEmpty()) {
                    // ما بنوقف النت عن كل شي لو ما في تطبيق مختار
                    problem = "ما في تطبيق مختار للوضع ده";
                    App.log(this, problem);
                    shutdown();
                    stopSelf();
                    return;
                }
                // كل النت يدخل الـVPN ويتوقف، ما عدا التطبيقات المختارة
                builder.addRoute("0.0.0.0", 0)
                        .addAddress("fd00:1:fd00:1::1", 128)
                        .addRoute("::", 0);
                Set<String> allowed = new LinkedHashSet<>(apps);
                allowed.addAll(Apps.system());
                for (String app : allowed) {
                    try {
                        builder.addDisallowedApplication(app);
                    } catch (PackageManager.NameNotFoundException notInstalled) {
                        // التطبيق ما مثبت
                    }
                }
            } else {
                builder.addRoute(Servers.VIRTUAL_DNS, 32)
                        .allowFamily(OsConstants.AF_INET6)
                        .allowBypass();
            }
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
            tun = builder.establish();
        } catch (Exception e) {
            App.log(this, "فشل تشغيل الـVPN: " + e);
            tun = null;
        }
        if (tun == null) {
            problem = "ما قدرنا نشغل الـVPN، جرب تاني";
            shutdown();
            stopSelf();
            return;
        }
        active = true;
        running = true;
        runningMode = mode;
        queries.set(0);
        cacheHits.set(0);
        failures.set(0);
        session = new NetStats();
        disconnects = 0;
        missed = 0;
        linkDown = false;
        lastLatency = -1;
        currentNetwork = null;
        startedAt = android.os.SystemClock.elapsedRealtime();
        workers = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(128), new ThreadPoolExecutor.DiscardOldestPolicy());
        scheduler = Executors.newSingleThreadScheduledExecutor();
        upstream = Servers.start(this);
        server = Servers.name(upstream.get(0));
        reader = new Thread(this::readLoop, "dns-reader");
        reader.start();

        boolean games = mode.equals("games");
        // لو عندنا نتيجة حديثة للشبكة دي ما بنعيد الفحص
        if (Servers.saved(this).isEmpty()) scheduleTest(0);
        // أثناء اللعب ما في فحوص ثقيلة دورية، بس قياس صغير
        if (!games) scheduler.scheduleWithFixedDelay(this::test, 30, 30, TimeUnit.MINUTES);
        scheduler.scheduleWithFixedDelay(this::monitor, 1, games ? 10 : 30, TimeUnit.SECONDS);

        // لو الشبكة اتغيرت (واي فاي / بيانات) نعيد الاختبار
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                Network previous = currentNetwork;
                currentNetwork = network;
                if (previous == null || previous.equals(network)) return;
                cache.clear();
                scheduleTest(3);
            }
        };
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(networkCallback);
        App.log(this, "بدأ " + modeName(mode) + " على " + Servers.transport(this));
    }

    static String modeName(String mode) {
        switch (mode) {
            case "games": return "Gaming PRO";
            case "social": return "Social PRO";
            default: return "تحسين الشبكة";
        }
    }

    private synchronized void scheduleTest(int delaySeconds) {
        if (!active) return;
        if (pendingTest != null) pendingTest.cancel(false);
        pendingTest = scheduler.schedule(this::test, delaySeconds, TimeUnit.SECONDS);
    }

    /** قياس صغير (طلب DNS واحد) لمراقبة الاتصال. */
    private void monitor() {
        try {
            int ms = DnsCore.probe(upstream.get(0), this::protect, 2000);
            if (!active) return;
            session.add(ms);
            lastLatency = ms;
            if (ms < 0) {
                if (++missed == 3) {
                    linkDown = true;
                    disconnects++;
                    App.log(this, "انقطاع في الاتصال");
                    update("الاتصال مقطوع");
                }
                return;
            }
            missed = 0;
            if (linkDown) {
                linkDown = false;
                App.log(this, "رجع الاتصال");
                cache.clear();
                scheduleTest(1);
            }
            update(server + " • استجابة DNS " + ms + " ms");
        } catch (RuntimeException e) {
            App.log(this, "خطأ في المراقبة: " + e);
        }
    }

    private void update(String text) {
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(text));
    }

    private void test() {
        try {
            List<InetAddress> candidates = Servers.candidates(this);
            List<DnsCore.Result> measured = DnsCore.benchmark(candidates, this::protect);
            if (!active) return;
            results = measured;
            List<InetAddress> best = new ArrayList<>();
            for (DnsCore.Result r : measured) {
                if (r.score() != Integer.MAX_VALUE && best.size() < 2) best.add(r.server);
            }
            if (best.isEmpty()) return;
            // ما نغير السيرفر الحالي لو لسه قريب من الأفضل
            InetAddress old = upstream.get(0);
            for (DnsCore.Result r : measured) {
                if (r.server.equals(old) && r.score() != Integer.MAX_VALUE
                        && r.score() <= measured.get(0).score() * 5 / 4 + 10 && !best.get(0).equals(old)) {
                    best.remove(old);
                    best.add(0, old);
                }
            }
            if (best.size() > 2) best = new ArrayList<>(best.subList(0, 2));
            Servers.save(this, best);
            if (Servers.manual(this).equals("auto")) {
                upstream = best.size() == 2 ? best : Servers.start(this);
                server = Servers.name(upstream.get(0));
            }
            if (!mode().equals("games")) prewarm();
        } catch (RuntimeException e) {
            App.log(this, "خطأ في الاختبار: " + e);
        }
    }

    /** نجهز عناوين السوشيال مقدماً. */
    private void prewarm() {
        for (String domain : DnsCore.TEST_DOMAINS) {
            try {
                byte[] reply = DnsCore.race(DnsCore.buildQuery(domain), upstream, 1500, this::protect);
                if (reply != null) cache.put(reply, android.os.SystemClock.elapsedRealtime());
            } catch (IOException ignored) {
                // نجرب تاني في الاختبار الجاي
            }
        }
    }

    private void readLoop() {
        byte[] buffer = new byte[32767];
        StructPollfd poll = new StructPollfd();
        poll.fd = tun.getFileDescriptor();
        poll.events = (short) OsConstants.POLLIN;
        FileInputStream in = new FileInputStream(tun.getFileDescriptor());
        FileOutputStream out = new FileOutputStream(tun.getFileDescriptor());
        while (active) {
            try {
                if (Os.poll(new StructPollfd[]{poll}, 500) <= 0) continue;
                if ((poll.revents & OsConstants.POLLIN) == 0) break;
                int length = in.read(buffer);
                if (length <= 0) continue;
                byte[] query = DnsCore.dnsPayload(buffer, length);
                if (query == null) continue;
                byte[] header = java.util.Arrays.copyOf(buffer, Math.min(length, 68));
                workers.execute(() -> answer(header, query, out));
            } catch (ErrnoException | IOException e) {
                break;
            }
        }
    }

    private void answer(byte[] header, byte[] query, FileOutputStream out) {
        queries.incrementAndGet();
        try {
            long now = android.os.SystemClock.elapsedRealtime();
            byte[] reply = cache.get(query, now);
            if (reply == null && DnsCore.isSocial(query)) {
                reply = cache.get(query, now, STALE_MS);
                if (reply != null) workers.execute(() -> refresh(query));
            }
            if (reply != null) {
                cacheHits.incrementAndGet();
            } else {
                List<InetAddress> servers = upstream;
                reply = DnsCore.race(query, servers, 1500, this::protect);
                if (reply == null) {
                    // محاولة أخيرة بكل السيرفرات
                    servers = Servers.candidates(this);
                    reply = DnsCore.race(query, servers, 3000, this::protect);
                }
                if (reply != null && (reply[2] & 0x02) != 0) {
                    byte[] full = DnsCore.tcpQuery(query, servers.get(0), 3000, this::protect);
                    if (full != null && full.length <= 4000) reply = full;
                }
                if (reply == null) {
                    failures.incrementAndGet();
                    return;
                }
                cache.put(reply, now);
            }
            byte[] packet = DnsCore.responsePacket(header, reply);
            synchronized (out) {
                if (active) out.write(packet);
            }
        } catch (IOException | RuntimeException e) {
            failures.incrementAndGet();
        }
    }

    private void refresh(byte[] query) {
        try {
            byte[] reply = DnsCore.race(query, upstream, 1500, this::protect);
            if (reply != null) cache.put(reply, android.os.SystemClock.elapsedRealtime());
        } catch (IOException ignored) {
            // النسخة القديمة لسه موجودة
        }
    }

    private void showForeground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                    new NotificationChannel("boost", "تسريع الشبكة", NotificationManager.IMPORTANCE_LOW));
        }
        Notification n = notification("شغال في الخلفية");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, BoostService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "boost") : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_bolt)
                .setContentTitle(mode().equals("normal") ? "تسريع الشبكة شغال"
                        : modeName(mode()) + ": باقي التطبيقات موقوفة")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "إيقاف", stop).build())
                .build();
    }

    private void saveReport() {
        NetStats stats = session;
        long minutes = (android.os.SystemClock.elapsedRealtime() - startedAt) / 60000;
        String report = modeName(runningMode) + " • " + minutes + " دقيقة • انقطاعات: " + disconnects
                + "\n" + stats.summary();
        Servers.prefs(this).edit().putString("report_" + runningMode, report).apply();
        App.log(this, "انتهى " + modeName(runningMode) + " بعد " + minutes + " دقيقة، انقطاعات: " + disconnects);
    }

    private synchronized void shutdown() {
        if (active) saveReport();
        active = false;
        running = false;
        results = new ArrayList<>();
        if (networkCallback != null) {
            getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
            networkCallback = null;
        }
        if (scheduler != null) scheduler.shutdownNow();
        if (workers != null) workers.shutdownNow();
        if (reader != null) {
            try {
                reader.join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            reader = null;
        }
        if (tun != null) {
            try {
                tun.close();
            } catch (IOException ignored) {
                // مقفول أصلاً
            }
            tun = null;
        }
        cache.clear();
        stopForeground(true);
    }

    @Override public void onRevoke() {
        App.log(this, "تطبيق VPN تاني أخد الاتصال، اتوقف التحسين");
        problem = "اتوقف لأن تطبيق VPN تاني اشتغل";
        shutdown();
        stopSelf();
    }

    @Override public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}
