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
import java.util.List;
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

    /** التطبيقات البتفضل شغالة في وضع السوشيال (gms عشان الإشعارات). */
    private static final String[] SOCIAL_APPS = {
            "com.facebook.katana", "com.facebook.lite", "com.facebook.orca", "com.facebook.mlite",
            "com.whatsapp", "com.whatsapp.w4b", "com.instagram.android", "com.instagram.lite",
            "com.zhiliaoapp.musically", "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill",
            "org.telegram.messenger", "com.snapchat.android", "com.twitter.android",
            "com.google.android.youtube", "com.google.android.apps.youtube.music",
            "org.thunderdog.challegram", "com.android.chrome", "com.android.vending",
            "com.android.providers.downloads", "com.google.android.gms"};

    static volatile boolean running;
    static volatile List<DnsCore.Result> results = new ArrayList<>();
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
            scheduleTest(0);
        }
        return START_STICKY;
    }

    private void start() {
        try {
            Builder builder = new Builder()
                    .setSession("تسريع الشبكة")
                    .addAddress("10.111.222.1", 32)
                    .addDnsServer(Servers.VIRTUAL_DNS)
                    .setMtu(4096);
            builder.addDisallowedApplication(getPackageName());
            String mode = mode();
            if (!mode.equals("normal")) {
                // كل النت يدخل الـVPN ويتوقف، ما عدا تطبيقات الوضع المختار
                builder.addRoute("0.0.0.0", 0)
                        .addAddress("fd00:1:fd00:1::1", 128)
                        .addRoute("::", 0);
                for (String app : mode.equals("games") ? GAME_APPS : SOCIAL_APPS) {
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
            tun = null;
        }
        if (tun == null) {
            shutdown();
            stopSelf();
            return;
        }
        active = true;
        running = true;
        queries.set(0);
        cacheHits.set(0);
        failures.set(0);
        workers = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(128), new ThreadPoolExecutor.DiscardOldestPolicy());
        scheduler = Executors.newSingleThreadScheduledExecutor();
        upstream = Servers.candidates(this, adBlock()).subList(0, 2);
        reader = new Thread(this::readLoop, "dns-reader");
        reader.start();
        scheduleTest(0);
        scheduler.scheduleWithFixedDelay(this::test, 15, 15, TimeUnit.MINUTES);

        // لو الشبكة اتغيرت (واي فاي / بيانات) نعيد الاختبار
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                cache.clear();
                scheduleTest(2);
            }
        };
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(networkCallback);
    }

    private boolean adBlock() {
        return getSharedPreferences("settings", MODE_PRIVATE).getBoolean("adblock", false);
    }

    /** normal أو social أو games. */
    private String mode() {
        return getSharedPreferences("settings", MODE_PRIVATE).getString("mode", "normal");
    }

    private String title() {
        switch (mode()) {
            case "games": return "وضع الألعاب: باقي التطبيقات موقوفة";
            case "social": return "وضع السوشيال: باقي التطبيقات موقوفة";
            default: return "تسريع الشبكة شغال";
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

    private synchronized void scheduleTest(int delaySeconds) {
        if (!active) return;
        if (pendingTest != null) pendingTest.cancel(false);
        pendingTest = scheduler.schedule(this::test, delaySeconds, TimeUnit.SECONDS);
    }

    private void test() {
        try {
            boolean adBlock = adBlock();
            List<InetAddress> candidates = Servers.candidates(this, adBlock);
            List<DnsCore.Result> measured = DnsCore.benchmark(candidates, this::protect);
            if (!active) return;
            List<InetAddress> best = new ArrayList<>();
            for (DnsCore.Result r : measured) {
                if (r.score() != Integer.MAX_VALUE && best.size() < 2) best.add(r.server);
            }
            upstream = best.isEmpty() ? candidates.subList(0, 2) : best;
            results = measured;
            prewarm();
            String text = best.isEmpty()
                    ? "ما في رد من السيرفرات، تأكد من الشبكة"
                    : Servers.name(best.get(0)) + " — " + measured.get(0).medianMs + " ms";
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(text));
        } catch (RuntimeException e) {
            // ما نوقف الجدولة بسبب خطأ عابر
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
                    servers = Servers.candidates(this, adBlock());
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
                .setContentTitle(title())
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "إيقاف", stop).build())
                .build();
    }

    private synchronized void shutdown() {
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
        shutdown();
        stopSelf();
    }

    @Override public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}
