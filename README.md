# ATAK 卫星追踪插件 — Satellite Tracker

在 ATAK 里看业余卫星、气象卫星、空间站：星下点画在地图上，天空图给出方位/仰角，过境预报告诉你几点几分能通。

- 显示名：**卫星追踪**（Satellite Tracker）
- 版本：**1.2.15**（versionCode 11215，versionName `1.2.15 (tpc) - [5.6.0]`）
- 包名 / namespace：`com.atakmap.plugins.sattracker`
- 插件扩展入口：`assets/plugin.xml` → `com.atakmap.plugins.sattracker.atak.SatTrackerLifecycle`
- ATAK 兼容：CIV 5.6.0（minSdk 21 / targetSdk 34 / compileSdk 36）
- 外部依赖：无。SGP4 传播器（**仅 LEO**，周期 >225 分钟的深空星位置不可信）、TLE 解析、过境计算全部自带实现，只依赖 ATAK SDK 的 `main.jar`

## 功能总览

| 能力 | 说明 |
|---|---|
| 监控页 | 天空图 + 最多 5 颗常驻监控列表；每行显示 NORAD 号、轨道周期、历元龄（超 168 h 转橙色） |
| 天空图 | 北向上 / 设备朝上（随罗盘旋转）两种模式；外圈 0°、内圈仰角刻度；波束圆与十字准星 |
| 对准卡片 | 显示目标方位/仰角、设备朝向、离轴角，容差 ±3° / ±5° / ±10° 可切 |
| 全部卫星 | 关键词搜索（名称/别名/编号）+ 云端分类下拉 + 分页；勾选框控制该星是否加入监控列表（上限 5 颗，默认不勾）；监控页最右勾选框控制地图上显隐 |
| 地图图层 | 星下点图标 + 常驻呼号标签；轨道线已过段实线、未来段虚线并带时间刻点；0° / 10° 覆盖圈；**星下点标记与覆盖圈每 1 秒刷新（与云端卫星网站一致）**，整圈轨迹变化慢、面板内 15 秒一次 |
| 过境预报 | 未来若干次过境的 AOS/LOS、最大仰角、方位、持续时长 |
| 星历源 | 5 种方案（双源合并 / 仅云端 OMM / 仅 bh3hni / 自定义单地址 / 自定义+补充地址） |
| 格式兼容 | 在线拉取同时支持云端卫星 manifest 整包快照（星历/分类/频率）与两行 TLE 文本 |
| 目录号兼容 | 经典 NORAD 号与 Alpha-5 编码（`A0000`~`Z9999`，对应 100000 以上新目录号） |
| 自动更新 | 打开面板时若星历超过 6 小时未更新，静默拉一次（30 分钟节流，失败不打扰） |
| 本地文件 | 目录浏览选 `.tle` / `.txt`，读取前可选合并或替换 |
| 存档管理 | 主存档 + 自动副本；可导出到共享目录、恢复上一版、清空（清空前先备份） |
| 卫星频率 | 每颗星多频率/多模式档位（云端 frequenciesV2 在线层 + SatNOGS 内置种子，CC BY-SA 4.0），选一档作为激活档；支持导入/导出/恢复内置；天空图侧边显示焦点星当前档 |
| 频率快捷入口 | 监控列表长按卫星 3 秒，直接打开该星的频率/模式档位选择器（同时设为焦点）；入口与星历页「频率档案」卡片一致，抬起或滑动会取消长按 |
| **APRS 插件联动** | 覆盖进入（仰角 0°）/ 离开（−1.5° 滞回）触发，3 秒防抖，同一过境只触发一次；守候期锁定目标并向 APRS-IS-feed 插件广播 ENTER / 实时 Doppler（RX/TX 按视线速度补偿）/ EXIT 事件，实现命令35自动写频、卫星模式单守、APRS 档定时信标。卫星侧开关「APRS 连通」默认关，需与 APRS 插件侧「卫星联动」同时开启；无观测点时停发站心事件但星下点照常显示 |

## 星历源与合并规则

在线源两种形态：

```
TLE 文本     GET <url>                          → 直接解析 "名称 / 1 行 / 2 行"
OMM 快照     GET <manifest.json>                → 读 generationId / files（每份带 sha256 + count）
             GET <ephemeris.<sha256>.json>      → 每条取 TLE_LINE1 / TLE_LINE2，名称优先 name
             GET <categories.<sha256>.json>     → 5 个卫星分类组（按 NORAD 号）
             GET <frequencies-v2.<sha256>.json> → 频率档在线层
             落盘 satellites.tle + cloud.json（别名 / 分类 / 频率档）
```

