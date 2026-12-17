# 安卓启动器 ↔ BananaOS 原版：存档 / 同步互通对比（只读）

对比日期：2026-12-17。目标：同一张卡、同一个同步服务器（Romhost / RomM）、同一个 LinkSave WebDAV，在
**RG DS 的安卓启动器**（本仓库）与**运行 BananaOS 原版（BananaLinux 0.8）的掌机**之间无缝切换。

对比对象：

- 安卓侧（本仓库）：`ui/src/save_norm.cpp`、`ui/src/sync.cpp`、`ui/src/linksave.cpp`、`ui/assets/linksave/`、
  `android/launcher/src/main/java/org/bananaos/launcher/Core.java`、`ui/src/settings_defaults.cpp`。
- 原版侧（BananaLinux 0.8）：`ui/src/save_paths.cpp`、`save_adapt.cpp`、`save_vault.cpp`、`sync.cpp`、
  `sync_core.cpp/.h`、`sync_romm.cpp`、`sync_util.h`；脚本 `system/rootfs/usr/libexec/banana/{nds-saves,saves-flat}`；
  `system/rootfs/etc/banana/retroarch.cfg`、`system/rootfs/usr/libexec/banana/run-retroarch`。

## 结论摘要

**2026-12-17 晚更新**：下面 4 个 P0 阻断项已在本仓库修复并完成模拟服务器真机验证（见 §8）。只读对比原文保留如下。

**已经互通（核对一致）**：卡片相对路径（`saves/`、`states/`、`saves/nds`、`saves/psp`、`PSP/SAVEDATA`）、
NDS 规范存档（raw `.sav`）与 DeSmuME footer 规则（122 / 40 字节，同一算法）、RetroArch 非 GBA 平铺存档与
平铺状态、Romhost 协议、RomM 低于 5.4 的旧接口、LinkSave profile 与云端目录、`settings.conf` 共享键名。

**阻断项（P0）**：

1. **RomM 5.4+ 存档槽（slot）不兼容**：安卓不识别带 slot 的存档行，上传也不带 slot；原版 0.8 只按
   `autosave`（默认）槽同步。同一台 RomM 5.4+ 服务器上两台设备各存一份、互不可见。
2. **GBA 存档目录不一致**：安卓把 RetroArch 的 GBA 存档平铺到 `saves/<游戏>.srm`，原版强制放在
   `saves/gba/<游戏>.srm`（`run-retroarch`）。同卡互切时找不到对方的 GBA 存档。
3. **空存档与存档格式/尺寸校验缺失**：原版不上传、不下载"空存档"（各核心新存档模板），并对下载的存档做
   footer 剪切、扩展名/尺寸校验与上限；安卓全部没有。安卓的新建空白存档上传后会成为服务器最新版，原版拒绝
   安装，双机同步会卡在空白版本上。
4. **从服务器下载的存档不做格式处理**：安卓只在 DraStic 引入时切 footer，下载路径原样落盘；原版在
   `adaptIn` 里切 footer、剥 GBA 16 字节时钟、校验尺寸。

**风险 / 差异（P1）**：

- NDS 双模拟器（DraStic ↔ BananaDS）一致性：原版按内容 MD5 记录（`banana/nds-saves/<game>.md5`），两边都变
  时暂停并保留；安卓按 mtime「新者胜」。文件格式互通，但同卡换机时语义不同。
- DraStic 目录大小写：安卓 `DraStic/backup`，原版 `drastic/backup`；在大小写敏感文件系统（如 ext4）上互相
  找不到（exFAT/FAT 卡无碍）。
- `romsync.json`：安卓写回时只序列化自己认识的字段，会丢掉原版 0.8 的 `stateVersion`/`slots`/`conflicts`/
  `held`/`queue`；同一张卡交替插两台机器会破坏槽协议记录。
- 原版新增设置键 `homesync_slot`、`homesync_slot_name`、`homesync_launch`，安卓设置 schema 里没有。

