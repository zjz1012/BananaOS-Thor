# BananaLauncher: banana-ui as Android's HOME app

BananaOS's menu (`ui/`, the same C++ core as on the Buildroot image) built as an Android app, the launcher of the
LineageOS-based BananaOS for the AYN Thor (`docs/THOR-LINEAGE.md`). Same look, same pages, same settings file on the
card; games start in Android emulators through intents.

Package `org.bananaos.launcher`; HOME activity `org.bananaos.launcher/.HomeActivity` (display 0, the top screen);
SECONDARY_HOME activity `org.bananaos.launcher/.BottomActivity` (display 1, the bottom screen).

**State: an APK of the core that runs on a real RG DDS (Anbernic's stock Android 16) as the HOME app; the Thor's
LineageOS image with banana-hwd has not been run yet.** What was checked where is at the end (and "On the RG DDS"
below).

## How it is put together

```
 HomeActivity (display 0)     BottomActivity (display 1)     QuickSheet (overlay, display 1)
   ScreenView: surface 0         ScreenView: surface 1           SurfaceView: surface 2
        |   keys, sticks, touches   |                                  |
        +-------------+-------------+----------------------------------+
                      | JNI (Core.java  <->  ui/src/android_jni.cpp)
            libbanana.so: ONE core, its main() on a thread of its own
              main.cpp (unchanged but for 4 #ifdef __ANDROID__ blocks)
              SoftBackend renders both screens as on Linux
              android_display.cpp  Display (kms.h) on the ANativeWindows: damaged rows copied in, fitted per display
              android_input.cpp    Input (input.h) fed from a queue: the kernel's key codes, stick, touch
              android_tools.cpp    the Linux paths and shell tools, taken where they leave the core (ld --wrap)
              android_platform.cpp the Platform interface: Java (Platform.java) and banana-hwd
              android_launch.cpp   the launch table (android/system/launch.conf) -> an intent spec
```

- **One core, two surfaces.** The core is started once per process by the Application and runs its own main loop
  (poll on an eventfd for input, the surfaces' changes and its workers), exactly as on Linux. Each activity hands it
  its surface; it draws whichever surfaces exist, and draws a surface whole when it comes back (the `compositor()`
  path of `kms_sdl.cpp`). The bottom screen is a second *activity* on display 1 rather than a `Presentation`: the
  system starts a SECONDARY_HOME activity there by itself, it stays up while a game runs on the top screen, and it
  doesn't depend on the top activity's lifecycle (a `Presentation` goes away with its activity when a game comes in
  front). HomeActivity also starts it explicitly (`setLaunchDisplayId`) in case display 1 shows no system decorations.
- **Drawing.** `present()` locks each window on the damaged rectangle (`ANativeWindow_lock`), runs the panel fit of
  `panelfit.h` (the 4:3 menu staged in 1920x1080 and 1240x1080 as on the Buildroot image), swaps red and blue
  (RGBX_8888) and posts. Pacing is the BufferQueue's: the next lock waits for a free buffer.
- **Input.** Keys become the kernel's codes (a pad button keeps its scan code, so the buttons mean what they mean on
  BananaOS's image and `BANANA_CONFIRM` works as there); the left stick and hat go through `stickStep()`; touches are
  fractions of the touched surface, mapped by `touchToCanvas` as the evdev ones are.
- **Platform.** The core's ~45 calls to `/usr/libexec/banana/*` (popen, system, fork+exec) and its few sysfs and FHS
  paths stay as they are. They are taken where they leave the core, with ld's `--wrap` (CMakeLists.txt's `WRAP`), so
  no shared source changed for them and the Linux build can't be affected:
  - paths: `/etc/banana`, `/usr/share/banana`, `/run/banana`, `/sys/class/{backlight,power_supply,net/wlan0}` and
    `/proc/device-tree/model` are mapped into `<files>/root`, which the app fills from the APK's assets and keeps
    the sysfs mirrors of up to date (battery, Wi-Fi's link, brightness). A brightness written there is applied.
  - tools: a command line naming a shell tool is read (quotes, `;`, `&&`, `||`, `&`, redirections) and run on the
    `Platform` interface (`android_platform.h`). A child the core forked to exec one sends it to the app's process
    over a socket (with its stdout) and waits for the exit status, since a forked child of the VM can't call Java.
  This was chosen over an interface edited into each call site: the tools' command lines already are the core's
  interface (the Linux tests swap them with stand-ins), and the alternative was ~45 edits across 8 shared files.
- **Games.** `runGame()` asks `android::runGame()`: the launch table's entry for the system (its variant if
  `settings.conf` has `launch.<id> = <variant>`), the placeholders filled in (`%ROM%`, `%CORE%`, `%ROMTEXT%`,
  `%ROMKEY:<k>%`; `%ROMURI%` by Java, from `RomProvider`), and Games.java starts the intent on display 0. The menu
  stays where it was behind the game. Tables read, later ones replacing a section whole: the APK's copy of
  `android/system/launch.conf`, `/vendor/etc/banana/launch.conf`, `/system_ext/etc/banana/launch.conf`,
  `banana/launch.conf` on the card. Systems whose entry is `package = none` are left off the shelves (a filtered
  copy of systems.conf); `package = banana:<page>` opens the menu's own page (`banana:browser`: Android's browser).
- **Files.** Games in `roms/` on a removable card that has one (`/storage/<uuid>/roms`), else `/sdcard/roms`;
  `banana/` beside it holds settings.conf and the rest, as on BananaOS's card. Fonts, pictures, languages, themes,
  the Thor's systems.conf and launch.conf are the APK's assets under `root/`, unpacked to `<files>/root` at the first
  start after each install or update.

## The Home button