云端卫星是 **manifest 驱动的整包快照**：`generationId` 相同就跳过重复下载，
每份文件按清单里的 sha256 与 count 校验，失败整批不落盘。命名按网站模式：
主名优先 `name`（如 `JAMX01`）覆盖官方 `OBJECT_NAME`（如 `OBJECT F`），
`alias`（如 `静安梦想星, JING'AN DREAM STAR, OBJECT F`）用于列表灰色副名与搜索。

内置两个源：

- 云端卫星 `https://omm.cloudsat.cn/manifest.json`：Space-Track OMM，每小时重建，约 330 颗，含 Alpha-5 新目录号（如 JAMX01 = 100470 = `A0470`）；附带 5 个分类组与 139 个频率档
- bh3hni.cn `https://bh3hni.cn/tle.txt`：约 410 颗，业余星覆盖全，但部分条目历元较旧

合并规则（按国际编号 `2026-195F` 判重，不按 NORAD 号）：

1. 两源都有 → 只把数据换成历元较新的那条，不新增条目；名字优先保留非 `OBJECT x` 的实际名称
2. 主源有、补充源没有 → 原样保留，不删不覆盖
3. 主源没有、补充源有 → 添加进来

按国际编号判重是为了解决同一颗星在两库编号不同的问题：JAMX01 在 bh3hni 是 98248，在 Space-Track 新版是 100470，两者国际编号都是 26195F，按 NORAD 号去重会变成两颗。

## 源码结构

```
app/src/main/java/com/atakmap/plugins/sattracker/
├── atak/
│   ├── SatTrackerLifecycle.java     # 插件生命周期（plugin.xml 入口）
│   ├── SatTrackerMapComponent.java  # 地图组件注册/注销
│   ├── SatTrackerTool.java          # 工具栏图标
│   ├── SatPaneReceiver.java         # 面板总控：三页切换、星历源、更新/导入、存档
│   ├── SatMapLayer.java             # 地图图层：星下点、轨迹、覆盖圈
│   ├── SensorHeading.java           # 设备朝向（罗盘）
│   └── MapTone.java                 # 深浅底色适配
├── core/
│   ├── Tle.java                     # TLE 解析（含 Alpha-5）与国际编号提取
│   ├── Sgp4.java                    # SGP4 传播器（仅 LEO）
│   ├── Astro.java                   # 时间、坐标、JD 换算
│   ├── Vec3.java                    # 三维向量
│   ├── GeoCircle.java               # 球面几何（覆盖圈、距离）
│   ├── PassPredictor.java           # 过境预报
│   ├── SatLab.java                  # 星表内存模型、加载/合并、追踪勾选
│   ├── SatEntry.java                # 单星条目
│   ├── SatState.java                # 单星当前状态（星下点、az/el、距离）
│   ├── SatStore.java                # 存档读写、副本、导出、清空、频率覆盖档与激活档
│   ├── SatFreqProfile.java          # 单个频率档（上下行 / 亚音 / 模式）
│   ├── SatFreqCatalog.java          # 种子 + 云端在线层 + 用户覆盖三层合并、选档、导入导出
│   ├── CloudSatData.java            # 云端快照：别名 / 分类 / 频率档查询
│   ├── SatPalette.java              # 配色
│   └── TleUpdater.java              # 在线拉取（TLE / OMM 双格式）
└── ui/
    ├── SatListAdapter.java          # 监控列表与全部卫星列表行
    └── SkyPlotView.java             # 天空图自绘
```

三页布局：`sat_pane.xml`（监控）、`sat_all.xml`（全部卫星）、`sat_ephem.xml`（星历与数据）。

## 数据存储

```
/data/data/com.atakmap.app.civ/files/sattracker/satellites.tle    # 主存档
同目录 satellites.tle.bak / meta                                 # 副本与元信息
同目录 watching.txt                                              # 追踪勾选（跨版本保留）
同目录 freqs.json / freqs.json.bak                               # 用户频率档覆盖层 / 备份
同目录 cloud.json                                                # 云端快照：别名 / 分类 / 频率在线层
同目录 meta.json 的 activeFreqProfile                             # 每颗星的激活档（按 NORAD 号）
APK assets/sat_freqs.json                                        # 内置频率种子（SatNOGS DB, CC BY-SA 4.0）
/sdcard/atak/tools/sattracker/                                   # 共享目录（导出副本 / 本地源文件 / freqs.json）
```

