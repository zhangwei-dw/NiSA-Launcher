package io.github.ybshayu.ns.data;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;

/**
 * 车头航向（度，正北 0、顺时针），供极简页指南针使用。
 *
 * <p>为什么需要它：高德 10001 帧里的 {@code CAR_DIRECTION} 在实际车机/模拟导航里
 * **经常不带**（实测全程为 -1），只靠它指南针会永远指北。这里使用系统
 * {@link LocationManager} 获取 GPS 定位的 bearing。
 *
 * <p>只在 Activity 可见时注册（{@link #start}/{@link #stop}），1 秒一次、不要求位移。
 * 没有 GPS 或没定位时 {@link #bearing()} 返回 -1，调用方回落到高德字段/正北。
 */
public final class Heading implements LocationListener {

    private static volatile float bearing = -1f;
    private static volatile Heading active;
    private final Handler worker;
    private final WeatherProvider weather;
    private LocationManager manager;
    private volatile Location latestFix;

    private Heading(WeatherProvider weather) {
        this.weather = weather;
        // 部分车机上，系统确认定位回调本身就可能阻塞数秒。注册、回调和注销都在后台执行。
        HandlerThread thread = new HandlerThread("NiSA-GPS");
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    public static void start(Context c) {
        if (c == null || active != null) return;
        final Context app = c.getApplicationContext();
        final Heading session = new Heading(DataHub.get(app).weather());
        active = session;
        session.worker.post(new Runnable() {
            @Override public void run() {
                if (active == session) session.register(app);
            }
        });
    }

    private void register(Context app) {
        try {
            manager = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
            if (manager != null) {
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f,
                        this, worker.getLooper());
            }
        } catch (RuntimeException ignored) {
            // 无 GPS 或定位权限时仍可使用高德车位。
            manager = null;
        }
    }

    public static void stop() {
        final Heading session = active;
        active = null;
        if (session == null) return;
        session.worker.post(new Runnable() {
            @Override public void run() {
                try {
                    if (session.manager != null) session.manager.removeUpdates(session);
                } catch (RuntimeException ignored) {
                } finally {
                    session.worker.getLooper().quit();
                }
            }
        });
    }

    @Override public void onLocationChanged(Location fix) {
        if (active != this || fix == null) return;
        if (fix.hasBearing()) bearing = fix.getBearing();
        latestFix = new Location(fix);
        if (weather != null) weather.onPositionAvailable();
    }

    /** 车机的最后位置可能滞后于回调。仅在本次前台会话内短暂复用新位置。 */
    static Location recentGpsFix() {
        Heading session = active;
        if (session == null) return null;
        Location fix = session.latestFix;
        if (fix == null) return null;
        long age = WeatherProvider.locationAgeMs(fix);
        return age >= 0L && age <= 5000L ? fix : null;
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    @Override public void onProviderEnabled(String provider) {
    }

    @Override public void onProviderDisabled(String provider) {
        latestFix = null;
        if (active == this) bearing = -1f;
    }

    /** 最近一次 GPS 航向（度）；未知返回 -1。 */
    public static float bearing() {
        return bearing;
    }
}