The button under the bottom screen is a GPIO key sending `KEY_F24` under LineageOS's kernel. It reaches the focused
app only, so while a game has the focus the launcher hears it from **banana-hwd** (`android/system/hwd/PROTOCOL.md`):
the daemon reads the key's input device without grabbing it, times the hold and sends `EVENT home down|tap|hold|
release` to the launcher's subscribed connection (Hwd.java). While the launcher (or its quick sheet) has the focus
the same key also arrives as a KeyEvent (scan code 194); HomeButton.java takes both and drops the second copy of a
press. The pad's `BTN_MODE` is taken as the Home button too when it reaches the launcher.

- **Tap over a game**: the launcher comes forward (`Games.toLauncher`), the game keeps running behind it as an
  Android app in the background (what the emulator does then is its own: most pause in `onPause`). This is the
  Android form of "the menu over a frozen game".
- **Tap in the menu with a game behind it**, or picking the same game again: back to the game's task
  (`ActivityManager.moveTaskToFront`, found with `getRunningTasks`, which REAL_GET_TASKS lets the launcher see; else
  the package's launch intent, which brings its existing task forward).
- **Android's own HOME** (the pad's `KEY_HOME`) does the same through the HOME intent: over a game it brings the
  launcher forward; when the launcher is already in front (paused for the intent, never stopped) it goes back to the
  game.
- **Held three seconds over a game**: the quick menu. The app tells the core (`nativeHome(2)`), and the core's own
  `homeMenu(quick)` runs as on the Buildroot image, with the sheet as an overlay window on display 1
  (`TYPE_APPLICATION_OVERLAY`, QuickSheet.java) instead of a KMS plane: `Display::sheetOpen()` shows it, `sheetAt()`
  draws the bottom screen into it slid by the existing `sheet.h` curves (the rows above its top edge transparent, so
  the game's bottom screen shows through), `sheetClose()` removes it. The game is never paused and the top screen is
  never touched. The overlay has the focus while it is up, so the pad and the bottom touchscreen are the menu's. B,
  or the button again, slides it down.
- A hold in the menu itself does nothing, as on BananaOS.

## Leaving the launcher: getting the stock desktop back

BananaLauncher is the HOME app: boot and the Home button go to it, and it has no exit row of its own yet. The
stock desktop is still installed beside it — only the preferred HOME activity points at the launcher. From adb
(or any shell on the device):

    cmd package set-home-activity com.anbernic.home/com.anbernic.home.ui.main.MainActivity
    am start -n com.anbernic.home/com.anbernic.home.ui.main.MainActivity
    am force-stop org.bananaos.launcher

The first line makes the stock Anbernic launcher the preferred HOME (`cmd package
resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN` then prints it); the
force-stop lets the bottom screen fall back from the launcher's `BottomActivity` to the system's
secondary-display launcher. `Settings > Apps > Default apps > Home app` on the device does the same when the ROM
exposes it. Nothing is uninstalled and no data is touched: `banana/` (settings, saves, scrapes) and the unpacked
`root/` stay in the app's files directory.

To run the launcher again without making it HOME, start it as an ordinary app (`am start -n
org.bananaos.launcher/.HomeActivity`, or the Banana icon on the stock desktop): both screens come up. To make it
HOME again, `cmd package set-home-activity org.bananaos.launcher/.HomeActivity` (the picker when both apps are
installed also works).

## On the RG DDS (Anbernic's stock Android 16)

Run on a real RG DDS (2026-12-17, through adb): the launcher as HOME, the library from `/storage/emulated/0/roms`,
games started in the emulators installed there. What differs from the Thor's image:

- **Screens.** Top display 0: 1200x720 (720x1200 rotated, density 240). Bottom display 2: 960x720
  (`FLAG_PRESENTATION`, density 213; `wm size`, `dumpsys display`). `root/etc/banana/board` = `dds`, `hw.conf`:
  `HW_NAME = "RG DDS"`, `HW_HOME=yes`, `HW_HOME_KEY=316` (not 194: there is no KEY_F24; 316 is the pad's
  BTN_MODE, the code the launcher hands the core for its Home button and the quick sheet's close). Emulators that
  make a Presentation on the second display (melonDS 2.0.1: its DS bottom screen) cover the launcher's bottom
  screen while they run; the others leave it to BottomActivity.
- **Input.** `retrogame_joypad` (Vendor_484b_Product_1101.kl) and the bottom touchscreen `fts_ts_sec`; the top
  screen's `fts_ts_7411` isn't used by the menu. The pad's buttons are the kernel's gamepad codes (BTN_SOUTH/EAST/
  NORTH/WEST, TL/TR, SELECT/START, DPAD_*), which `Keys` keeps. On Android `android_input.cpp` defaults to
  `BANANA_CONFIRM=south` (A and B swapped from the Linux image): the south button (Android's BUTTON_A) confirms and
  the east button (BUTTON_B) goes back, matching the menu's A 打开 / B 返回 hints. D-pad, A/B, L1/R1
  (shelves), START (Settings), SELECT (Search), and the bottom touch (tap a card, drag the rail, tap 启动) were
  checked with key events and touches.
- **The Home button is Android's HOME.** The pad sends KEY_HOMEPAGE (172) -> KEYCODE_HOME; gpio-keys has no
  KEY_F24 and the stock image has no banana-hwd (no `/dev/socket/banana-hwd`; the app's SELinux domain can't open
  `/dev/input/event0`: EACCES, checked from the app). So:
  - over a game: HOME brings HomeActivity forward (`onResume byHome=true`; `Games.launcherBack()` records the play
    time once) showing the library the game was launched from;
  - in the menu with the game behind: HOME again (`onNewIntent`, running=true) returns to the game
    (`Games.backToGame`), melonDS given only its component so its task comes up without a ROM-switch intent;
  - the game exited by itself: HomeActivity resumes without a Home press and `Games.ended()` forgets it, so the next
    HOME does not start it again (`cameByHome`/`byHome` in HomeActivity, `ended()` in Games);
  - the pad's BTN_MODE (316) reaches the launcher only while the launcher or quick sheet has the focus: a tap is
    backToGame, or closes the sheet (`HomeButton.CORE_CODE` = 316, matching hw.conf `HW_HOME_KEY`).
- **The quick sheet (held Home over a game) needs the key while a game has the focus.** On the Thor's image that
  is banana-hwd; on the DDS stock image there is no daemon and the input device isn't readable by the app, so the
  quick menu isn't reachable there. (The overlay and its SYSTEM_ALERT_WINDOW path are unchanged for the ROM build;
  on a rooted DDS, hwd with `home_keys = 316`, `home_devices = retrogame_joypad` would be the way to add it.
  QuickSheet's Quit game row is also a no-op on Android: the core's `home.end` has no game process of its own to
  end there.)
- **Home server (`banana-sync`) runs on the DDS.** The helper is built from `ui/src/sync.cpp` + `json.cpp` as an
  arm64 executable packaged as `lib/arm64/libbanana_sync.so` (the app starts it as its own process; libraries are
  now extracted, `useLegacyPackaging true` / `extractNativeLibs="true"`). Its libcurl is the system's
  `/system/lib64/libcurl.so` (`sync.cpp` tries `BANANA_CURL`, `libcurl.so.4`, `/system/lib64/libcurl.so`,
  `libcurl.so`). `Core.java` sets `BANANA_SYNC` to that program and `BANANA_RUN` to `<files>/root/run/banana`
  (the menu's mapped `/run/banana`, where `sync.status` / `sync.pid` live). `Settings::hsRun` forks and executes
  the program directly on Android (no `/bin/sh` to hand a command line to); `discover` / `probe` / `games` go through
  plain `popen`, which uses `/system/bin/sh`. Checked with a mock RomM behind `adb reverse`: paired page shows the
  server, Sync now runs to `done …`, sync.log is written, Forget unpairs. The games (`roms/`) and the files in
  `<root>/saves|states` sync.
- **Emulator saves (`ui/src/save_norm.cpp`, Network > Home server > Emulator saves).** Android's app sandbox sees
  other apps' `Android/data/<pkg>` only when those folders are world-writable (DuckStation, AetherSX2, RetroArch,
  Flycast...): PPSSPP's, melonDS's and Azahar's aren't readable at all, so only public storage is used. The page
  lists each emulator (`Ready`/`Not set up`/`Not synced`) and `Tidy saves now` runs the same pass that also runs
  before a game starts and before/after a Home server sync (states only for Tidy and sync):
  - RetroArch: `RetroArch/saves/<core>/<file>` and `RetroArch/states/<core>/<file>` flattened into `saves/` and
    `states/` (a system folder such as `gba/` kept as `saves/gba/`), and `saves/` written back into the core
    folder (by name, or by the ROM's system -> core: `FCEUmm`, `Snes9x`, `Gambatte`, `mGBA`, `SwanStation`,
    `Beetle PCE Fast`, `PicoDrive`, `Mupen64Plus-Next`...) and flat.
  - Nintendo DS: DraStic's `DraStic/backup/<game>.dsv` (DeSmuME 122/40-byte footer stripped; DraStic reads a raw
    `.dsv`), melonDS's `roms/nds/<game>.sav` (Store in ROM directory) and `saves/nds/<game>.sav` share one raw save:
    the newest valid power-of-two copy wins, is written to `saves/nds/<game>.sav` and back to both emulators.
  - PPSSPP: `PSP/SAVEDATA/**` and `PSP/PPSSPP_STATE/**` on the card mirrored to `saves/psp/SAVEDATA/**` and
    `states/psp/PPSSPP_STATE/**` once PPSSPP's Memory Stick folder is set to the card's `PSP` folder. The row opens
    PPSSPP (`Platform.call` `openapp`, also for melonDS) and its help says what to change there.
  - AetherSX2 (memory cards in `Android/data/xyz.aethersx2.android`) and DuckStation
    (`Android/data/com.github.stenzek.duckstation`, has Transfer Data export/import) are reported `Not synced`;
    Azahar (`Azahar_User_Folder`, its own layout) is `Not synced` too.
  - Overwritten copies go to `banana/save-backup/<name>.<mtime>`. Files are written in place with `futimens`: on the
    RG DDS's Android 16 a rename over an existing file leaves the app's own `stat()` reading the old file's mtime
    (adb shell sees the new one), which made the pass rewrite the same files every time; equal bytes are also
    skipped before writing, so a second run reports "Everything was already in step".
  - Checked on the RG DDS: PPSSPP's 7 old SAVEDATA folders and melonDS's 8 old `.sav` files were copied from their
    private `Android/data` folders to `PSP/` and `saves/nds/` with adb (copies, originals left in place); Tidy
    then filled `saves/`, `saves/nds/`, `saves/psp/SAVEDATA/`, `roms/nds/*.sav` and `DraStic/backup/*.dsv`, both
    directions (a melonDS save and a RetroArch core-folder save edited by shell were taken in and put back to the
    other copy; the old ones landed in `banana/save-backup/`).
- **Box art (`banana-scrape`) is built in and runs on the DDS.** `ui/src/scrape.cpp` + `ui/src/boxart_zh.h` are
  built as `lib/arm64/libbanana_scrape.so` (same pattern as `banana-sync`; `Core.java` sets `BANANA_SCRAPE`,
  `BANANA_BOXART_ZH`, and `BANANA_RUN`/`BANANA_DATA`/`BANANA_ROMS` are the mapped card paths). The program's paths
  and libcurl are Android's: `settings.conf` in `<root>/etc/banana` or `banana/`, `systems.conf` from
  `<root>/run/banana` (written by `nativeStart`; folders found through the `aliases`), the system libcurl
  (`BANANA_CURL`, then `libcurl.so.4`, `/system/lib64/libcurl.so`, `libcurl.so`), status in `<root>/run/banana`.
  - **Chinese titles.** `ui/assets/boxart-zh.tsv` (19,003 titles: nds 5117, psx 4075, snes 2011, gba 1884, nes 1839,
    gb 1234, megadrive 1192, gbc 1150, n64 427; taken from `zjz1012/BananaLinux`'s `feat/boxart-zh` branch) is
    packaged as `root/share/banana/boxart-zh.tsv`. For a ROM whose file name has CJK characters the table is
    looked up first (its system, then `*`; brackets/tags stripped; roman numerals <-> arabic digits and an NDS
    trailing `ds` tried as variants) and the English name is what the collection list and `--search`/`--match` use.
    Output files keep the ROM's own name (`media/box/<中文名>.jpg`, `media/label/...`). Settings > System > Box art
    has a "Chinese titles" INFO row (`settings.cpp` `boxart_zh`, `zh-cn.tsv`).
  - **The thumbnails server was down.** `thumbnails.libretro.com` answered 200 with an empty index and 404 under
    every system (2026-12), so `Libretro` falls back to the collections' GitHub repositories
    (`libretro-thumbnails/<System>`, spaces as `_`): the listing through the trees API (`api.github.com`, anonymous
    60/hour, cached 7 days in `banana/cache/libretro/<repo>_<kind>.txt`), images from `raw.githubusercontent.com`.
    `boxart_libretro_url` in `settings.conf` names the server (a mirror); once the server fails in a run, the rest
    of that run goes to GitHub directly.
  - Checked on the RG DDS: `--search nds 恶魔城` through `run-as` lists the English Castlevania names; `--match`
    wrote `media/box` and `media/label` for `俄罗斯方块.nds`; a full scrape from Settings > System > Box art > Box
    art: first run `done 150 357` (~10 min: GitHub's rate limit and one HTTPS request per image) — NES 47 box /
    50 label, SNES 92 / 93, NDS 11 / 7, PCE 0; `gamelist.xml` has 51 NES, 93 SNES and 2 NDS entries (the NDS
    metadat DAT itself has only a handful of genre/releaseyear entries); a second run adds only what was missing
    (`155`), a third takes 2 s with the cached lists; game pages show the cover and genre/year (恶魔城 苍月十字架:
    Action, 2005; 大金刚3); the Settings row shows its Chinese help text.
- **File sharing is an in-app HTTP file server (`FileServer.java`).** Settings > Network > File sharing on
  Android toggles it (the core's `share up|down|restart` goes through `Platform.call("fileserver", ...)`), the SSH
  row is hidden, and `share = on` starts it again at the app's start (`FileServer.resume`). It serves the folder
  holding `roms/` and `banana/` on port 8080: a folder listing (UTF-8 names, sizes, dates, a hidden-file filter), a
  browser upload form (multipart), `PUT` uploads (curl), downloads with `Range`/`HEAD`, a login from the existing
  Sharing login rows (`share_login = guest` asks nothing; otherwise `accounts.conf`'s `smb_user`/`smb_password`,
  `banana`/`linux` at first, HTTP Basic), and the same files hidden as the Linux share (`accounts.conf`,
  `wifi.conf`, `nas.conf`, `nas.key`, `ra.token`, `host_key*`). Paths are canonicalised under the root. The
  listening socket is bound from the first `share = on` and stays bound for the process's life while a stop only
  flags the server off: closing it and binding again right away gave `EADDRINUSE` on Android 16 for some twenty
  seconds. `banana/logs/fileserver.log` lists starts, stops and requests. The help text shows `http://<ip>:8080/`
  (the core's wlan0 ioctl gives the address).
- **LinkSave** (`ui/src/linksave.cpp`, Settings > Network > LinkSave) syncs save files (not save states) both ways with
  a WebDAV folder. The APK carries the upstream LinkSave CLI (v0.0.9, Rust, GPL-3.0, `libbanana_linksave_bin.so`;
  `prebuilt/build-linksave.sh` rebuilds it with `cargo build --profile linkslot --features tls-rustls --target
  aarch64-linux-android`) and the profile files (`ui/assets/linksave/{flat,gba,nds}.json` -> `share/banana/linksave`).
  The `banana-linksave` helper (`BANANA_LINKSAVE`) answers `sync|upload|download` (runs one `linksave sync --root
  <root> --data-dir <root>/linksave --profile <id> --platform <sys> --game <stem> --rom <path> --only sav [--resolve
  upload|download] --json` per game that has a save, 13 profiles over `roms/` and `saves/`), and `seturl <url>` /
  `setuser <name>` for the two Settings rows: both edit `<root>/linksave/Config/config.toml` through `linksave
  config init/set` (`--user ""` is refused by the CLI, so an empty name or the template's `rg34xx` is blanked by
  rewriting the `username` line in the helper; a first `seturl` also clears the template placeholder). The password
  is kept in `banana/accounts.conf` (`linksave_password = ...`, the same file as the sharing login) and passed to
  the CLI as `LINKSAVE_WEBDAV_PASSWORD`, which LinkSave applies over the active storage's `webdav` block. The
  LinkSave page has Sync now, Upload, Download (A twice: the second press confirms), WebDAV address, User name and
  Password rows; `sync` stops at a conflict (exit 2), Upload keeps the card's copy and Download the server's
  (`--resolve`). The status file `run/banana/linksave.status` (`running <done> <total> <game>` then `done <ok>
  <conflicts> <failed> <detail>` or `error <rest>`, written by the helper; a `running` line older than 180 s whose
  `linksave.lock` is free becomes `error stopped`) drives the progress bar (`3 / 10`, the game's name), the row
  values (`Done`, `Conflicts`, `Didn't work`) and the help text, whose sentences are placeholder templates in
  `zh-cn.tsv`. Limits: the server's certificate is LinkSave's config (`ca_cert`/`insecure` in config.toml, no
  row); the remote root stays the template's `/linkSlot` unless config.toml is edited; each game is its own
  `linksave` run (~a few seconds each; 10 saves took about half a minute); there is no row to clear a saved
  address.
- **Syncthing** (`ui/src/syncthing.cpp`, Settings > Network > Syncthing): the same daemon as the BananaOS Ports add-on
  (`extras/syncthing`, which shipped the official static build; on Android its Go resolver can't read Android's DNS,
  so it is rebuilt here with cgo against the NDK). The APK carries the daemon (v2.1.7, MPL-2.0,
  `libbanana_syncthing_bin.so`; `prebuilt/build-syncthing.sh` runs `go generate` for the web UI's packed assets and
  `GOOS=android GOARCH=arm64 CGO_ENABLED=1` with the NDK's `aarch64-linux-android26-clang`, tags `noupgrade`,
  `-checklinkname=0` for `github.com/wlynxg/anet` on Go 1.27, 16 KB page alignment). The `banana-syncthing` helper
  (`BANANA_SYNCTHING`) answers `start|stop|status|id`: `start` runs `<bin> serve --home=<home> --gui-address=0.0.0.0:8384
  --no-browser --no-upgrade` detached in its own session (stdout and stderr to `syncthing/syncthing.log` on the card,
  `STNOUPGRADE=1`, `TMPDIR=<home>/tmp`), writes the pid to `run/banana/syncthing.pid`; `stop` sends SIGTERM (SIGKILL
  after 10 s). The daemon's home is the app's own files folder (`<files>/syncthing` on Android, the parent of
  `BANANA_RUN`'s `root/run/banana`; `syncthing/config` beside `roms/` on the image): Syncthing locks its config folder
  with `flock`, and the card's FUSE storage answers `flock` with `ENOSYS` ("Failed to acquire lock: function not
  implemented"), so config.xml, keys and the index-v2 database stay in the app's ext4 storage; only the log and the
  synced folders live on the card. The Settings page has Syncthing (Off/On, `syncthing = on` in `settings.conf`),
  Device ID (from the home's config.xml, read every 2 s) and Web page (`http://<ip>:8384/`, A opens the system browser
  through `Platform.call("openurl", ...)`). `Core.java`'s `syncthingResume()` starts the helper again at the app's
  start while `syncthing = on` (the daemon is the app uid's child and force-stop takes it down with the process).
  Limits: no rows of its own for folders or devices (the web page does that, as the add-on intended); the GUI has no
  password until one is set in its settings; HTTPS to remote devices still uses Syncthing's own trust model.
- **Plugins (Settings > System > Plugins).** Banana's optional parts are plugins: each has a switch there and its own
  `settings.conf` key `plugin.<id> = on | off` (no line is on, so older cards get everything; the five are in the
  schema of `ui/src/settings_defaults.cpp`). `ui/src/plugins.h`/`.cpp` is the registry (id, row label, help) and
  `plugins::on()` the check the rest of the menu asks. A plugin that is off keeps its rows and pages out of Settings
  (the page rebuilds its rows after a switch, so the Network and System lists shrink and grow back) and stops what
  it runs: `homesync` (Home server pages, the `homesync_auto` sync after a game in `main.cpp`, the setup's Home
  server slide), `scrape` (Box art page, the game page's Box art row, the setup's Box art slide, starting a scrape),
  `linksave` (LinkSave page), `syncthing` (Syncthing page; switching it off also writes `syncthing = off` and stops
  the daemon, and `Core.syncthingResume()` starts it only while the plugin is on), `fileserver` (File sharing pages;
  switching it off writes `share = off` and stops the HTTP server, and `FileServer.start()` refuses while the plugin
  is off). Android only: on the Buildroot image these are the image's own parts (`plugins::all()` is empty there, so
  the page does not appear on Linux). The Chinese strings are `settings` rows in `zh-cn.tsv`.
- **Themes (BananaOS's, on the card or in the image).** `theme.h/.cpp` reads themes as on BananaOS: the image's
  (`/usr/share/banana/themes`, the APK's `root/share/banana/themes`) and the card's `/data/banana/themes`, which
  `android_tools.cpp` now maps to `BANANA_DATA` (the card's `banana/` folder), so a theme copied or synced there as on a
  BananaOS handheld is listed in Display & sound > Theme as `user:<file name>`. From BananaLinux's 0.7/0.8 engine ported
  here: `glass.h/.cpp` (a box blur, `glassBackdrop`/`glassPiece`, `softShadow`) and the theme's `settings.glass` / `pane`
  / `edge` / `frost` / `round` / `shadow` / `pills` in `GlassLook` (`theme.h`), `switches` in `rnds::ThemeFiles`, and
  flat `"accents": { "green": "#30d158" }` colours with the orange accent (`rnds::ACCENTS`). `Settings::box()` draws
  a Glass theme's panels as frosted pieces of the theme's picture with its tint and edge (`glassBox`), the keyboard
  chip's letter in the screen's colour, the volume/brightness card with the theme's `level-*` icon and a smooth bar
  (`Settings::level`), the theme's own icons for Settings rows (`pictureIcon`, as BananaLinux's `icon()`), and its
  `switches` rows as iOS-style switches and sliders. The bundled Glass dark and Glass light themes (`system/rootfs/
  usr/share/banana/themes/glass*.json` + `glass/`, copied from BananaLinux 0.7.0) render on the DDS.
  BananaLinux's layout-theme features were merged into `ui/src/layout.cpp` too: `behavior.zoom` (`zoom`,
  `zoom.steps`, `zoomed` hooks; `zoomIn`/`zoomOut`; the level kept per view in `banana/zoom.txt` by `Library::zoom`/
  `setZoom`), element `"ease": "bounce"` and `behavior.scrollEase: "bounce"` (timed moves on
  `cubicBezier(0.2, 1.4, 0.32, 1)`), `list` `"direction": "pages"` with the `page`/`pages` hooks, `gridLeft/Right/Up/
  Down`, `nextPage`/`prevPage`, `nextLetter`/`prevLetter` (the `letter` hook and the A-Z button), taps with
  `"do:<action>"`, finger-drag lists (`touchMove`/`endDrag`), bottom-screen swipes, and `pressNamed("l2"/"r2")` /
  `takeTapKey()` (`Menu` virtuals; `main.cpp` routes L2/R2 to the theme before L/R, and re-injects a tapped `x` /
  `start` / `select` button as that key, opening the game page, Settings or Search). `timeLeftAt` reads the theme's
  `timeLeft`. `rnds::GameInfo` gained `marquee`, `genre`, `year`, `developer`, `publisher`, `players`, `esrb`,
  `accent` and `tool` (`genre`/`year`/`accent` filled from the library; the rest empty until a scraper provides
  them), `rnds::SysInfo` an `apps` flag (`sys.apps`). The bundled Plaza dark and Plaza light themes (`plaza*.json` +
  `plaza/`, from BananaLinux 0.8.0) render and play on the DDS.
- **Switching games** (`android/system/launch.conf`):
  - `[nds]` (melonDS 2.0.1) has no FLAG_ACTIVITY_CLEAR_TASK: with it a second game recreated EmulatorActivity while
    the singleton MelonEmulator still held the old GL context (SIGSEGV in its emulator thread). Without it the
    launch intent reaches the singleTask activity's onNewIntent, which asks "stop emulation and load the new ROM?"
    (确定) and calls stopEmulation before the next game, as its own ROM list does.
  - RetroArch (the vendor build is 1.20.0_GIT): singleInstance RetroActivityFuture with no onNewIntent, so the
    launcher adds QUITFOCUS to the launch intent (`quitsOnStop`: versionName < 1.22): onStop exits RetroArch when
    the menu comes up, and the next game starts it cold. HOME -> HOME does not go back to RetroArch (its task is
    gone; the next HOME does nothing: `Games.ended`).
  - AetherSX2, PPSSPP, Azahar, DraStic: HOME -> HOME resends the game's intent (Azahar ignores the same URI:
    "Ignoring relaunch"; DraStic's DraSticEmuActivity comes back in the same pid). `banana/launch.conf` overriding
    `[nds]` with `[nds.drastic]` was checked: DraStic boots the ROM (its own first-run storage and microphone
    permission dialogs come first).
  - A failed launch (no emulator for the system, startActivity refused) shows its toast and the menu backs out of
    the "Starting..." view to the library.
- **Choosing the emulator** (Settings > Other systems > Emulators, `ui/src/settings.cpp`): every system with two or
  more installed emulators in the launch table gets a row whose choice is written to `settings.conf` as
  `launch.<id> = <variant>` (an empty value: the default `[<id>]` section). The rows are built from the table:
  each section's `label` (the name shown) and `note` (one line on the top screen while its row is picked), the
  variants of `<id>` grouped, those whose `package` is not installed (`Platform.call("pkg", ...)`, a new `pkg` case
  in Platform.java: one `1`/`0` line per package) left out, and the systems in `systems.conf`'s order with its
  names. `launch.<id>` is read by `runGame` as before.
  - `android/system/launch.conf` now names every emulator the DDS ships that takes a game by intent: RetroArch,
    Dolphin, melonDS, DraStic, Azahar, AzaharPlus (lime3ds), Citra MMJ, MAME4droid, AetherSX2, ARMSX3, PPSSPP,
    Vita3K, Flycast, redream, Yaba Sanshiro 2 Pro, ScummVM, DuckStation, Dolphin MMJR2, M64Plus FZ Pro, Cemu, Eden
    Duo, and the .emu family (NES.emu, Snes9x EX+, GBC.emu, GBA.emu, MD.emu, MSX.emu, NEO.emu, NGP.emu, PCE.emu).
    The new systems `wiiu`, `switch` and `ps3` were added to `buildroot/board/thor/systems.conf` and
    `ui/assets/rnds/systems.cfg`. EasyRPG Player is the one left out: its exported InitActivity reads neither the
    intent's data nor extras, so no game can be handed to it.
  - A `file://` URI is what DraStic and redream take (DraStic died in its GL thread on a content:// one; redream
    reads `getData().getPath()`); Android 7+ refuses to hand one out unless the VM policy allows it, so
    `Games.start` relaxes it for that one `startActivity` and restores it right after (the launcher's target SDK
    throws `FileUriExposedException` otherwise). Yaba Sanshiro 2's `FileNameUri` and Dolphin MMJR2's `AutoStartFile`
    are content URIs (both open them through `ContentResolver`); Citra MMJ's `GamePath` and ARMSX3's `path` are
    plain paths; DuckStation's `bootPath` is a content URI.
- **Theme store** (Settings' last tile, `ui/src/settings.cpp` page `THEMESTORE` + `Platform.java` `themes`): replaces
  the Emulators tile on Android (the Emulators page itself stays under Other systems). It reads BananaThemes'
  GitHub Pages store (`https://zjz1012.github.io/BananaThemes/index.json`, schema 1) and downloads a theme's zip
  (`packages/<id>-<ver>-<sha>.zip`, length and SHA-256 checked) into `banana/themes`, unpacked beside its
  `<id>.json` where the launcher's own theme picker finds it (`banana/themes/.store` keeps the index, the installed
  records and the pages' screenshots). B Back, Y Refresh, A Download / Update / Use, X Remove (twice: confirm; the
  theme in use is refused). An update of the theme in use is applied at once (`themeDirty` -> `applySettings(THEME)`).
  A theme's optional `mirrors` array (absolute https URLs to the same zip: same size and SHA-256) is tried after
  its main `download` URL; a source that answers 4xx (not 408/429) or serves wrong bytes is skipped, a stall
  (15 s without bytes) or dropped connection is retried once from where the file stopped, and the package is
  streamed into `banana/themes/.store/dl/<id>.part` with a `.painfo` sidecar (version, SHA-256, size, URLs). A resume
  sends `Range: bytes=<have>-` (206 appends, 200 starts over), survives a dropped connection and an app restart, and
  a `.part` with another version or a bad hash is discarded and downloaded fresh. Sources can be at most 12; a
  slow link has room down to about 8 KB/s (2 to 5 minutes per attempt).

- **Core.** main.cpp's Android block: after `android::takeGameBack` (the launcher came back over a game, or the game
  ended) a menu still in UI::LAUNCH ("Starting...") goes to LIBRARY (`setLibrary`): on Android nothing else leaves
  the launch view, unlike Linux where the game's own loop ends. Same when `android::runGame` returns false.

## What the ROM must provide

- **The platform signature** (`certificate: "platform"` in Android.bp) and **privileged** install on `/system_ext`.
  The signature grants SYSTEM_ALERT_WINDOW (the quick sheet's overlay), MANAGE_EXTERNAL_STORAGE (the card),
  WRITE_SETTINGS, CONTROL_DISPLAY_BRIGHTNESS and NETWORK_SETTINGS. The privileged permissions it uses are allowed by
  name in `privapp-permissions-org.bananaos.launcher.xml` (REAL_GET_TASKS, START_ACTIVITIES_FROM_BACKGROUND,
  CONTROL_DISPLAY_BRIGHTNESS, NETWORK_SETTINGS, BLUETOOTH_PRIVILEGED, SET_TIME_ZONE); its runtime ones (location for
  Wi-Fi's scan, Bluetooth's) are granted at the first boot by `default-permissions-org.bananaos.launcher.xml`.
  A platform-signed privileged app runs in the `platform_app` SELinux domain, which banana-hwd's policy lets connect
  (`android/system/sepolicy/private/banana_hwd.te`).
- **banana-hwd** running with its socket at `/dev/socket/banana-hwd` (`android/system/hwd`): the Home button's
  events, the fan, the stick lights, the performance modes (`PERF SET`, `GAME START <system> <perf>` at each game),
  the stats of the quick menu, and the backlights where Android's own brightness doesn't reach the bottom panel.
- **The key**: nothing to change: `KEY_F24` stays unmapped (no app binds it) and banana-hwd reports it. The stock
  launchers are replaced (Android.bp's `overrides`), and there is no recents screen.
- **The bottom display as a home display**: `config_secondaryHomePackage` = `org.bananaos.launcher` (the ROM's
  `android/product/overlay`; the activity it resolves is `.BottomActivity`, the package's SECONDARY_HOME), and
  display 1 allowed to show system decorations so the system starts it there. HomeActivity starts it anyway.
- **`launch.conf`** in `/system_ext/etc/banana/launch.conf` (it wins over the APK's copy) and the emulators it names.

## Building the APK

Needs a JDK 17+, Gradle 8.13+, the Android SDK (platform 35, build-tools 35) and NDK r28 (28.2.13676358), and CMake
3.31.6 from the SDK. FreeType is downloaded by CMake (or given with `-PfreetypeDir=<its unpacked source>`).

```sh
sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;28.2.13676358" "cmake;3.31.6"
cd android/launcher
ANDROID_HOME=<sdk> gradle assembleRelease      # build/outputs/apk/release/BananaLauncher-release-unsigned.apk
ANDROID_HOME=<sdk> gradle assembleDebug        # a debug-signed one to sideload: adb install -r ...
```

Into the ROM: copy the release APK (unsigned: the build signs it with the platform key) to
`android/launcher/prebuilt/BananaLauncher.apk` (the module `BananaLauncher` of Android.bp, which
`android/product/banana.mk` adds) and build the ROM.

Sideloaded on an ordinary Android device it starts too (it asks for all-files access once); the quick sheet, the
task switching and Wi-Fi's joining then lack their permissions.

Tests on a PC (the launch table against the real `android/system/launch.conf` and the Thor's systems, and the tools'
layer: the shell syntax, the forked children's tools, the mapped paths):

```sh
sh android/launcher/tests/run.sh
```

## Stubbed (TODO)

What the Buildroot image does that the Android build doesn't yet (each logged once as `TODO(android)` when asked):

- Tools answered "not here" (exit 127): `update` (OTA: the ROM's own updater instead), `steam` and `pc-games` (PC
  games go to GameNative / Winlator through launch.conf; the Steam login and downloads pages are hidden),
  `rocknix-options`, `nds-reset`, `ra-reset`, `ssh` (the File sharing page hides its SSH row on Android), `sd2`,
  `boot-log`, `saves-flat`, `data-layout`, `data-link`, `tune`, `panel-tune`, `one-panel`, `usb-debug`,
  `sound-server`.
- Wi-Fi: scan, status, on/off, the setup's test and joining the network chosen in the menu (privileged
  `addNetwork`) work; WPA3-only and enterprise networks, and a join the system refuses, open the system's Wi-Fi panel.
- Bluetooth: on/off and the paired devices' list work; search, pairing, connecting and forgetting open the system's
  Bluetooth page.
- Time zone: settings.conf keeps a POSIX rule; only an Olson name (`Europe/Paris`) is passed to the system. The
  menu's own clock follows the setting either way.
- Screen colours (the DRM gamma table): not applied.
- The menu's sounds (ALSA on Linux): silent; an AAudio backend for `sound.cpp` is to do.
- The game panel beside a RetroArch game (the leased panel, the companions, the touch tiles, the DS companion's
  overlay, the virtual keyboard): not on Android. The bottom screen shows the menu's bottom screen while a game runs.
- Files' servers (`banana-fetch`), Bshare (`banana-bshare`): their helper programs aren't built for Android.
- LinkSave (`banana-linksave` and the upstream CLI): built and run (above); still missing: a row for the server's
  certificate (`ca_cert`/`insecure`), a row for the remote folder, an https server tried only through the CLI's
  own checks, and the LinkSave binary's DNS/network stack is the one it ships with (no Android resolver hookup;
  IP addresses and names the system resolver knows work through libc).
- Syncthing (`banana-syncthing` and the Go daemon): built and run (above); still missing: rows for folders and
  remote devices (the web page does both), and the daemon's home is app-private storage rather than the card (the
  card's FUSE storage can't lock files), so the device ID and pairing live under the app's data and are lost on
  uninstall.
- Home server sync (`banana-sync`): the helper is built and runs (above), but the emulators' own save folders on
  Android are not mapped into `<root>/saves|states` yet, `game.pid` isn't written while a game runs, and the
  RomM device-pairing identifier is `localhost` (no `/etc/machine-id`).
- A game's end isn't seen: its play time is recorded when the launcher first comes back over it.
- Performance: the core's own clock boost while scrolling (`banana-perf ui`) maps to `PERF SET ui`; the CPU stays the
  framework's otherwise.

## What was checked, and what wasn't

Checked on a PC: the APK builds (debug and release, arm64-v8a, `aapt2 dump badging` reads it, 16 KB page-aligned
native library); the core links with every Linux call taken by the wrappers (`llvm-objdump` shows `quickPoll` calling
`__wrap_popen`); `tests/run.sh` passes (the real launch.conf reads with no warning, every system it leaves on the
shelves has an entry, and a variant's label and extra are read); the Linux builds (`make -C ui host`, the aarch64 cross build) and `ui/tests/run.sh` are as
before.

Checked on an RG DDS (stock Android 16, debug APK sideloaded through adb, `board = dds`):

- cold start as HOME (system started it on display 0; BottomActivity on display 2), the 7 shelves with ROMs on the
  card (nes, snes, nds, 3ds, ps2, psp, pcengine);
- launches: NES/SNES/PCE in RetroArch (fceumm, snes9x, mednafen_pce), NDS in melonDS and in DraStic (card
  `launch.conf` override), PSP in PPSSPP, PS2 in AetherSX2, 3DS in Azahar (the ROM is encrypted: Azahar's own
  "does not support encrypted Applications" dialog, not the launcher);
- HOME over each running game -> the launcher's library (not the launch view; play time recorded once), HOME
  again -> the same game's task and pid (melonDS, PPSSPP, AetherSX2, Azahar, DraStic), or nothing for RetroArch
  (exited via QUITFOCUS) and for a game that exited by itself (`am force-stop`: no relaunch on HOME);
- launching another NDS game while melonDS ran -> its "stop emulation and load the new ROM?" dialog, 确定, the new
  ROM booted with no crash; the melonDS bottom screen on display 2 (its own Presentation);
- the bottom touchscreen (tap a card, drag the rail, tap 启动) and the pad's keys (d-pad, A/B, L1/R1, START,
  SELECT; synthetic KeyEvents through `input keyevent`, not physical presses);
- `banana/launch.conf` on the card overriding `[nds]`; `hw.conf` / `board = dds` as unpacked;
- the emulator choice (Settings > Other systems > Emulators, Chinese UI): 22 rows for the systems with two or more
  installed emulators, the top screen's help and notes; switching a row wrote `launch.<id>` to the card's
  `settings.conf`; from the shelves with real ROMs: 3DS in Azahar, AzaharPlus and Citra MMJ (AzaharPlus and Citra
  both booted 逆转裁判123), NDS in melonDS and DraStic (DraStic boots 恶魔城 苍月十字架 with `data = file`), NES in
  RetroArch and NES.emu, SNES in RetroArch and Snes9x EX+, PCE in RetroArch and PCE.emu, and choosing the empty
  value went back to the default (NDS -> melonDS). With one-byte dummy ROMs (no disc for them on the card): PSX ->
  DuckStation (opened the content URI as `test.chd`, "Startup Failed" on the dummy), PS3 -> ARMSX3 (MainActivity),
  GameCube -> Dolphin MMJR2 (EmulationActivity: "test.iso is an invalid GCM/ISO file"), N64 -> M64Plus FZ Pro
  (SplashActivity, gallery after the dummy was rejected), Dreamcast -> redream (MainActivity opened the file://
  path; its thread died on the dummy), Saturn -> Yaba Sanshiro 2 Pro (content URI opened, abort in native init on
  the dummy), GBA -> GBA.emu (BaseActivity), Switch -> Eden Duo (EmulationActivity read the content URI:
  "test.nsp has a different type (unknown) than its extension"), Wii U -> Cemu (EmulationProcess started, exited on
  the dummy). The dummy files, their folders and the `launch.*` test lines were removed afterwards;
- Settings > Network > Home server against a mock RomM through `adb reverse`: the page reads the pairing, Sync now
  (HSRun's Android fork/exec) reaches "Done" with the binary's status line, `banana/logs/sync.log` is written,
  Forget removes `banana/romsync.json`, and `banana-sync probe/pair/status/sync` from adb reach a mock server
  through the system libcurl (pairing, conf file, status file).
- box art scraping (`libbanana_scrape.so`, `boxart-zh.tsv`; above): `--search`/`--match` and the full scrape from
  Settings, with the GitHub fallback, the Chinese title table, covers shown on the game pages and genre/year from
  the DATs (the NDS DAT is sparse).
- file sharing (`FileServer.java`; above), from the Settings toggle and through `adb forward`: 401 without the
  login and 200 with `banana`/`linux`, listing of `/` and `/roms/nds/` with Chinese names, download with matching
  md5, `Range` (206), `HEAD`, `PUT`, multipart form upload (binary md5 equal, Chinese file name), 403 for the
  secret names (listing and upload), 400 for `..` traversal; guest login needs no password; toggle off closes the
  service and stops serving (`curl` fails), on again serves at once; an app restart with `share = on` starts it,
  with `share = off` nothing listens; the top panel shows `http://192.168.2.180:8080/` and the page was also
  reached directly on the LAN IP.
- LinkSave (`libbanana_linksave.so`, `libbanana_linksave_bin.so`; above): the stripped CLI runs on the device
  (`version --json`, `sync`, `config`), the helper's `seturl`/`setuser` write `config.toml` (`username = ""` for an
  empty name), and against a local WebDAV through `adb reverse` the CLI/helper paths were checked: unconfigured ->
  `nothing to sync yet`; first sync uploads `linkSlot/<system>/<sha256>/sav/<Game>.sav` + `meta.json` (version 1);
  a second client's change -> version 2; a local change on top -> exit 2, status `1 save changed on both sides...`,
  neither copy touched; `upload` keeps the card's copy and version 3 goes up; `download` takes the server's (also
  for the second client, and recreates a deleted local save); `sync` with no local save says `nothing to sync yet`;
  Basic auth: no or wrong password -> exit 1, `linksave_password` in `accounts.conf` -> success. In the app (Chinese
  UI): Network > LinkSave page has 6 rows, Sync now without an address shows its Chinese message, the on-screen
  keyboard typed `http://127.0.0.1:8765/`, user `banana`, password `linux` (saved to `accounts.conf`, entering the
  password screen straight from the user name), Sync now showed the progress bar (`3 / 10`, game name) and finished
  `10 saves synced.` with the 10 files on the server (NDS x8, SNES x2, NES x1); Upload's two presses ran it; a
  conflict status file showed `Conflicts` and the Chinese conflict sentence.
- Syncthing (`libbanana_syncthing.so`, `libbanana_syncthing_bin.so`; above): the cross-built daemon runs on the
  device (`version` reads v2.1.7 android-arm64, `serve` listens on 8384 and resolves DNS: discovery errors list only
  IPv6 "not announced", no lookup errors; GUI `http://192.168.2.180:8384/` answers 200). In the app (Chinese UI):
  Network > Syncthing 同步 is the 7th row; the page's 3 rows show 开/关闭, the device ID (from the private home's
  config.xml) and `http://<ip>:8384/` when running / 未启动 when off; the Chinese help texts with the IP address
  fill in from the `{addr}`/`{id}` templates in `zh-cn.tsv`; turning Off stopped the daemon and closed the port,
  On started a new pid, and the Web page row opened Chrome on the Syncthing GUI. `syncthing = on` in settings.conf
  brought the daemon back at the app's next start (force-stop took the daemon down with the app). First start on the
  card's FUSE folder failed with `Failed to acquire lock: function not implemented` (flock), hence the private home;
  with it a whole run was checked against a host Syncthing v2.1.7 on Windows (REST API: paired, folder on
  `/storage/emulated/0/banana/stsavestest`, both connected over LAN): a file and a Chinese-named file went card ->
  PC, a file and a Chinese-named file went PC -> card, and changes on either side propagated within seconds
  (fsWatcher on the card works). The test pairing, folder and config were removed afterwards.
- Plugins (Settings > System > Plugins, Chinese UI): the page lists the five switches under 系统 > 插件 (家庭服务器
  同步, 封面, LinkSave 存档同步, Syncthing 同步, 文件共享) with 开/关闭, the top screen showing each one's help and
  value; switching Syncthing 同步 off wrote `syncthing = off` and `plugin.syncthing = off`, stopped the daemon and
  dropped the Syncthing row from Network (01/07 -> 01/06); switching 文件共享 off wrote `share = off` and
  `plugin.fileserver = off`, the server stopped answering (curl got no reply; the listening socket stays bound as
  FileServer's stop intends), and switching it on again wrote `plugin.fileserver = on`; with `syncthing = on` in
  settings.conf but `plugin.syncthing = off` an app restart started no daemon, while `plugin.syncthing = on` started
  it again (`libbanana_syncthing_bin.so`); with `share = on` but `plugin.fileserver = off` nothing listened on 8080
  (with the plugin on it did). The test lines were removed from the card afterwards.
- Themes (built-in Glass dark/light + Plaza dark/light, Chinese UI): with `theme = user:glass-dark` the launcher's
  home, library view and Settings drew in Glass (picture backdrop, frosted glass panels with the theme's tint, Inter,
  rounded iOS switches on the 快速继续 row, sliders on Volume and the two brightness rows, the accent row offering the
  theme's accents and switching to orange wrote `accent = orange` and recoloured the UI). With `theme = user:plaza-dark`
  and `user:plaza-light` the Plaza home (top: status bar, system tile and numbers, Continue card; bottom: 5x3 system
  grid with names at zoom 1, zoom pill, dots, START/A pills) rendered in Nunito; R1/L1 changed the zoom (5x3 <-> 3x2,
  names shown at zoom 2) and wrote `home 2` to `banana/zoom.txt`; tapping the bottom screen's `+`/`-` zoom buttons did
  the same; the D-pad moved through the grid (taps on tiles selected too), a drag on the bottom grid moved the
  selection by rows, L2 turned the page back (11 systems, 2 pages); tapping the gear opened Settings and the
  magnifier opened Search (`takeTapKey`), the A-Z button jumped to the next letter (chip `#` -> `G`), the X 选项 pill
  opened the game's options page (`takeTapKey` "x"), and the library page showed the game's box, numbers, genre/year
  chips and icons (12 games, A-Z and 选项/收藏/游玩 pills). Settings restored to `dark` / `yellow` and `zoom.txt`
  removed afterwards.

Not checked on the DDS: physical presses and sticks/triggers, analog stick motion (Keys.motion forwards the left
stick and hat only), the quick sheet (not reachable: above), the fan/LED/performance daemon features, the setup
wizard (the card's `banana/setup-done` skips it), and the top screen's touch (unused by the menu). For the emulator
variants, the ones without a real ROM on the card (DuckStation, ARMSX3, Dolphin MMJR2, M64Plus FZ Pro, redream,
Yaba Sanshiro 2 Pro, GBA.emu, Eden Duo, Cemu) were only taken to the emulator with a dummy file; the remaining
.emu variants (GBC.emu, MD.emu, MSX.emu, NEO.emu, NGP.emu) share GBA.emu's activity and were not launched.

Not checked on a Thor / LineageOS image: both surfaces' sizes from the ROM's own config, the overlay over a game
and its focus, banana-hwd's Home button events, the fan/LED/perf commands, and each launch.conf entry against the
ROM's emulators.
