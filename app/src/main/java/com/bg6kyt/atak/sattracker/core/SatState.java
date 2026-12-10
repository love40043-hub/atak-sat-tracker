package com.bg6kyt.atak.sattracker.core;

/** 某时刻一颗卫星的计算结果，UI 与地图层都只读这个对象。 */
public final class SatState {

    /** 星下点纬度（度） */
    public double lat;
    /** 星下点经度（度） */
    public double lon;
    /** 卫星高度（km） */
    public double altKm;

    /** 站心方位角 0-360（度） */
    public double az;
    /** 站心仰角 -90~90（度） */
    public double el;
    /** 斜距（km） */
    public double rangeKm;

    /** 惯性速度（km/s） */
    public double speedKmS;
    /** 是否处于日照区 */
    public boolean sunlit;

    /** 卫星 ECEF 位置（km），画覆盖圈时用 */
    public Vec3 ecef;
    /** 计算时刻 */
    public long timeMs;

    public boolean aboveHorizon() {
        return el > 0.0;
    }

    /** 轨道周期（分钟）超过 225 视为深空，SGP4 精度不足。 */
    public boolean isVisibleByEye() {
        return sunlit && el > 10.0;
    }
}