package io.github.ybshayu.ns;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import io.github.ybshayu.ns.diag.FlightLog;

/**
 * Receives HSAE ACC state broadcast.
 *
 * Per protocol manual section 6:
 * - Action: com.hsae.auto.ACTION_ACC_STATE
 * - ACC ON = ignition on (car electronics active)
 * - ACC OFF = ignition off (car electronics shutting down)
 *
 * The launcher uses this to:
 * - Update the ACC pill in status bar
 * - Pause/resume car data polling
 * - Future: manage wake-up recording window
 */
public class AccStateReceiver extends BroadcastReceiver {

    private static final String TAG = "AccStateReceiver";
    private static final String ACTION = "com.hsae.auto.ACTION_ACC_STATE";
    /* P0-6：此 receiver 是 exported 且无权限保护，任意应用可反复伪造 ACC_STATE；
     * 原实现在主线程 logSync → 同步 flush + U 盘全量镜像，构成阻塞主线程的 DoS。
     * 这里对同状态短时重复广播去抖，并把落盘改为后台异步入队。 */
    private static final long MIN_INTERVAL_MS = 3000;
    private static volatile boolean sLastAcc = true;
    private static volatile long sLastAt;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;

        String action = intent.getAction();
        if (!ACTION.equals(action)) return;

        boolean accOn = intent.getBooleanExtra("acc_state", false);
        // Some systems use int
        if (!accOn) {
            int state = intent.getIntExtra("acc_state", -1);
            if (state == 1) accOn = true;
        }

        long now = android.os.SystemClock.elapsedRealtime();
        if (sLastAt != 0 && accOn == sLastAcc && now - sLastAt < MIN_INTERVAL_MS) return;
        sLastAcc = accOn;
        sLastAt = now;

        Log.i(TAG, "ACC state: " + (accOn ? "ON" : "OFF"));
        // v3.3.2: ACC OFF means power is about to be cut - flush promptly.
        // P0-6: 改为后台线程落盘（flushAsync），不再阻塞主线程；状态变化仍需写日志。
        try {
            FlightLog fl = FlightLog.get(context);
            if (accOn) {
                fl.log("ACC", "ACC ON 点火");
            } else {
                fl.log("ACC", "ACC OFF 熄火");
                fl.flushAsync();
            }
        } catch (Throwable ignored) {
        }
        // M2: DataHub will subscribe to ACC state to pause/resume car data polling.
    }
}
