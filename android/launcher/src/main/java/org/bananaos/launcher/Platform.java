package org.bananaos.launcher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.role.RoleManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Java half of the platform (ui/src/android_platform.h): what the core's shell tools did on BananaOS's image, done
 * with Android's own services. The core calls call() with a tool's words and gets "<exit status>\n<output>" back, the
 * output in the tool's own format (wpa_cli's for Wi-Fi, the bluetooth tool's tab-separated devices...).
 *
 * It also keeps the sysfs files the core reads mirrored under <files>/root/sys (the battery, Wi-Fi's link, the
 * backlights), since an app can't read the real ones.
 */
@SuppressLint("MissingPermission")
public final class Platform {
    private static Context app;
    private static File sys;

    static void init(Context c) {
        app = c;
        sys = new File(Core.root, "sys/class");
        Core.write(new File(Core.root, "proc/device-tree/model"), deviceName());
        for (String s : new String[] { "top", "bottom" }) {
            Core.write(new File(sys, "backlight/" + s + "/max_brightness"), "1000\n");
            File b = new File(sys, "backlight/" + s + "/brightness");
            if (!b.exists()) Core.write(b, "500\n");
        }
        Core.write(new File(sys, "power_supply/battery/type"), "Battery\n");
        Core.write(new File(sys, "power_supply/usb/type"), "USB\n");
        IntentFilter f = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent sticky = c.registerReceiver(battery, f);
        if (sticky != null) battery.onReceive(c, sticky);
        c.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { link(); }
            @Override public void onLost(Network n) { link(); }
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) { link(); }
        });
        link();
        // (the daemon stops the fan and the lights for a sleep, PROTOCOL.md: Android suspends by itself)
        IntentFilter sc = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        sc.addAction(Intent.ACTION_SCREEN_ON);
        c.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                String req = Intent.ACTION_SCREEN_OFF.equals(i.getAction()) ? "SUSPEND" : "RESUME";
                new Thread(() -> Hwd.request(req)).start();
            }
        }, sc);
    }

    private static final BroadcastReceiver battery = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0), plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            if (level >= 0 && scale > 0) Core.write(new File(sys, "power_supply/battery/capacity"), (level * 100 / scale) + "\n");
            String st = status == BatteryManager.BATTERY_STATUS_CHARGING ? "Charging" : status == BatteryManager.BATTERY_STATUS_FULL ? "Full"
                : status == BatteryManager.BATTERY_STATUS_NOT_CHARGING ? "Not charging" : "Discharging";
            Core.write(new File(sys, "power_supply/battery/status"), st + "\n");
            Core.write(new File(sys, "power_supply/usb/online"), (plugged != 0 ? "1" : "0") + "\n");
        }
    };

    /** the handheld's name: hw.conf's HW_NAME (the APK's root/etc/banana/hw.conf, "RG DDS"), else the build's model */
    private static String deviceName() {
        String hw = Core.read(new File(Core.root, "etc/banana/hw.conf"));
        if (hw != null) {
            Matcher m = Pattern.compile("^\\s*HW_NAME\\s*=\\s*\"?([^\"\\r\\n]*)\"?\\s*$", Pattern.MULTILINE).matcher(hw);
            if (m.find() && !m.group(1).trim().isEmpty()) return m.group(1).trim();
        }
        return Build.MODEL == null || Build.MODEL.isEmpty() ? "Android" : Build.MODEL;
    }

    /** whether a Wi-Fi network is up (through ConnectivityManager: WifiInfo's network id is hidden without location) */
    private static boolean wifiConnected() {
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
        }
        return false;
    }

    private static void link() {
        boolean wifi = false;
        try { wifi = wifiConnected(); } catch (Exception e) { Log.w(Core.TAG, "link: " + e); }
        Core.write(new File(sys, "net/wlan0/operstate"), wifi ? "up\n" : "down\n");
    }

    /** a tool's words (the tool's name first): "<status>\n<output>" */
    public static String call(String[] a) {
        try {
            switch (a[0]) {
                case "volume": return volume(a);
                case "brightness": return brightness(a);
                case "wifi": return wifi(a);
                case "bluetooth": return bluetooth(a);
                case "timezone": return timezone(a);
                case "openapp": return openapp(a);
                case "openurl": return openurl(a);
                case "pkg": return pkg(a);
                case "fileserver": return FileServer.control(a.length > 1 ? a[1] : "");
                case "home": return home(a);
                case "permissions": return permissions(a);
                case "update": return update(a);
            }
            return "127\n";
        } catch (Exception e) {
            Log.w(Core.TAG, "platform " + String.join(" ", a), e);
            return "1\n";
        }
    }

    private static String ok(String out) { return "0\n" + out; }

    // ---- pkg: which of the packages are installed (one line each: 1 or 0), for Settings > Other systems > Emulators ----
    private static String pkg(String[] a) {
        PackageManager pm = app.getPackageManager();
        StringBuilder b = new StringBuilder();
        for (int i = 1; i < a.length; i++) {
            try { pm.getPackageInfo(a[i], 0); b.append("1\n"); }
            catch (Exception e) { b.append("0\n"); }
        }
        return ok(b.toString());
    }

    // ---- volume: the media stream's level in percent ----
    private static String volume(String[] a) {
        AudioManager am = app.getSystemService(AudioManager.class);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        if (a[1].equals("get")) return ok((am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 + max / 2) / max + "\n");
        if (a[1].equals("set")) { am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(Integer.parseInt(a[2]) * max / 100f), 0); return ok(""); }
        return "2\n";
    }

    // ---- brightness without banana-hwd: DisplayManager's per display (a system API: the platform-signed launcher
    // has CONTROL_DISPLAY_BRIGHTNESS), else the system's own Settings values (top: screen_brightness, 0..255, manual
    // mode, which need WRITE_SETTINGS - the permissions guide asks for it; bottom: secondary_brightness is the vendor's
    // own key and SettingsProvider refuses it from a non-system app, even with WRITE_SETTINGS, so the bottom screen's
    // brightness is the BottomActivity window's screenBrightness attribute: WindowManager hands the top window's value
    // on a display to DisplayPowerController as that display's brightness override, no permission needed) ----
    private static String brightness(String[] a) {
        int screen = Integer.parseInt(a[2]);
        DisplayManager dm = app.getSystemService(DisplayManager.class);
        Display d = screen == 0 ? dm.getDisplay(Display.DEFAULT_DISPLAY) : Core.bottomDisplay(dm);
        if (d == null) return "1\n";
        if (a[1].equals("set")) {
            float f = Math.max(0.01f, Math.min(1f, Integer.parseInt(a[3]) / 1000f));
            try {
                Method m = DisplayManager.class.getMethod("setBrightness", int.class, float.class);
                m.invoke(dm, d.getDisplayId(), f);
                return ok("");
            } catch (Exception e) {
                Log.w(Core.TAG, "DisplayManager.setBrightness: " + e);
            }
            if (screen == 0 && Settings.System.canWrite(app)) {
                try {
                    Settings.System.putInt(app.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                    Settings.System.putInt(app.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.round(f * 255));
                    return ok("");
                } catch (Exception e) {
                    Log.w(Core.TAG, "brightness set", e);
                }
            }
            if (screen != 0) app.getSharedPreferences("banana", Context.MODE_PRIVATE).edit().putFloat("bottomBrightness", f).apply();
            windowBrightness(screen, f);
            return ok("");
        }
        try {
            Method m = DisplayManager.class.getMethod("getBrightness", int.class);
            return ok(Math.round((float) m.invoke(dm, d.getDisplayId()) * 1000) + "\n");
        } catch (Exception e) {
            try {
                if (screen == 0) {
                    int v = Settings.System.getInt(app.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                    return ok(v * 1000 / 255 + "\n");
                }
                float f = app.getSharedPreferences("banana", Context.MODE_PRIVATE).getFloat("bottomBrightness", -1f);
                if (f < 0) f = Settings.System.getFloat(app.getContentResolver(), "secondary_brightness", -1f);
                if (f < 0) return "1\n";
                return ok(Math.round(Math.max(0.01f, Math.min(1f, f)) * 1000) + "\n");
            } catch (Exception e2) {
                Log.w(Core.TAG, "brightness get: " + e2);
                return "1\n";
            }
        }
    }

    /** the screen's activity window's screenBrightness (0.01..1): WindowManager passes it to that display's
     * DisplayPowerController; false when the window isn't there (the bottom activity stores the value and applies it
     * when it comes up) */
    private static boolean windowBrightness(int screen, float f) {
        if (Looper.myLooper() == Looper.getMainLooper()) return windowBrightnessNow(screen, f);
        final boolean[] ok = { false };
        final CountDownLatch latch = new CountDownLatch(1);
        Core.ui.post(() -> { ok[0] = windowBrightnessNow(screen, f); latch.countDown(); });
        try { latch.await(1500, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return ok[0];
    }

    private static boolean windowBrightnessNow(int screen, float f) {
        Activity host = screen == 0 ? HomeActivity.current : BottomActivity.current;
        if (host == null) return false;
        try {
            WindowManager.LayoutParams lp = host.getWindow().getAttributes();
            lp.screenBrightness = f;
            host.getWindow().setAttributes(lp);
            return true;
        } catch (Exception e) {
            Log.w(Core.TAG, "window brightness", e);
            return false;
        }
    }

    // ---- Wi-Fi, in wpa_cli's words (ui/src/wifi.cpp reads them) ----
    @SuppressWarnings("deprecation")
    private static String wifi(String[] a) throws Exception {
        WifiManager wm = app.getSystemService(WifiManager.class);
        switch (a[1]) {
            case "up": case "down": {
                final boolean want = a[1].equals("up");
                if (wm.isWifiEnabled() == want) return ok("");
                try { wm.setWifiEnabled(want); } catch (Exception e) { Log.w(Core.TAG, "wifi " + a[1], e); }
                // (Android 10 and newer: an ordinary app can't switch Wi-Fi; Android's own Wi-Fi panel switches it)
                for (int i = 0; i < 6 && wm.isWifiEnabled() != want; i++) { try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; } }
                if (wm.isWifiEnabled() == want) return ok("");
                openWifiPanel();
                return "1\n";
            }
            case "status": {
                // (connected: the active networks, not WifiInfo.getNetworkId(): that is hidden without location)
                if (wifiConnected()) {
                    WifiInfo w = wm.getConnectionInfo();
                    String ssid = w == null ? null : w.getSSID();
                    if (ssid != null && ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) ssid = ssid.substring(1, ssid.length() - 1);
                    if (ssid == null || ssid.startsWith("<")) ssid = "";
                    StringBuilder b = new StringBuilder("wpa_state=COMPLETED\n");
                    if (!ssid.isEmpty()) b.append("ssid=").append(ssid).append('\n');
                    String ip = ip();
                    if (!ip.isEmpty()) b.append("ip_address=").append(ip).append('\n');
                    return ok(b.toString());
                }
                return ok("wpa_state=" + (wm.isWifiEnabled() ? "SCANNING" : "INTERFACE_DISABLED") + "\n");
            }
            case "scan": {
                StringBuilder o = new StringBuilder("bssid / frequency / signal level / flags / ssid\n");
                try {
                    if (!wm.isWifiEnabled()) wm.setWifiEnabled(true);
                    wm.startScan();
                    Thread.sleep(3000);
                    List<ScanResult> rs = wm.getScanResults();
                    for (ScanResult r : rs) o.append(r.BSSID).append('\t').append(r.frequency).append('\t').append(r.level).append('\t')
                        .append(r.capabilities).append('\t').append(r.SSID).append('\n');
                } catch (SecurityException e) {
                    // (no location permission: the list stays empty; the permissions guide grants it)
                    Log.w(Core.TAG, "wifi scan: " + e);
                }
                return ok(o.toString());
            }
            case "restart": return join(wm);
            case "test": {
                ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
                NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
                String ipa = ip();
                boolean net = nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                return ok((ipa.isEmpty() ? "link fail\n" : "link ok " + ipa + "\n") + (net ? "internet ok\ntime ok\n" : "internet fail\ntime fail\n"));
            }
        }
        return "2\n";
    }

    private static volatile long lastWifiPanel;

    private static void openWifiPanel() {
        if (System.currentTimeMillis() - lastWifiPanel < 2000) return;
        lastWifiPanel = System.currentTimeMillis();
        Core.ui.post(() -> {
            try {
                Intent i = new Intent(Settings.Panel.ACTION_WIFI);
                if (HomeActivity.current != null) HomeActivity.current.startActivity(i);
                else app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) { Log.w(Core.TAG, "wifi panel", e); }
        });
    }

    private static String ip() {
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
        if (lp != null) for (LinkAddress la : lp.getLinkAddresses()) if (la.getAddress() instanceof Inet4Address) return la.getAddress().getHostAddress();
        return "";
    }

    // ---- openapp: another app (an emulator's own settings page, from Settings > Home server > Emulator saves) ----
    private static String openapp(String[] a) {
        if (a.length < 2) return "2\n";
        Intent i = app.getPackageManager().getLaunchIntentForPackage(a[1]);
        if (i == null) return "1\n";
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Core.ui.post(() -> app.startActivity(i));
        return ok("");
    }

    // ---- openurl: a web page in the browser (Settings > Network > Syncthing's Web page row) ----
    private static String openurl(String[] a) {
        if (a.length < 2) return "2\n";
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(a[1]));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Core.ui.post(() -> {
            try { app.startActivity(i); } catch (Exception e) { Log.w(Core.TAG, "openurl " + a[1], e); }
        });
        return ok("");
    }

    /** the network Settings put first in banana/wifi.conf joined: the system's Wi-Fi as a privileged app may (the
     * platform-signed launcher), else the system's Wi-Fi panel to pick it there */
    @SuppressWarnings("deprecation")
    private static String join(WifiManager wm) {
        String conf = Core.read(new File(Core.data, "wifi.conf"));
        Matcher m = conf == null ? null : Pattern.compile("network=\\{(.*?)\\}", Pattern.DOTALL).matcher(conf);
        if (m != null && m.find()) {
            String block = m.group(1);
            Matcher s = Pattern.compile("ssid=\"(.*)\"").matcher(block), p = Pattern.compile("psk=\"(.*)\"").matcher(block);
            if (s.find()) {
                WifiConfiguration c = new WifiConfiguration();
                c.SSID = "\"" + s.group(1) + "\"";
                if (p.find()) c.preSharedKey = "\"" + p.group(1) + "\"";
                else c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                int id = wm.addNetwork(c);
                if (id >= 0 && wm.enableNetwork(id, true)) return ok("");
            }
        }
        Core.ui.post(() -> app.startActivity(new Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        return ok("");
    }

    // ---- Bluetooth, in the bluetooth tool's words (ui/src/bluetooth.cpp) ----
    @SuppressWarnings("deprecation")
    private static String bluetooth(String[] a) {
        BluetoothAdapter ad = app.getSystemService(BluetoothManager.class).getAdapter();
        if (ad == null) return "1\n";
        switch (a[1]) {
            case "status":
                try { return ok(ad.isEnabled() ? "on\n" : "off\n"); }
                catch (SecurityException e) { return "1\n"; }
            case "up": case "down": {
                final boolean want = a[1].equals("up");
                boolean now;
                try { now = ad.isEnabled(); } catch (SecurityException e) { now = false; }
                if (now == want) return ok("");
                try {
                    boolean r = want ? ad.enable() : ad.disable();
                    if (r || ad.isEnabled() == want) return ok("");
                } catch (SecurityException e) { Log.w(Core.TAG, "bluetooth " + a[1], e); }
                // Android doesn't let an ordinary app switch Bluetooth: the system's page (at most once every 2 minutes:
                // the devices page's scan calls up again every few seconds)
                if (System.currentTimeMillis() - lastBtPage > 120000) {
                    lastBtPage = System.currentTimeMillis();
                    openBluetoothSettings();
                }
                return "1\n";
            }
            case "audio": return ok("");
            case "devices": case "scan": {
                // TODO(android): no scan or pairing of our own (BluetoothDevice.createBond): the paired devices here,
                // the system's Bluetooth page for the rest
                StringBuilder o = new StringBuilder();
                try {
                    for (BluetoothDevice d : ad.getBondedDevices()) {
                        BluetoothClass c = d.getBluetoothClass();
                        int major = c == null ? 0 : c.getMajorDeviceClass();
                        String kind = major == BluetoothClass.Device.Major.AUDIO_VIDEO ? "audio" : major == BluetoothClass.Device.Major.PERIPHERAL
                            ? (c.getDeviceClass() & 0xC0) == 0x40 ? "keyboard" : (c.getDeviceClass() & 0xC0) == 0x80 ? "mouse" : "gamepad" : "other";
                        boolean connected = false;
                        try { connected = (boolean) BluetoothDevice.class.getMethod("isConnected").invoke(d); } catch (Exception ignored) { }
                        o.append(d.getAddress()).append("\t1\t").append(connected ? "1" : "0").append('\t').append(kind).append('\t')
                            .append(d.getName() == null ? "" : d.getName()).append('\n');
                    }
                } catch (SecurityException e) { Log.w(Core.TAG, "bluetooth devices: " + e); }
                return ok(o.toString());
            }
            default:
                // pair, connect, disconnect, forget: the system's Bluetooth page, with the answer the core knows how to show
                openBluetoothSettings();
                return ok("ERROR Pair and connect it in Android's Bluetooth settings\n");
        }
    }

    private static volatile long lastBtPage;

    private static void openBluetoothSettings() {
        Core.ui.post(() -> {
            try {
                if (HomeActivity.current != null) HomeActivity.current.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                else app.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) { Log.w(Core.TAG, "Bluetooth settings", e); }
        });
    }

    // ---- the time zone: settings.conf keeps a POSIX rule; Android wants a zone's name ----
    private static String timezone(String[] a) {
        // TODO(android): the POSIX rule (CET-1CEST,M3.5.0,M10.5.0/3) to an Olson name for AlarmManager.setTimeZone
        // (SET_TIME_ZONE): the core's own clock follows TZ already
        if (a.length > 1 && a[1].contains("/")) {
            app.getSystemService(android.app.AlarmManager.class).setTimeZone(a[1]);
            return ok("");
        }
        return "1\n";
    }

    // ---- home: Settings > System > Exit to stock desktop / Default home screen ----
    private static String home(String[] a) {
        String verb = a.length > 1 ? a[1] : "";
        if (verb.equals("stock")) {
            // the stock desktop: Anbernic Home on the top screen, launcher3's secondary-display launcher on the bottom
            PackageManager pm = app.getPackageManager();
            Intent top = new Intent().setComponent(new ComponentName("com.anbernic.home", "com.anbernic.home.ui.main.MainActivity"));
            top.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (top.resolveActivity(pm) == null) {
                Intent alt = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage("com.anbernic.home");
                if (alt.resolveActivity(pm) == null) return "1\n";
                top = alt;
                top.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            final Intent topI = top;
            final Display bottom = Core.bottomDisplay(app.getSystemService(DisplayManager.class));
            Core.ui.post(() -> {
                try { app.startActivity(topI); } catch (Exception e) { Log.w(Core.TAG, "stock desktop", e); }
                if (bottom != null) {
                    try {
                        Intent bot = new Intent().setComponent(new ComponentName("com.android.launcher3", "com.android.launcher3.secondarydisplay.SecondaryDisplayLauncher"));
                        bot.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        if (bot.resolveActivity(app.getPackageManager()) != null) {
                            ActivityOptions o = ActivityOptions.makeBasic().setLaunchDisplayId(bottom.getDisplayId());
                            app.startActivity(bot, o.toBundle());
                        }
                    } catch (Exception e) { Log.w(Core.TAG, "stock bottom desktop", e); }
                }
            });
            return ok("");
        }
        if (verb.equals("role")) {
            // the system's home-app chooser (RoleManager's ROLE_HOME request, startActivityForResult: the permission
            // controller reads the caller's package from it), or the Home app page when Banana holds the role
            Core.ui.post(() -> {
                try {
                    RoleManager rm = app.getSystemService(RoleManager.class);
                    Activity host = HomeActivity.current;
                    if (host != null && rm != null && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                        host.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 101);
                        return;
                    }
                    Intent i = new Intent(Settings.ACTION_HOME_SETTINGS);
                    if (host != null) host.startActivity(i);
                    else app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception e) { Log.w(Core.TAG, "home role", e); }
            });
            return ok("");
        }
        return "2\n";
    }

    // ---- permissions: Settings > System > Permissions guide (PermissionsActivity) ----
    private static String permissions(String[] a) {
        if (a.length > 1 && a[1].equals("open")) {
            Core.ui.post(() -> {
                try {
                    Intent i = new Intent(app, PermissionsActivity.class);
                    if (HomeActivity.current != null) HomeActivity.current.startActivity(i);
                    else app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception e) { Log.w(Core.TAG, "permissions guide", e); }
            });
            return ok("");
        }
        return "2\n";
    }

    // ---- update: Settings > System > Updates on Android (the update script's "check", answered from GitHub's
    // releases of the launcher's repository and kept in banana/updates/.check in the script's fields) ----
    private static final String RELEASES = "https://api.github.com/repos/zjz1012/BananaOS-Thor/releases?per_page=10";

    private static String currentVersion() {
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Exception e) { return ""; }
    }

    /** settings.conf's value for key, or def (as the core reads it: the last line of that key wins) */
    private static String confValue(String key, String def) {
        String c = Core.read(new File(Core.data, "settings.conf"));
        if (c == null) return def;
        String v = def;
        for (String ln : c.split("\n")) {
            String t = ln.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int eq = t.indexOf('=');
            if (eq > 0 && t.substring(0, eq).trim().equals(key)) v = t.substring(eq + 1).trim();
        }
        return v;
    }

    private static String fieldOf(String content, String key) {
        if (content == null) return null;
        for (String ln : content.split("\n")) {
            int eq = ln.indexOf('=');
            if (eq > 0 && ln.substring(0, eq).equals(key)) return ln.substring(eq + 1);
        }
        return null;
    }

    private static String stripV(String tag) {
        String t = tag == null ? "" : tag.trim();
        if (t.length() > 1 && (t.charAt(0) == 'v' || t.charAt(0) == 'V') && Character.isDigit(t.charAt(1))) t = t.substring(1);
        return t;
    }

    private static boolean parseVer(String v, List<Long> nums, List<Long> pre) {
        int dash = v.indexOf('-');
        String main = dash < 0 ? v : v.substring(0, dash), tail = dash < 0 ? "" : v.substring(dash + 1);
        for (String s : main.split("[^0-9]+")) if (!s.isEmpty()) nums.add(Long.parseLong(s));
        Matcher m = Pattern.compile("\\d+").matcher(tail);
        while (m.find()) pre.add(Long.parseLong(m.group()));
        return dash >= 0;
    }

    /** as the core's versionCmp: the numbers, then a release after its pre-releases, then theirs */
    private static int versionCmp(String a, String b) {
        List<Long> na = new java.util.ArrayList<>(), pa = new java.util.ArrayList<>(), nb = new java.util.ArrayList<>(), pb = new java.util.ArrayList<>();
        boolean prea = parseVer(a, na, pa), preb = parseVer(b, nb, pb);
        for (int i = 0; i < Math.max(na.size(), nb.size()); i++) {
            long x = i < na.size() ? na.get(i) : 0, y = i < nb.size() ? nb.get(i) : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        if (prea != preb) return prea ? -1 : 1;
        for (int i = 0; i < Math.max(pa.size(), pb.size()); i++) {
            long x = i < pa.size() ? pa.get(i) : 0, y = i < pb.size() ? pb.get(i) : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    private static String httpGet(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "BananaLauncher");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        int code = c.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        StringBuilder b = new StringBuilder();
        if (in != null) try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String ln; (ln = r.readLine()) != null;) b.append(ln).append('\n');
        }
        c.disconnect();
        if (code < 200 || code >= 300) throw new Exception("GitHub answered " + code);
        return b.toString();
    }

    private static String update(String[] a) throws Exception {
        if (a.length < 2 || !a[1].equals("check")) return "2\n";
        String cur = currentVersion();
        String pre = confValue("update_prerelease", "on");
        File chk = new File(Core.data, "updates/.check");
        String old = Core.read(chk);
        long now = System.currentTimeMillis() / 1000;
        StringBuilder b = new StringBuilder();
        try {
            JSONArray arr = new JSONArray(httpGet(RELEASES));
            JSONObject best = null;
            String bestTag = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null || r.optBoolean("draft", false)) continue;
                if (r.optBoolean("prerelease", false) && pre.equals("off")) continue;
                String tag = r.optString("tag_name", "").trim();
                if (tag.isEmpty()) continue;
                if (best == null || versionCmp(stripV(tag), stripV(bestTag)) > 0) { best = r; bestTag = tag; }
            }
            if (best == null) {
                b.append("state=none\n");
                b.append("current=").append(cur).append('\n');
                b.append("checked=").append(now).append('\n');
            }
            else {
                String ver = stripV(bestTag);
                boolean isPre = best.optBoolean("prerelease", false);
                String apkUrl = "", apkName = "", size = "";
                JSONArray assets = best.optJSONArray("assets");
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject as = assets.optJSONObject(i);
                    if (as == null) continue;
                    String name = as.optString("name", "");
                    if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
                        apkUrl = as.optString("browser_download_url", "");
                        apkName = name;
                        size = Long.toString(as.optLong("size", 0));
                        break;
                    }
                }
                boolean newer = !cur.isEmpty() && versionCmp(ver, cur) > 0;
                b.append("state=").append(newer ? "newer" : "current").append('\n');
                b.append("current=").append(cur).append('\n');
                b.append("latest=").append(bestTag).append('\n');
                // (onlineNewer() wants a file name: the APK's, or the release's when it carries no asset yet)
                b.append("file=").append(apkName.isEmpty() ? "BananaLauncher-" + ver + ".apk" : apkName).append('\n');
                if (!apkUrl.isEmpty()) b.append("apk=").append(apkUrl).append('\n');
                if (!size.isEmpty()) b.append("size=").append(size).append('\n');
                String html = best.optString("html_url", "");
                if (!html.isEmpty()) b.append("url=").append(html).append('\n');
                if (isPre) b.append("prerelease=1\n");
                b.append("checked=").append(now).append('\n');
            }
        } catch (Exception e) {
            Log.w(Core.TAG, "update check: " + e);
            b.setLength(0);
            b.append("state=error\n");
            b.append("current=").append(cur).append('\n');
            // what the last check found, as the script keeps it (the previous answer shown beside the error)
            if (cur.equals(fieldOf(old, "current"))) {
                String os = fieldOf(old, "state");
                if (os != null && !os.isEmpty() && !os.equals("error")) {
                    b.append("last_state=").append(os).append('\n');
                    for (String k : new String[] { "latest", "file", "apk", "url", "size", "prerelease" }) {
                        String v = fieldOf(old, k);
                        if (v != null && !v.isEmpty()) b.append(k).append('=').append(v).append('\n');
                    }
                }
            }
            String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            b.append("error=").append(err.replace('\n', ' ').replace('\r', ' ')).append('\n');
            b.append("checked=").append(now).append('\n');
        }
        // (the core drops an answer for another board: etc/banana/board, "dds" in the APK's root)
        String board = Core.read(new File(Core.root, "etc/banana/board"));
        if (board != null && !board.trim().isEmpty()) b.append("board=").append(board.trim()).append('\n');
        b.append("prerelease_setting=").append(pre).append('\n');
        b.append("channel=github\n");
        Core.write(chk, b.toString());
        return ok("");
    }

    private Platform() { }
}
