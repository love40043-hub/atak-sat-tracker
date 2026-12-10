package com.bg6kyt.atak.sattracker.atak;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * 设备指向：把屏幕法线（设备坐标 +Z）转到"东-北-天"，得到方位角与仰角。
 *
 * 直接用旋转矩阵的第三列，而不是拿欧拉角拼——欧拉角在设备接近垂直时会出现万向节附近的跳变。
 * 平滑也是对向量做，不对角度做，顺手避开 0/360 环绕问题。
 */
public class SensorHeading implements SensorEventListener {

    public interface Listener {
        void onPointing(double azDeg, double elDeg, boolean valid);
    }

    private static final double ALPHA = 0.15;   // 低通系数
    private static final double DEADBAND = 0.3; // 度

    private final SensorManager sm;
    private final Sensor rotVec;
    private Listener listener;

    private final float[] r = new float[9];
    private final double[] v = new double[3];
    private boolean primed = false;

    private double declinationDeg = 0;
    private double outAz = 0;
    private double outEl = 90;
    private boolean enabled = false;

    public SensorHeading(Context ctx) {
        sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        rotVec = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
    }

    public boolean available() {
        return rotVec != null;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** 磁偏角（度，东正西负），由调用方按当前经纬度用 GeomagneticField 算好传进来。 */
    public void setDeclination(double deg) {
        this.declinationDeg = deg;
    }

    public void start() {
        if (sm == null || rotVec == null || enabled) return;
        enabled = true;
        sm.registerListener(this, rotVec, SensorManager.SENSOR_DELAY_GAME);
    }

    public void stop() {
        if (sm == null || !enabled) return;
        enabled = false;
        sm.unregisterListener(this);
        primed = false;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_ROTATION_VECTOR) return;
        SensorManager.getRotationMatrixFromVector(r, event.values);

        // 设备 +Z（屏幕法线）在东-北-天坐标下的分量
        double ex = r[2];
        double ny = r[5];
        double uz = r[8];

        if (!primed) {
            v[0] = ex;
            v[1] = ny;
            v[2] = uz;
            primed = true;
        } else {
            v[0] = v[0] + ALPHA * (ex - v[0]);
            v[1] = v[1] + ALPHA * (ny - v[1]);
            v[2] = v[2] + ALPHA * (uz - v[2]);
        }

        double len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len < 1e-6) return;

        double el = Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, v[2] / len))));
        double az = Math.toDegrees(Math.atan2(v[0], v[1]));

        // 平放时方位无意义，保留上一次的值
        if (Math.abs(v[0]) < 1e-4 && Math.abs(v[1]) < 1e-4) {
            az = outAz;
        } else {
            az += declinationDeg;
        }
        if (az < 0) az += 360;
        if (az >= 360) az -= 360;

        boolean moved = Math.abs(az - outAz) > DEADBAND
                || Math.abs(el - outEl) > DEADBAND
                || (360 - Math.abs(az - outAz)) > 360 - DEADBAND;

        outAz = az;
        outEl = el;

        if (moved && listener != null) {
            listener.onPointing(az, el, el > 0);
        }
        if (listener != null && !moved) {
            // 保持数值刷新但不算"移动"，UI 侧按需要决定是否重绘
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // 磁力计精度下降（靠近金属）时，由 UI 读 getAccuracy 给出校准提示
    }

    public int accuracy() {
        // 简化：借用注册后的最后一次精度，实际使用时可在 onAccuracyChanged 里记录
        return SensorManager.SENSOR_STATUS_ACCURACY_HIGH;
    }

    public double lastAz() {
        return outAz;
    }

    public double lastEl() {
        return outEl;
    }
}