**一致地不支持**：3DS（Azahar 存档不在 `saves/`）、PS2（AetherSX2）与 DuckStation 独立版（Android/data 不可
达）；原版状态页同样标为 Info / Unsupported。

---

## 1. 卡片目录布局

安卓 `Core.java` 选卡：有 `roms/` 的可移动卷优先，否则 `/storage/emulated/0`；`banana = <卡根>/banana`；
`Settings::hsRun` 以 `--root <banana 的上级>` 调 `banana-sync`。因此两侧的相对路径可直接对齐（原版 `/data` 即
卡根）。真机 RG DDS 核对（只读 `adb shell ls`）：

- `RetroArch/saves/` 下有 `Snes9x/`、`FCEUmm/`、`Beetle PCE Fast/` 核心子目录（RetroArch 按核心分类开着），
  同时 `saves/` 已出现平铺的 `*.srm`（`save_norm::raSaves` 的归一/分发在生效）。
- `saves/nds/*.sav`（8 个 raw）、`DraStic/backup/*.dsv`（与 nds 同名）、`PSP/SAVEDATA` ↔ `saves/psp/SAVEDATA`。
- `saves/gba` 不存在（机器当前无 GBA ROM，冲突尚未暴露）；`Azahar_User_Folder/sdmc/` 在卡上但不在 `saves/`。

| 系统 | 安卓（save_norm.cpp） | BananaOS 0.8 | 判定 |
|---|---|---|---|
| RetroArch 非 GBA（nes/snes/gb/gbc/n64/psx/pce/…） | `RetroArch/saves/<core>/<g>.srm` → 平铺 `saves/<g>.srm`；回写 core 目录 + 平铺 | `retroarch.cfg`：`savefile_directory=/data/saves`、`sort_savefiles_enable=false`；`saves-flat` 迁移旧核心目录；规范位置 `saves/<g>.srm` | ✅ |
| **GBA** | 同样平铺到 `saves/<g>.srm`（`systemDir()` 只认与 `roms/<sys>` 同名的目录，`mGBA`/`gpSP` 不命中） | `run-retroarch` 对 gba 强制 `savefile_directory=/data/saves/gba`；规范位置 `saves/gba/<g>.srm` | ❌ **P0-2** |
| RetroArch 状态 | `RetroArch/states/<core>/*` → 平铺 `states/<file>`，回写 core 目录 + 平铺 | `savestate_directory=/data/states` 平铺；GBA 各核心状态目录 `states/<core>/` 也被原版兼容 | ✅ |
| NDS | 规范 `saves/nds/<g>.sav`（raw）；DraStic `DraStic/backup/<g>.dsv`（raw）；melonDS `roms/nds/<g>.sav` | 规范 `saves/nds/<g>.sav`（BananaDS raw）；DraStic `drastic/backup/<g>.dsv`；`nds-saves` 双向同步 | ✅ 格式一致；⚠️ 目录大小写差异 |
| PSP | `PSP/SAVEDATA/**` ↔ `saves/psp/SAVEDATA/**`；`PSP/PPSSPP_STATE/**` ↔ `states/psp/PPSSPP_STATE/**` | 相同（PPSSPP 记忆棒指向卡上 PSP 目录） | ✅ |
| 3DS / PS2 / PS1 独立版 | 3DS 在 `Azahar_User_Folder/sdmc/`（不在 `saves/`）；PS2/鸭站存档在 Android/data 不可达 | sync/save_* 不处理 3DS；状态页 `azahar` Info、`ps2-aethersx2`/`ps1-duckstation` Unsupported | ✅ 一致地不同步 |

## 2. 存档内容规则

