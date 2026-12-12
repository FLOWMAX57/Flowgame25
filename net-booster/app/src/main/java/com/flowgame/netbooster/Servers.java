package com.flowgame.netbooster;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/** قائمة سيرفرات DNS. */
final class Servers {
    static final String VIRTUAL_DNS = "10.111.222.2";

    private static final String[][] PUBLIC = {
            {"Cloudflare", "1.1.1.1"}, {"Cloudflare 2", "1.0.0.1"},
            {"Google", "8.8.8.8"}, {"Google 2", "8.8.4.4"},
            {"Quad9", "9.9.9.9"}, {"OpenDNS", "208.67.222.222"}};

    private static final String[][] AD_BLOCK = {
            {"AdGuard", "94.140.14.14"}, {"AdGuard 2", "94.140.15.15"}};

    static List<InetAddress> candidates(Context context, boolean adBlock) {
        List<InetAddress> out = new ArrayList<>();
        for (String[] s : adBlock ? AD_BLOCK : PUBLIC) out.add(parse(s[1]));
        if (!adBlock) {
            // DNS شركة الاتصالات نفسها، أحياناً هو الأسرع
            for (InetAddress a : network(context)) {
                if (!out.contains(a) && !VIRTUAL_DNS.equals(a.getHostAddress())) out.add(a);
            }
        }
        return out;
    }

    private static List<InetAddress> network(Context context) {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network active = cm.getActiveNetwork();
        LinkProperties link = active == null ? null : cm.getLinkProperties(active);
        return link == null ? new ArrayList<>() : link.getDnsServers();
    }

    static String name(InetAddress address) {
        String ip = address.getHostAddress();
        for (String[][] list : new String[][][]{PUBLIC, AD_BLOCK}) {
            for (String[] s : list) if (s[1].equals(ip)) return s[0];
        }
        return "DNS الشبكة";
    }

    private static InetAddress parse(String ip) {
        try {
            return InetAddress.getByName(ip);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }
}
