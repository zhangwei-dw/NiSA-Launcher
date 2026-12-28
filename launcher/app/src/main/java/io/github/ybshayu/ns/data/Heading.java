package io.github.ybshayu.ns.data;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

/**
 * 车头航向（度，正北 0、顺时针）与 GPS 位置桥。
 *
 * <p>为什么需要它：高德 10001 帧里的 {@code CAR_DIRECTION} 在实际车机/模拟导航里
 * **经常不带**（实测全程为 -1），只靠它指南针会永远指北。这里使用系统
 * {@link LocationManager} 获取 GPS 定位的 bearing。
 *
 * <p>只在 Activity 可见时注册（{@link #start}/{@link #stop}），1 秒一次、不要求位移。
 * 没有 GPS 或没定位时 {@link #bearing()} 返回 -1，调用方回落到高德字段/正北。
 *
 * <p>v1.1.4（性能）：导航中且高德已提供新鲜车位时，**停用桌面 GPS**，坐标与航向
 * 直接使用高德的 CAR_LATITUDE/CAR_LONGITUDE 与 CAR_DIRECTION（{@code hub.carPos}
 * 已由 WeatherProvider 优先消费），避免与高德导航争抢 GPS 硬件；导航结束或高德
 * 位置超过 30 秒未更新时自动恢复 GPS（天气定位兜底）。
 */
public final class Heading implements LocationListener {

    /** 高德位置视为“新鲜”的窗口：超过则恢复 GPS 兜底。 */
    private static final long AMAP_POS_FRESH_MS = 30000L;
    /** 导航状态巡检周期（导航可能在桌面不可见时切换，只在可见会话内轮询）。 */
    private static final long MODE_CHECK_MS = 3000L;

    private static volatile float bearing = -1f;
    private static volatile Heading active;
    private final Handler worker;
    private final WeatherProvider weather;
    private final DataHub hub;
    private LocationManager manager;
    private volatile Location latestFix;
    /** 当前是否登记了 GPS 监听（仅 worker 线程访问）。 */
    private boolean gpsRegistered;
    /** true = 导航中且高德位置新鲜，已停用桌面 GPS（跨线程读）。 */
    private volatile boolean gpsSuspended;

    private final DataHub.NavListener navWatcher = new DataHub.NavListener() {
        @Override
        public void onNav() {
            worker.post(new Runnable() {
                @Override
                public void run() {
                    if (active == Heading.this) applyNavMode();
                }
            });
        }
    };

    private final Runnable stateCheck = new Runnable() {
        @Override
        public void run() {
            if (active != Heading.this) return;
            applyNavMode();
            worker.postDelayed(this, MODE_CHECK_MS);
        }
    };

    private Heading(DataHub hub) {
        this.hub = hub;
        this.weather = hub == null ? null : hub.weather();
        // 部分车机上，系统确认定位回调本身就可能阻塞数秒。注册、回调和注销都在后台执行。
        HandlerThread thread = new HandlerThread("NiSA-GPS");
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    public static void start(Context c) {
        if (c == null || active != null) return;
        final Context app = c.getApplicationContext();
        final Heading session = new Heading(DataHub.get(app));
        active = session;
        session.worker.post(new Runnable() {
            @Override
            public void run() {
                if (active == session) session.register(app);
            }
        });
    }

    private void register(Context app) {
        try {
            manager = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
        } catch (RuntimeException ignored) {
            manager = null;
        }
        if (hub != null) hub.addNavListener(navWatcher);
        applyNavMode();
        worker.postDelayed(stateCheck, MODE_CHECK_MS);
    }

    /** 导航中且高德车位新鲜 → 停掉 GPS 用高德坐标/方向；否则保持 / 恢复 GPS。 */
    private void applyNavMode() {
        boolean useAmap = false;
        if (hub != null && hub.navigating()) {
            DataHub.CarPos p = hub.carPos;
            synchronized (p) {
                long age = SystemClock.elapsedRealtime() - p.updatedMs;
                useAmap = p.valid() && age >= 0 && age <= AMAP_POS_FRESH_MS;
            }
        }
        gpsSuspended = useAmap;
        if (manager == null) return;
        if (useAmap) {
            stopGps();
        } else {
            startGps();
        }
    }

    private void startGps() {
        if (manager == null || gpsRegistered) return;
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f,
                    this, worker.getLooper());
            gpsRegistered = true;
        } catch (RuntimeException ignored) {
            // 无 GPS 或定位权限时仍可使用高德车位。
            manager = null;
        }
    }

    private void stopGps() {
        if (manager != null && gpsRegistered) {
            try {
                manager.removeUpdates(this);
            } catch (RuntimeException ignored) {
            }
        }
        gpsRegistered = false;
        latestFix = null;   // 停用期间让天气定位直接走高德 carPos
    }

    public static void stop() {
        final Heading session = active;
        active = null;
        if (session == null) return;
        session.worker.post(new Runnable() {
            @Override
            public void run() {
                session.worker.removeCallbacks(session.stateCheck);
                if (session.hub != null) session.hub.removeNavListener(session.navWatcher);
                try {
                    if (session.manager != null) session.manager.removeUpdates(session);
                } catch (RuntimeException ignored) {
                } finally {
                    session.gpsRegistered = false;
                    session.worker.getLooper().quit();
                }
            }
        });
    }

    @Override public void onLocationChanged(Location fix) {
        if (active != this || fix == null || gpsSuspended) return;
        if (fix.hasBearing()) bearing = fix.getBearing();
        latestFix = new Location(fix);
        if (weather != null) weather.onPositionAvailable();
    }

    /** 车机的最后位置可能滞后于回调。仅在本次前台会话内短暂复用新位置。 */
    static Location recentGpsFix() {
        Heading session = active;
        if (session == null || session.gpsSuspended) return null;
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

    /**
     * 最近一次 GPS 航向（度）；未知返回 -1。
     * 导航中 GPS 已停用时，直接取高德 10001 的 CAR_DIRECTION（同一份导航数据，不再唤醒 GPS）。
     */
    public static float bearing() {
        Heading session = active;
        if (session != null && session.gpsSuspended) {
            DataHub hub = session.hub;
            if (hub != null && hub.guide.fresh()) {
                int dir = hub.guide.direction;
                if (dir >= 0 && dir <= 360) return dir;
            }
            return -1f;
        }
        return bearing;
    }
}