| 规则 | 安卓 | BananaOS 0.8 | 判定 |
|---|---|---|---|
| DeSmuME footer 剪切 | `save_norm::rawOfDsv`：末尾 16 字节 `\|-DESMUME SAVE-\|`，-20 版本 0，-36 padded = n-122 或 n-40，raw 512B–8MiB 且 2 的幂 | `save_adapt::cutFooter`：逐字节相同的规则（`adaptIn` 下载时也用）；`nds-saves` 同规则 | ✅ 算法一致；❌ 安卓下载路径不切 footer（P0-4） |
| 空存档判定 | 无 | `blankSave(bytes, folder)`：全 00 / 全 FF；平铺或核心目录还认 Snes9x 0x60/0x6B、PCSX-ReARMed 空记忆卡（131072）、Mupen64Plus-Next 新存档结构 | ❌ **P0-3** |
| 服务端存档合法性 | 无（`fetchTo` 无大小上限） | `wireOk`（扩展名）、`maxSave`（DS 8MiB+122、GBA 128KiB+16、PSX 131072、N64 296960、NES 32K、MD 64K、其余 128K、DS 512B–8MiB 2 的幂）、`adaptIn`（GBA 剥 16 字节时钟、接受 128KiB 0xFF 填充、拒绝坏 footer） | ❌ **P0-3/4** |
| NDS 两模拟器一致 | `ndsSaves`：三个候选（DraStic 切 footer 后 raw / melonDS `.sav` / 规范 `.sav`），**按 mtime 新者胜**，旧文件备份到 `banana/save-backup` | `nds-saves`：**按内容 MD5** 记录一致版本（`banana/nds-saves/<g>.md5`）；两边都变（exit 3）时两边都不动，等下次启动该游戏时按 `--prefer` 收编并保 vault | 文件格式互通；语义不同（P1） |
| 冲突/备份 | RomM：`<file>.server-*.bak` / `.card-*.bak` 并存 `saves/`（`.bak` 被两边过滤，不同步）；Romhost：无备份，直接覆盖 | `banana/save-vault/saves/<folder>/<game>/<UTC>-<md5前8>.<ext>` + `last-good` + journal；`resolve`/`restore` | 互补，P2 建议移植 |

## 3. 同步服务器互通

### 3.1 Romhost：协议互通

两侧实现同一 `romhost/PROTOCOL.md`：`GET /api/v1/saves/rules` → `POST /api/v1/saves/plan` →
`PUT /api/v1/saves/file/<rel>?expect=…|conflict=1&base=…`（`X-Save-Sha1`、`X-Save-Mtime`）→
`GET /api/v1/saves/file/<rel>?version=…`。安卓 `sync.cpp` Romhost 段（第 856–939 行）与原版一致。
原版多出来的空存档过滤、`adaptIn`、vault、journal、`--rom` 单游戏同步都是客户端行为，不影响协议。
→ 双机共用一个 Romhost 服务器可以互通；安卓补齐 P0-2/3/4 后即无空白存档与坏格式风险。

### 3.2 RomM < 5.4（无 slot 的旧存档行）：基本互通

两侧都按 `GET /api/saves?platform_id=…&device_id=…` 列出无 slot 行，`POST /api/saves?rom_id=…&emulator=…`
上传、`GET /api/saves/<id>/content` 下载，按 `state/saves` 的 `{id, md5, updated_at}` 判变更。
原版 `sync()`（`sync_romm.cpp:1305`）保留给低于 5.4 的 RomM 与 states 使用，逻辑同源。
→ 互通，但仍受 P0-3/4（空白/格式）影响。

### 3.3 RomM 5.4+ 存档槽（slot）：❌ 阻断（P0-1）

原版 0.8 的做法（`sync_romm.cpp:614` 起注释）：

- 每个 ROM 的存档同步到槽 `SLOT`，默认 `autosave`；设置 `homesync_slot = autosave | custom`、
  `homesync_slot_name` 可改名（`sync_util.h::slotOf`，非法名回落 `autosave`）。
