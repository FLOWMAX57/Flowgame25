package com.flowgame.netbooster;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** التطبيقات البتفضل شغالة في وضع الألعاب ووضع السوشيال. */
final class Apps {
    private static final List<String> GAMES = Arrays.asList(
            "com.dts.freefireth", "com.dts.freefiremax", "com.tencent.ig", "com.tencent.iglite",
            "com.pubg.imobile", "com.pubg.krmobile", "com.vng.pubgmobile", "com.rekoo.pubgm",
            "com.activision.callofduty.shooter", "com.mobile.legends", "com.supercell.clashofclans",
            "com.supercell.clashroyale", "com.roblox.client");

    private static final List<String> SOCIAL = Arrays.asList(
            "com.whatsapp", "com.whatsapp.w4b", "com.facebook.katana", "com.facebook.lite",
            "com.facebook.orca", "com.facebook.mlite", "com.zhiliaoapp.musically",
            "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill", "com.google.android.youtube",
            "com.google.android.apps.youtube.music", "org.telegram.messenger", "org.thunderdog.challegram",
            "com.instagram.android", "com.instagram.lite", "com.snapchat.android", "com.twitter.android",
            "com.android.chrome", "com.android.vending");

    /** خدمات ضرورية للإشعارات وتسجيل الدخول ما بنوقفها. */
    private static final List<String> SYSTEM = Arrays.asList(
            "com.google.android.gms", "com.google.android.gsf", "com.google.android.play.games",
            "com.android.providers.downloads");

    static boolean installed(Context context, String app) {
        try {
            context.getPackageManager().getApplicationInfo(app, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    static String label(Context context, String app) {
        PackageManager pm = context.getPackageManager();
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(app, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return app;
        }
    }

    /** كل التطبيقات الليها أيقونة، بالاسم. */
    static Map<String, String> launchable(Context context) {
        PackageManager pm = context.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<String[]> found = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ResolveInfo info : pm.queryIntentActivities(main, 0)) {
            String app = info.activityInfo.packageName;
            if (!app.equals(context.getPackageName()) && seen.add(app)) {
                found.add(new String[]{app, label(context, app)});
            }
        }
        found.sort((a, b) -> a[1].compareToIgnoreCase(b[1]));
        Map<String, String> out = new LinkedHashMap<>();
        for (String[] f : found) out.put(f[0], f[1]);
        return out;
    }

    private static Set<String> detect(Context context, String mode) {
        Set<String> out = new LinkedHashSet<>();
        for (String app : mode.equals("games") ? GAMES : SOCIAL) {
            if (installed(context, app)) out.add(app);
        }
        if (mode.equals("games") && Build.VERSION.SDK_INT >= 26) {
            for (String app : launchable(context).keySet()) {
                try {
                    if (context.getPackageManager().getApplicationInfo(app, 0).category
                            == ApplicationInfo.CATEGORY_GAME) out.add(app);
                } catch (PackageManager.NameNotFoundException ignored) {
                    // اتمسح للتو
                }
            }
        }
        return out;
    }

    /** اختيار المستخدم، ولو ما اختار: المكتشف تلقائياً. */
    static Set<String> selected(Context context, String mode) {
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        Set<String> saved = prefs.getStringSet("apps_" + mode, null);
        if (saved == null) return detect(context, mode);
        Set<String> out = new LinkedHashSet<>();
        for (String app : saved) if (installed(context, app)) out.add(app);
        return out;
    }

    static void select(Context context, String mode, Set<String> apps) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putStringSet("apps_" + mode, apps).apply();
    }

    static List<String> system() { return SYSTEM; }
}
