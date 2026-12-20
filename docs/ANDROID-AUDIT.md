# BananaLauncher 真机审计（2026-12-20，RG DS / Android 16）

- 设备：RG DS（Anbernic 原厂 Android 16，无 root），debug APK 0.5.3.4（sideload，非平台签名）
- 方式：无线 adb 起 `HomeActivity`（普通应用方式，未改默认 HOME），手柄键值 + 下屏触摸逐页走查；关键项对照
  `ui/src/settings.cpp`、`main.cpp`、`android_platform.cpp`、`android_tools.cpp`、`Platform.java` 与 logcat
- 结论：**核心玩法（主页/文库/主题/模拟器启动/存档/刮削/网络服务/插件）正常**；主要问题集中在「原版 Linux
  专属设置项在安卓上是空转的假开关」和「sideload 版缺运行时权限导致亮度 / Wi-Fi / 蓝牙部分失效」。

## 1. 真机确认可用

| 功能 | 实测证据 |
|---|---|
| 启动 / 双屏 / 输入 | 普通应用方式启动即占上屏（Display 0，HomeActivity）与下屏（Display 2，BottomActivity）；手柄键值（A/B/START/SELECT/方向）与下屏触摸导航正常 |
| 主页 / 文库 / 游戏页 | 7 个有 ROM 的系统书架、游戏启动/返回、游玩时间、搜索、A-Z 等 |
| 主题 | Dark / Light / Glass / Plaza（前轮已验证；本轮中文界面 Dark 下渲染正常） |
| 音量 | 「显示与声音 > 音量」20%→10%：`volume set 10` 工具返回 0，AudioManager `STREAM_MUSIC` streamVolume=2（Max 15），测完已恢复 20% |
| 插件 | 系统 > 插件 5 行（家庭服务器同步 / 封面 / LinkSave / Syncthing / 文件共享）全部显示“开”，中文正常 |
| 模拟器切换 | 其他系统 > 模拟器 22 行（NES→RetroArch、GameCube→Dolphin…）；`launch.nds = drastic`、`launch.3ds = citra` 已写入 `settings.conf` |
| 模拟器存档 | 网络 > 家庭服务器 > 模拟器存档：立即整理存档 + RetroArch 3 / DraStic 8 / melonDS 8 / PPSSPP 7 + AetherSX2 / DuckStation / Azahar 提示行，共 8 行 |
| Home server 页面 | 12 行齐全（服务器/立即同步/游戏/即时存档/存档槽位/模拟器存档/自动同步/系统/要同步的游戏/选择游戏/检查证书/忘记此服务器） |
| LinkSave 页面 | 6 行齐全（立即同步/上传/下载/WebDAV 地址/用户名/密码），未设置为“未设置” |
| 封面刮削 | 系统 > 封面行显示 `155 / 357 已找到`；状态行正常 |
| 家庭服务器未配对状态 | 网络页显示“家庭服务器 未配对”，服务器行帮助为中文配对说明 |
| 时区 / 语言行 | 系统页显示 `语言 简体中文`、`时区 UTC`，正常读取 `settings.conf` |
| 无线 ADB / 设备识别 | 无线调试连接下可正常截图（上 1200×720、下 960×720）与注入按键/触摸 |

## 2. 发现的问题（按优先级）

### P0：功能失效 / 误导

