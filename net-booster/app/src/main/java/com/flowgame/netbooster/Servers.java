package com.flowgame.netbooster;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.telephony.TelephonyManager;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/** سيرفرات DNS ومعلومات الشبكة الحالية. */
final class Servers {
    static final String VIRTUAL_DNS = "10.111.222.2";

    static final String[][] PUBLIC = {
            {"Cloudflare", "1.1.1.1"}, {"Cloudflare 2", "1.0.0.1"},
            {"Google", "8.8.8.8"}, {"Google 2", "8.8.4.4"},
            {"Quad9", "9.9.9.9"}, {"OpenDNS", "208.67.222.222"}};

    static final String[][] AD_BLOCK = {
            {"AdGuard", "94.140.14.14"}, {"AdGuard 2", "94.140.15.15"}};

    private static final long FRESH_MS = 6 * 60 * 60 * 1000L;

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static boolean adBlock(Context context) { return prefs(context).getBoolean("adblock", false); }

    /** "auto" أو عنوان اختاره المستخدم. */
    static String manual(Context context) { return prefs(context).getString("dns", "auto"); }

    static List<InetAddress> candidates(Context context) {
        boolean adBlock = adBlock(context);
        List<InetAddress> out = new ArrayList<>();
        for (String[] s : adBlock ? AD_BLOCK : PUBLIC) out.add(parse(s[1]));
        if (!adBlock) {
            // DNS شركة الاتصالات نفسها، أحياناً هو الأسرع
            for (InetAddress a : system(context)) {
                if (!out.contains(a) && !VIRTUAL_DNS.equals(a.getHostAddress())) out.add(a);
            }
        }
        return out;
    }

    /** السيرفرين البنبدأ بيهم: اختيار المستخدم، أو آخر نتيجة محفوظة للشبكة دي. */
    static List<InetAddress> start(Context context) {
        List<InetAddress> out = new ArrayList<>();
        String manual = manual(context);
        if (!manual.equals("auto")) out.add(parse(manual));
        else out.addAll(saved(context));
        for (InetAddress a : candidates(context)) {
            if (out.size() >= 2) break;
            if (!out.contains(a)) out.add(a);
        }
        return out;
    }

    static List<InetAddress> saved(Context context) {
        String[] value = prefs(context).getString("best_" + networkKey(context), "").split("\\|");
        List<InetAddress> out = new ArrayList<>();
        if (value.length == 3 && System.currentTimeMillis() - Long.parseLong(value[1]) < FRESH_MS
                && value[2].equals(Boolean.toString(adBlock(context)))) {
            for (String ip : value[0].split(",")) out.add(parse(ip));
        }
        return out;
    }

    static void save(Context context, List<InetAddress> best) {
        StringBuilder ips = new StringBuilder();
        for (InetAddress a : best) ips.append(ips.length() == 0 ? "" : ",").append(a.getHostAddress());
        prefs(context).edit().putString("best_" + networkKey(context),
                ips + "|" + System.currentTimeMillis() + "|" + adBlock(context)).apply();
    }

    private static NetworkCapabilities capabilities(Context context) {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network active = cm.getActiveNetwork();
        return active == null ? null : cm.getNetworkCapabilities(active);
    }

    static String transport(Context context) {
        NetworkCapabilities c = capabilities(context);
        if (c == null) return "ما في شبكة";
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "واي فاي";
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "بيانات الموبايل";
        return "شبكة أخرى";
    }

    static boolean online(Context context) {
        NetworkCapabilities c = capabilities(context);
        return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    /** تقدير النظام نفسه، ما قياس سرعة. */
    static int estimatedKbps(Context context) {
        NetworkCapabilities c = capabilities(context);
        return c == null ? 0 : c.getLinkDownstreamBandwidthKbps();
    }

    static String operator(Context context) {
        TelephonyManager phone = context.getSystemService(TelephonyManager.class);
        String name = phone == null ? null : phone.getNetworkOperatorName();
        return name == null ? "" : name;
    }

    static String networkKey(Context context) {
        String transport = transport(context);
        return transport.equals("واي فاي") ? "wifi" : transport + "_" + operator(context);
    }

    private static LinkProperties link(Context context) {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network active = cm.getActiveNetwork();
        return active == null ? null : cm.getLinkProperties(active);
    }

    static List<InetAddress> system(Context context) {
        LinkProperties link = link(context);
        return link == null ? new ArrayList<>() : link.getDnsServers();
    }

    /** لو "DNS الخاص" مضبوط على اسم، الـDNS بتاعنا ما بيشتغل. */
    static String privateDns(Context context) {
        LinkProperties link = link(context);
        return android.os.Build.VERSION.SDK_INT >= 28 && link != null ? link.getPrivateDnsServerName() : null;
    }

    static String name(InetAddress address) { return name(address.getHostAddress()); }

    static String name(String ip) {
        for (String[][] list : new String[][][]{PUBLIC, AD_BLOCK}) {
            for (String[] s : list) if (s[1].equals(ip)) return s[0];
        }
        return "DNS الشبكة";
    }

    static InetAddress parse(String ip) {
        try {
            return InetAddress.getByName(ip);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }
}
