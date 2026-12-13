package com.flowgame.netbooster;

import android.app.Application;
import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** سجل العمليات والأخطاء (محفوظ في التلفون بس، وما فيه بيانات شخصية). */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Thread.UncaughtExceptionHandler system = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            StackTraceElement[] trace = error.getStackTrace();
            log(this, "خطأ: " + error + (trace.length > 0 ? " @ " + trace[0] : ""));
            if (system != null) system.uncaughtException(thread, error);
        });
        // لو التطبيق اتقفل أثناء تنزيل، نعرضه كمتوقف عشان يتكمل
        Downloads downloads = downloads(this);
        for (Downloads.Item item : downloads.list()) {
            if (Downloads.RUNNING.equals(item.status) || Downloads.QUEUED.equals(item.status)) {
                item.status = Downloads.PAUSED;
                item.note = "اتوقف لأن التطبيق اتقفل";
                downloads.save(item);
            }
        }
    }

    private static Downloads store;

    static synchronized Downloads downloads(Context context) {
        if (store == null) {
            File base = context.getExternalFilesDir(null);
            if (base == null) base = context.getFilesDir();
            store = new Downloads(new File(base, "queue"));
        }
        return store;
    }

    static synchronized void log(Context context, String message) {
        File file = new File(context.getFilesDir(), "log.txt");
        if (file.length() > 40_000) file.delete();
        String line = new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date()) + "  "
                + message.replace('\n', ' ') + "\n";
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // السجل ما ضروري
        }
    }

    /** آخر الأسطر، الأحدث أولاً. */
    static synchronized String recent(Context context, int lines) {
        File file = new File(context.getFilesDir(), "log.txt");
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            byte[] data = new byte[(int) in.length()];
            in.readFully(data);
            String[] all = new String(data, StandardCharsets.UTF_8).trim().split("\n");
            List<String> out = new ArrayList<>();
            for (int i = all.length - 1; i >= 0 && out.size() < lines; i--) out.add(all[i]);
            return String.join("\n", out);
        } catch (IOException e) {
            return "";
        }
    }
}
