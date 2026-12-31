package com.atakmap.plugins.sattracker.core;

/** 一颗卫星的运行时对象：TLE、传播器、开关、最近一次计算结果。 */
public final class SatEntry {

    public final String name;
    public final int catnum;
    public final Tle tle;
    public final Sgp4 sgp4 = new Sgp4();
    /** TLE 历元儒略日，避免每帧重算 */
    public final double epochJd;

    /** 是否加入监控列表（最多 5 颗；在「全部卫星」页勾选加入，取消则移出） */
    public boolean tracked = false;
    /** 是否在地图上显示（标记/轨迹/覆盖圈）；false 只是隐藏地图元素，仍留在监控列表里 */
    public boolean showOnMap = true;
    /** 是否在地图上画轨迹 */
    public boolean showTrack = true;
    /** 是否在地图上画覆盖圈 */
    public boolean showFootprint = true;

    /** 最近一次计算结果，可能为 null */
    public volatile SatState state;

    public SatEntry(Tle tle) {
        this.tle = tle;
        this.name = tle.name;
        this.catnum = tle.satnum;
        this.epochJd = Astro.tleEpochJd(tle);
        this.sgp4.init(tle);
    }

    public boolean valid() {
        return sgp4.initialized;
    }

    /** 轨道周期（分钟） */
    public double periodMinutes() {
        return tle.periodMinutes();
    }

    public boolean deepSpace() {
        return periodMinutes() > 225.0;
    }

    /** TLE 年龄（天），用于界面上提示精度 */
    public double tleAgeDays(long nowMs) {
        return (Astro.jdFromUnixMs(nowMs) - epochJd);
    }
}