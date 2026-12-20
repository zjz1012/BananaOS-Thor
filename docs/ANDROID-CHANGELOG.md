# BananaLauncher（BananaOS 安卓启动器）开发记录

把 **BananaOS 的双屏前端（`ui/`，C++ 核心）** 直接编译成 Android 应用，作为掌机的 HOME 启动器：同一套界面、
同一份 `banana/settings.conf`、同一套主题与存档/同步生态。目标是在 **Anbernic RG DS（Android 16）** 与运行
**BananaOS 原版**（Buildroot）的掌机之间自由切换，游戏与设置互通。

- 上游：`Bananalinux/BananaOS-Thor`（0.5.3.4 基线，MIT）
- 实现与构建细节：[`android/launcher/README.md`](../android/launcher/README.md)
- 目标设备：RG DS / RG DS Plus（Android 16，`board = dds`，无 root，`adb` 调试）

## 当前状态（2026-12-17）

APK 可在真机 RG DDS 上作为 HOME 启动器运行，中文界面，双屏（上屏 `HomeActivity` + 下屏 `BottomActivity`）
渲染与输入正常，游戏通过 intent 交给 Android 模拟器。

### 已完成

1. **基础移植**
   - `libbanana.so` 一套核心驱动两块屏（`android_display.cpp` / `android_input.cpp` / `android_tools.cpp` /
     `android_platform.cpp` / `android_launch.cpp`）；资源从 APK assets 解包到应用私有目录。
   - 平台路径映射：`/data/banana` → 卡上 `banana/`（`BANANA_DATA`），主题、设置、存档与 BananaOS 原版同构。
   - Home 键、QuickSheet、省电/亮度/音量等已有模块。

2. **P0：存档与中文刮削**
   - 存档归一：`save_norm.cpp`（PPSSPP / melonDS 等旧存档目录归并）。
   - 中文刮削：`boxart-zh.tsv`、`boxart_zh.h`、`scrape.cpp` 适配盒图来源。

3. **P1：同步与文件服务**
   - `FileServer.java`：内嵌 HTTP 文件服务器（浏览/下载/上传，设置里的 File sharing 页）。
   - **LinkSave**：`linksave.cpp` + `prebuilt/linksave`（arm64 CLI，`prebuilt/build-linksave.sh` 重建）。
   - **Syncthing**：`syncthing.cpp` + `prebuilt/syncthing`（v2.1.7 arm64，`prebuilt/build-syncthing.sh` 重建），
     守护进程随应用启动/停止，设置页可改配置。
   - **全部模拟器接入**：`android/system/launch.conf` 列出 DDS 上可通过 intent 启动的模拟器（RetroArch、Dolphin、
     melonDS、DraStic、Azahar、AzaharPlus、Citra MMJ、MAME4droid、AetherSX2、ARMSX3、PPSSPP、Vita3K、Flycast、
     redream、Yaba Sanshiro 2 Pro、ScummVM、DuckStation、Dolphin MMJR2、M64Plus FZ Pro、Cemu、Eden Duo、.emu 系列），
     新增 `wiiu` / `switch` / `ps3` 系统；**设置 > 其他系统 > 模拟器** 可按系统切换默认模拟器
     （`launch.<id> = <variant>`）。

4. **插件框架（Settings > System > Plugins）**
   - `ui/src/plugins.h/.cpp` 注册 5 个已有功能为可开关插件：`homesync`（家庭服务器同步）、`scrape`（封面刮削）、
     `linksave`、`syncthing`、`fileserver`（文件共享）；配置键 `plugin.<id> = on | off`（缺省 on，五键已进
     `settings_defaults.cpp` schema）。
   - 关闭插件后：设置里的入口行/子页隐藏（重建列表），自动同步跳过，`scrape` 的启动入口/游戏页行/首启幻灯片隐藏；
     `syncthing` 关闭时写入 `syncthing = off` 并停守护进程，重启由 `Core.syncthingResume()` 门控；`fileserver`
     关闭时写入 `share = off`、停止 HTTP 服务，`FileServer.start()` 拒绝启动。
   - 中文翻译已补入 `ui/assets/lang/zh-cn.tsv`。

