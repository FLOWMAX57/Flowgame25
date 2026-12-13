package com.flowgame.netbooster;

import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** اختبارات المنطق بدون أندرويد. */
public class CoreTest {
    static void ok(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
        System.out.println("OK " + what);
    }

    public static void main(String[] args) throws Exception {
        dns();
        stats();
        download();
        System.exit(0);
    }

    static void dns() throws Exception {
        DatagramSocket socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        DnsCore.port = socket.getLocalPort();
        Thread server = new Thread(() -> {
            byte[] buffer = new byte[512];
            try {
                while (true) {
                    DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                    socket.receive(p);
                    byte[] reply = Arrays.copyOf(buffer, p.getLength() + 16);
                    reply[2] = (byte) 0x81;
                    reply[3] = (byte) 0x80;
                    reply[7] = 1;
                    byte[] answer = {(byte) 0xC0, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 1, 2, 3, 4};
                    System.arraycopy(answer, 0, reply, p.getLength(), 16);
                    socket.send(new DatagramPacket(reply, reply.length, p.getSocketAddress()));
                }
            } catch (IOException ignored) {
                // انتهى الاختبار
            }
        });
        server.setDaemon(true);
        server.start();
        InetAddress good = InetAddress.getByName("127.0.0.1");
        InetAddress dead = InetAddress.getByName("127.0.0.9");
        byte[] q = DnsCore.buildQuery("Google.com");
        byte[] r = DnsCore.race(q, Arrays.asList(dead, good), 1000, null);
        ok(r != null && r[0] == q[0] && r[1] == q[1], "dns race");
        DnsCore.Cache cache = new DnsCore.Cache();
        cache.put(r, 0);
        byte[] q2 = DnsCore.buildQuery("google.com");
        ok(cache.get(q2, 1000) != null && cache.get(q2, 61000) == null, "cache ttl");
        ok(cache.get(q2, 61000, 5000) != null, "stale");
        ok(DnsCore.isSocial(DnsCore.buildQuery("web.WhatsApp.com"))
                && !DnsCore.isSocial(DnsCore.buildQuery("notfacebook.com")), "social match");
        ok(DnsCore.probe(good, null, 500) >= 0 && DnsCore.probe(dead, null, 200) == -1, "probe");
        byte[] ip = new byte[28 + q.length];
        ip[0] = 0x45;
        ip[9] = 17;
        ip[23] = 53;
        ip[25] = (byte) (8 + q.length);
        System.arraycopy(q, 0, ip, 28, q.length);
        ok(Arrays.equals(DnsCore.dnsPayload(ip, ip.length), q), "parse packet");
    }

    static void stats() {
        NetStats s = new NetStats();
        for (int ms : new int[]{100, 120, -1, 90, 110}) s.add(ms);
        ok(s.lossPercent() == 20 && s.min() == 90 && s.max() == 120 && s.jitter() == 20, "stats");
    }

    static void download() throws Exception {
        byte[] data = new byte[5_000_017];
        new Random(1).nextBytes(data);
        AtomicInteger requests = new AtomicInteger();
        int[] delay = {0};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", x -> {
            String header = x.getRequestHeaders().getFirst("Range");
            int from = 0, to = data.length - 1;
            boolean range = header != null && !x.getRequestURI().getPath().startsWith("/plain");
            if (range) {
                String[] p = header.substring(6).split("-");
                from = Integer.parseInt(p[0]);
                to = Integer.parseInt(p[1]);
                x.getResponseHeaders().add("Content-Range", "bytes " + from + "-" + to + "/" + data.length);
            }
            int length = to - from + 1;
            x.sendResponseHeaders(range ? 206 : 200, length);
            boolean cut = range && length > 1000 && requests.incrementAndGet() % 6 == 0;
            try (OutputStream out = x.getResponseBody()) {
                Thread.sleep(delay[0]);
                out.write(data, from, cut ? length / 2 : length);
                out.flush();
            } catch (IOException | InterruptedException ignored) {
                // قطع مقصود
            }
            x.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        for (String path : new String[]{"/my%20file.bin", "/plain.bin"}) {
            Downloader d = downloader(base + path);
            File file = Files.createTempFile("dl", null).toFile();
            d.download(file);
            ok(Arrays.equals(Files.readAllBytes(file.toPath()), data), "download " + d.name);
            file.delete();
        }

        // إيقاف في النص ثم استكمال بكائن جديد (كأن التطبيق اتقفل)
        delay[0] = 150;
        Downloader first = downloader(base + "/resume.bin");
        File file = Files.createTempFile("dl", null).toFile();
        new Thread(() -> {
            while (first.done.get() < 1_000_000) Thread.yield();
            first.stop();
        }).start();
        boolean stopped = false;
        try {
            first.download(file);
        } catch (InterruptedIOException e) {
            stopped = true;
        }
        ok(stopped && first.done.get() < data.length, "pause");
        delay[0] = 0;
        Downloader second = downloader(base + "/resume.bin");
        second.restore(first.total, first.chunkSize, first.validator, first.saveProgress());
        long kept = second.done.get();
        second.download(file);
        ok(kept >= 1_000_000 && Arrays.equals(Files.readAllBytes(file.toPath()), data), "resume");
        ok(Downloader.sha256(file).length() == 64, "sha256");

        Downloads list = new Downloads(Files.createTempDirectory("list").toFile());
        Downloads.Item item = new Downloads.Item();
        item.id = "1";
        item.url = base;
        item.progress = "1,2,3";
        list.save(item);
        ok(list.list().size() == 1 && list.load("1").progress.equals("1,2,3"), "list persisted");
        list.remove("1");
        ok(list.list().isEmpty(), "list removed");
        server.stop(0);
    }

    static Downloader downloader(String url) {
        Downloader d = new Downloader(url);
        d.retryDelayMs = 10;
        d.readTimeoutMs = 1000;
        return d;
    }
}
