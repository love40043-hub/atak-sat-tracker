package com.atakmap.plugins.sattracker.core;

/**
 * 地图底色对应的配色。
 *
 * 深色底图用亮青，浅色底图用深青，保证轨迹和覆盖圈在两种底图上都看得清。
 * 覆盖圈填充一律低透明度，避免糊住地形。
 */
public final class SatPalette {

    public final int trackPast;     // 已过轨迹
    public final int trackFuture;   // 未来轨迹（虚线）
    public final int footOuter;     // 0° 仰角覆盖圈
    public final int footInner;     // 10° 仰角覆盖圈
    public final int footFill;      // 覆盖圈填充
    public final int marker;        // 卫星图标着色（仍为青色，不跟轨迹变红）

    private SatPalette(int past, int future, int outer, int inner, int fill, int marker) {
        this.trackPast = past;
        this.trackFuture = future;
        this.footOuter = outer;
        this.footInner = inner;
        this.footFill = fill;
        this.marker = marker;
    }

    /** 深色底图：轨迹大红色 #E01A1A，覆盖圈仍亮青 #25D9D9 */
    public static final SatPalette DARK = new SatPalette(
            0xFFE01A1A, 0xFFE01A1A, 0x9925D9D9, 0xCC25D9D9, 0x1825D9D9, 0xFF25D9D9);

    /** 浅色底图：轨迹仍用大红色，覆盖圈换深青 #00695C */
    public static final SatPalette LIGHT = new SatPalette(
            0xFFD01414, 0xFFD01414, 0x99007A6E, 0xCC00695C, 0x1A00695C, 0xFF007A6E);

    public static SatPalette of(boolean lightMap) {
        return lightMap ? LIGHT : DARK;
    }
}