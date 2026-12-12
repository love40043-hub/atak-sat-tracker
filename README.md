# ATAK 卫星追踪插件 — Satellite Tracker

在 ATAK 里看业余卫星、气象卫星、空间站：星下点画在地图上，天空图给出方位/仰角，过境预报告诉你几点几分能通。

- 显示名：**卫星追踪**（Satellite Tracker）
- 版本：**1.2.1**（versionCode 11201，versionName `1.2.1 (tpc) - [5.6.0]`）
- 包名 / namespace：`com.bg6kyt.atak.sattracker`
- 插件扩展入口：`assets/plugin.xml` → `com.bg6kyt.atak.sattracker.atak.SatTrackerLifecycle`
- ATAK 兼容：CIV 5.6.0（minSdk 21 / targetSdk 34 / compileSdk 36）
- 外部依赖：无。SGP4 传播器（**仅 LEO**，周期 >225 分钟的深空星位置不可信）、TLE 解析、过境计算全部自带实现，只依赖 ATAK SDK 的 `main.jar`

## 功能总览

| 能力 | 说明 |
|---|---|
| 监控页 | 天空图 + 最多 5 颗常驻监控列表；每行显示 NORAD 号、轨道周期、历元龄（超 168 h 转橙色） |
| 天空图 | 北向上 / 设备朝上（随罗盘旋转）两种模式；外圈 0°、内圈仰角刻度；波束圆与十字准星 |
| 对准卡片 | 显示目标方位/仰角、设备朝向、离轴角，容差 ±3° / ±5° / ±10° 可切 |
| 全部卫星 | 关键词搜索 + 分页；勾选框控制该星是否加入监控列表（上限 5 颗，默认不勾）；监控页最右勾选框控制地图上显隐 |
| 地图图层 | 星下点图标 + 常驻呼号标签；轨道线已过段实线、未来段虚线并带时间刻点；0° / 10° 覆盖圈 |
| 过境预报 | 未来若干次过境的 AOS/LOS、最大仰角、方位、持续时长 |
| 星历源 | 5 种方案（双源合并 / 仅云端 OMM / 仅 bh3hni / 自定义单地址 / 自定义+补充地址） |
| 格式兼容 | 在线拉取同时支持 CCSDS OMM JSON（云端卫星）与两行 TLE 文本 |
| 目录号兼容 | 经典 NORAD 号与 Alpha-5 编码（`A0000`~`Z9999`，对应 100000 以上新目录号） |
| 自动更新 | 打开面板时若星历超过 6 小时未更新，静默拉一次（30 分钟节流，失败不打扰） |
| 本地文件 | 目录浏览选 `.tle` / `.txt`，读取前可选合并或替换 |
| 存档管理 | 主存档 + 自动副本；可导出到共享目录、恢复上一版、清空（清空前先备份） |

## 星历源与合并规则

在线源两种形态：

```
TLE 文本     GET <url>                         → 直接解析 "名称 / 1 行 / 2 行"
OMM JSON     GET <manifest.json>                → 取 files.ephemeris.url
             GET <ephemeris.<sha256>.json>      → 每条取 TLE_LINE1 / TLE_LINE2 拼回 TLE
```

内置两个源：

- 云端卫星 `https://omm.cloudsat.cn/manifest.json`：Space-Track OMM，每小时重建，约 330 颗，含 Alpha-5 新目录号（如 JAMX01 = 100470 = `A0470`）
- bh3hni.cn `https://bh3hni.cn/tle.txt`：约 410 颗，业余星覆盖全，但部分条目历元较旧

合并规则（按国际编号 `2026-195F` 判重，不按 NORAD 号）：

1. 两源都有 → 只把数据换成历元较新的那条，不新增条目；名字优先保留非 `OBJECT x` 的实际名称
2. 主源有、补充源没有 → 原样保留，不删不覆盖
3. 主源没有、补充源有 → 添加进来

按国际编号判重是为了解决同一颗星在两库编号不同的问题：JAMX01 在 bh3hni 是 98248，在 Space-Track 新版是 100470，两者国际编号都是 26195F，按 NORAD 号去重会变成两颗。

## 源码结构

```
app/src/main/java/com/bg6kyt/atak/sattracker/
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
│   ├── SatStore.java                # 存档读写、副本、导出、清空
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
/sdcard/atak/tools/sattracker/                                   # 共享目录（导出副本 / 本地源文件）
```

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
pwsh -File tools/package-tpp.ps1 -OutZip <输出>\ATAK-SatTracker-1.2.1-5.6.0-source-clean.zip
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

### 1.2.1（当前，versionCode 11201）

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