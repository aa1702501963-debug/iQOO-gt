package com.iqoogt.app.ui;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * 玻璃反射的环境光。
 *
 * 液态玻璃的「真实反射」靠两件事：一是材质本身的高光位置会跟着手机倾斜变化，
 * 二是整屏的光源方向一致。这里用重力传感器算出手机相对水平的倾角，
 * 归一化成 -1..1 的两个值，所有玻璃控件共用同一份光源，
 * 所以倾斜手机时所有卡片的高光会朝同一个方向滑，像同一块玻璃对着同一盏灯。
 *
 * 省电：只在界面可见时监听；倾角变化小于阈值不通知重绘；
 * 没有重力传感器的机型直接停在正上方光源，不做任何事。
 */
public final class GlassEnv implements SensorEventListener {

    private static GlassEnv sInstance;

    private final List<WeakReference<Runnable>> listeners = new ArrayList<>();
    private SensorManager sm;
    private Sensor gravity;
    private boolean listening;

    /** 光源方向：-1..1，0 表示正上方 */
    private volatile float tiltX = 0f;
    private volatile float tiltY = -0.35f;

    private float rawX, rawY;
    private long lastNotify;
    private volatile boolean enabled = true;

    private GlassEnv() {}

    public static synchronized GlassEnv get() {
        if (sInstance == null) sInstance = new GlassEnv();
        return sInstance;
    }

    /** 关掉光效：停掉传感器，高光回到固定位置 */
    public void setEnabled(boolean on) {
        enabled = on;
        if (!on) {
            tiltX = 0f;
            tiltY = -0.35f;
            stop();
            notifyListeners();
        }
    }

    public boolean isEnabled() { return enabled; }

    public float tiltX() { return tiltX; }
    public float tiltY() { return tiltY; }

    /** 0..1，倾斜越厉害高光越亮（正对光源时最亮） */
    public float energy() {
        float m = (float) Math.sqrt(tiltX * tiltX + tiltY * tiltY);
        return Math.min(1f, m);
    }

    /** 注册「光源变了就重绘」的回调，返回一个可长期持有的 Runnable（重复注册会去重） */
    public void addListener(Runnable r) {
        if (r == null) return;
        for (WeakReference<Runnable> w : listeners) {
            Runnable o = w.get();
            if (o == null || o == r) return;
        }
        listeners.add(new WeakReference<>(r));
    }

    public void start(Context c) {
        if (listening || !enabled) return;
        try {
            if (sm == null) {
                sm = (SensorManager) c.getApplicationContext()
                        .getSystemService(Context.SENSOR_SERVICE);
                if (sm != null) gravity = sm.getDefaultSensor(Sensor.TYPE_GRAVITY);
                if (gravity == null) gravity = sm == null ? null
                        : sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
            if (sm != null && gravity != null) {
                sm.registerListener(this, gravity, SensorManager.SENSOR_DELAY_UI);
                listening = true;
            }
        } catch (Throwable ignored) { }
    }

    public void stop() {
        if (!listening) return;
        try {
            if (sm != null) sm.unregisterListener(this);
        } catch (Throwable ignored) { }
        listening = false;
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e == null || e.values == null || e.values.length < 3) return;
        float gx = e.values[0], gy = e.values[1], gz = e.values[2];
        // 平放时 gz≈9.8、gx/gy≈0；竖持时 gy≈9.8。以「屏幕法线方向」换算成光源偏移，
        // 竖着拿手机左右晃 → 高光左右滑；前后晃 → 高光上下滑。
        float nx = gx / 9.8f;
        float ny = -gy / 9.8f;
        // 竖持时 gy 很大会把 ny 顶到 -1，压缩成轻微偏移，避免高光甩到屏幕外
        float x = clamp(nx * 1.25f);
        float y = clamp(ny * 0.45f - 0.35f);
        rawX = rawX + (x - rawX) * 0.35f;   // 低通，手抖不至于让高光乱跳
        rawY = rawY + (y - rawY) * 0.35f;

        long now = System.currentTimeMillis();
        if (Math.abs(rawX - tiltX) < 0.012f && Math.abs(rawY - tiltY) < 0.012f) return;
        if (now - lastNotify < 48) return;
        lastNotify = now;
        tiltX = rawX;
        tiltY = rawY;
        notifyListeners();
    }

    private void notifyListeners() {
        for (int i = listeners.size() - 1; i >= 0; i--) {
            Runnable r = listeners.get(i).get();
            if (r == null) {
                listeners.remove(i);
                continue;
            }
            try {
                r.run();
            } catch (Throwable ignored) { }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    private static float clamp(float v) {
        return v < -1f ? -1f : (v > 1f ? 1f : v);
    }
}
