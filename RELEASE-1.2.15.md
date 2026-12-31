# 发行说明 — ATAK 卫星追踪插件 1.2.15

- 版本：1.2.15（versionCode 11215）
- 兼容：ATAK-CIV 5.6.0（minSdk 21 / targetSdk 34 / compileSdk 36）
- 包名：`com.atakmap.plugins.sattracker`
- TPP 源码包：`release/1.2.15/ATAK-SatTracker-1.2.15-5.6.0-source-clean.zip`
- 配套：APRS-IS Feed 1.5.4（`SAT_DOPPLER` 事件新增电台卫星屏字段，APRS 插件需同步升级）

## 本版主题

守候期每秒的 `SAT_DOPPLER` 事件补充电台卫星屏所需字段，配合 APRS-IS Feed 1.5.4 的命令 77，把目标卫星的方位、仰角、斜距、轨道高度和下次 AOS 倒计时同步到 N76 电台的卫星屏左列；右列由电台自身传感器计算天线对准偏差。不加独立开关，激活卫星模式即自动下发。

## 改动

- `SatGuardBroadcaster` 新增事件字段（随 `SAT_DOPPLER` 每秒下发）：
  - `azDeg` 目标方位角；
  - `elDeg` 目标仰角（原先只在 `ENTER` 携带，现随 DOPPLER 每秒刷新）；
  - `rangeKm` 斜距；
  - `satAltKm` 卫星轨道高度；
  - `nextAosSec` 下次 AOS 倒计时秒数。
- 下次 AOS 倒计时：当前位于覆盖区内（el > 0°）时为 0；地平线下由 `SatLab.passes()`（`PassPredictor`，最多向后 12 小时）预测下一次升起时刻，结果缓存并最多每 60 秒重扫一次，上限 65535 秒。
- `DOPPLER` 日志行同步补充 `az / el / range / alt / aosSec` 便于实测比对。
- 仅扩展事件字段与日志，守候激活/退出判定、Doppler 计算、按钮与界面行为均未改动。

## 验证

- 编译：`assembleCivDebug --offline` BUILD SUCCESSFUL。
- 实机：1.2.15 + APRS 1.5.4 装机重启后激活卫星模式，N76 电台卫星屏已显示卫星名与方位/仰角/距离/轨道高度/倒计时（用户实测确认「电台侧显示出来了」）。
- 重启后无自动 ENTER；TLE 409 / 频率档 278 加载正常。

## 安装与签名

- 提交流程：本仓库源码 + 本 zip 推入 TPP 源码仓触发云编译 → 拿回 APK 用 `tools/sign-release.ps1` 以发行密钥重签 → 上传 APK 走白名单审核。
- 发行密钥（`release-keystore.jks`）与 `keystore.properties` 不入库，本包亦不含。
- 配套 APRS-IS Feed 1.5.4 TPP 源码包：`APRS-IS-Feed-1.5.4-Feed-5.6.0-source-clean.zip`（同批申请发行签名）。
