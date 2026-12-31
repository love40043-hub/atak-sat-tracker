# 发行说明 — ATAK 卫星追踪插件 1.2.9

- 版本：1.2.9（versionCode 11209）
- 兼容：ATAK-CIV 5.6.0（minSdk 21 / targetSdk 34 / compileSdk 36）
- 包名：`com.atakmap.plugins.sattracker`
- TPP 源码包：`release/1.2.9/ATAK-SatTracker-1.2.9-5.6.0-source-clean.zip`

## 本版主题

补齐与 APRS-IS-feed 插件的过境联动事件桥，并修复「无定位时地图不显示卫星」。

## 改动

### 1. 卫星 ↔ APRS 联动（阶段一事件桥）

- 触发口径从固定 10° 改为**覆盖进入**：仰角上穿 0° 触发 ENTER，下穿 −1.5° 触发 EXIT，各 3 秒防抖。
- 过境唯一键 `catnum@真实AOS`，同一次过境只触发一次；守候期锁定目标，不因面板焦点或后台首颗 tracked 星变化误发 EXIT。
- 通过进程内 `AtakBroadcast` 向 APRS 插件广播：
  - `com.atakmap.plugins.sattracker.ENTER_SAT_GUARD_PREP` —— 带卫星名、AOS、仰角与频率档 `profileJson`。
  - `com.atakmap.plugins.sattracker.SAT_DOPPLER` —— 每秒一帧，RX = 下行×(1−vr/c)、TX = 上行×(1+vr/c)，c=299792.458 km/s，vr 为视线径向速度（正=远离）。
  - `com.atakmap.plugins.sattracker.EXIT_SAT_GUARD` —— 带 reason=`coverage_lost` / `disabled`。
- 频率数据来源 `assets/sat_freqs.json`（58 星 / 139 档，SatNOGS DB，CC BY-SA 4.0）。
- 卫星侧新增「APRS 连通」开关（默认关）。开关读写统一用 ATAK 宿主 MapView Context：插件私有 Context 与主进程 uid 隔离，`shared_prefs` 存不住。

### 2. 无定位时星下点照常显示

- `SatLab.compute()` 拆成两层：星下点/高度/速度/日照/ECEF 只靠 TLE 任何时候都计算；站心量（方位/仰角/斜距/视线速度）仅在有观测点时计算，否则置 NaN（不能用 0，否则误判仰角 0°）。
- 新增 `SatLab.clearObserver()`；后台 ticker 与前台同步在 fix==null 时清观测点但继续 compute + 刷新地图。
- UI NaN 保护：天空图跳过非有限 el/az；状态栏显示「未定位·仅显示星下点」；列表显示「—」；地图层格式化对 NaN 返回空串。
- 联动侧 `isCovered()` 已用 `Double.isFinite(el)`，NaN 自动跳过，不误触发。

## 验证

- 编译：`assembleCivDebug -PlocalDev=true` BUILD SUCCESSFUL。
- 装机：ISS（catnum 25544）多次过境 ENTER / DOPPLER / EXIT 链路零丢失，无重复 ENTER、无 target_changed、无看门狗超时。
- 无定位场景：`diag observer=N tracked=2 subpoint=2 station=0` 连续多次，星下点 2 颗全有效、无联动误触发。
- Doppler 算法与 HTCommander（satellite_observer / Vallado SGP4）逐项对比：频率公式、光速常数、vr 符号、ECEF 速度投影含 ω×r 修正均一致，计算值吻合到 Hz 级。

## 已知限制

- SGP4 仅适用于 LEO（周期 > 225 分钟的深空星位置不可信）；星历历元越旧误差越大。
- 过境预报不考虑地形与建筑物遮挡。
- 当前 APK 使用 ATAK SDK demo 证书，仅供开发测试。
