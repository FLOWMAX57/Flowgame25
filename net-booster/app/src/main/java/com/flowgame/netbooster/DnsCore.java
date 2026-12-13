package com.flowgame.netbooster;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** منطق الـDNS وحزم الشبكة (Java عادي بدون أندرويد). */
public final class DnsCore {
    private static final Random RANDOM = new Random();
    static int port = 53;

    /** يستثني السوكت من الـVPN. */
    public interface Protector { void protect(DatagramSocket socket); }

    public static byte[] buildQuery(String domain) {
        byte[] out = new byte[12 + domain.length() + 2 + 4];
        out[0] = (byte) RANDOM.nextInt(256);
        out[1] = (byte) RANDOM.nextInt(256);
        out[2] = 1;  // recursion desired
        out[5] = 1;  // one question
        int p = 12;
        for (String label : domain.split("\\.")) {
            out[p++] = (byte) label.length();
            for (char c : label.toCharArray()) out[p++] = (byte) c;
        }
        p++;
        out[p + 1] = 1; // type A
        out[p + 3] = 1; // class IN
        return out;
    }

    /** نهاية قسم السؤال، أو -1 لو الرسالة غير صالحة. */
    static int questionEnd(byte[] m) {
        if (m.length < 17 || m[4] != 0 || m[5] != 1) return -1;
        int p = 12;
        while (p < m.length && m[p] != 0) {
            if ((m[p] & 0xC0) != 0) return -1;
            p += (m[p] & 0xFF) + 1;
        }
        return p + 5 <= m.length ? p + 5 : -1;
    }

    static String key(byte[] m, int end) {
        char[] k = new char[end - 12];
        for (int i = 12; i < end; i++) {
            int c = m[i] & 0xFF;
            if (i < end - 4 && c >= 'A' && c <= 'Z') c += 32;
            k[i - 12] = (char) c;
        }
        return new String(k);
    }

    private static boolean answers(byte[] query, byte[] reply) {
        int q = questionEnd(query), r = questionEnd(reply);
        return q > 0 && q == r && query[0] == reply[0] && query[1] == reply[1]
                && (reply[2] & 0x80) != 0 && key(query, q).equals(key(reply, r));
    }

    /**
     * يرسل السؤال لكل السيرفرات في نفس اللحظة ويرجع أول رد صالح.
     * ردود الفشل (SERVFAIL / REFUSED) لا تفوز إلا لو ما جا غيرها.
     */
    public static byte[] race(byte[] query, List<InetAddress> servers, int timeoutMs, Protector protector)
            throws IOException {
        try (DatagramSocket socket = new DatagramSocket()) {
            if (protector != null) protector.protect(socket);
            int sent = 0;
            for (InetAddress server : servers) {
                try {
                    socket.send(new DatagramPacket(query, query.length, server, port));
                    sent++;
                } catch (IOException ignored) {
                    // مثلاً سيرفر IPv6 على شبكة بدونه
                }
            }
            if (sent == 0) return null;
            long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
            byte[] buffer = new byte[4096];
            byte[] failure = null;
            int failures = 0;
            while (true) {
                int left = (int) ((deadline - System.nanoTime()) / 1_000_000L);
                if (left <= 0) return failure;
                socket.setSoTimeout(left);
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (java.net.SocketTimeoutException e) {
                    return failure;
                }
                if (!servers.contains(packet.getAddress())) continue;
                byte[] reply = Arrays.copyOf(buffer, packet.getLength());
                if (!answers(query, reply)) continue;
                int code = reply[3] & 0x0F;
                if (code == 0 || code == 3) return reply;
                failure = reply;
                if (++failures >= sent) return failure;
            }
        }
    }