5. **主题互通 Phase 1：Glass（BananaLinux 0.7/0.8 → 安卓）**
   - 移植 `ui/src/glass.h/.cpp`（盒式模糊、`glassBackdrop`/`glassPiece`/`softShadow`）。
   - `theme.h/.cpp`：`GlassLook`（`settings.glass/pane/edge/frost/round/shadow/pills`）、`switches`、扁平
     `accents` 颜色与橙色强调色；`RndsUI` 增加对应支持。
   - `settings.cpp`：玻璃面板（`glassBox` + 预模糊 `glassPrewarm`）、Inter 字体、iOS 开关/滑块、主题自带
     `level-*` 音量亮度图标、`pictureIcon` 主题图标。
   - `/data/banana` 路径映射修复：卡上 `banana/themes` 的同步主题现在可在「主题」里直接选。
   - APK 内置 **Glass dark / Glass light**（`system/rootfs/usr/share/banana/themes/glass*`）。

6. **主题互通 Phase 2：Plaza 与布局引擎特性**
   - `ui/src/layout.cpp/.h` 合并 BananaLinux 布局主题特性：
     - `behavior.zoom`（`zoom` / `zoom.steps` / `zoomed` 钩子、`zoomIn`/`zoomOut`、按视图持久化到
       `banana/zoom.txt` 的 `Library::zoom`/`setZoom`）；
     - 元素 `"ease": "bounce"` 与 `behavior.scrollEase: "bounce"`（`cubicBezier(0.2, 1.4, 0.32, 1)` 定时动画）；
     - `list` 的 `"direction": "pages"` 与 `page` / `pages` 钩子（分页网格平移）；
     - 输入动作：`gridLeft/Right/Up/Down`、`nextPage`/`prevPage`、`nextLetter`/`prevLetter`（`letter` 钩子与
       A-Z 按钮）、`do:<action>` 点击动作；
     - 触摸：列表拖拽（`touchMove`/`endDrag`）、下屏横向滑动切页；
     - `pressNamed("l2"/"r2")` 与 `takeTapKey()`（`Menu` 虚函数）：`main.cpp` 先让主题处理 L2/R2，再回落 L/R；
       下屏点击主题的 `x` / `start` / `select` 按钮会重放为主机按键（游戏页 / 设置 / 搜索）；
     - `timeLeftAt` 读取主题的 `timeLeft`。
   - 数据接口扩展：`rnds::GameInfo` 增加 `marquee`、`genre`、`year`、`developer`、`publisher`、`players`、
     `esrb`、`accent`、`tool`（`genre`/`year`/`accent` 由库填充，其余待刮削数据补齐）；`rnds::SysInfo` 增加
     `apps`。
   - APK 内置 **Plaza dark / Plaza light**（`plaza*.json` + `plaza/`，1.5MB，来自 BananaLinux 0.8.0）。

7. **存档/同步互通只读对比（2026-12-17）**
   - 详细报告：[`docs/ANDROID-INTEROP.md`](ANDROID-INTEROP.md)（安卓 `save_norm.cpp`/`sync.cpp` 对 BananaLinux
     0.8 的 `save_paths.cpp`/`save_adapt.cpp`/`save_vault.cpp`/`sync_romm.cpp` 与 `nds-saves`/`saves-flat` 脚本）。
   - 已互通：`saves/`、`states/`、`saves/nds`（raw `.sav`）、`saves/psp`、RetroArch 非 GBA 平铺存档与状态、
     DeSmuME footer 规则（122/40 字节）、Romhost 协议、RomM < 5.4 旧接口、LinkSave profile（哈希一致）、
     `settings.conf` 共享键名。
   - 阻断项：① **RomM 5.4+ slot 不兼容**（安卓跳过带 slot 的存档行并上传无 slot 行，原版只同步 `autosave` 槽）；
     ② **GBA 存档目录**（安卓 `saves/<g>.srm`，原版 `saves/gba/<g>.srm`）；③ **无空存档检测**（各核心新存档模板）；
     ④ 下载存档不做 footer 剪切/尺寸/扩展名校验。
   - 风险：NDS 双模拟器一致性（mtime 新者胜 vs 内容 MD5 记录）、`DraStic`/`drastic` 目录大小写、
     `romsync.json` 写回丢原版 `stateVersion`/`slots` 字段、`homesync_slot`/`homesync_slot_name`/`homesync_launch`
     设置键缺失。
   - 真机（RG DDS，只读）：`RetroArch/saves` 核心子目录（Snes9x/FCEUmm/Beetle PCE Fast）已归一为平铺 `saves/`；
     `saves/nds/*.sav` 8 个、`DraStic/backup/*.dsv` 对应；`PSP/SAVEDATA` ↔ `saves/psp/SAVEDATA`；无 `saves/gba`
     （当前无 GBA ROM）；无 `banana/romsync.json`（未配对，双机实测待第二台机器/服务器）。

