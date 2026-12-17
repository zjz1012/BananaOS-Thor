package org.bananaos.launcher;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.StrictMode;
import android.util.Log;
import android.view.Display;
import android.widget.Toast;

import java.io.File;
import java.lang.reflect.Field;

/**
 * Games as other apps. The core finds a system's entry in the launch table (ui/src/android_launch.h) and hands it here
 * as "key=value" lines; this makes the Intent and starts it on the top display. The game's task stays behind the
 * launcher when the Home button brings the menu forward, and is brought back to the front by the next tap (or by picking
 * the same game again).
 */
final class Games {
    private static String pkg, rom;
    private static Intent last;	// the intent that started the game: started again to bring its task back
    private static long started;
    private static boolean told;	// (the launcher back over this game told to the core once: its play time)
    // the emulator exits itself when the menu comes up (RetroArch before 1.22: singleInstance RetroActivityFuture with
    // no onNewIntent, so it can neither be handed another game nor be kept behind the menu; see launch())
    private static boolean quitsOnStop;

    private static final String MELON = "me.magnum.melonds";

    static boolean running() { return pkg != null; }

    /** null when started, else why not (shown to the player too) */
    static String launch(Context c, String[] spec) {
        String system = "", action = Intent.ACTION_VIEW, data = "none", mime = null, activity = null, flags = "", romPath = "", error = null;
        String p = null;
        boolean quits = false;
        Intent i = new Intent();
        for (String kv : spec) {
            int eq = kv.indexOf('=');
            if (eq < 0) continue;
            String k = kv.substring(0, eq), v = kv.substring(eq + 1);
            switch (k) {
                case "error": error = v; break;
                case "system": system = v; break;
                case "package": p = v; break;
                case "activity": activity = v; break;
                case "action": action = v; break;
                case "data": data = v; break;
                case "mime": mime = v; break;
                case "flags": flags = v; break;
                case "rom": romPath = v; break;
                default:
                    if (k.equals("extra.QUITFOCUS")) quits = true;
                    if (k.startsWith("extra.")) i.putExtra(k.substring(6), v.replace("%ROMURI%", RomProvider.uriFor(c, romPath).toString()));
            }
        }
        if (error != null) { Toast.makeText(c, error, Toast.LENGTH_LONG).show(); return error; }
        if (p == null) return "no package";
        // RetroArch 1.20 (the DDS's vendor build): RetroActivityFuture is singleInstance and does not override
        // onNewIntent, so a second game only raises the first game's task. Its own QUITFOCUS extra exits RetroArch as
        // the menu comes up (RetroActivityFuture.onStop); then the next game starts it fresh. 1.22 made launches restart
        // it (onNewIntent), so later builds keep the game behind the menu.
        if (!quits && quitsOnStop(c, p)) quits = true;
        // (launch.conf's package = banana:browser: the web browser is Android's own here)
        if (p.equals("banana:browser")) {
            try {
                c.startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), onTop().toBundle());
                return null;
            } catch (Exception e) { return "no web browser: " + e.getMessage(); }
        }
        // the same game again, still running behind the menu: back into it, not started over
        if (p.equals(pkg) && romPath.equals(rom)) {
            if (!quitsOnStop) { backToGame(c); return null; }
            pkg = null; rom = null; last = null; told = false; quitsOnStop = false;	// (it exited on the way out)
        }
        // another game: one at a time. An emulator whose activity handles a new intent itself does so (melonDS:
        // singleTask EmulatorActivity, its own "stop emulation and load the new ROM?" dialog; launch.conf gives it
        // no CLEAR_TASK for that reason); the others get FLAG_ACTIVITY_CLEAR_TASK in launch.conf (recreating their
        // activity in place), and RetroArch before 1.22 has already quit via QUITFOCUS above as the menu came up.
        if (pkg != null) { pkg = null; rom = null; last = null; told = false; quitsOnStop = false; }
        if (quits) i.putExtra("QUITFOCUS", 1);
        i.setAction(action);
        if (activity != null) i.setComponent(new ComponentName(p, activity.startsWith(".") ? p + activity : activity));
        else i.setPackage(p);
        Uri u = null;
        Uri romUri = RomProvider.uriFor(c, romPath);
        if (data.equals("file")) u = Uri.fromFile(new File(romPath));
        else if (data.equals("content")) u = romUri;
        // (a URI template, its placeholders filled in by the core but %ROMURI%: scummvm:<id>, gamenative://run?appid=...)
        else if (!data.equals("none") && !data.isEmpty()) u = Uri.parse(data.replace("%ROMURI%", romUri.toString()));
        boolean grant = data.equals("content") || data.contains("%ROMURI%");
        for (String kv : spec) grant |= kv.startsWith("extra.") && kv.contains("%ROMURI%");
        if (grant) {
            // (the emulator reads the game through the launcher's provider: the grant on the intent, its ClipData too)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri("", romUri));
            c.grantUriPermission(p, romUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }
        if (u != null && mime != null) i.setDataAndType(u, mime);
        else if (u != null) i.setData(u);
        else if (mime != null) i.setType(mime);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        for (String f : flags.trim().split("\\s+")) {
            if (f.isEmpty()) continue;
            try {
                Field fl = Intent.class.getField(f);
                i.addFlags(fl.getInt(null));
            } catch (Exception e) { Log.w(Core.TAG, "launch.conf: no Intent flag " + f); }
        }
        pkg = p;
        rom = romPath;
        last = new Intent(i);
        started = System.currentTimeMillis();
        told = false;
        quitsOnStop = quits;
        try {
            start(c, i);
        } catch (Exception e) {
            String why = "The emulator for " + system + " (" + p + ") didn't start: " + e.getMessage();
            Toast.makeText(c, why, Toast.LENGTH_LONG).show();
            return why;
        }
        Log.i(Core.TAG, "game: " + i);
        return null;
    }

    /** RetroArch before 1.22: no onNewIntent, singleInstance RetroActivityFuture (see launch()) */
    private static boolean quitsOnStop(Context c, String p) {
        if (!"com.retroarch.aarch64".equals(p)) return false;
        try {
            String v = c.getPackageManager().getPackageInfo(p, 0).versionName;
            String[] n = v == null ? new String[0] : v.split("[^0-9]+");
            int major = n.length > 0 && !n[0].isEmpty() ? Integer.parseInt(n[0]) : 0;
            int minor = n.length > 1 && !n[1].isEmpty() ? Integer.parseInt(n[1]) : 0;
            return major < 1 || (major == 1 && minor < 22);
        } catch (Exception e) { return false; }
    }

    private static ActivityOptions onTop() { return ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY); }

    /** the running game's task to the front again */
    static void backToGame(Context c) {
        if (pkg == null) return;
        if (last == null) { pkg = null; rom = null; return; }
        // Starting the game's own intent again finds its task (the same package's affinity) and brings it to the
        // front: the activity on top gets the intent in onNewIntent. Most emulators ignore it and the game goes on;
        // Azahar ignores the URI of the game it is already running; melonDS reads any ROM in a new intent as
        // "switch to this ROM" (onNewIntent), so it is given none. If the process was reclaimed meanwhile, the
        // same intent starts that very game again instead of the emulator's main menu instead of nothing.
        // CLEAR_TASK is dropped: it recreates the activity (the game starts over) rather than resuming it.
        Intent i = MELON.equals(pkg) ? new Intent().setComponent(last.getComponent()) : new Intent(last);
        i.setFlags((i.getFlags() & ~(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_TASK_ON_HOME))
                | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try { start(c, i); }
        catch (Exception e) {
            Log.w(Core.TAG, "back to the game", e);
            pkg = null; rom = null; last = null;
        }
    }

    /**
     * startActivity on the top display. A file:// URI is what some emulators take and nothing else (DraStic: a
     * content:// URI killed it): Android 7+ refuses to hand one out unless the process's VM policy says otherwise, so
     * the policy is relaxed for that one call and put back right after.
     */
    private static void start(Context c, Intent i) {
        boolean file = i.getData() != null && "file".equals(i.getData().getScheme());
        StrictMode.VmPolicy vp = file ? StrictMode.getVmPolicy() : null;
        if (file) StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
        try { c.startActivity(i, onTop().toBundle()); }
        finally { if (file) StrictMode.setVmPolicy(vp); }
    }

    /**
     * The launcher came back on its own (no Home press): the game ended by itself, its task gone. Forget it, so the
     * next Home press in the menu doesn't start it again.
     */
    static void ended() {
        if (pkg == null) return;
        if (!told && !quitsOnStop) Core.nativeGameBack(rom, (System.currentTimeMillis() - started) / 1000);
        pkg = null; rom = null; last = null; told = false; quitsOnStop = false;
    }

    /** the menu over whatever is in front (the Home button's tap over a game) */
    static void toLauncher(Context c) {
        Intent i = new Intent(c, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try { c.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()); }
        catch (Exception e) { Log.w(Core.TAG, "to the launcher", e); }
    }

    /** the launcher came back to the front: the game's play time so far, once a start (the core records it) */
    static void launcherBack() {
        if (pkg == null) return;
        if (quitsOnStop) {
            // the game exits itself as the menu comes up (QUITFOCUS): it is over, so the next pick starts afresh
            if (!told) Core.nativeGameBack(rom, (System.currentTimeMillis() - started) / 1000);
            pkg = null; rom = null; last = null; told = false; quitsOnStop = false;
            return;
        }
        if (told) return;
        told = true;
        Core.nativeGameBack(rom, (System.currentTimeMillis() - started) / 1000);
    }

    private Games() { }
}
