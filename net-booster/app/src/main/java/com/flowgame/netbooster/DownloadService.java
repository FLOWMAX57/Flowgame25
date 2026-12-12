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
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** ينزل ملف واحد في الخلفية. */
public class DownloadService extends Service {
    static final String ACTION_CANCEL = "com.flowgame.netbooster.CANCEL";
    private static final int NOTIFICATION_ID = 2;

    static volatile boolean busy;
    static volatile String message = "";
    private volatile Downloader current;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_CANCEL.equals(intent.getAction())) {
            if (current != null) current.cancelled = true;
            else stopSelf();
            return START_NOT_STICKY;
        }
        String url = intent.getStringExtra("url");
        if (busy || url == null) return START_NOT_STICKY;
        busy = true;
        message = "جاري الاتصال…";
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("download", "التنزيلات", NotificationManager.IMPORTANCE_LOW));
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification(message, true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification(message, true));
        }
        current = new Downloader();
        new Thread(() -> run(url, current)).start();
        return START_NOT_STICKY;
    }

    private void run(String url, Downloader d) {
        PowerManager.WakeLock lock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netbooster:download");
        lock.acquire(6 * 60 * 60 * 1000L);
        Thread progress = new Thread(() -> {
            long last = 0;
            try {
                while (true) {
                    Thread.sleep(1000);
                    long now = d.done.get();
                    if (d.total > 0) {
                        message = d.fileName + "\n" + (now * 100 / d.total) + "%  •  "
                                + mb(now) + " / " + mb(d.total) + "  •  " + (now - last) / 1024 + " KB/s";
                    } else if (now > 0) {
                        message = d.fileName + "\n" + mb(now) + "  •  " + (now - last) / 1024 + " KB/s";
                    }
                    last = now;
                    notify(notification(message, true));
                }
            } catch (InterruptedException ignored) {
                // انتهى التنزيل
            }
        });
        Uri uri = null;
        File file = null;
        String result;
        try {
            d.probe(url);
            progress.start();
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, d.fileName);
                values.put(MediaStore.Downloads.IS_PENDING, 1);
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new IOException("ما قدرنا ننشئ الملف");
                try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "rw");
                     FileOutputStream out = new FileOutputStream(fd.getFileDescriptor())) {
                    d.download(out.getChannel());
                }
                values.clear();
                values.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, values, null, null);
                result = "اكتمل ✓ تلقاه في مجلد التنزيلات (Download):\n" + d.fileName;
            } else {
                file = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                        System.currentTimeMillis() + "-" + d.fileName);
                try (FileOutputStream out = new FileOutputStream(file)) {
                    d.download(out.getChannel());
                }
                result = "اكتمل ✓ الملف في:\n" + file.getAbsolutePath();
            }
        } catch (IOException | RuntimeException e) {
            if (uri != null) getContentResolver().delete(uri, null, null);
            if (file != null) file.delete();
            result = d.cancelled ? "اتلغى التنزيل" : "فشل التنزيل: " + e.getMessage();
        }
        progress.interrupt();
        try {
            progress.join();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (lock.isHeld()) lock.release();
        message = result;
        busy = false;
        current = null;
        stopForeground(true);
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID + 1, notification(result, false));
        stopSelf();
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0);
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
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .setOngoing(ongoing)
                .setContentIntent(PendingIntent.getActivity(this, 2,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        if (ongoing) {
            PendingIntent cancel = PendingIntent.getService(this, 3,
                    new Intent(this, DownloadService.class).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(null, "إلغاء", cancel).build());
        }
        return b.build();
    }

    @Override public void onDestroy() {
        if (current != null) current.cancelled = true;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
