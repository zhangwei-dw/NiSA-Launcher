package io.github.ybshayu.ns.data;

import android.os.Handler;
import android.os.SystemClock;

import io.github.ybshayu.ns.binder.DiagnoseClient;

/**
 * Vehicle-signals bridge over IBINDER_DIAGNOSE (v2.4.0).
 *
 * This is the only channel on this car that actually carries doors, lights
 * and the parking brake: the vehicle callback stream only pushes
 * speed(21)+park(27) and its door callback(26) never fires (0910-0912 logs).
 * Polled every 2 s AND pushed on change (callback code 18).
 *
 * <p>v2.5.2：胎压（原 4 个 int）按用户要求从桌面移除 —— 帧里照旧读掉但不保存，
 * 也不要再往 DataHub 里写。
 */
public final class DiagnoseProvider {

    private static final long POLL_MS = 2000;

    private final DataHub hub;
    private final Handler main;
    /** P0-5：轮询与 Binder 取数放后台线程，主线程不再每 2 秒做同步 Binder 调用。 */
    private final Handler bg;
    private volatile DiagnoseClient client;
    private volatile boolean registered;
    private volatile boolean pollWarned;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            pollOnce();
            bg.postDelayed(this, POLL_MS);
        }
    };

    public DiagnoseProvider(DataHub hub, Handler main) {
        this(hub, main, main);
    }

    public DiagnoseProvider(DataHub hub, Handler main, Handler bg) {
        this.hub = hub;
        this.main = main;
        this.bg = bg == null ? main : bg;
    }

    public void start() {
        bg.post(new Runnable() {
            @Override
            public void run() {
                connect();
            }
        });
    }

    private void connect() {
        try {
            client = DiagnoseClient.connect(new DiagnoseClient.Listener() {
                @Override
                public void onSignals(DiagnoseClient.Signals s) {
                    apply(s, "push");
                }

                @Override
                public void onDiagKey(int hmiKeyCode, boolean down) {
                    /* v2.5.7：方控取消 —— 只留日志，不再分发给桌面。
                     * 这个回调必须保留（接口要求），但它只是回调，不影响诊断帧解析。 */
                    hub.fl().log("KEYRAW", "[DIAG] code=" + hmiKeyCode
                            + " " + (down ? "down" : "up") + " (方控已停用)");
                }
            });
        } catch (Throwable t) {
            client = null;
        }
        if (client == null) {
            hub.car.diagOnline = false;
            hub.fl().log("DIAG", "IBINDER_DIAGNOSE 不可用");
            return;
        }
        registered = client.register();
        hub.car.diagOnline = true;
        hub.fl().log("DIAG", "注册=" + registered);
        pollOnce();
        bg.postDelayed(poll, POLL_MS);
    }

    private void pollOnce() {
        if (client == null) return;
        try {
            DiagnoseClient.Signals s = client.getVehicleSignals();
            if (s != null) {
                apply(s, "poll");
            } else if (!pollWarned) {
                pollWarned = true;
                hub.fl().log("DIAG", "getVehicleSignals 返回 null");
            }
        } catch (Throwable ignored) {
        }
    }

    private long lastRawLog;

    private int lastIllLog = Integer.MIN_VALUE;

    private void apply(DiagnoseClient.Signals s, String via) {
        DataHub.Car c = hub.car;
        boolean changed;
        synchronized (c) {
            changed = c.lights != s.lights
                    || c.diagDoors[0] != s.flDoor || c.diagDoors[1] != s.frDoor
                    || c.diagDoors[2] != s.rlDoor || c.diagDoors[3] != s.rrDoor
                    || c.diagDoors[4] != s.backDoor
                    || (s.pkb >= 0 && c.parkState != s.pkb)
                    || (s.acc >= 0 && c.acc != (s.acc != 0))
                    || (c.doorsKnown != (s.flDoor > -1));
            c.lights = s.lights;
            c.diagDoors[0] = s.flDoor;
            c.diagDoors[1] = s.frDoor;
            c.diagDoors[2] = s.rlDoor;
            c.diagDoors[3] = s.rrDoor;
            c.diagDoors[4] = s.backDoor;
            if (s.pkb >= 0) c.parkState = s.pkb;
            if (s.acc >= 0) c.acc = s.acc != 0;
            c.doorsKnown = s.flDoor > -1;
            if (s.speed >= 0 && SystemClock.elapsedRealtime() - c.updatedMs > 5000) {
                // speed from here only as a fallback when CB_SPEED is silent
                if (c.speed != s.speed) {
                    c.speed = s.speed;
                    changed = true;
                }
            }
            c.updatedMs = SystemClock.elapsedRealtime();
        }
        // v3.2.1: raw lights bitmask (bit mapping TBD by B2 vs real headlights)
        if (s.lights != lastIllLog) {
            lastIllLog = s.lights;
            hub.fl().log("ILL", "诊断灯光 lights=" + s.lights
                    + " (0b" + Integer.toBinaryString(s.lights & 0xFF) + ")"
                    + " via=" + via);
            // v3.3.2: this byte is what the car itself uses for day/night
            hub.onLightChanged();
        }
        if (changed) {
            hub.fl().log("DIAG", "信号变化(" + via + ") " + s);
        } else {
            long now = SystemClock.elapsedRealtime();
            if (now - lastRawLog > 30000) {
                lastRawLog = now;
                hub.fl().log("DIAG", "原帧采样 " + s);
            }
        }
        /* P0-5：仅在字段真的变化时通知 UI（原实现每 2 秒无条件 notifyCarPublic）。 */
        if (changed) hub.notifyCarPublic();
    }

    /** v2.1.5：看门狗/自检页用——是否持有连接。 */
    public boolean isBound() {
        return client != null;
    }

    public void stop() {
        bg.removeCallbacks(poll);
        if (client != null && registered) {
            try {
                client.unregister();
            } catch (Throwable ignored) {
            }
        }
        client = null;
        registered = false;
    }
}