频率档合并规则（三层，优先级从低到高）：`assets/sat_freqs.json` 内置种子 →
`cloud.json` 里的云端 `frequenciesV2` 在线层 → 本地 `freqs.json` 用户覆盖/新增/删除项，
同 `(catnum, profileId)` 后者覆盖前者。这样离线有种子、在线自动跟新档、
升级 APK 与云端更新都冲不掉用户的选档。
一颗星多档时优先推荐档，其次 FM 且上下行齐全的档；用户点选后写入 `activeFreqProfile`。
数据来自 SatNOGS DB（CC BY-SA 4.0），种子文件顶部保留署名；离线时频率档仍可用。

## 构建

```bash
export JAVA_HOME=<JDK 17 或 21>

# 本机没有 takrepo（离线）时，R8 需要一个 mapping 占位
export GRADLE_OPTS="-Datak.proguard.mapping=<工程>/app/build/tmp/identity-mapping.txt"
./gradlew assembleCivRelease --offline --no-daemon

# 调试包（不混淆）
./gradlew assembleCivDebug -PlocalDev=true --offline
```

签名：默认回落到 ATAK SDK 自带的 demo keystore（`app/libs/atak-civ/android_keystore`，别名 `wintec_mapping`，口令 `tnttnt`），仅用于开发自测。要换自己的证书，在仓库根放 `keystore.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`），缺失则自动回落 demo keystore。

TPP 源代码包：

```bash
pwsh -File tools/package-tpp.ps1 -OutZip <输出>\release\1.2.15\ATAK-SatTracker-1.2.15-5.6.0-source-clean.zip
```

脚本会排除 `keystore.properties*`、`signing/`、`app/libs/`（`main.jar` 与 SDK keystore 由构建机自备）、`local.properties`、`build/`、`.gradle/`、`*.apk`、`*.zip`，根目录固定为 `ATAK-SatTracker`，并给 `gradlew` 打上 0755 权限位。

## 已知限制

- SGP4 精度随历元变旧而下降：低轨星历元超过一天，沿轨误差可达秒级到十几秒；本插件不做事后拟合，只能靠更新源解决
- 过境预报不计算地形遮挡、不考虑建筑物与地物
- 覆盖圈只按仰角阈值画圆，不做多站覆盖联算
- 轨道线按当前历元外推，长时间不更新会与实际轨迹偏离
- 布局以平板横屏为主，手机上星历页为单列滚动
- 当前 APK 使用 ATAK SDK demo 证书，仅供开发测试；正式发行版签名待申请，届时用同一份源码重新出包

## 版本记录

### 1.2.15（当前，versionCode 11215）— DOPPLER 帧补充电台卫星屏数据（命令77）

- 守候期每秒的 `SAT_DOPPLER` 事件新增 `azDeg` / `elDeg` / `rangeKm` / `satAltKm` / `nextAosSec` 字段（`elDeg` 原先只在 ENTER 携带，现随 DOPPLER 每秒刷新）。
- 下次 AOS 倒计时在地平线下由 `PassPredictor` 预测（最多 12 小时），结果缓存并最多每 60 秒重扫一次；当前在覆盖区内时倒计时为 0。
- APRS 插件 1.5.4 起据这些字段用命令77 把卫星名、方位、仰角、斜距、轨道高度、下次 AOS 写入 N76 卫星屏（不加独立开关，激活卫星模式即自动随写频每秒下发）。

### 1.2.14（versionCode 11214）— 提前激活不再被立刻自动退出

- 修复 1.2.13 实机问题：地平线下点「激活卫星模式」后约 3 秒就 `EXIT reason=coverage_lost`（实测 ISS 仰角 −72.7° 激活，3.3 秒退出）。
- 自动退出阈值与滞回保持不动（仰角下穿 −1.5° 稳定 3 秒），但增加 `coverageReached` 武装条件：只有本次守候真正进过覆盖区（仰角 ≥ 0°）后才启用覆盖退出判定；提前激活期间持续 Doppler 等待 AOS，过境结束仍照常自动退出。目标丢失、频率档丢失与手动退出不受影响。

### 1.2.13（versionCode 11213）— 取消激活时的过境限制

- 取消「激活卫星模式」的过境/覆盖门槛：只要已打开 APRS连通、选中了有频率档的卫星，即可随时手动激活（不再要求仰角 ≥ 0° 或已有定位仰角）。
- 自动退出判定保持原样：守候中仰角下穿 −1.5° 并稳定 3 秒、目标丢失或频率档丢失仍自动发 EXIT；手动点「退出卫星模式」立即发 EXIT。