- 列表：`GET /api/saves?slot=<SLOT>&device_id=<dev>`（:788）；上传：
  `POST /api/saves?rom_id=…&slot=<SLOT>&device_id=…&emulator=<label>&content_hash=<md5>`（:1170），
  409 表示版本已前进（重新列 slot 头、相同则确认，不同则 hold）；下载前 `POST /api/saves/<id>/downloaded`
  标记已见（:896）。
- 决策只按内容 MD5：卡片当前 `L`、槽头 `S`、上次双方一致的版本 `A`（`romsync.json` 的 `slots["<rom id>/<slot>"]`）。
  只有一边变了就传那一边；两边都变或首次不一致 → **冲突 hold，两边都留**（服务器版本取回进 vault），等用户在
  Saves 页 `resolve`。从不删/覆盖服务器版本（无 overwrite）。
- 状态文件：`stateVersion: 2` + `slots`/`conflicts`/`held`/`queue`；`saves` 仅保留旧接口用。
- 旧的无 slot 行只在「槽还空且本卡从未与该槽一致过」时读取做一次性迁移（`listUnslotted`，:826–850）。

安卓现状（`sync.cpp:1188`、`:1281`）：

- 列表时 `if (!s->str("slot").empty()) continue;` —— **所有带 slot 的行直接跳过**；
- 上传不带 `slot`，`emulator` 固定 `bananaos-nds` / `retroarch`，冲突时带 `overwrite=true` 直接覆盖；
- `romsync.json` 无 `stateVersion`/`slots`，写回时丢弃原版字段。

后果：同一台 RomM 5.4+ 服务器上，原版设备的存档全在 slot 里，安卓看不到；安卓上传的是无 slot 旧式行，
原版设备在对应槽已有版本时不会再读旧式行（只作为空槽迁移用）。**两台设备各用各的，无法共享存档。**

修复要点：把原版 `sync_romm.cpp` 的 `slots()` 决策（`Head`、`slots` 状态、`confirm`/`downloaded`、
`agree`、hold/queue/vault、`followSlot`）与 `sync_core.h` 的 `SlotSt/SlotNote/QueueSt`、`stateVersion 2`、
`homesync_slot`/`homesync_slot_name` 设置项与设置行移植过来；保留旧 `sync()` 分支给 RomM < 5.4 和 states；
`emulator` 标签按原版 `systemSaves().label`（`melonds`、`gpsp`/`mgba`/`snes9x` 等核心名，`save_paths.cpp:220`）。

### 3.4 状态（states）

RomM 的 states 两侧都走旧接口 `/api/states`（原版在 `slots()` 之外仍调 `sync("state", …)`），无 slot 行；
`homesync_states` 默认 off，两侧同名同值。→ 互通。

## 4. settings.conf 与 romsync.json

- 共享键（两侧同名同值，直接写同一份卡上 `banana/settings.conf`）：`homesync_roms`（on/off）、
  `homesync_roms_to`（card/sd2）、`homesync_states`（on/off）、`homesync_auto`（off/quit/both）、
  `homesync_tls`（on/off）、`homesync_games`（all/chosen，`banana/homesync-games.txt`）、`homesync.<system>`。✅
- 原版 0.8 新增：`homesync_slot`（autosave/custom，默认 autosave）、`homesync_slot_name`、`homesync_launch`
  （off/on，启动游戏前同步）。安卓缺前三者的 schema/设置行（`settings_defaults.cpp`）。P1，随 P0-1 一起补。
- 安卓独有 `plugin.homesync` 等 `plugin.*` 开关：原版会忽略未知键，无影响。
- `romsync.json`：两台机器各用自己的卡时互不影响；**同一张卡在两台机器间交替使用**时，安卓重写该文件会丢掉
  原版 0.8 的 `stateVersion`/`slots`/`conflicts`/`held`/`queue`（安卓 `saveConf` 只写自己的字段）。移植 slot
  状态时一并让安卓识别并保留这些字段。

## 5. LinkSave