| # | 问题 | 实测 / 原因 | 建议 |
|---|---|---|---|
| P0-1 | **上/下屏亮度调节不生效** | 「显示与声音」把上屏 100%→80%：`banana/backlight` 更新为 `800 900`，但 `dumpsys display`（0.7007874）与 `Settings.System.SCREEN_BRIGHTNESS`（179）都不变，logcat 无任何 platform 亮度调用。原因：`settings.cpp` 用 `std::ofstream` 写 `/sys/class/backlight/*/brightness`，只有 `__wrap_fopen` 挂了 `setBrightness` 钩子；libc++ 的 ofstream 走 `open()`，`__wrap_open` 没有亮度处理。且 sideload 版未授予 `WRITE_SETTINGS` 特殊权限、`CONTROL_DISPLAY_BRIGHTNESS` 是系统签名权限，`DisplayManager.setBrightness` 反射调用也会失败 | 修复写入链路（`open` 也走映射+亮度应用，或 settings 直接调 `backlight set` 工具）；sideload 版回退 `Settings.System` 前引导授予「修改系统设置」；下屏无系统权限时提示 |
| P0-2 | **关于页显示“运行于 AYN Thor”** | 真机实际 RG DS，关于页写 `Banana 0.5.3.4 运行于 AYN Thor`。`Platform.java:53` 把镜像的 `proc/device-tree/model` 硬编码写成 `AYN Thor` | 改为读 `hw.conf` 的 `HW_NAME`（`RG DDS`）或按机型写（RG DS / RG DS Plus） |
| P0-3 | **Wi-Fi 状态误报“未连接”，网络扫描 0 个** | Wi-Fi 实际已连接 `192.168.2.180`（帮助行显示 `Connected: 192.168.2.180`），但网络子页顶屏和首页状态显示“未连接”；「网络」扫描页显示 0 个网络。原因：`Platform.java` 的 `wifi status` 用 `WifiInfo.getNetworkId()`，无定位权限时被系统隐去为 -1；`ACCESS_FINE_LOCATION` 运行时权限为 `granted=false`，`getScanResults()` 空 | 状态改用 `ConnectivityManager`/已校验网络判断；申请定位权限（sideload 必须）；扫描为空/无权限时给「打开系统 Wi-Fi 设置」入口 |
| P0-4 | **蓝牙开关/设备页在 sideload 下不可用** | `BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` 运行时权限 `granted=false`（targetSdk 35 必须授权）；`Platform.java` 里配对/连接/扫描回退系统蓝牙页，但打开/读取已配对设备可能直接抛 SecurityException 返回失败 | 首次使用时请求蓝牙权限；失败统一回退 `Settings.ACTION_BLUETOOTH_SETTINGS` |
| P0-5 | **原版 Linux 专属设置大面积空转（假开关）** | 见 §3 清单：改值后没有任何效果，也没有提示 | 按 §4 待确认方案隐藏或改造 |

### P1：体验 / 文案

| # | 问题 | 实测 |
|---|---|---|
| P1-1 | **没有「退出到原桌面 / 切换默认 HOME」入口** | 设为 HOME 后无法从菜单内退出（2026-12-17 已遇到，本次仍无入口） |
| P1-2 | 中文翻译缺口 | 「Display & sound」磁贴与页标题仍是英文（zh-cn.tsv 无此串）；音量/亮度帮助、更新页帮助、重置说明等仍是英文；「立即同步」等个别行中文正常 |
| P1-3 | 顶屏标题过长被裁切 | 其他系统 > 模拟器：`Nintendo Entertainment System` 显示成 `tendo Entertainment Syste…` |
| P1-4 | 「家庭服务器 > 立即同步」未配对时显示“完成” | 服务器行显示“未配对”，但立即同步行状态为“完成”，易误解 |
| P1-5 | QuickSheet（长按 Home 的快捷菜单）在 RG DS 原厂系统不可达 | 无 `banana-hwd`、应用读 `/dev/input` 被 SELinux 拒绝（README 已记录）；菜单仍按 Home 两下回游戏 |

## 3. 原版功能在安卓上不适用的原因（代码 / 实测）