8. **存档/同步互通修复（P0，2026-12-17 晚）**
   - **GBA 归一到 `saves/gba/`**：`save_norm.cpp` 的 `raSaves` 按游戏系统/核心目录（`mGBA`、`gpSP`、`VBA*`）把 GBA
     存档放入 `saves/gba/<g>.srm`；旧平铺 `saves/<g>.srm` 迁移（新者胜，旧文件进 `banana/save-backup`）；回写覆盖
     RA 核心目录与平铺位置。
   - **空存档/格式校验**：新增 `ui/src/save_adapt.h/.cpp`（`blankSave`、`cutFooter`、`wireOk`、`maxSave`、`adaptIn`）；
     `sync.cpp` 上传前拒空白存档与尺寸不合法的文件，下载校验 MD5 后做 footer 剪切 / GBA 时钟剥离 / 尺寸校验再写入。
   - **RomM 5.4+ 存档槽同步**：`sync.cpp` 的 `Romm` 后端按 `/api/heartbeat` 版本选择 slot 同步（≥5.4 且有
     `device_id`）：按 L/S/A 三个 MD5 决策，`GET /api/saves?slot=…`、上传带 `slot`/`device_id`/`emulator`/
     `content_hash`、`/downloaded` 确认与 409 重列；一致时记 `slots`，两边都变时记 `conflicts` 保留两边。
     `romsync.json` 读写 `stateVersion: 2`、`slots`/`conflicts`/`held`/`queue`（不再丢原版字段）；设置新增
     `homesync_slot`、`homesync_slot_name`（Settings > Network > Home server > Save slot，含中文翻译）。
   - **验证（RG DS 真机，`run-as` 运行 `lib/arm64/libbanana_sync.so` + 本机 mock RomM，`adb reverse`）**：
     5.4.1：空槽上传、空白存档不上传、带 DeSmuME footer 的槽头下载为 raw、GBA 归一/上传/平铺副本删除、空槽下载到
     `saves/gba/`、冲突保留两边、二次同步幂等、本地改动上传与服务器新版本下载；5.3.0：旧接口 footer 剪切下载、
     空白存档不上传。APK 重新编译并安装，启动器启动无报错。
   - 未移植：vault/journal 与 Saves 页 `resolve`/`restore`、queue 离线待传、`negotiate` 会话、旧无 slot 行一次性
     迁移、`homesync_launch`、单游戏 `--rom`；冲突目前只记录不动两边（见 `romsync.json` 的 `conflicts`）。

### 真机验证（RG DDS，中文界面）

- 插件：5 行开关显示与中文；切换 Syncthing/文件共享的配置写入、进程/端口停止、重启门控均符合预期（测试行已清）。
- Glass：主页/文库/设置全 Glass 化，主题 accents 可在强调色行切换（橙色写入 `accent = orange`）。
- Plaza：主页（上屏状态栏/系统信息/继续游玩卡片，下屏 5×3 网格、缩放胶囊、页码点、START/A 胶囊）；L1/R1 与屏幕
  按钮缩放（5×3 ↔ 3×2，写入 `zoom.txt`）；方向键/触摸选择、下屏拖动换行、L2 翻页；齿轮开设置、放大镜开搜索、
  A-Z 跳字母、X 选项开游戏页；文库页显示封面、游玩数据、年份/类型标签与系统图标；浅色主题同样验证。测完已还原
  `theme = dark` / `accent = yellow` 并删除 `zoom.txt`。

### 构建

```sh
export JAVA_HOME="<JDK 21>"
export ANDROID_HOME="<Android SDK>"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
gradle -p android/launcher --no-daemon -Dorg.gradle.jvmargs=-Xmx3g assembleDebug \
  -PfreetypeDir=<freetype-2.13.3>
adb install -r android/launcher/build/outputs/apk/debug/BananaLauncher-debug.apk
```

- `prebuilt/linksave`、`prebuilt/syncthing` 已随仓库提交 arm64 二进制；重建见各自 `build-*.sh`。
- 键盘/手柄映射：`KEYCODE_BUTTON_B` 确认、`KEYCODE_BUTTON_A` 返回、`KEYCODE_BUTTON_START` 设置、`L1`/`R1`
  对应 L/R、`L2`/`R2` 对应 L2/R2。

## 真机审计（2026-12-20）