- 两侧 `profile` 文件完全相同（`flat.json` / `gba.json` / `nds.json` SHA-256 一致：fork `extras/linksave/profiles`
  vs 本仓库 `ui/assets/linksave`）。
- 都调用同一上游 LinkSave CLI，云端按 `linkSlot/<system>/<sha256>/sav/<Game>.sav` 组织，与服务器地址（WebDAV）
  共享即可互通；安卓的规范存档由 `save_norm` 写入 `saves/`，路径与原版一致（GBA 例外见 P0-2）。
- 待双机实测确认：两台设备的 LinkSave CLI 版本、WebDAV 目录下的冲突行为（exit 2 停止）。

## 6. 双机实测计划（待第二台 BananaOS 机 / 已配对服务器）

只读阶段无法在单机上完成配对与双机验证（真机当前无 `banana/romsync.json`），按下列顺序实测：

1. RomM ≥ 5.4（同一账号）：两机各配对，`homesync_slot = autosave`；A 机玩 GBA/NDS/SNES 各存一档 → B 机同步
   应下载并写入同一路径；B 机继续玩并保存 → A 机取回。改动一端、另一端验证冲突 hold + Saves 页 resolve。
2. Romhost：同账号两机，验证 plan 上传/下载与冲突（服务器裁决）。
3. 同卡换机：A（安卓）玩 GBA/NDS 后拔卡插 B（BananaOS 原版），检查 `saves/gba`、`saves/nds`、`states/` 是否
   被原版核心/模拟器直接识别；再反向插回。
4. 空存档：安卓新开一个从未保存过的游戏（制造核心新存档），确认不上传、不覆盖服务器版本。
5. LinkSave：同一 WebDAV，两机各同步同一游戏存档，确认收敛。
6. 回归：`theme`/`settings` 与既有插件开关在两机间共用不互相破坏。

## 7. 建议修复顺序

| 优先级 | 改动 | 涉及文件 |
|---|---|---|
| P0-2 | 安卓 GBA 归一到 `saves/gba/`（引入平铺化时按 `systemOfGame()==gba` 分区；回写仍覆盖 RA 核心目录与平铺；`status` 计数同步） | `ui/src/save_norm.cpp` |
| P0-3/4 | 移植 `blankSave`、`cutFooter`、`wireOk`、`maxSave`、`adaptIn`（含 GBA 16 字节时钟 / 128K 填充）到安卓同步与 `save_norm`；上传前跳过空存档、下载前拦截空白/越界/坏 footer | 新增 `ui/src/save_adapt.*`（或 `save_norm.*`）+ `ui/src/sync.cpp` Romhost/RomM 上传下载 |
| P0-1 | 移植 RomM 5.4+ slot 同步（`slots`/`Head`/`confirm`/`downloaded`/`agree`/hold/queue）、`stateVersion 2` 状态字段、`homesync_slot`/`homesync_slot_name` 设置与设置行、`emulator` 标签规则；保留 legacy 分支 | `ui/src/sync.cpp`、`ui/src/sync_core.*`（拆分自 sync.cpp 或内陪）、`ui/src/settings*`、`ui/assets/lang/zh-cn.tsv` |
| P1 | NDS 双模拟器一致性记录（读写 `banana/nds-saves/<game>.md5`、两边都变时保守）；DraStic 路径大小写兼容 | `ui/src/save_norm.cpp` |
| P2 | save-vault/journal/`resolve`/`restore` 页面（数据安全，不阻断互通）；`homesync_launch` 启动前同步 | `ui/src/sync.cpp`、`ui/src/settings*` |

## 8. 修复记录（2026-12-17，安卓侧）

已在本仓库实现，并用本机模拟 RomM（5.4.1 与 5.3.0）在 RG DS 真机上以 `run-as` 直接运行
`lib/arm64/libbanana_sync.so`（`adb reverse` 到本机）验证：

