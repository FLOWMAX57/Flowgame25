package com.flowgame.netbooster;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.telephony.TelephonyManager;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {
    private static final int REQUEST_VPN = 1;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Button power;
    private Button retest;
    private TextView status;
    private TextView stats;
    private TextView servers;
    private EditText link;
    private Button download;
    private TextView downloadStatus;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            render();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int pad = dp(20);
        page.setPadding(pad, pad, pad, pad);

        page.addView(text("تسريع الشبكة", 28, Color.WHITE));
        TelephonyManager phone = getSystemService(TelephonyManager.class);
        String operator = phone == null ? "" : phone.getNetworkOperatorName();
        if (!operator.isEmpty()) page.addView(text("الشريحة: " + operator, 15, Color.LTGRAY));

        power = new Button(this);
        power.setTextSize(24);
        power.setTextColor(Color.WHITE);
        power.setAllCaps(false);
        power.setOnClickListener(v -> toggle());
        LinearLayout.LayoutParams round = new LinearLayout.LayoutParams(dp(170), dp(170));
        round.setMargins(0, dp(28), 0, dp(16));
        page.addView(power, round);

        status = text("", 17, Color.WHITE);
        page.addView(status);
        stats = text("", 14, Color.LTGRAY);
        page.addView(stats);

        Switch adBlock = new Switch(this);
        adBlock.setText("حجب الإعلانات (يوفر البيانات)  ");
        adBlock.setTextColor(Color.WHITE);
        adBlock.setPadding(0, dp(20), 0, dp(8));
        adBlock.setChecked(getSharedPreferences("settings", MODE_PRIVATE).getBoolean("adblock", false));
        adBlock.setOnCheckedChangeListener((v, checked) -> {
            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("adblock", checked).apply();
            if (BoostService.running) send(BoostService.ACTION_RETEST);
        });
        page.addView(adBlock);

        RadioGroup modes = new RadioGroup(this);
        String[][] options = {
                {"normal", "عادي: كل التطبيقات شغالة"},
                {"games", "🎮 وضع الألعاب: فري فاير وببجي"},
                {"social", "وضع السوشيال والتنزيل"}};
        String selected = getSharedPreferences("settings", MODE_PRIVATE).getString("mode", "normal");
        for (String[] option : options) {
            RadioButton button = new RadioButton(this);
            button.setId(View.generateViewId());
            button.setTag(option[0]);
            button.setText(option[1]);
            button.setTextColor(Color.WHITE);
            button.setTextSize(16);
            modes.addView(button);
            if (option[0].equals(selected)) modes.check(button.getId());
        }
        modes.setOnCheckedChangeListener((group, id) -> {
            String mode = (String) group.findViewById(id).getTag();
            getSharedPreferences("settings", MODE_PRIVATE).edit().putString("mode", mode).apply();
            if (BoostService.running) send(BoostService.ACTION_RESTART);
        });
        page.addView(modes);
        page.addView(text("وضع الألعاب ووضع السوشيال بيوقفوا النت عن أي تطبيق خارج الوضع. "
                + "قبل ما تلعب أوقف أي تنزيل.", 13, Color.GRAY));

        TextView title = text("منزّل الملفات السريع", 20, Color.WHITE);
        title.setPadding(0, dp(24), 0, dp(4));
        page.addView(title);
        link = new EditText(this);
        link.setHint("الصق رابط الملف المباشر هنا");
        link.setTextColor(Color.WHITE);
        link.setHintTextColor(Color.GRAY);
        link.setSingleLine(true);
        link.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        page.addView(link, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        download = new Button(this);
        download.setOnClickListener(v -> startDownload());
        page.addView(download);
        downloadStatus = text("", 14, Color.LTGRAY);
        page.addView(downloadStatus);
        fillShared(getIntent());

        retest = new Button(this);
        retest.setText("اختبر السيرفرات تاني");
        retest.setOnClickListener(v -> send(BoostService.ACTION_RETEST));
        page.addView(retest);

        servers = text("", 15, Color.WHITE);
        servers.setPadding(0, dp(12), 0, dp(12));
        page.addView(servers);

        page.addView(text("التطبيق بيسرّع فتح المواقع والتطبيقات عن طريق اختيار أسرع DNS. "
                + "ما بيزيد سرعة التحميل ولا بيقوي التغطية.", 13, Color.GRAY));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(16, 22, 26));
        scroll.setFitsSystemWindows(true);
        scroll.addView(page);
        setContentView(scroll);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
    }

    private void startDownload() {
        if (DownloadService.busy) {
            startService(new Intent(this, DownloadService.class).setAction(DownloadService.ACTION_CANCEL));
            return;
        }
        String url = link.getText().toString().trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            downloadStatus.setText("الرابط لازم يبدأ بـ http أو https");
            return;
        }
        Intent intent = new Intent(this, DownloadService.class).putExtra("url", url);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
        else startService(intent);
    }

    /** لما المستخدم "يشارك" رابط للتطبيق. */
    private void fillShared(Intent intent) {
        String shared = intent == null ? null : intent.getStringExtra(Intent.EXTRA_TEXT);
        if (shared == null) return;
        java.util.regex.Matcher m = android.util.Patterns.WEB_URL.matcher(shared);
        if (m.find()) link.setText(m.group());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        fillShared(intent);
    }

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toggle() {
        if (BoostService.running) {
            send(BoostService.ACTION_STOP);
            return;
        }
        Intent permission = VpnService.prepare(this);
        if (permission != null) {
            startActivityForResult(permission, REQUEST_VPN);
        } else {
            send(null);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == REQUEST_VPN && result == RESULT_OK) send(null);
    }

    private void send(String action) {
        Intent intent = new Intent(this, BoostService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= 26 && !BoostService.ACTION_STOP.equals(action)) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    private void render() {
        boolean on = BoostService.running;
        power.setText(on ? "إيقاف" : "تشغيل");
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(on ? Color.rgb(14, 124, 102) : Color.rgb(70, 80, 88));
        power.setBackground(circle);
        status.setText(on ? "شغال في الخلفية" : "متوقف");
        retest.setVisibility(on ? View.VISIBLE : View.GONE);
        stats.setText(on ? "طلبات: " + BoostService.queries.get()
                + "  •  من الذاكرة: " + BoostService.cacheHits.get()
                + "  •  فشلت: " + BoostService.failures.get() : "");

        StringBuilder list = new StringBuilder();
        if (on && BoostService.results.isEmpty()) list.append("جاري اختبار السيرفرات…");
        int rank = 1;
        for (DnsCore.Result r : BoostService.results) {
            list.append(rank++).append(". ").append(Servers.name(r.server)).append(" — ");
            if (r.lost == r.total) {
                list.append("ما بيرد\n");
            } else {
                list.append(r.medianMs).append(" ms");
                if (r.lost > 0) list.append(" (ضاع ").append(r.lost).append(" من ").append(r.total).append(")");
                list.append('\n');
            }
        }
        servers.setText(list.toString().trim());
        download.setText(DownloadService.busy ? "إلغاء التنزيل" : "نزّل بسرعة");
        downloadStatus.setText(DownloadService.message);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }
}
