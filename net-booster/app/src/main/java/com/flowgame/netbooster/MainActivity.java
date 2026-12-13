package com.flowgame.netbooster;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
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
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
    private static final int REQUEST_VPN = 1;
    private static final int BACKGROUND = Color.rgb(11, 18, 22);
    private static final int CARD = Color.rgb(21, 34, 41);
    private static final int ACCENT = Color.rgb(13, 148, 136);
    private static final int GAME = Color.rgb(217, 119, 6);
    private static final int SOCIAL = Color.rgb(37, 99, 235);
    private static final int OFF = Color.rgb(55, 68, 77);
    private static final int DANGER = Color.rgb(185, 28, 28);
    private static final int MUTED = Color.rgb(148, 163, 184);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Button> nav = new ArrayList<>();
    private ScrollView scroll;
    private LinearLayout page;
    private String current = "home";
    private Runnable updater = () -> { };
    private String linkDraft = "";
    private static volatile boolean testing;
    private static volatile int testStep;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            updater.run();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(BACKGROUND);
        root.setFitsSystemWindows(true);
        scroll = new ScrollView(this);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout bar = new LinearLayout(this);
        bar.setBackgroundColor(CARD);
        String[][] tabs = {{"home", "الرئيسية"}, {"games", "الألعاب"}, {"downloads", "التنزيلات"},
                {"network", "الشبكة"}, {"settings", "الإعدادات"}};
        for (String[] tab : tabs) {
            Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
            b.setText(tab[1]);
            b.setTag(tab[0]);
            b.setTextSize(12);
            b.setPadding(0, 0, 0, 0);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setOnClickListener(v -> show((String) v.getTag()));
            nav.add(b);
            bar.addView(b, new LinearLayout.LayoutParams(0, dp(56), 1));
        }
        root.addView(bar);
        setContentView(root);

        if (state != null) current = state.getString("page", "home");
        else handleIntent(getIntent());
        show(current);
        Update.check(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
    }

    /** رابط "مشاركة" أو فتح من إشعار التنزيل. */
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getStringExtra("page") != null) current = intent.getStringExtra("page");
        String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (shared != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://\\S+").matcher(shared);
            if (m.find()) {
                linkDraft = m.group();
                current = "downloads";
            }
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
        show(current);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("page", current);
    }

    @Override public void onBackPressed() {
        if (!current.equals("home")) show("home");
        else super.onBackPressed();
    }

    private void show(String name) {
        current = name;
        for (Button b : nav) b.setTextColor(name.equals(b.getTag()) ? Color.rgb(45, 212, 191) : MUTED);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        page.setPadding(dp(16), dp(12), dp(16), dp(24));
        updater = () -> { };
        switch (name) {
            case "games": boostPage("games"); break;
            case "social": boostPage("social"); break;
            case "downloads": downloadsPage(); break;
            case "network": networkPage(); break;
            case "settings": settingsPage(); break;
            case "update": updatePage(); break;
            default: homePage();
        }
        scroll.removeAllViews();
        scroll.addView(page);
        scroll.scrollTo(0, 0);
        page.setAlpha(0);
        page.animate().alpha(1).setDuration(180);
        updater.run();
    }

    // ---------- أدوات الواجهة ----------

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private TextView text(LinearLayout parent, String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(3), 0, dp(3));
        parent.addView(t);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(CARD, 14));
        c.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(6), 0, dp(6));
        page.addView(c, p);
        return c;
    }

    private Button button(LinearLayout parent, String label, int color, Runnable click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        b.setBackground(rounded(color, 12));
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(50));
        p.setMargins(0, dp(5), 0, dp(5));
        parent.addView(b, p);
        return b;
    }

    private EditText field(LinearLayout parent, String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(MUTED);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    // ---------- التشغيل ----------

    private void startMode(String mode) {
        if (!mode.equals("normal") && Apps.selected(this, mode).isEmpty()) {
            toast("اختار تطبيق واحد على الأقل");
            chooseApps(mode);
            return;
        }
        Servers.prefs(this).edit().putString("mode", mode).apply();
        Intent permission = VpnService.prepare(this);
        if (permission != null) startActivityForResult(permission, REQUEST_VPN);
        else send(BoostService.running ? BoostService.ACTION_RESTART : null);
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

    private void restartIfRunning() {
        if (BoostService.running) send(BoostService.ACTION_RESTART);
    }

    // ---------- الرئيسية ----------

    private void homePage() {
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_bolt);
        page.addView(logo, new LinearLayout.LayoutParams(-1, dp(64)));
        text(page, "تسريع الشبكة", 26, Color.WHITE).setGravity(Gravity.CENTER);
        text(page, "Network Booster PRO", 13, MUTED).setGravity(Gravity.CENTER);
        TextView network = text(card(), "", 15, Color.WHITE);
        Button newVersion = button(page, "🔄 في تحديث جديد — اضغط هنا", GAME, () -> show("update"));

        Button power = button(page, "تشغيل", ACCENT, () -> {
            if (BoostService.running) send(BoostService.ACTION_STOP);
            else startMode("normal");
        });
        power.setTextSize(22);
        power.getLayoutParams().height = dp(76);
        TextView status = text(card(), "", 15, Color.WHITE);

        button(page, "Gaming PRO — وضع الألعاب", GAME, () -> show("games"));
        button(page, "Download PRO — التنزيلات", OFF, () -> show("downloads"));
        button(page, "Social PRO — التواصل", SOCIAL, () -> show("social"));

        LinearLayout logCard = card();
        text(logCard, "آخر العمليات", 15, Color.WHITE);
        TextView log = text(logCard, "", 12, MUTED);

        updater = () -> {
            newVersion.setVisibility(Update.available(this) ? View.VISIBLE : View.GONE);
            boolean on = BoostService.running;
            String operator = Servers.operator(this);
            network.setText((Servers.online(this) ? "● الإنترنت متصل" : "○ ما في إنترنت")
                    + "\n" + Servers.transport(this) + (operator.isEmpty() ? "" : " • الشريحة: " + operator));
            power.setText(on ? "إيقاف" : "تشغيل");
            power.setBackground(rounded(on ? DANGER : ACCENT, 38));
            StringBuilder s = new StringBuilder(on
                    ? BoostService.modeName(BoostService.runningMode) + " شغال" : "متوقف");
            if (on) {
                s.append("\nDNS: ").append(BoostService.server);
                s.append("\nاستجابة DNS: ").append(BoostService.lastLatency < 0
                        ? "—" : BoostService.lastLatency + " ms");
                if (BoostService.linkDown) s.append("\n⚠ الاتصال مقطوع");
            } else if (!BoostService.problem.isEmpty()) {
                s.append("\n⚠ ").append(BoostService.problem);
            }
            if (Servers.privateDns(this) != null) {
                s.append("\n⚠ \"DNS الخاص\" مفعل في إعدادات التلفون، أقفله عشان DNS التطبيق يشتغل");
            }
            status.setText(s);
            log.setText(App.recent(this, 5));
        };
    }

    // ---------- الألعاب والسوشيال ----------

    private void chooseApps(String mode) {
        Map<String, String> all = Apps.launchable(this);
        String[] apps = all.keySet().toArray(new String[0]);
        String[] labels = all.values().toArray(new String[0]);
        Set<String> selected = new LinkedHashSet<>(Apps.selected(this, mode));
        boolean[] checked = new boolean[apps.length];
        for (int i = 0; i < apps.length; i++) checked[i] = selected.contains(apps[i]);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(mode.equals("games") ? "اختار الألعاب" : "اختار التطبيقات")
                .setMultiChoiceItems(labels, checked, (dialog, i, on) -> {
                    if (on) selected.add(apps[i]);
                    else selected.remove(apps[i]);
                })
                .setPositiveButton("حفظ", (dialog, which) -> {
                    Apps.select(this, mode, selected);
                    if (BoostService.running && BoostService.runningMode.equals(mode)) restartIfRunning();
                    show(current);
                })
                .setNegativeButton("رجوع", null)
                .show();
    }

    private void boostPage(String mode) {
        boolean games = mode.equals("games");
        text(page, games ? "Gaming PRO" : "Social PRO", 24, Color.WHITE);
        text(page, games
                ? "بيخلي الشبكة للعبة بس، وبيوقف النت عن باقي التطبيقات (وده بيوفر البيانات كمان)."
                : "بيخلي الشبكة للتطبيقات المختارة، وبيوقف النت عن الباقي.", 14, MUTED);

        LinearLayout appsCard = card();
        text(appsCard, games ? "الألعاب المختارة" : "التطبيقات المختارة", 15, Color.WHITE);
        StringBuilder names = new StringBuilder();
        for (String app : Apps.selected(this, mode)) {
            if (names.length() > 0) names.append("، ");
            names.append(Apps.label(this, app));
        }
        text(appsCard, names.length() == 0 ? "ما لقينا شي، اختار يدوياً" : names.toString(), 13, MUTED);
        button(appsCard, "اختيار التطبيقات", OFF, () -> chooseApps(mode));

        String startLabel = games ? "تشغيل Gaming PRO" : "تشغيل Social PRO";
        Button toggle = button(page, startLabel, games ? GAME : SOCIAL, () -> {
            if (BoostService.running && BoostService.runningMode.equals(mode)) send(BoostService.ACTION_STOP);
            else startMode(mode);
        });

        LinearLayout live = card();
        text(live, "مراقبة الاتصال", 15, Color.WHITE);
        TextView monitor = text(live, "", 14, Color.WHITE);
        text(live, "الأرقام دي مقاسة لسيرفر DNS، ما لسيرفر اللعبة. بينق اللعبة بتشوفه جوه اللعبة.", 12, MUTED);

        LinearLayout report = card();
        text(report, "تقرير آخر جلسة", 15, Color.WHITE);
        TextView last = text(report, "", 13, MUTED);

        if (games) {
            text(page, "مهم: سجل دخولك في اللعبة قبل التشغيل، لأن فيسبوك والمتصفح بيتوقفوا. "
                    + "وأوقف أي تنزيل قبل ما تلعب.", 13, MUTED);
        }

        updater = () -> {
            boolean on = BoostService.running && BoostService.runningMode.equals(mode);
            toggle.setText(on ? "إيقاف والرجوع للوضع الطبيعي" : startLabel);
            toggle.setBackground(rounded(on ? DANGER : games ? GAME : SOCIAL, 12));
            monitor.setText(!on ? (BoostService.problem.isEmpty() ? "الوضع متوقف" : BoostService.problem)
                    : (BoostService.linkDown ? "⚠ الاتصال مقطوع" : "● متصل")
                    + "\n" + BoostService.session.summary() + "\nانقطاعات: " + BoostService.disconnects);
            last.setText(Servers.prefs(this).getString("report_" + mode, "لسه ما في تقرير"));
        };
    }

    // ---------- التنزيلات ----------

    private void command(String action, String id) {
        Intent intent = new Intent(this, DownloadService.class).setAction(action).putExtra("id", id);
        startDownloadService(intent);
    }

    private void startDownloadService(Intent intent) {
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
        else startService(intent);
    }

    private void downloadsPage() {
        text(page, "Download PRO", 24, Color.WHITE);
        text(page, "للروابط المباشرة. ما بيدعم المواقع البتحتاج تسجيل دخول، ولا فيديوهات يوتيوب.", 13, MUTED);
        LinearLayout add = card();
        EditText link = field(add, "الصق رابط الملف هنا");
        link.setText(linkDraft);
        EditText sha = field(add, "SHA-256 للتحقق (اختياري)");
        button(add, "أضف التنزيل", ACCENT, () -> {
            String url = link.getText().toString().trim();
            String sum = sha.getText().toString().trim();
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                toast("الرابط لازم يبدأ بـ http أو https");
                return;
            }
            if (!sum.isEmpty() && !sum.matches("[0-9a-fA-F]{64}")) {
                toast("SHA-256 لازم يكون 64 حرف");
                return;
            }
            startDownloadService(new Intent(this, DownloadService.class).setAction(DownloadService.ADD)
                    .putExtra("url", url).putExtra("sha", sum));
            link.setText("");
            sha.setText("");
            linkDraft = "";
        });

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        page.addView(list);
        String[] signature = {null};
        List<Runnable> rows = new ArrayList<>();
        updater = () -> {
            List<Downloads.Item> items = App.downloads(this).list();
            StringBuilder s = new StringBuilder();
            for (Downloads.Item i : items) s.append(i.id).append(i.status).append(';');
            if (!s.toString().equals(signature[0])) {
                signature[0] = s.toString();
                list.removeAllViews();
                rows.clear();
                for (int i = items.size() - 1; i >= 0; i--) rows.add(row(list, items.get(i).id));
            }
            for (Runnable r : rows) r.run();
        };
    }

    private Runnable row(LinearLayout list, String id) {
        Downloads store = App.downloads(this);
        Downloads.Item first = store.load(id);
        if (first == null) return () -> { };
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(CARD, 14));
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(6), 0, dp(6));
        list.addView(box, p);
        TextView name = text(box, "", 15, Color.WHITE);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        box.addView(bar, new LinearLayout.LayoutParams(-1, dp(12)));
        TextView info = text(box, "", 13, MUTED);
        String status = first.status;
        if (status.equals(Downloads.RUNNING) || status.equals(Downloads.QUEUED)) {
            button(box, "إيقاف مؤقت", OFF, () -> command(DownloadService.PAUSE, id));
        } else if (!status.equals(Downloads.DONE)) {
            button(box, "استكمال", ACCENT, () -> command(DownloadService.RESUME, id));
        }
        button(box, status.equals(Downloads.DONE) ? "حذف من القائمة" : "إلغاء", OFF,
                () -> command(DownloadService.CANCEL, id));

        return () -> {
            Downloads.Item item = store.load(id);
            if (item == null) return;
            boolean active = id.equals(DownloadService.activeId);
            long done = active ? DownloadService.activeDone : item.done;
            name.setText(item.name.isEmpty() ? item.url : item.name);
            bar.setProgress(item.status.equals(Downloads.DONE) ? 1000
                    : item.total > 0 ? (int) (done * 1000 / item.total) : 0);
            StringBuilder s = new StringBuilder();
            switch (item.status) {
                case Downloads.DONE: s.append("اكتمل ✓"); break;
                case Downloads.RUNNING: s.append("جاري التنزيل"); break;
                case Downloads.QUEUED: s.append("في الانتظار"); break;
                case Downloads.PAUSED: s.append("متوقف"); break;
                default: s.append("فشل");
            }
            s.append("  •  ").append(mb(item.status.equals(Downloads.DONE) && item.total < 0 ? item.done : done));
            if (item.total > 0) s.append(" / ").append(mb(item.total));
            if (active) {
                long speed = DownloadService.speed;
                s.append("\n").append(speed / 1024).append(" KB/s  •  اتصالات: ")
                        .append(DownloadService.connections);
                if (speed > 0 && item.total > done) {
                    s.append("  •  باقي حوالي ").append(duration((item.total - done) / speed));
                }
            }
            if (!item.note.isEmpty()) s.append("\n").append(item.note);
            info.setText(s);
        };
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    private static String duration(long seconds) {
        if (seconds < 60) return seconds + " ثانية";
        if (seconds < 3600) return (seconds / 60) + " دقيقة";
        return (seconds / 3600) + " ساعة و" + (seconds % 3600 / 60) + " دقيقة";
    }

    // ---------- الشبكة ----------

    private void networkPage() {
        text(page, "Network Analyzer", 24, Color.WHITE);
        TextView info = text(card(), "", 14, Color.WHITE);
        Button test = button(page, "ابدأ الاختبار", ACCENT, this::runTest);
        TextView off = text(card(), "", 14, Color.WHITE);
        TextView on = text(card(), "", 14, Color.WHITE);
        text(page, "للمقارنة: اختبر والتحسين متوقف، بعدين شغل وضع الألعاب واختبر تاني. "
                + "الاختبار 20 طلب DNS صغير، وبيقيس الاستجابة ما سرعة التحميل.", 13, MUTED);
        updater = () -> {
            List<InetAddress> system = Servers.system(this);
            StringBuilder dns = new StringBuilder();
            for (InetAddress a : system) dns.append(a.getHostAddress()).append(' ');
            int kbps = Servers.estimatedKbps(this);
            String operator = Servers.operator(this);
            info.setText("الإنترنت: " + (Servers.online(this) ? "متصل" : "غير متصل")
                    + "\nنوع الشبكة: " + Servers.transport(this)
                    + (operator.isEmpty() ? "" : "\nالشريحة: " + operator)
                    + "\nDNS الشبكة: " + (dns.length() == 0 ? "—" : dns.toString().trim())
                    + "\nDNS التطبيق: " + (BoostService.running ? BoostService.server : "متوقف")
                    + (kbps > 0 ? "\nتقدير النظام للتنزيل (ما قياس): " + kbps / 1000 + " Mbps" : ""));
            test.setText(testing ? "جاري الاختبار " + testStep + "/20" : "ابدأ الاختبار");
            test.setEnabled(!testing);
            off.setText("بدون تحسين\n" + Servers.prefs(this).getString("test_off", "لسه ما اختبرت"));
            on.setText("مع التحسين\n" + Servers.prefs(this).getString("test_on", "لسه ما اختبرت"));
        };
    }

    private void runTest() {
        if (testing) return;
        testing = true;
        testStep = 0;
        boolean boosted = BoostService.running;
        String mode = BoostService.runningMode;
        android.content.Context app = getApplicationContext();
        InetAddress server = Servers.start(app).get(0);
        String header = Servers.transport(app) + " • " + Servers.name(server)
                + (boosted ? " • " + BoostService.modeName(mode) : "")
                + " • " + new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date());
        new Thread(() -> {
            NetStats stats = new NetStats();
            try {
                for (int i = 0; i < 20; i++) {
                    testStep = i + 1;
                    stats.add(DnsCore.probe(server, null, 2000));
                    Thread.sleep(250);
                }
                Servers.prefs(app).edit()
                        .putString(boosted ? "test_on" : "test_off", header + "\n" + stats.summary()).apply();
                App.log(app, "اختبار شبكة: " + stats.median() + " ms، فقدان " + stats.lossPercent() + "%");
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                testing = false;
            }
        }).start();
    }

    // ---------- الإعدادات ----------

    private void settingsPage() {
        text(page, "الإعدادات", 24, Color.WHITE);
        LinearLayout dns = card();
        text(dns, "سيرفر DNS", 15, Color.WHITE);
        List<String[]> options = new ArrayList<>();
        options.add(new String[]{"تلقائي (الأسرع)", "auto"});
        for (String[] s : Servers.adBlock(this) ? Servers.AD_BLOCK : Servers.PUBLIC) options.add(s);
        RadioGroup group = new RadioGroup(this);
        for (String[] option : options) {
            RadioButton b = new RadioButton(this);
            b.setId(View.generateViewId());
            b.setText(option[0]);
            b.setTag(option[1]);
            b.setTextColor(Color.WHITE);
            group.addView(b);
            if (option[1].equals(Servers.manual(this))) group.check(b.getId());
        }
        group.setOnCheckedChangeListener((g, id) -> {
            Servers.prefs(this).edit().putString("dns", (String) g.findViewById(id).getTag()).apply();
            if (BoostService.running) send(BoostService.ACTION_RETEST);
        });
        dns.addView(group);

        Switch adBlock = new Switch(this);
        adBlock.setText("حجب الإعلانات (AdGuard DNS)");
        adBlock.setTextColor(Color.WHITE);
        adBlock.setChecked(Servers.adBlock(this));
        adBlock.setOnCheckedChangeListener((v, checked) -> {
            Servers.prefs(this).edit().putBoolean("adblock", checked).putString("dns", "auto").apply();
            if (BoostService.running) send(BoostService.ACTION_RETEST);
            show("settings");
        });
        dns.addView(adBlock);
        TextView results = text(dns, "", 13, MUTED);

        button(page, "إيقاف كل الخدمات", DANGER, () -> {
            if (BoostService.running) send(BoostService.ACTION_STOP);
            for (Downloads.Item item : App.downloads(this).list()) {
                if (item.status.equals(Downloads.QUEUED)) command(DownloadService.PAUSE, item.id);
            }
            if (DownloadService.activeId != null) command(DownloadService.PAUSE, DownloadService.activeId);
            toast("تم إيقاف كل الخدمات");
        });

        button(page, "التحقق من التحديث", ACCENT, () -> {
            Update.check(this);
            show("update");
        });

        LinearLayout logCard = card();
        text(logCard, "سجل العمليات والأخطاء", 15, Color.WHITE);
        TextView log = text(logCard, "", 12, MUTED);
        text(page, "الإصدار " + Update.installedName(this) + " • ما بنجمع أي بيانات، والسجل محفوظ في تلفونك بس.", 12, MUTED);

        updater = () -> {
            StringBuilder s = new StringBuilder();
            for (DnsCore.Result r : BoostService.results) {
                s.append(Servers.name(r.server)).append(" — ")
                        .append(r.lost == r.total ? "ما بيرد" : r.medianMs + " ms").append('\n');
            }
            results.setText(s.toString().trim());
            log.setText(App.recent(this, 30));
        };
    }

    // ---------- التحديث ----------

    private void updatePage() {
        text(page, "تحديث التطبيق", 24, Color.WHITE);
        TextView info = text(card(), "", 15, Color.WHITE);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        page.addView(bar, new LinearLayout.LayoutParams(-1, dp(14)));
        TextView note = text(page, "", 14, MUTED);
        Button install = button(page, "تنزيل وتثبيت التحديث", ACCENT, () -> {
            // أندرويد 8 وأحدث: لازم تسمح للتطبيق يثبت
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                toast("فعل \"السماح من هذا المصدر\" وارجع اضغط تاني");
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:" + getPackageName())));
                return;
            }
            Update.downloadAndInstall(this);
        });
        updater = () -> {
            boolean available = Update.available(this);
            info.setText("النسخة المثبتة: " + Update.installedName(this)
                    + (available ? "\nالنسخة الجديدة: " + Update.latestName
                    + (Update.size.isEmpty() ? "" : " (" + Update.size + ")") : ""));
            install.setVisibility(available ? View.VISIBLE : View.GONE);
            install.setEnabled(!Update.busy);
            bar.setVisibility(Update.percent >= 0 ? View.VISIBLE : View.GONE);
            bar.setProgress(Math.max(0, Update.percent));
            note.setText(Update.message);
        };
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