| 设置位置 | 涉及行 | 写入目标 / 依赖 | 安卓实际 |
|---|---|---|---|
| Nintendo DS 磁贴（6 行 + SuperDrastic / BananaDS 两个子页） | 按键、快速继续、DS 语言、DS 名称、SuperDrastic、BananaDS | `/data/drastic/config/drastic.cfg`、`/data/bananads/bananads.conf`（Linux 路径，未映射）；`nds-buttons` / `nds-reset` 工具 | 实测改「DS 语言」英语→日语：UI 临时显示日语，`settings.conf` mtime 未变、无 `ds_language` 行、`/storage/emulated/0/bananads` 不存在，改动不落盘、模拟器配置未变；安卓上也没有 SuperDrastic / BananaDS 这两个 App |
| 其他系统（9 行） | 按键、画面与声音、快速继续、屏幕、第二屏幕、Frontend、RetroAchievements、重置 RetroArch | `/data/retroarch/retroarch.cfg`（未映射）、`ra_btn_*` 由 Linux `run-retroarch` 应用、`ra-reset` 工具 | 安卓 RetroArch 是独立 App，读自己卡上 `RetroArch/` 配置；这些行全部无效 |
| 休眠与电源（6 行） | Sleep when idle、Dim when idle、Closing the lid、Power off after sleeping、Waking up、LEDs | 由 Linux `bananad` / 内核读取；`led_brightness` 写 sysfs | 安卓无 bananad；息屏、休眠、电源键已由 Android 系统接管；LED 写 sysfs 不可用 |
| 电源组（Y） | Sleep / Restart / Shut down | Sleep 写 `/run/banana/sleep-now` + `poke("bananad")`；Restart/Shut down → `kill(1, SIGTERM/SIGUSR2)`（main.cpp:3010-3011） | 无 bananad；非 root 应用无法向 init 发信号，且安卓不走 busybox init |
| 系统 > 更新（4 行 + 更新页） | 更新、测试版本、更新检查、上一版本 | `/usr/libexec/banana/update`（安卓 127 桩） | 实测打开更新页 `update list → 127`（README 的 TODO），点检查 `update check → 127`，顶屏显示“检查未响应。” |
| 显示与声音 | 屏幕色彩 | DRM gamma 表；安卓不应用（README Stubbed） | 无效 |
| 显示与声音 | 扬声器均衡器（EQ） | 写 `/run/banana/speaker-eq` 给 ALSA 插件；`sound.cpp` 的 ALSA 后端在安卓未编（无 `BANANA_ALSA`） | 无效 |
| 显示与声音 | 菜单音效 | `sound.cpp` ALSA 后端 | 无声（菜单静音） |
| 系统 / NDS 子页 | 重置系统设置 / 重置模拟器设置 / 重置按钮 / 重置 DraStic | 调 `nds-reset` / `ra-reset` 工具（127）或清 Linux 配置 | 部分可清 `settings.conf`，模拟器侧不可用；提示可能误导 |

## 4. 原版功能调整方案与实施结果（2026-12-20 已确认并落地）

| 编号 | 调整 | 推荐方案 | 备选 |
|---|---|---|---|
| A1 | 「Nintendo DS」磁贴 | **Android 上隐藏整个磁贴**（DS 模拟器选择在 其他系统 > 模拟器；DraStic / melonDS 的设置用它自己的 App） | 保留磁贴但只放一个指向「模拟器」页的入口 |
| A2 | 「其他系统」页 | **只保留「模拟器」**，隐藏 按键 / 画面与声音 / 快速继续 / 屏幕 / 第二屏幕 / Frontend / RetroAchievements / 重置 RetroArch | 保留但全部标注“安卓不适用”；或另做映射到安卓 RetroArch 配置（不推荐，格式/路径不受控） |
| A3 | 「休眠与电源」磁贴 | **Android 上隐藏整页**（电源由系统处理） | 保留一行说明“使用系统电源键/息屏设置” |
| A4 | 电源组 Sleep / Restart / Shut down | **Android 上隐藏三项** | 改成跳转系统电源菜单/提示长按电源键；或用 Shizuku 执行 `svc power reboot/shutdown`（可选增强） |
| A5 | 「系统 > 更新」页 | **Android 上隐藏整页** | 改成 APK 更新：查 GitHub Release 并在浏览器/安装器打开（另做） |
| A6 | 「显示与声音」中 屏幕色彩 / 扬声器均衡器 / 菜单音效 | **Android 上隐藏三行**（避免假开关） | 菜单音效后续做 AAudio 后端再放出 |
| A7 | QuickSheet 入口/文案 | 隐藏相关提示；保留现有 HOME 行为 | 用 Shizuku 或无障碍服务做长按 Home 快捷菜单（可选增强） |
| A8 | **新增**「退出到原桌面 / 切换默认 HOME」入口 | 放在 系统 页（或点击 HOME 时二次进入的电源组旁）：用 `RoleManager` 请求 `ROLE_HOME` 弹系统选择器；另提供「设为默认主屏幕」 | — |
| A9 | 修复项（不需改变原版语义） | P0-1 亮度链路、P0-2 设备名、P0-3 Wi-Fi 状态/权限、P0-4 蓝牙权限、P1-2 翻译、P1-3 标题、P1-4 立即同步状态 | — |
| A10 | 可选 Android 专属增强 | 首启权限引导（所有文件访问/修改系统设置/定位/附近设备）；Shizuku 可选增强（重启关机、后台读键做 QuickSheet） | — |

