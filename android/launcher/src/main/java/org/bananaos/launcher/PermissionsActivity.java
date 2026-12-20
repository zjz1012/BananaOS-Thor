package org.bananaos.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * The permissions guide (Settings > System > Permissions guide, and the first start on a fresh install): what each
 * Android permission BananaLauncher asks for is for, whether it is granted, and a button that opens the system's own
 * page or dialog for it. All-files access (the card's games and banana/), modify system settings (the screens'
 * brightness, the time zone), location (Wi-Fi scanning) and nearby devices (Bluetooth).
 *
 * Drawn here and not in the core: the system pages for these are ordinary Android activities, and the top screen's
 * touchscreen works too (fts_ts_7411; only the menu itself takes the bottom screen's touches). Four cards in two
 * columns: all of it fits the top screen without scrolling (800x480 dp).
 */
public class PermissionsActivity extends Activity {
    private static final int REQ_LOCATION = 61, REQ_NEARBY = 62;
    private static final String[] NEARBY = { Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN };

    private static final int BG = 0xff0d1015, CARD = 0xff181d26, INK = 0xfff2f4f8, MUTED = 0xff9aa3b2, ACCENT = 0xfff2c14e, DARK = 0xff14161a, GOOD = 0xff6ad07a;

    private boolean zh;
    private LinearLayout rows;

    static boolean filesOk(Activity a) { return Environment.isExternalStorageManager(); }
    static boolean writeOk(Activity a) { return Settings.System.canWrite(a); }
    static boolean locationPermOk(Activity a) { return a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }
    /** Wi-Fi scanning on Android also needs the system's Location switch on, not just the app's permission */
    static boolean locationOn(Activity a) {
        LocationManager lm = a.getSystemService(LocationManager.class);
        return lm != null && lm.isLocationEnabled();
    }
    static boolean locationOk(Activity a) { return locationPermOk(a) && locationOn(a); }
    static boolean nearbyOk(Activity a) {
        for (String p : NEARBY) if (a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }
    static boolean allGranted(Activity a) { return filesOk(a) && writeOk(a) && locationOk(a) && nearbyOk(a); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        zh = useChinese();

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(BG);
        sc.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(14), dp(20), dp(14));
        sc.addView(col);

        col.addView(tv(t("权限引导", "Permissions"), 26, INK, true));
        TextView sub = tv(t("Banana 需要这些权限来管理游戏、亮度、网络和手柄。点每一项的按钮去授权。",
            "Banana uses these permissions for your games, brightness, network and controllers. Tap a button to grant each one."), 14, MUTED, false);
        col.addView(sub, lp(0, 0f, 8));

        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        col.addView(rows);

        TextView note = tv(t("在系统页面授权后返回这里，再点「完成」。授予「所有文件访问」后 Banana 会自动重启一次。",
            "Come back here after granting it on the system page, then tap Done. After all-files access is granted, Banana restarts once."), 13, MUTED, false);
        col.addView(note, lp(0, 0f, 4));

        Button done = button(t("完成", "Done"), ACCENT, DARK, 16, v -> finish());
        col.addView(done, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0f, 10));

        setContentView(sc);
        immersive();
        refresh();
    }

    private void immersive() {
        // (after setContentView: before it the window has no decor view to ask for an insets controller)
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController ic = getWindow().getInsetsController();
        if (ic != null) {
            ic.hide(WindowInsets.Type.systemBars());
            ic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override protected void onResume() { super.onResume(); if (rows != null) refresh(); }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grant) {
        super.onRequestPermissionsResult(req, perms, grant);
        refresh();
    }

    private void refresh() {
        rows.removeAllViews();
        SharedPreferences p = getSharedPreferences("banana", MODE_PRIVATE);
        final boolean locPerm = locationPermOk(this);
        final boolean locOn = locationOk(this);
        View[] cards = {
            card(t("所有文件访问", "All files access"), t("读取记忆卡上的游戏、存档、封面和设置。", "Read games, saves, box art and settings on the card."),
                filesOk(this), false, null, this::grantFiles),
            card(t("修改系统设置", "Modify system settings"), t("调节屏幕亮度、切换时区等。", "Screen brightness, time zone and more."),
                writeOk(this), false, null, this::grantWrite),
            card(t("定位", "Location"), t("扫描附近的 Wi-Fi 网络。已授权的话，再在系统设置里打开「位置信息」开关。",
                    "Scan for nearby Wi-Fi networks. Also turn on the system's Location switch."),
                locOn, p.getBoolean("permLocAsked", false), locPerm ? t("打开定位开关", "Turn on Location") : null,
                locPerm ? this::locationSettings : this::grantLocation),
            card(t("附近设备", "Nearby devices"), t("连接蓝牙手柄和耳机。", "Connect Bluetooth controllers and headphones."),
                nearbyOk(this), p.getBoolean("permBtAsked", false), null, this::grantNearby),
        };
        for (int i = 0; i < cards.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            l.topMargin = dp(10);
            l.rightMargin = dp(6);
            row.addView(cards[i], l);
            LinearLayout.LayoutParams r = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            r.topMargin = dp(10);
            r.leftMargin = dp(6);
            if (i + 1 < cards.length) row.addView(cards[i + 1], r);
            else row.addView(new View(this), r);
            rows.addView(row);
        }
    }

    private View card(String title, String desc, boolean granted, boolean askedBefore, String offLabel, Runnable grant) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(12));
        c.setBackground(bg);
        int cp = dp(12);
        c.setPadding(cp, cp, cp, cp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(tv(title, 19, INK, true), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        String label = granted ? t("已授予 ✓", "Granted ✓") : offLabel != null ? offLabel
            : askedBefore ? t("打开应用设置", "Open app settings") : t("去授予", "Grant");
        Button btn = button(label, granted ? 0xff23402e : ACCENT, granted ? GOOD : DARK, 14, v -> { if (!granted) grant.run(); });
        btn.setEnabled(!granted);
        btn.setAlpha(1f);
        head.addView(btn);
        c.addView(head);

        TextView dd = tv(desc, 13.5f, MUTED, false);
        dd.setPadding(0, dp(4), 0, 0);
        c.addView(dd);
        return c;
    }

    private void grantFiles() {
        try { startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))); }
        catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            catch (Exception e2) { appDetails(); }
        }
    }

    private void grantWrite() {
        try { startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        catch (Exception e) { appDetails(); }
    }

    private void grantLocation() { ask(new String[] { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }, "permLocAsked", REQ_LOCATION); }
    private void locationSettings() {
        try { startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); }
        catch (Exception e) { appDetails(); }
    }
    private void grantNearby() { ask(NEARBY, "permBtAsked", REQ_NEARBY); }

    private void ask(String[] perms, String key, int req) {
        SharedPreferences p = getSharedPreferences("banana", MODE_PRIVATE);
        if (p.getBoolean(key, false)) { appDetails(); return; }	// (asked before and still missing: the app's page)
        p.edit().putBoolean(key, true).apply();
        requestPermissions(perms, req);
    }

    private void appDetails() {
        try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        catch (Exception ignored) { }
    }

    private boolean useChinese() {
        String conf = Core.data == null ? null : Core.read(new File(Core.data, "settings.conf"));
        if (conf != null) for (String ln : conf.split("\n")) {
            String t = ln.trim();
            if (t.startsWith("#")) continue;
            int eq = t.indexOf('=');
            if (eq > 0 && t.substring(0, eq).trim().equals("language"))
                return t.substring(eq + 1).trim().toLowerCase(Locale.ROOT).startsWith("zh");
        }
        return Locale.getDefault().getLanguage().toLowerCase(Locale.ROOT).startsWith("zh");
    }

    private String t(String zhS, String en) { return zh ? zhS : en; }

    private int dp(int v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics())); }

    private LinearLayout.LayoutParams lp(int heightDp, float weight, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, heightDp > 0 ? dp(heightDp) : LinearLayout.LayoutParams.WRAP_CONTENT, weight);
        p.topMargin = dp(topDp);
        return p;
    }

    private TextView tv(String s, float size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setLineSpacing(0, 1.12f);
        return v;
    }

    private Button button(String s, int bg, int fg, float size, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(fg);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(10));
        b.setBackground(d);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setMinWidth(dp(96));
        b.setMinimumHeight(dp(40));
        b.setFocusable(true);
        b.setOnClickListener(click);
        return b;
    }
}