- **P0-2 GBA 目录**：`ui/src/save_norm.cpp` 把 GBA 存档（`systemOfGame()==gba`、`mGBA`/`gpSP`/`VBA*` 核心目录、
  `RetroArch/saves/gba/`）归一到 `saves/gba/<g>.srm`；旧平铺 `saves/<g>.srm` 迁入 `saves/gba/`（新者胜，旧文件
  备份进 `banana/save-backup` 后删除平铺副本）；回写仍覆盖 RA 核心目录（`mGBA`/`gpSP`/`gba`）与平铺位置。
- **P0-3/4 空存档与格式校验**：新增 `ui/src/save_adapt.h/.cpp`（移植 0.8 的 `blankSave`、`pcsxBlankCard`、
  `cutFooter`、`wireOk`、`maxSave`、`adaptIn`：DS footer 剪切、GBA 16 字节时钟剥离/128KiB 填充规则等）。
  `ui/src/sync.cpp` 的 RomM 旧接口与 slot 路径均在上传前拒绝空存档与尺寸不合法的文件；下载先落到
  `run/sync-dl.*` 校验服务器 MD5，再 `adaptIn`、拒空白、限尺寸（`maxSave`/`wireOk`），最后原子写入 `saves/`。
- **P0-1 RomM 5.4+ slot**：`ui/src/sync.cpp` 的 Romm 后端同步前查 `/api/heartbeat` 版本（写入 `serverVersion`），
  ≥5.4 且卡片有 `device_id` 时走 slot 同步：`GET /api/saves?slot=<slot>&device_id=…&rom_ids=…` 列头，按内容
  MD5 三值（L 卡片 / S 槽头 / A 上次一致）决策；上传带 `slot`/`device_id`/`emulator`/`content_hash`，上传前对
  本设备未见的头调用 `/api/saves/<id>/downloaded` 确认，409 时重列并确认同一版本或判冲突；下载完成后标记已见；
  `wire` 记录服务器格式 MD5（`.dsv` footer 与 raw 的关系）。`romsync.json` 读写 `stateVersion: 2` 与
  `slots`/`conflicts`/`held`/`queue`（保留 0.8 写入的字段）；设置新增 `homesync_slot`（autosave/custom）与
  `homesync_slot_name`（Settings > Network > Home server > Save slot，中文翻译已补）。
- **冲突处理**：两边都变或从未一致且字节不同 → 记入 `conflicts`，两边都不动（不上传、不覆盖服务器版本），
  同步日志与状态注明冲突数。尚未移植：vault（把服务器版本另存到 `banana/save-vault`）、Saves 页 `resolve`/`restore`。
- **未移植的 0.8 特性**：`negotiate` 会话（直接按 `rom_ids` 列头）、旧无 slot 行一次性迁移（`listUnslotted`）、
  queue 离线待传、`homesync_launch` 启动前同步、单游戏 `--rom`。
- **真机模拟验证（RG DS）**：
  - 5.4.1：空槽上传（`game1` → 201）；空白本地存档不上传（`game2`）；服务器槽头带 122 字节 DeSmuME footer 的
    `game3.sav` 下载落盘 4096 字节 raw 且 `server_md5` 记入 `slots`；`RetroArch/saves/mGBA/poke.srm` 归一为
    `saves/gba/poke.srm` 并上传、旧平铺副本删除；服务器槽下载到 `saves/gba/legacy.srm`；本地与服务器字节不同
    且未一致的 `mario.srm` 判冲突保留两边；第二次同步幂等（0 上/0 下）；本地改动上传与服务器新版本下载均成功。
  - 5.3.0：旧接口下载 `game4.sav`（带 footer）得到 raw 4096 字节并写 `saves` 状态；空白 `game5.sav` 未上传。
- **仍待**：双机实测（需第二台 BananaOS 机或已配对服务器）、P1 项（NDS 双模拟器一致性、`DraStic`/`drastic`
  大小写、`romsync.json` 同卡交替的 vault/queue 语义）、冲突 `resolve` UI（P2）。
