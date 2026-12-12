package com.flowgame.netbooster;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** تنزيل ملف على أجزاء متوازية مع إكمال تلقائي عند انقطاع الشبكة (Java عادي). */
final class Downloader {
    private static final int PARTS = 8;
    private static final int MAX_FAILS = 20;
    int retryDelayMs = 3000;
    int readTimeoutMs = 20000;

    final AtomicLong done = new AtomicLong();
    volatile long total = -1;
    volatile boolean cancelled;
    private volatile IOException error;

    private String url;
    private boolean ranges;
    private String validator;
    String fileName = "download";
    String contentType;

    private HttpURLConnection open(String address, String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(readTimeoutMs);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (range != null) c.setRequestProperty("Range", range);
        return c;
    }

    /** يعرف حجم الملف واسمه وهل السيرفر بيدعم التقسيم. */
    void probe(String address) throws IOException {
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = open(address, "bytes=0-0");
            try {
                int code = c.getResponseCode();
                String location = c.getHeaderField("Location");
                if (code >= 300 && code < 400 && location != null) {
                    // تحويل بين http و https ما بيتم تلقائياً
                    address = new URL(new URL(address), location).toString();
                    continue;
                }
                if (code != 200 && code != 206) throw new IOException("السيرفر رد بـ " + code);
                url = c.getURL().toString();
                contentType = c.getContentType();
                String etag = c.getHeaderField("ETag");
                validator = etag != null && !etag.startsWith("W/") ? etag : c.getHeaderField("Last-Modified");
                String contentRange = c.getHeaderField("Content-Range");
                if (code == 206 && contentRange != null && contentRange.matches("bytes 0-0/\\d+")) {
                    ranges = true;
                    total = Long.parseLong(contentRange.substring(contentRange.indexOf('/') + 1));
                } else {
                    total = c.getContentLengthLong();
                }
                fileName = name(c.getHeaderField("Content-Disposition"), c.getURL().getPath());
                return;
            } finally {
                c.disconnect();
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

    /** ينزل الملف في القناة. لازم تنادي probe قبلها. */
    void download(FileChannel out) throws IOException {
        if (!ranges || total < 1_000_000) {
            single(out);
            return;
        }
        List<Thread> threads = new ArrayList<>();
        long size = total / PARTS;
        for (int i = 0; i < PARTS; i++) {
            long from = i * size;
            long to = i == PARTS - 1 ? total - 1 : from + size - 1;
            Thread t = new Thread(() -> part(out, from, to));
            threads.add(t);
            t.start();
        }
        try {
            for (Thread t : threads) t.join();
        } catch (InterruptedException e) {
            cancelled = true;
            throw new InterruptedIOException();
        }
        if (cancelled) throw new InterruptedIOException("اتلغى");
        if (error != null) throw error;
    }

    private void part(FileChannel out, long from, long to) {
        long position = from;
        int fails = 0;
        byte[] buffer = new byte[65536];
        while (position <= to && !cancelled && error == null) {
            long before = position;
            IOException problem = null;
            HttpURLConnection c = null;
            try {
                c = open(url, "bytes=" + position + "-" + to);
                if (validator != null) c.setRequestProperty("If-Range", validator);
                String contentRange = c.getResponseCode() == 206 ? c.getHeaderField("Content-Range") : null;
                if (contentRange == null || !contentRange.startsWith("bytes " + position + "-")) {
                    throw new IOException("السيرفر رفض إكمال الجزء (" + c.getResponseCode() + ")");
                }
                try (InputStream in = c.getInputStream()) {
                    int n;
                    while (position <= to && !cancelled && error == null
                            && (n = in.read(buffer, 0, (int) Math.min(buffer.length, to - position + 1))) > 0) {
                        write(out, buffer, n, position);
                        position += n;
                        done.addAndGet(n);
                    }
                }
            } catch (IOException e) {
                problem = e;
            } finally {
                if (c != null) c.disconnect();
            }
            if (position > to) return;
            fails = position > before ? 0 : fails + 1;
            if (fails >= MAX_FAILS) {
                error = problem != null ? problem : new IOException("الشبكة قطعت");
                return;
            }
            try {
                Thread.sleep(retryDelayMs);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void single(FileChannel out) throws IOException {
        HttpURLConnection c = open(url, null);
        try (InputStream in = c.getInputStream()) {
            byte[] buffer = new byte[65536];
            long position = 0;
            int n;
            while (!cancelled && (n = in.read(buffer)) > 0) {
                write(out, buffer, n, position);
                position += n;
                done.addAndGet(n);
            }
            if (cancelled) throw new InterruptedIOException("اتلغى");
            if (total >= 0 && position != total) throw new IOException("الملف ما اكتمل");
        } finally {
            c.disconnect();
        }
    }

    private static void write(FileChannel out, byte[] data, int length, long position) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(data, 0, length);
        while (b.hasRemaining()) position += out.write(b, position);
    }
}