> 注：A1–A7 是「隐藏原版 Linux 专属项」，会在 Android 上改变设置页可见内容；A8/A9 属于 Android 适配与 bug 修复；
> A10 为新增功能。

### 确认结果与实现（2026-12-20）

| 编号 | 确认方案 | 实现位置 | 真机验证 |
|---|---|---|---|
| A1 | 隐藏 Nintendo DS 磁贴 | `ui/src/settings.cpp`（仅 Android 构建去掉该页/磁贴） | 设置首页 6 个磁贴，无 Nintendo DS |
| A2 | 「其他系统」只保留「模拟器」行 | `ui/src/settings.cpp`（`#ifdef __ANDROID__` 只加模拟器行） | 其他系统页仅「模拟器」一行；模拟器页长标题完整显示（P1-3） |
| A3 | 隐藏「休眠与电源」整页 | `ui/src/settings.cpp`（Android 不加入该页） | 设置首页无「休眠与电源」磁贴 |
| A4 | 隐藏 Sleep / Restart / Shut down | `ui/src/settings.cpp`（Power 页项 `#ifndef __ANDROID__`） | 系统页 14 行无这三项 |
| A5 | 系统「更新」改查 GitHub Release | `Platform.java` `update()`（`api.github.com/repos/zjz1012/BananaOS-Thor/releases`）；`settings.cpp` `readOnline()/renderUpdates()` 解析 `url/apk` 并在浏览器打开下载/页面；`ui/src/android_platform.cpp` 接入 `update check`；`zh-cn.tsv` 文案 | `.check` 写 `state=none/current=0.5.3.4/board=dds/...`；更新页中文提示「GitHub 上尚无发布版本」 |
| A6 | 隐藏 屏幕色彩 / 扬声器均衡器 / 菜单音效 | `ui/src/settings.cpp`（`#ifndef __ANDROID__`） | 显示与声音页 8 项、可见 5 行中无这三项 |
| A7 | 隐藏 QuickSheet 提示、保留现有 HOME 行为 | `ui/src/settings_gamepanel.cpp`（`Hold: quick settings` 提示仅非 Android） | 菜单底部提示不再出现 QuickSheet |
| A8 | 新增「退出到原桌面 / 默认主屏幕」 | `Platform.java` `home(stock/role)`；`settings.cpp` 系统页三行 ACTION；`HomeActivity.startBottom()` 每次 resume 重新拉起下屏 | 退出后上屏 `com.anbernic.home/.ui.main.MainActivity`、下屏 `launcher3/.secondarydisplay.SecondaryDisplayLauncher`；返回 Banana 两屏均恢复（下屏 `BottomActivity`）；`role` 弹出系统默认主屏幕选择器（未改默认 HOME） |
| A9 | 修复 P0-1..P0-4 与 P1 | 见下 | 已逐项验证 |
| A10 | 首启权限引导（Shizuku 不做） | 新增 `PermissionsActivity.java` + `HomeActivity.askPermissions()`；`AndroidManifest.xml` 声明 `ACCESS_COARSE_LOCATION` | 四卡（所有文件访问/修改系统设置/定位/附近设备）可跳转授权并显示 ✓；定位权限已授但系统定位关闭时按钮变「打开定位开关」；系统页「权限引导」可再次进入 |