完整记录见 [`docs/ANDROID-AUDIT.md`](ANDROID-AUDIT.md)：RG DS 真机（sideload debug APK，普通应用方式启动）逐页走查
设置与子页，并对照 `settings.cpp` / `main.cpp` / `android_platform.cpp` / `Platform.java`。要点：

- 核心功能确认可用：双屏/输入、主页/文库/游戏页、主题、音量（AudioManager 生效）、插件 5 行、模拟器切换
  （`launch.nds/3ds`）、模拟器存档 8 行、Home server / LinkSave 页面、封面刮削状态、中文界面。
- 问题：亮度两行不生效（`std::ofstream` 绕过 `__wrap_fopen` 钩子，sideload 也缺 `WRITE_SETTINGS`）；关于页
  显示“运行于 AYN Thor”（`Platform.java` 硬编码模型名）；Wi-Fi 状态误报“未连接”、扫描 0 个网络（无定位权限，
  `getNetworkInfo` 被隐去）；蓝牙运行时权限缺失；原版 Linux 专属页（Nintendo DS 磁贴、其他系统除模拟器外的
  子页、休眠与电源、更新页、屏幕色彩/EQ/菜单音效）在安卓为空转假开关；无退出/切换默认 HOME 入口；中文翻译/
  标题截断/立即同步状态等 P1 项。
- 待确认的原版功能调整方案（隐藏 Linux 专属项、新增退出桌面入口、修复项）列在 `ANDROID-AUDIT.md` §4，确认后实施。

## 2026-12-20 调整落地（A1–A10 确认版）

按 `ANDROID-AUDIT.md` §4 确认的方案实施并真机验证：

- **隐藏 Linux 专属项**：Nintendo DS 磁贴、休眠与电源整页、Power 组三项、显示与声音里的 屏幕色彩/扬声器均衡器/菜单音效、
  其他系统页仅保留「模拟器」；QuickSheet 提示在 Android 隐藏。
- **系统页新增**：退出到原桌面、默认主屏幕（`RoleManager` 系统选择器）、权限引导；「更新」改为查
  `zjz1012/BananaOS-Thor` GitHub Release 并打开下载/发布页。
- **权限引导**：新增 `PermissionsActivity`（所有文件访问/修改系统设置/定位/附近设备），首启未授权时自动进入，
  系统页可再次进入；定位卡在权限已授但系统定位关闭时提示「打开定位开关」。
- **修复**：上屏亮度（`SCREEN_BRIGHTNESS`）+ 下屏亮度（`BottomActivity` 窗口 `LayoutParams.screenBrightness`，绕开
  `secondary_brightness` 被 `SettingsProvider` 拒绝的问题）；设备名 RG DDS；Wi-Fi 状态/扫描；蓝牙权限与设备页；
  中文翻译补齐；模拟器页标题不再裁切；「立即同步」未配对显示「未配对」。
- **Wi-Fi/蓝牙行跟随 Android 实际状态**：`settings.cpp` 在 Android 下 `load()` 读真实状态、`radioUpdate()` 每 1.5s（核心空闲时约 5s）
  轮询同步；点击时调平台打开 Android Wi-Fi 面板/蓝牙设置页，不再出现配置值与系统实际不符的假开关。
- **下屏恢复**：`HomeActivity.startBottom()` 每次 `onResume` 重新拉起下屏 `BottomActivity`，从原桌面返回后下屏不再停留在
  `launcher3` 的 SecondaryDisplayLauncher。
- **设置网格「菜单外观 / 模拟器」可选**：Android 隐藏 Nintendo DS 与 休眠与电源 后，这两个子页组漏进了设置首页网格但
  `gridCount()` 仍按 `tileless()` 排除它们，方向键只能在 4 个磁贴间循环。`settings.cpp` 在 Android 下不再把
  `Menu look` / `Emulators` 当子页、并把它们排到网格末尾，6 个磁贴都可选中，A 打开各自的页面、B 回到网格对应磁贴。
- **A/B 键互换**：`ui/src/android_input.cpp` 的 `southConfirm()` 默认视为 south（未设 `BANANA_CONFIRM` 时由南侧键确认、东侧键返回），
  即 Android 的 BUTTON_A 确认、BUTTON_B 返回，与界面底部「A 打开 / B 返回」一致（设 `BANANA_CONFIRM=east` 可切回）。
