package com.flowgame.netbooster;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * تنزيل على قطع بعدة اتصالات، وعدد الاتصالات بيزيد وبينقص حسب استقرار الشبكة.
 * التقدم بيتحفظ عشان نكمل بعد الإيقاف أو قفل التطبيق. (Java عادي)
 */
final class Downloader {
    static final int MIN_WORKERS = 1;
    static final int MAX_WORKERS = 8;
    private static final int MAX_FAILS = 30;

    int retryDelayMs = 3000;
    int readTimeoutMs = 20000;

    /** البيانات البتتحفظ. */
    String url;
    String name = "";
    String validator = "";
    long total = -1;
    boolean ranges;
    long chunkSize;
    private AtomicLongArray progress = new AtomicLongArray(0);

    final AtomicLong done = new AtomicLong();
    volatile boolean stopped;
    private volatile IOException error;
    private final Set<HttpURLConnection> connections = ConcurrentHashMap.newKeySet();
    private boolean[] taken;
    private int workers;
    private int target = 4;
    private int streak;
    private int fails;

    Downloader(String url) { this.url = url; }

    synchronized int connections() { return workers; }

    String saveProgress() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < progress.length(); i++) s.append(i == 0 ? "" : ",").append(progress.get(i));
        return s.toString();
    }

    /** يرجع تقدم محفوظ من قبل. */
    void restore(long savedTotal, long savedChunk, String savedValidator, String saved) {
        if (savedTotal <= 0 || savedChunk <= 0 || saved.isEmpty()) return;
        String[] parts = saved.split(",");
        if (parts.length != chunks(savedTotal, savedChunk)) return;
        total = savedTotal;
        chunkSize = savedChunk;
        validator = savedValidator;
        progress = new AtomicLongArray(parts.length);
        long sum = 0;
        for (int i = 0; i < parts.length; i++) {
            progress.set(i, Long.parseLong(parts[i]));
            sum += progress.get(i);
        }
        done.set(sum);
    }

    void stop() {
        stopped = true;
        for (HttpURLConnection c : connections) c.disconnect();
    }

    private static int chunks(long total, long chunk) { return (int) ((total + chunk - 1) / chunk); }

    private HttpURLConnection open(String address, String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(readTimeoutMs);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (range != null) c.setRequestProperty("Range", range);
        connections.add(c);
        return c;
    }

    private void close(HttpURLConnection c) {
        connections.remove(c);
        c.disconnect();
    }

    /** يعرف الحجم والاسم ودعم Range. لو الملف اتغير في السيرفر بنبدأ من جديد. */
    private String probe(File file) throws IOException {
        String address = url;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = open(address, "bytes=0-0");
            try {
                int code = c.getResponseCode();
                String location = c.getHeaderField("Location");
                if (code >= 300 && code < 400 && location != null) {
                    address = new URL(new URL(address), location).toString();
                    continue;
                }
                if (code != 200 && code != 206) throw new IOException("السيرفر رد بـ " + code);
                String etag = c.getHeaderField("ETag");
                String modified = c.getHeaderField("Last-Modified");
                String newValidator = etag != null && !etag.startsWith("W/") ? etag : modified == null ? "" : modified;
                String contentRange = c.getHeaderField("Content-Range");
                long newTotal;
                ranges = code == 206 && contentRange != null && contentRange.matches("bytes 0-0/\\d+");
                if (ranges) newTotal = Long.parseLong(contentRange.substring(contentRange.indexOf('/') + 1));
                else newTotal = c.getContentLengthLong();

                boolean resumable = ranges && progress.length() > 0 && newTotal == total
                        && newValidator.equals(validator) && file.exists();
                total = newTotal;
                validator = newValidator;
                if (!resumable) {
                    done.set(0);
                    if (ranges && total > 0) {
                        chunkSize = Math.max(262144, total / 256);
                        progress = new AtomicLongArray(chunks(total, chunkSize));
                    } else {
                        ranges = false;
                        progress = new AtomicLongArray(0);
                    }
                }
                if (name.isEmpty()) name = name(c.getHeaderField("Content-Disposition"), c.getURL().getPath());
                return c.getURL().toString();
            } finally {
                close(c);
            }
        }
        throw new IOException("تحويلات كتيرة");
    }

    static String name(String disposition, String path) {
        String name = null;
        if (disposition != null) {
            Matcher m = Pattern.compile("filename=\"?([^\";]+)").matcher(disposition);
            if (m.find()) name = m.group(1);
        }
        if (name == null) {
            name = path.substring(path.lastIndexOf('/') + 1);
            try {
                name = URLDecoder.decode(name.replace("+", "%2B"), "UTF-8");
            } catch (Exception ignored) {
                // نستعمل الاسم كما هو
            }
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.length() > 100) name = name.substring(name.length() - 100);
        return name.isEmpty() || name.startsWith(".") ? "download" + name : name;
    }

    /** ينزل في الملف. يرمي InterruptedIOException لو اتوقف. */
    void download(File file) throws IOException {
        String resolved = probe(file);
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            if (ranges) parallel(resolved, out.getChannel());
            else single(resolved, out);
        }
    }

    private void parallel(String resolved, FileChannel out) throws IOException {
        taken = new boolean[progress.length()];
        synchronized (this) {
            while (!stopped && error == null) {
                while (workers < target && next(false) >= 0) {
                    int chunk = next(true);
                    workers++;
                    new Thread(() -> work(resolved, out, chunk)).start();
                }
                if (workers == 0) break;
                pause(500);
            }
            while (workers > 0) pause(100);
        }
        if (stopped) throw new InterruptedIOException("متوقف");
        if (error != null) throw error;
        if (done.get() != total) throw new IOException("الملف ما اكتمل");
    }

    private void pause(int ms) throws InterruptedIOException {
        try {
            wait(ms);
        } catch (InterruptedException e) {
            stopped = true;
            throw new InterruptedIOException("متوقف");
        }
    }

    private long length(int chunk) { return Math.min(chunkSize, total - chunk * chunkSize); }

    private synchronized int next(boolean take) {
        for (int i = 0; i < taken.length; i++) {
            if (!taken[i] && progress.get(i) < length(i)) {
                if (take) taken[i] = true;
                return i;
            }
        }
        return -1;
    }

    private void work(String resolved, FileChannel out, int chunk) {
        byte[] buffer = new byte[32768];
        try {
            while (chunk >= 0 && !stopped && error == null) {
                long start = chunk * chunkSize;
                long end = start + length(chunk) - 1;
                long position = start + progress.get(chunk);
                long before = position;
                IOException problem = null;
                HttpURLConnection c = null;
                try {
                    c = open(resolved, "bytes=" + position + "-" + end);
                    if (!validator.isEmpty()) c.setRequestProperty("If-Range", validator);
                    int code = c.getResponseCode();
                    String range = code == 206 ? c.getHeaderField("Content-Range") : null;
                    if (range == null || !range.startsWith("bytes " + position + "-")) {
                        throw new IOException("السيرفر رفض إكمال الجزء (" + code + ")");
                    }
                    try (InputStream in = c.getInputStream()) {
                        int n;
                        while (position <= end && !stopped
                                && (n = in.read(buffer, 0, (int) Math.min(buffer.length, end - position + 1))) > 0) {
                            ByteBuffer data = ByteBuffer.wrap(buffer, 0, n);
                            long at = position;
                            while (data.hasRemaining()) at += out.write(data, at);
                            position += n;
                            progress.addAndGet(chunk, n);
                            done.addAndGet(n);
                        }
                    }
                } catch (IOException e) {
                    problem = e;
                } finally {
                    if (c != null) close(c);
                }
                if (position > end) {
                    synchronized (this) {
                        fails = 0;
                        if (++streak >= 4 && target < MAX_WORKERS) {
                            target++;
                            streak = 0;
                        }
                        if (workers > target) return;
                    }
                    chunk = next(true);
                } else if (!stopped) {
                    synchronized (this) {
                        streak = 0;
                        fails = position > before ? 0 : fails + 1;
                        if (target > MIN_WORKERS) target--;
                        if (fails >= MAX_FAILS) {
                            error = problem != null ? problem : new IOException("الشبكة قطعت");
                            return;
                        }
                        if (workers > target) {
                            taken[chunk] = false;
                            return;
                        }
                    }
                    Thread.sleep(retryDelayMs);
                }
            }
        } catch (InterruptedException e) {
            stopped = true;
        } finally {
            synchronized (this) {
                workers--;
                notifyAll();
            }
        }
    }

    /** السيرفر ما بيدعم Range: اتصال واحد ومن البداية. */
    private void single(String resolved, RandomAccessFile out) throws IOException {
        done.set(0);
        out.setLength(0);
        HttpURLConnection c = open(resolved, null);
        synchronized (this) { workers = 1; }
        try (InputStream in = c.getInputStream()) {
            byte[] buffer = new byte[32768];
            int n;
            while (!stopped && (n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                done.addAndGet(n);
            }
            if (stopped) throw new InterruptedIOException("متوقف");
            if (total >= 0 && done.get() != total) throw new IOException("الملف ما اكتمل");
        } finally {
            synchronized (this) { workers = 0; }
            close(c);
        }
    }

    static String sha256(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
            StringBuilder s = new StringBuilder();
            for (byte b : digest.digest()) s.append(String.format(java.util.Locale.US, "%02x", b & 0xFF));
            return s.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