**A9 修复要点**

- **P0-1 亮度**：`Platform.brightness()` 先反射 `DisplayManager.setBrightness`（隐藏 API 被拒）→ 上屏回退
  `Settings.System.putInt(SCREEN_BRIGHTNESS)`（需 WRITE_SETTINGS，实测 179→204 生效）；下屏 `secondary_brightness` 是厂商键，
  AOSP `SettingsProvider` 对非系统应用直接抛 `IllegalArgumentException: You cannot keep your settings in the secure settings`
  （非 `PUBLIC_SETTINGS` 键，WRITE_SETTINGS 也绕不过），改为给 `BottomActivity` 窗口设
  `WindowManager.LayoutParams.screenBrightness`（AOSP `RootWindowContainer.handleNotObscuredLocked` → WMS 按 display 下发
  `DisplayBrightnessOverrideRequest`，无需系统权限）；数值保存在 SharedPreferences `banana/bottomBrightness`，Activity
  重建/`onResume` 时恢复。C++ 侧 `settings.cpp` 保存后调用 `platform::setBrightness`。
- **P0-2 设备名**：`Platform.deviceName()` 读 `etc/banana/hw.conf` 的 `HW_NAME`，否则 `Build.MODEL`；关于页显示「运行于 RG DDS」。
- **P0-3 Wi-Fi**：`wifi status` 改用 `ConnectivityManager` 活动网络判断，SSID/IP 去引号与 `<` 占位；`scan` 捕获
  `SecurityException`。另：**Android 要求系统「位置信息」开关打开才能扫描 Wi-Fi**（否则 `WifiService: Location mode is disabled`，
  列表为 0 个）；权限引导的定位卡在权限已授但系统定位关闭时提示「打开定位开关」。真机打开后扫描列出 6 个网络并标记已连接。
- **P0-4 蓝牙**：`bluetooth` 各分支捕获 `SecurityException`；`devices` 读 `getBondedDevices()`；普通应用在 Android 13+
  无法直接开关/配对/连接蓝牙，`up/down` 尝试后仍失败则打开系统蓝牙页（2 分钟节流）；`default`（pair/connect 等）打开系统蓝牙页
  并回 `ERROR ...` 文案。设置行现在按 Android 实际无线电状态显示（`settings.cpp` 的 `load()` / `radioUpdate()` 轮询
  `wifi status; bluetooth status`，从系统面板返回约 5 秒内自动同步；必要时用系统 Wi-Fi 面板）。
- **P1-2 翻译**：`zh-cn.tsv` 追加约 40 条（系统页三行、更新页、Wi-Fi/蓝牙/同步帮助等）。
- **P1-3 标题裁切**：模拟器页名字号 30→18，`Nintendo Entertainment System` 完整显示。
- **P1-4 立即同步**：未配对时行值显示「未配对」并有对应帮助文案。

**仍存在的 Android 平台限制（非缺陷，已在 UI 上按真实状态呈现）**

- 普通应用无法直接开关 Wi-Fi/蓝牙：点击这两行会打开 Android 自带面板/设置页，返回后界面自动跟随系统状态。
- Wi-Fi 扫描依赖系统定位开关（权限引导已提示）；系统定位关闭时列表显示 0 个网络。
- `banana-hwd`/`/sys/class/backlight` 不可读：亮度走 `DisplayManager`（被拒）→ 上屏 Settings、下屏窗口属性；`F + 音量`
  的全局调光仍由核心按 `banana/backlight` 文件驱动。