### 1.2.12（versionCode 11212）— 手动激活卫星模式 + 监控列表仰角防遮挡

- 取消覆盖自动激活：启动插件或卫星过境时不再自动把电台切进卫星模式，避免前后两颗星连续入境时无法选择跟踪目标。
- 主监控页底部「过境预报」右侧按钮改为二合一「激活 / 退出卫星模式」：未守候时显示青色「激活卫星模式」，先点监控列表选中目标星（焦点星），确认后仅对该星发 ENTER 并锁定 Doppler；守候中显示琥珀色「退出卫星模式」，点它发 EXIT 恢复普通模式，退出后不会自动重进。
- 「APRS连通」总开关语义不变（仍需在「星历与数据」打开）；守候中仰角下穿 −1.5° 稳定 3 秒自动 EXIT，TX 单守与定时信标仍由 APRS 插件负责。
- 修复监控列表右侧「仰角 / 方位」列左侧偶尔被长星名/中文别名盖住一半：名称与副标题启用尾部省略号，数据列固定最小宽度，并保证首屏渲染与每秒刷新的名称显示一致。

### 1.2.11（versionCode 11211）— 强制退出防重进修复

- 修复实机问题：点「强制退出卫星模式」后约 3 秒又自动 ENTER。`PassPredictor` 每拍重算真实 AOS 存在毫秒级抖动（实测同一过境 ENTER 用 `…529`、退出后重算得 `…526`），导致 `enteredPassKeys` 的精确 `catnum@aosMs` 键不匹配而重复触发。
- 双重修复：`forceExit()` 记下 `manualExitCatnum`，该星离开覆盖区（仰角下穿）前一律抑制再次 ENTER；`enteredPassKeys` 判定改为同星 AOS ±60 秒容差匹配，吸收抖动且不合并相邻过境。两个联动开关仍保持开启，下一次过境照常自动联动。

### 1.2.10（versionCode 11210）— 主页面强制退出卫星模式

- 主监控页底部「过境预报」同行新增强制退出按钮（琥珀警示色），仅守候中显示、未守候自动隐藏，不占额外高度。
- 点击弹确认后调 `SatGuardBroadcaster.forceExit()` 发 `EXIT(reason=manual)`：APRS 插件发全零命令35 退出卫星频率模式、恢复现场、解 TxGuard、停定时信标；本次过境受 `enteredPassKeys` 保护不再重进，**两个联动开关保持开启**，下一次过境照常自动联动。
- APRS 插件无需改动。

### 1.2.9（versionCode 11209）— APRS 联动 + 无定位地图修复

- 覆盖触发联动：以 ATAK 蓝箭头 self marker 为观测点，仰角上穿 0° 触发 ENTER、下穿 −1.5° 触发 EXIT，各 3 秒防抖，`catnum@真实AOS` 做过境唯一键；守候期锁定目标，不再因面板焦点或后台首颗 tracked 星变化误发 `target_changed` EXIT。
- 通过进程内 `AtakBroadcast` 向 APRS-IS-feed 插件广播三事件：`ENTER_SAT_GUARD_PREP`（带频率档 profileJson）、`SAT_DOPPLER`（每秒 RX/TX = 基准频率 ×(1∓vr/c)，c=299792.458 km/s，vr 为视线速度、正=远离）、`EXIT_SAT_GUARD`。频率数据用 `sat_freqs.json`（58 星 / 139 档）。
- 卫星侧新增「APRS 连通」开关（默认关，持久化在 ATAK 宿主 MapView Context），关闭时发 `EXIT(reason=disabled)`；开关读写必须用宿主 Context，插件私有 Context 因 uid 隔离存不住。
- 无定位不显示卫星修复：`SatLab.compute()` 拆两层，星下点/高度/速度/日照只靠 TLE 常算，站心量（方位/仰角/斜距/视线速度）仅在有观测点时算、否则置 NaN；ticker 与面板在 fix==null 时清观测点但继续计算刷新地图；UI 各处加 NaN 保护显示「—」。联动 `isCovered()` 用 `Double.isFinite(el)`，NaN 自动跳过、不误触发。
- 实机：ISS/JAMX01 多次过境 ENTER/DOPPLER/EXIT 零丢失；无定位场景诊断 `observer=N tracked=2 subpoint=2 station=0`，星下点正常显示、无联动误触发。

### 1.2.3 ~ 1.2.8（联动事件桥与开关持久化演进）

