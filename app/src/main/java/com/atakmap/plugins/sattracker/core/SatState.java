package com.atakmap.plugins.sattracker.core;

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
    /** 径向速度：卫星相对观测者远离为正 / 靠近为负（km/s），用于多普勒频移 */
    public double rangeRateKmS;
    /** 是否处于日照区 */
    public boolean sunlit;

    /** 卫星 ECEF 位置（km），画覆盖圈时用 */
    public Vec3 ecef;
    /** 计算时刻 */
    public long timeMs;

    public boolean aboveHorizon() {
        return el > 0.0;
    }

    /** 肉眼可见条件：处于日照、且相对观测者仰角超过 10°。 */
    public boolean isVisibleByEye() {
        return sunlit && el > 10.0;
    }
}