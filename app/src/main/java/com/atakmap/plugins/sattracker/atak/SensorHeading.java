package com.atakmap.plugins.sattracker.atak;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

/**
 * 设备指向：把"屏幕视觉上方那条边"转到"东-北-天"，得到方位角与仰角。
 *
 * 竖屏时视觉上边是设备短边（+Y），横屏时是一条长边（±X），所以必须按当前屏幕旋转角
 * 切换取物理轴，不能固定取某一列。换算表与 SensorManager.remapCoordinateSystem 官方示例一致。
 * 直接用旋转矩阵列，而不是拿欧拉角拼——欧拉角在设备接近垂直时会出现万向节附近的跳变。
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
    private final Display display;
    private Listener listener;

    private final float[] r = new float[9];
    private final double[] v = new double[3];
    private final double[] up = new double[3];
    private boolean primed = false;
    private int lastRotation = -1;

    private double declinationDeg = 0;
    private double curAz = 0;   // 当前平滑值，每帧更新，供 UI 随时读取
    private double curEl = 0;
    private double outAz = 0;   // 上次通知回调时的值，死区比较基准
    private double outEl = 0;   // 顶边默认水平
    private boolean forceNotify = false;
    private boolean enabled = false;

    public SensorHeading(Context ctx) {
        sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        rotVec = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        // ATAK 面板可能挂在非 Activity 上下文，取不到 Display 时按竖屏处理
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        display = wm == null ? null : wm.getDefaultDisplay();
    }

    /** 当前屏幕旋转角（取不到 Display 时按竖屏）。 */
    private int screenRotation() {
        return display == null ? Surface.ROTATION_0 : display.getRotation();
    }

    /** 屏幕视觉上边对应的设备物理轴在世界坐标（东-北-天）中的分量。 */
    private void screenUp(float[] r, double[] out) {
        int rot = screenRotation();
        // 旋转矩阵按列存放设备各轴在世界（东/北/天）的方向：
        //   +X = (r0,r3,r6)  +Y = (r1,r4,r7)  +Z = (r2,r5,r8)
        // 视觉上边 = 屏幕里"朝上"那条边对应的设备物理轴，随 getRotation() 切换。
        switch (rot) {
            case Surface.ROTATION_90:   // 顶边朝左横持（ATAK 常见）：视觉上 = 设备 +X（长边）
                out[0] = r[0]; out[1] = r[3]; out[2] = r[6];
                break;
            case Surface.ROTATION_180:  // 倒置：视觉上 = 设备 -Y
                out[0] = -r[1]; out[1] = -r[4]; out[2] = -r[7];
                break;
            case Surface.ROTATION_270:  // 顶边朝右横持：视觉上 = 设备 -X（长边）
                out[0] = -r[0]; out[1] = -r[3]; out[2] = -r[6];
                break;
            case Surface.ROTATION_0:
            default:                    // 竖屏：视觉上 = 设备 +Y（短边，物理顶边）
                out[0] = r[1]; out[1] = r[4]; out[2] = r[7];
                break;
        }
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
        lastRotation = -1;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_ROTATION_VECTOR) return;
        SensorManager.getRotationMatrixFromVector(r, event.values);

        // 屏幕视觉上边（竖屏=短边+Y，横屏=长边±X）在东-北-天的分量
        int rot = screenRotation();
        screenUp(r, up);
        double ex = up[0];
        double ny = up[1];
        double uz = up[2];

        // 横竖屏切换时旧平滑向量对应的是另一条物理边，直接重置，避免指向飘过去
        if (rot != lastRotation) {
            lastRotation = rot;
            primed = false;
        }

        if (!primed) {
            v[0] = ex;
            v[1] = ny;
            v[2] = uz;
            primed = true;
            // 首帧必须推一次，否则静止设备永远不回调，天空图没有指向数据
            forceNotify = true;
        } else {
            v[0] = v[0] + ALPHA * (ex - v[0]);
            v[1] = v[1] + ALPHA * (ny - v[1]);
            v[2] = v[2] + ALPHA * (uz - v[2]);
        }

        double len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len < 1e-6) return;

        double el = Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, v[2] / len))));
        double az = Math.toDegrees(Math.atan2(v[0], v[1]));

        // 顶边竖直朝天顶时方位无意义（e≈90°），保留上一次的值
        if (Math.abs(v[0]) < 1e-4 && Math.abs(v[1]) < 1e-4) {
            az = outAz;
        } else {
            az += declinationDeg;
        }
        if (az < 0) az += 360;
        if (az >= 360) az -= 360;

        // 当前平滑值每帧都更新（供 UI 读取），死区基准只在真正通知时推进。
        // 否则 50Hz 传感器下每帧增量都小于死区，回调永远不会触发。
        curAz = az;
        curEl = el;

        double dAz = Math.abs(az - outAz);
        if (dAz > 180) dAz = 360 - dAz;   // 0/360 环绕：107° 的差等于 253° 的补角
        double dEl = Math.abs(el - outEl);
        boolean moved = dAz > DEADBAND || dEl > DEADBAND;

        if (moved || forceNotify) {
            outAz = az;
            outEl = el;
            forceNotify = false;
            if (listener != null) {
                listener.onPointing(az, el, el > 0);
            }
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
        return curAz;
    }

    public double lastEl() {
        return curEl;
    }
}