- 1.2.3：触发从固定 10° 改为覆盖进入；引入双开关与过境唯一键。
- 1.2.4 ~ 1.2.6：开关持久化 Context 排障（插件 Context 无权建 `shared_prefs`）。
- 1.2.7：面板 `v.getContext()` 写入仍读 false。
- 1.2.8：改用 `MapView.getMapView().getContext()`，重启后双开关保持开启，实测 `toggle ctx=com.atakmap.app.civ on=true`。

### 1.2.2（versionCode 11202）

- 新增卫星频率数据：内置 58 颗星 / 139 个频率档（SatNOGS DB，CC BY-SA 4.0），含上下行频率、上下行亚音、模式、线性转发标志
- 解决“一星多频/多模式”：每档唯一键 `(catnum, profileId)`，设置页「卫星频率」里先选星再选档，点一下即设为激活档；推荐档带 ★ 标记
- 种子与用户修改分层：APK 内置种子只读，本地 `freqs.json` 只存覆盖项，升级不会冲掉用户选档；支持导入/导出 JSON、恢复内置种子
- 监控页天空图侧边新增第三行，显示焦点星激活档的上行/下行频率与 CTCSS；不改列表布局
- 为后续卫星模式联动预留查询接口：`SatFreqCatalog.active(catnum)` 返回完整档位对象
- **星历模式对齐云端卫星**：`doFetchOmm` 改为 manifest 驱动整包快照，按 `generationId` 跳过重复下载、逐份校验 sha256/count，一次拉齐星历 + 分类 + 频率三份文件
- **卫星分类**：全部卫星页新增「分类」下拉（气象 / 业余无线电 / 可见 / 空间站 / 常用业余无线电），可与文字筛选、只看在跟踪叠加；数据来自 `categories` 快照
- **频率在线化**：新增 `frequenciesV2` 云端在线层，优先级 内置种子 < 云端层 < 用户覆盖；`cloud.json` 落盘缓存，离线仍可用
- **命名模式对齐**：列表主名优先用快照 `name`（`JAMX01` 而非 `OBJECT F`），后跟灰色小字别名首项；搜索同时匹配整条 `alias`（中文名 `静安梦想星` 也能搜到）
- 设置页新增云端快照状态行（generationId / 星历 / 分类 / 频率档数），新增 `CloudSatData` 数据层
- **地图刷新对齐云端卫星网站**：星下点标记与覆盖圈由 2s / 3s 节流改为 1 秒；`now` 取样移到后台计算任务内部并让 `applyUi` 复用同一时刻，消掉单线程排队造成的相位滞后；面板关闭时的后台刷新由 5 秒改为 1 秒；整圈轨迹仍 15s（后台 60s），避免每拍重建上百个采样点

### 1.2.1（versionCode 11201）

相对 1.2.0 的改动：

**界面**
- 天空图只显示焦点星；监控列表中焦点行整行高亮
- 标题栏下方新增整行**活动方位尺**（5° 小刻度 / 30° 大刻度、中央指针，随设备方位滚动，可见范围 240°）；指针正上方新增**实时方位读数框**（黑底、青色细边）
- 天空图右侧新增**竖向仰角尺**（−20°~90°，0° 地平线偏下并以琥珀色强调），顶部黑底青边读数框显示实时仰角
- 天空图左侧补对称占位，使圆心与方位尺中央三角、顶部方位框三者共线
- 右上角 `0/5` / ⚙ / 朝向按钮归位；方位尺压扁至 18dp；读数框字号收紧；修复 N/E/S/W 方位字母被裁切
- 焦点星在地平线下时显示灰色提示；星历年龄与跟踪数移到天空图左上角并加半透明底垫
- 整体字体去粗调小，列表行高 38→33dp；天空图区与监控列表权重调至 1.9 : 1.0，列表恰好完整显示 2 条

**指向与交互**
- 设备对准基准由屏幕法线改为**屏幕视觉上边**，并按 `Display.getRotation()` 在四种旋向下切换机身轴（横屏用长边对准）
- 修复指向死区：每帧更新当前角、仅在通知时推进基准角、方位差按 360° 环形取最小、首帧强制通知
- 修复监控列表滑不动：列表数据加签名（内容不变不重置适配器），每秒只刷新可见行数值

**稳定性与构建**
- 竖屏面板恢复半屏（`showDropDown` 参数顺序按 SDK 逐槽核对后修正）
- `SatStore` 原子写入改为直接覆盖，避免先删后建的空档
- 版本 1.2.0 → 1.2.1；README 纠正勾选语义、传播器说明改为仅 LEO SGP4

未纳入本版：主线程 `meta.json` I/O 迁移、导入与在线合并判重逻辑统一（改动面大，涉及缓存一致性）。