    /** للردود المقطوعة (TC) نعيد السؤال عبر TCP. */
    public static byte[] tcpQuery(byte[] query, InetAddress server, int timeoutMs,
                                  java.util.function.Consumer<Socket> protector) throws IOException {
        try (Socket socket = new Socket()) {
            socket.bind(null);
            if (protector != null) protector.accept(socket);
            socket.connect(new InetSocketAddress(server, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeShort(query.length);
            out.write(query);
            out.flush();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            byte[] reply = new byte[in.readUnsignedShort()];
            in.readFully(reply);
            return answers(query, reply) ? reply : null;
        }
    }

    /** قياس واحد: زمن رد السيرفر بالملي ثانية، أو -1 لو ما رد. */
    public static int probe(InetAddress server, Protector protector, int timeoutMs) {
        long start = System.nanoTime();
        try {
            byte[] reply = race(buildQuery("google.com"), java.util.Collections.singletonList(server),
                    timeoutMs, protector);
            return reply == null ? -1 : (int) ((System.nanoTime() - start) / 1_000_000L);
        } catch (IOException e) {
            return -1;
        }
    }

    public static final class Result {
        public final InetAddress server;
        public final int medianMs;
        public final int lost;
        public final int total;
        Result(InetAddress server, int medianMs, int lost, int total) {
            this.server = server;
            this.medianMs = medianMs;
            this.lost = lost;
            this.total = total;
        }
        /** الأقل أفضل: الزمن + غرامة لكل رد ضائع. */
        public int score() { return lost == total ? Integer.MAX_VALUE : medianMs + lost * 400; }
    }

    static final String[] TEST_DOMAINS = {
            "facebook.com", "graph.facebook.com", "web.whatsapp.com", "mmg.whatsapp.net",
            "instagram.com", "tiktok.com"};

    private static final String[] SOCIAL = {
            "facebook.com", "facebook.net", "fbcdn.net", "fbsbx.com", "messenger.com", "whatsapp.com",
            "whatsapp.net", "instagram.com", "cdninstagram.com", "tiktok.com", "tiktokcdn.com", "tiktokv.com",
            "telegram.org", "t.me", "snapchat.com", "sc-cdn.net", "twitter.com", "x.com", "twimg.com"};

    /** هل السؤال عن تطبيق تواصل اجتماعي؟ */
    public static boolean isSocial(byte[] query) {
        int end = questionEnd(query);
        if (end < 0) return false;
        StringBuilder name = new StringBuilder();
        for (int p = 12; query[p] != 0; p += (query[p] & 0xFF) + 1) {
            name.append('.');
            for (int i = 1; i <= (query[p] & 0xFF); i++) name.append((char) (query[p + i] & 0xFF));
        }
        String full = name.toString().toLowerCase(java.util.Locale.ROOT);
        for (String domain : SOCIAL) if (full.endsWith("." + domain)) return true;
        return false;
    }

    public static Result measure(InetAddress server, Protector protector) {
        List<Integer> times = new ArrayList<>();
        for (String domain : TEST_DOMAINS) {
            long start = System.nanoTime();
            try {
                byte[] reply = race(buildQuery(domain), java.util.Collections.singletonList(server), 2000, protector);
                if (reply != null && (reply[3] & 0x0F) == 0) {
                    times.add((int) ((System.nanoTime() - start) / 1_000_000L));
                }
            } catch (IOException ignored) {
                // يُحسب ضائع
            }
        }
        java.util.Collections.sort(times);
        int median = times.isEmpty() ? 0 : times.get(times.size() / 2);
        return new Result(server, median, TEST_DOMAINS.length - times.size(), TEST_DOMAINS.length);
    }

    /** يقيس كل السيرفرات بالتوازي ويرتبها من الأسرع. */
    public static List<Result> benchmark(List<InetAddress> servers, Protector protector) {
        Result[] results = new Result[servers.size()];
        Thread[] threads = new Thread[servers.size()];
        for (int i = 0; i < threads.length; i++) {
            final int n = i;
            threads[i] = new Thread(() -> results[n] = measure(servers.get(n), protector));
            threads[i].start();
        }
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < threads.length; i++) {
            try {
                threads[i].join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return out;
            }
            if (results[i] != null) out.add(results[i]);
        }
        out.sort((a, b) -> Integer.compare(a.score(), b.score()));
        return out;
    }

    /** ذاكرة مؤقتة للردود الناجحة. */
    public static final class Cache {
        private static final class Cached {
            final byte[] reply;
            final long expires;
            Cached(byte[] reply, long expires) { this.reply = reply; this.expires = expires; }
        }

        private final Map<String, Cached> map = new LinkedHashMap<String, Cached>(64, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Cached> e) { return size() > 500; }
        };

        public byte[] get(byte[] query, long nowMs) { return get(query, nowMs, 0); }

        /** maxStaleMs: نقبل رد منتهي حديثاً (للسوشيال) ونحدثه في الخلفية. */
        public synchronized byte[] get(byte[] query, long nowMs, long maxStaleMs) {
            int end = questionEnd(query);
            if (end < 0) return null;
            Cached entry = map.get(key(query, end));
            if (entry == null || entry.expires + maxStaleMs <= nowMs) return null;
            byte[] reply = entry.reply.clone();
            reply[0] = query[0];
            reply[1] = query[1];
            System.arraycopy(query, 12, reply, 12, end - 12);
            return reply;
        }

        public synchronized void put(byte[] reply, long nowMs) {
            int end = questionEnd(reply);
            if (end < 0 || (reply[3] & 0x0F) != 0 || (reply[2] & 0x02) != 0) return;
            int ttl = minTtl(reply, end);
            if (ttl <= 0) return;
            map.put(key(reply, end), new Cached(reply.clone(), nowMs + Math.min(ttl, 300) * 1000L));
        }

        public synchronized void clear() { map.clear(); }
    }

