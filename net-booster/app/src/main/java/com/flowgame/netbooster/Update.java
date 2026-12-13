package com.flowgame.netbooster;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** التحديث من جوه التطبيق: يشوف آخر إصدار، ينزله، ويطلب من أندرويد يثبته. */
final class Update {
    static volatile long latestCode;
    static volatile String latestName = "";
    static volatile String size = "";
    static volatile String message = "";
    static volatile boolean busy;
    static volatile int percent = -1;
    private static volatile String apkUrl = "";
    private static volatile String sha = "";

    static long installed(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    static String installedName(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    static boolean available(Context context) { return latestCode > installed(context); }

    static void check(Context context) {
        if (busy) return;
        busy = true;
        message = "جاري البحث عن تحديث…";
        Context app = context.getApplicationContext();
        String address = app.getString(R.string.update_url);
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setUseCaches(false);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int n;
                    while ((n = in.read(buffer)) > 0 && out.size() < 65536) out.write(buffer, 0, n);
                    JSONObject json = new JSONObject(out.toString("UTF-8"));
                    apkUrl = new URL(new URL(address), json.getString("apk")).toString();
                    sha = json.getString("sha256");
                    latestName = json.getString("versionName");
                    size = json.optString("size", "");
                    latestCode = json.getLong("versionCode");
                } finally {
                    c.disconnect();
                }
                message = available(app) ? "" : "أنت على آخر إصدار ✓";
            } catch (IOException | JSONException e) {
                message = "ما قدرنا نتحقق من التحديث، تأكد من الإنترنت";
            } finally {
                busy = false;
            }
        }).start();
    }

    static void downloadAndInstall(Context context) {
        if (busy) return;
        busy = true;
        percent = 0;
        message = "جاري تنزيل التحديث…";
        Context app = context.getApplicationContext();
        new Thread(() -> {
            File apk = new File(app.getCacheDir(), "update-" + latestCode + ".apk");
            Downloader downloader = new Downloader(apkUrl);
            Thread progress = new Thread(() -> {
                try {
                    while (true) {
                        if (downloader.total > 0) percent = (int) (downloader.done.get() * 100 / downloader.total);
                        Thread.sleep(500);
                    }
                } catch (InterruptedException ignored) {
                    // انتهى
                }
            });
            progress.start();
            try {
                apk.delete();
                downloader.download(apk);
                if (!sha.equalsIgnoreCase(Downloader.sha256(apk))) throw new IOException("الملف تالف، جرب تاني");
                percent = 100;
                message = "اضغط \"تثبيت\" في نافذة أندرويد";
                install(app, apk);
            } catch (IOException | RuntimeException e) {
                message = "فشل التحديث: " + e.getMessage();
                App.log(app, message);
            } finally {
                progress.interrupt();
                busy = false;
            }
        }).start();
    }

    private static void install(Context context, File apk) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("app", 0, apk.length())) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                session.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent status = PendingIntent.getBroadcast(context, id,
                    new Intent(context, InstallReceiver.class), flags);
            session.commit(status.getIntentSender());
        }
    }
}