## 5. 主题商店（2026-12-20 追加）

原「模拟器」磁贴与第一个磁贴「其他系统」（已含模拟器行）功能重叠，确认改为主题商店并接入 `zjz1012/BananaThemes`。

| 能力 | 实现 | 真机验证 |
|---|---|---|
| 入口 | `settings.cpp` Android 组新增 `Theme store`（`PAGE` → `openStore()`），`ORDER[""]` 末项；`Emulators` 子页保留 | 设置首页 6 磁贴：其他系统 / 显示与声音 / 网络 / 系统 / 菜单外观 / 主题商店 |
| 商店索引、下载、删除、预览图 | `Platform.java` `themes`（`refresh` / `install` / `remove` / `previews`）+ `android_platform.cpp` 工具路由；数据在 `banana/themes/.store/` | 刷新得 24 项；安装 `banana-dusk`、`bl-classic`、`bl-canvas`、`bl-hillside`、`bl-glass-dark`；X 两次确认删除；在用主题拒绝删除 |
| 卡片浏览与操作 | `settings.cpp` `renderStore` / `pressStore` / `touchStore` / `storeChips`；B 返回、Y 刷新、A 下载·更新·使用、X 移除 | 触摸与按键均可；上屏 hero 显示类型/版本/作者/状态/两屏预览，下屏 3×2 卡片带状态标签 |
| 本地更新 | 比较 `installed.tsv` 版本与索引版本；更新在用主题后 `themeDirty` → `applySettings(Settings::THEME)` 即时重建 | 伪造 0.9.0 后显示「使用中 · 有可用更新（0.9.0 → 1.0.0）」，A 更新到 1.0.0 并即时应用 |
| 错误处理 | `storeWhy()` 映射 Java 错误并本地化；`httpBytes` 断连/5xx 重试一次、15 秒无数据判停滞、慢链路最长 5 分钟 | 断网（无效代理）刷新/下载给出中文提示；慢速网络下停滞会报「连接中断了：请重试。」 |
| 中文 | `zh-cn.tsv` 追加 35 条 | 界面与提示均为中文 |
| 多源 `mirrors` | `Platform.java` `themeSources/themeDownload`：主源后按序尝试可选 `mirrors`（每主题内绝对 https URL 数组，≤12 个）；4xx（408/429 除外）或整包校验失败换下一个源，停滞/断连/5xx 续传重试一次 | 主源 404 自动切镜像安装成功；真实索引 24/24 项含 `mirrors` |
| `.part` 断点续传 | 流式写 `banana/themes/.store/dl/<id>.part` + `.painfo`（版本/大小/SHA-256/URL）；`Range` 206 追加、200 重写；15 秒无数据判停滞；大小+SHA-256 校验后才解压；坏包/旧版本包丢弃重下 | 放入 300000/932118 字节半截包后按 A，日志 `resuming at 300000`，校验安装 1.0.1 成功；坏包 `bad partial removed` 后重下成功 |

**限制**

- 商店与下载依赖 `zjz1012.github.io` 可达；本机 Wi-Fi 到 `github.com` / GitHub Releases 资产地址连接超时（设备
  curl 25 秒无响应，主机正常），因此当前网络下真实的 GitHub Releases 镜像会报 `no connection`，镜像回退改用可达
  的 Pages 地址验证；在有 GitHub 访问的网络下按同样的重定向+Range 流程工作（资产地址已实测 302+206）。
- 主题只下载到卡上 `banana/themes`，不随启动器 APK 内置；清理卡上该目录后需重新刷新与下载。
- 设备网络过慢时大主题可能超时或停滞，但已下的字节保留在 `.part`，重按 A 或点其他源可从断点续传；索引刷新到新版本
  后旧版本的半截包会被丢弃（不续传旧版）。
