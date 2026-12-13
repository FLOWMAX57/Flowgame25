package com.flowgame.netbooster;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** مدير التنزيلات: واحد شغال والباقي في الانتظار. */
public class DownloadService extends Service {
    static final String ADD = "com.flowgame.netbooster.ADD";
    static final String PAUSE = "com.flowgame.netbooster.PAUSE";
    static final String RESUME = "com.flowgame.netbooster.RESUME";
    static final String CANCEL = "com.flowgame.netbooster.CANCEL";
    private static final int NOTIFICATION_ID = 2;

    static volatile String activeId;
    static volatile long speed;
    static volatile long activeDone;
    static volatile int connections;

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Downloader current;
    private volatile boolean cancelled;
    private int lastStartId;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        createChannel();
        Notification n = notification("التنزيلات", true);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
        if (intent != null) handle(intent);
        pump();
        return START_NOT_STICKY;
    }

    private void handle(Intent intent) {
        Downloads store = App.downloads(this);
        String action = intent.getAction();
        String id = intent.getStringExtra("id");
        if (ADD.equals(action)) {
            Downloads.Item item = new Downloads.Item();
            item.id = Long.toString(System.currentTimeMillis());
            item.url = intent.getStringExtra("url");
            item.sha = intent.getStringExtra("sha");
            if (item.sha == null) item.sha = "";
            if (item.url != null) store.save(item);
            return;
        }
        if (id == null) return;
        boolean isActive = id.equals(activeId);
        if (CANCEL.equals(action)) {
            if (isActive) {
                cancelled = true;
                current.stop();
            } else {
                store.remove(id);
            }
        } else if (PAUSE.equals(action) && isActive) {
            current.stop();
        } else if (!isActive) {
            Downloads.Item item = store.load(id);
            if (item == null || Downloads.DONE.equals(item.status)) return;
            item.status = RESUME.equals(action) ? Downloads.QUEUED : Downloads.PAUSED;
            item.note = "";
            store.save(item);
        }
    }

    private void pump() {
        if (activeId != null) return;
        for (Downloads.Item item : App.downloads(this).list()) {
            if (Downloads.QUEUED.equals(item.status)) {
                cancelled = false;
                speed = 0;
                connections = 0;
                activeDone = item.done;
                activeId = item.id;
                current = new Downloader(item.url);
                current.name = item.name;
                current.restore(item.total, item.chunk, item.validator, item.progress);
                Downloader d = current;
                new Thread(() -> run(item, d)).start();
                return;
            }
        }
        stopForeground(true);
        stopSelf(lastStartId);
    }

    private void snapshot(Downloads.Item item, Downloader d) {
        item.name = d.name;
        item.total = d.total;
        item.chunk = d.chunkSize;
        item.validator = d.validator;
        item.progress = d.saveProgress();
        item.done = d.done.get();
    }

    private void run(Downloads.Item item, Downloader d) {
        Downloads store = App.downloads(this);
        PowerManager.WakeLock lock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netbooster:download");
        lock.acquire(6 * 60 * 60 * 1000L);
        item.status = Downloads.RUNNING;
        item.note = "";
        store.save(item);
        Thread progress = new Thread(() -> {
            long last = -1;
            try {
                while (true) {
                    Thread.sleep(1000);
                    long now = d.done.get();
                    speed = last < 0 ? 0 : Math.max(0, now - last);
                    last = now;
                    activeDone = now;
                    connections = d.connections();
                    if (d.total > 0) {
                        snapshot(item, d);
                        store.save(item);
                    }
                    notify(notification(d.name + "  " + (d.total > 0 ? now * 100 / d.total + "%  " : "")
                            + speed / 1024 + " KB/s", true));
                }
            } catch (InterruptedException ignored) {
                // انتهى التنزيل
            }
        });
        progress.start();
        File part = store.part(item.id);
        try {
            d.download(part);
            stopProgress(progress);
            snapshot(item, d);
            if (!item.sha.isEmpty() && !item.sha.equalsIgnoreCase(Downloader.sha256(part))) {
                part.delete();
                item.progress = "";
                item.status = Downloads.FAILED;
                item.note = "SHA-256 ما مطابق، الملف اتمسح";
            } else {
                item.note = publish(part, d.name);
                if (!item.sha.isEmpty()) item.note += " • SHA-256 مطابق ✓";
                part.delete();
                item.status = Downloads.DONE;
            }
        } catch (IOException | RuntimeException e) {
            stopProgress(progress);
            if (d.total > 0) snapshot(item, d);
            item.status = d.stopped ? Downloads.PAUSED : Downloads.FAILED;
            item.note = d.stopped ? "" : "فشل: " + e.getMessage();
        }
        if (cancelled) store.remove(item.id);
        else store.save(item);
        if (lock.isHeld()) lock.release();
        if (!cancelled) {
            App.log(this, "تنزيل " + item.name + ": " + item.status);
            if (!Downloads.PAUSED.equals(item.status)) {
                getSystemService(NotificationManager.class).notify(item.id.hashCode(), notification(
                        item.name + (Downloads.DONE.equals(item.status) ? " اكتمل ✓" : " — " + item.note), false));
            }
        }
        main.post(() -> {
            activeId = null;
            current = null;
            pump();
        });
    }

    private static void stopProgress(Thread progress) {
        progress.interrupt();
        try {
            progress.join();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** ينقل الملف المكتمل لمجلد التنزيلات. */
    private String publish(File part, String name) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("ما قدرنا ننشئ الملف");
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                copy(part, out);
            } catch (IOException e) {
                getContentResolver().delete(uri, null, null);
                throw e;
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, values, null, null);
            return "في مجلد Download";
        }
        File file = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name);
        if (file.exists()) file = new File(file.getParentFile(), System.currentTimeMillis() + "-" + name);
        try (OutputStream out = new FileOutputStream(file)) {
            copy(part, out);
        }
        return file.getAbsolutePath();
    }

    private static void copy(File from, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(from)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("download", "التنزيلات", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private void notify(Notification n) {
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, n);
    }

    private Notification notification(String text, boolean ongoing) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "download") : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_bolt)
                .setContentTitle("تنزيل")
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(ongoing)
                .setContentIntent(PendingIntent.getActivity(this, 2,
                        new Intent(this, MainActivity.class).putExtra("page", "downloads"),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        String id = activeId;
        if (ongoing && id != null) {
            PendingIntent pause = PendingIntent.getService(this, 3,
                    new Intent(this, DownloadService.class).setAction(PAUSE).putExtra("id", id),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, "إيقاف مؤقت", pause).build());
        }
        return b.build();
    }

    @Override public void onDestroy() {
        if (current != null) current.stop();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