    /** أقل TTL في قسم الإجابات، أو 0 لو ما في إجابات. */
    static int minTtl(byte[] m, int p) {
        int count = ((m[6] & 0xFF) << 8) | (m[7] & 0xFF);
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            while (p < m.length && m[p] != 0 && (m[p] & 0xC0) != 0xC0) p += (m[p] & 0xFF) + 1;
            if (p >= m.length) return 0;
            p += (m[p] & 0xC0) == 0xC0 ? 2 : 1;
            if (p + 10 > m.length) return 0;
            int ttl = ((m[p + 4] & 0xFF) << 24) | ((m[p + 5] & 0xFF) << 16)
                    | ((m[p + 6] & 0xFF) << 8) | (m[p + 7] & 0xFF);
            min = Math.min(min, Math.max(ttl, 0));
            p += 10 + (((m[p + 8] & 0xFF) << 8) | (m[p + 9] & 0xFF));
        }
        return count == 0 ? 0 : min;
    }

    /** يستخرج رسالة DNS من حزمة IPv4/UDP متجهة للمنفذ 53، أو null. */
    public static byte[] dnsPayload(byte[] p, int length) {
        if (length < 28 || (p[0] >> 4) != 4 || p[9] != 17) return null;
        if ((p[6] & 0x3F) != 0 || p[7] != 0) return null; // مجزأة
        int ip = (p[0] & 0x0F) * 4;
        if (ip < 20 || length < ip + 8) return null;
        if ((((p[ip + 2] & 0xFF) << 8) | (p[ip + 3] & 0xFF)) != 53) return null;
        int udp = ((p[ip + 4] & 0xFF) << 8) | (p[ip + 5] & 0xFF);
        if (udp < 8 || ip + udp > length) return null;
        return Arrays.copyOfRange(p, ip + 8, ip + udp);
    }

    /** يبني حزمة الرد بعكس العناوين والمنافذ. */
    public static byte[] responsePacket(byte[] request, byte[] dns) {
        int ip = (request[0] & 0x0F) * 4;
        byte[] out = new byte[28 + dns.length];
        out[0] = 0x45;
        out[2] = (byte) (out.length >> 8);
        out[3] = (byte) out.length;
        out[8] = 64;
        out[9] = 17;
        System.arraycopy(request, 16, out, 12, 4);
        System.arraycopy(request, 12, out, 16, 4);
        int sum = 0;
        for (int i = 0; i < 20; i += 2) sum += ((out[i] & 0xFF) << 8) | (out[i + 1] & 0xFF);
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        out[10] = (byte) (~sum >> 8);
        out[11] = (byte) ~sum;
        System.arraycopy(request, ip + 2, out, 20, 2);
        System.arraycopy(request, ip, out, 22, 2);
        int udp = 8 + dns.length;
        out[24] = (byte) (udp >> 8);
        out[25] = (byte) udp;
        // checksum = 0 مسموح في UDP فوق IPv4
        System.arraycopy(dns, 0, out, 28, dns.length);
        return out;
    }
}