- 回归：设置首页/系统页/显示与声音/其他系统/模拟器/关于/Wi-Fi 扫描（系统定位开启时 6 个网络）/蓝牙/家庭服务器/更新页/
  权限引导/退出原桌面并返回 全部通过；测后已恢复 `/sdcard/banana/backlight`（700 700）、上屏亮度 179、系统定位关闭。

## 2026-12-20 主题商店（BananaThemes，替换设置首页「模拟器」磁贴）

按确认：设置首页网格最后一个磁贴（原「模拟器」）改成「主题商店」，接入 `zjz1012/BananaThemes`
（GitHub Pages：`https://zjz1012.github.io/BananaThemes/`），支持在线浏览、下载、本地更新、删除管理。

- **入口**：`settings.cpp` 在 Android 构建新增 `Theme store` 分组项（`PAGE` → `openStore()`），`ORDER[""]` 末项改为
  `Theme store`（`Emulators` 仍是「其他系统」子页，经 `ra_cores` 行打开，页面本身未删）。
- **平台层**：`Platform.java` 新增 `themes` 工具（`refresh` / `install <id>` / `remove <id>` / `previews [id]`），
  `android_platform.cpp` 把 `/usr/libexec/banana/themes` 路由到它。索引校验 `schema_version == 1`、id/版本/下载路径/
  大小/SHA-256 格式，写 `.store/index.json`、`.store/index.tsv`；安装下载后校验长度与 SHA-256，解压到临时目录
  （拒绝绝对路径 / `..` / `\` / `:`，只接受 `<entry>` 或 `<id>/…`，≤4000 文件、≤68 MiB，必须含 `tmp/<entry>`），
  旧文件移到 `.store/old-<id>/` 后替换，失败回滚；`.store/installed.tsv` 记录 `id/version/entry/type/name`。
  删除只接受 `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`；`previews` 后台抓取各主题两屏截图到 `.store/shots/`（`priority`
  文件指定当前选中项优先）。
- **界面**（`settings.cpp` `renderStore` / `pressStore` / `touchStore`）：上屏 hero 显示名称、类型（布局主题 / 配色主题）、
  版本、作者、状态（未安装 / 已安装 / 有可用更新 / 使用中 / 使用中 · 有可用更新（旧 → 新））、两屏预览（截图到达前用
  palette 色条代替）和说明或消息；下屏 3×2 卡片带预览图、名称、状态标签与 `n / 24` 计数。操作：B 返回、Y 刷新、
  A 下载 / 更新 / 使用、X 移除（按两次确认；正在使用的主题拒绝删除）。更新在用主题后立即重新应用
  （`themeDirty` → `main.cpp` `applySettings(Settings::THEME)`），无需重启。
- **下载健壮性**：`httpBytes` 对连接中断 / 5xx 重试一次，`too big`、非 5xx 应答与超时不重试；单次读取 15 秒无数据判定
  停滞（`connection lost`），整体允许慢速链路（下限约 8 KB/s，至少 2 分钟、最多 5 分钟，`timed out`）。
- **文案**：`zh-cn.tsv` 追加 35 条主题商店译文（含类型、状态、操作与错误提示）；类型行的动态后缀用
  `lang::tr("Layout theme"/"Colour theme")` 后拼接。
- **真机验证**：设置网格 6 磁贴（主题商店在右下）；冷启动进店自动刷新 24 项、预览图逐步到达；下载安装
  `banana-dusk`（配色）、`bl-classic` / `bl-canvas` / `bl-hillside`（布局）、`bl-glass-dark`（2.7 MB）成功；
  A 使用后 `theme = user:<id>` 且界面即时变色 / 换布局，设置 → 显示与声音 → 主题列表同步出现；伪造旧版本刷新后
  显示「使用中 · 有可用更新（0.9.0 → 1.0.0）」、A 更新恢复 1.0.0 并即时重建菜单；X 两次确认移除、在用主题被拦截并
  提示「该主题正在使用中：请先选择其他主题。」；无效代理下刷新/下载报「无法连接到主题商店。」「无法下载该主题。」。
  测后已清理 `/sdcard/banana/themes`、恢复 `theme = dark`。

### 主题商店：多源 mirrors 与 .part 断点续传（配合 BananaThemes 上游调整）

上游同步调整：主题包瘦身；备用下载源（GitHub Releases，保留 Pages 原地址）；索引增加可选 `mirrors` 字段
（每个主题对象内、指向同一个 zip 的绝对 https URL 数组，与 `download` 并列，旧索引无此字段照常工作）；保留历史包，
使缓存索引/半截下载的旧地址仍可续传。客户端配合（`Platform.java`）：

- **多源下载**：`themeSources()` 按顺序排 `THEME_STORE + download` 与 `mirrors`（最多 12 个，只接受 `https://` 绝对
  地址，去重）；`themeDownload()` 逐个源尝试，404 等 4xx（408/429 除外）或整包哈希不符直接换下一个源，停滞 / 断连 /
  5xx 从半截处重试一次；全部失败抛出最后一个错误（`storeWhy()` 原有映射不变）。
- **`.part` 流式下载与续传**：包先写入 `banana/themes/.store/dl/<id>.part`，旁挂 `<id>.painfo`（id、版本、SHA-256、
  大小、源 URL 列表）；有 `.part` 时发 `Range: bytes=<have>-`，收到 206 校验 `Content-Range` 后追加、收到 200 则从头
  重写；读 15 秒无数据判停滞、整次尝试允许慢链路（下限约 8 KB/s，至少 2 分钟、最多 5 分钟）；只有大小与 SHA-256 都
  对上才解压，成功后删除 `.part/.painfo`；损坏或超长的 `.part` 删除后从当前源重下；索引版本变化时丢弃旧半截包；
  删除主题时一并清理其半截包。
- **真机验证**（RG DS，2026-12-20 深夜，设备缓存索引已含上游真实 `mirrors` 24/24、包体已瘦身）：
  - 主源改成不存在的 `packages/missing-test.zip`：日志 `answered 404` 后自动切到 mirrors 下载并安装成功
    （`banana-dusk`）；坏 `.part`（满大小、内容为 0）+ 有效主源：日志 `bad partial removed` 后重新下载安装成功
    （`bl-canvas`）；坏 `.part` + 主源 404 + 可用镜像：三者连续生效并安装成功（`mint-arcade`）。
  - 续传：手工放入 `bl-plaza-dark.part` 300000 字节（共 932118，1.0.1）与 `.painfo`，界面按 A 后日志
    `download: resuming at 300000 from …/bl-plaza-dark-1.0.1-16d5742dae29.zip`，剩余 632KB 下载完成、校验通过、
    安装 1.0.1，`.store/dl` 清空。
  - 说明：本机所在网络到 `github.com` / `release-assets.githubusercontent.com` 连接 25 秒无响应（设备 curl 超时，
    主机正常），因此真实 GitHub Releases 镜像在本机报 `no connection`；镜像回退路径用可达的 Pages 地址验证。
    另实测 GitHub Release 资产地址支持 302 跳转与 `Range`（206）。
- 测后已清理 `/sdcard/banana/themes`（含 `.store`、`.store/dl`）、`Download` 临时文件，恢复 `theme = dark`、
  `svc power stayon false`。

## 路线图（未完成）

- [x] **存档/同步互通 P0 修复**：只读对比（[`docs/ANDROID-INTEROP.md`](ANDROID-INTEROP.md)）已完成；
  - [x] P0-2 GBA 存档归一到 `saves/gba/`（`save_norm.cpp`）。
  - [x] P0-3/4 空存档检测、footer 剪切、扩展名/尺寸校验（`save_adapt.h/.cpp` + `sync.cpp`）。
  - [x] P0-1 RomM 5.4+ slot 同步移植（`stateVersion 2`、`homesync_slot*` 设置；模拟 RomM 5.4.1/5.3.0 真机验证）。
  - [ ] P1 NDS 双模拟器一致性（按内容 MD5）、DraStic 路径大小写；`romsync.json` 字段保留已完成。
  - [ ] 冲突 `resolve`/vault/journal/queue/`homesync_launch`（0.8 剩余同步特性，P2）。
  - [ ] 双机实测（安卓 ↔ BananaOS 原版，需第二台机器或已配对 RomM/Romhost 服务器）。
- [x] 启动器内「退出到原桌面 / 切换默认 HOME」入口（2026-12-20：系统页「退出到原桌面」「默认主屏幕」）。
- [ ] 上游 0.7/0.8 功能按插件回移：随机游戏、Home row 改版、新版刮削页、家长控制、按游戏配置等。
- [ ] 持续补齐 `GameInfo` 元数据（marquee / developer / publisher / players / esrb），让 Plaza 文库页完整显示。
- [ ] 发布：整理 release 工作流与安装包。
- 不做：代理/镜像设置（安卓机代理不在启动器内实现，P2-1 取消）；PPSSPP 独立版、FBNeo、SFTP、商店应用等
  Linux 专属功能。
