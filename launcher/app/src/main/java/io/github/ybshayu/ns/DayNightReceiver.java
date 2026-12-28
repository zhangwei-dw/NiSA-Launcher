package io.github.ybshayu.ns;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Receives the HSAE day/night mode broadcast.
 *
 * Recovered from autosdk VehicleConst.Ill (0911 - the extra name was wrong
 * before, so this never fired):
 *   action: com.hsae.auto.ACTION_DAY_NIGHT_MODE
 *   extra : com.hsae.auto.EXTRA_BE_AT_NIGHT (boolean)
 *   extra : com.hsae.auto.EXTRA_BRIGHTNESS_VALUE (int, backlight)
 */
public class DayNightReceiver extends BroadcastReceiver {

    private static final String TAG = "DayNightReceiver";
    private static final String ACTION = "com.hsae.auto.ACTION_DAY_NIGHT_MODE";
    private static final String EXTRA_AT_NIGHT = "com.hsae.auto.EXTRA_BE_AT_NIGHT";
    private static final String EXTRA_BRIGHTNESS = "com.hsae.auto.EXTRA_BRIGHTNESS_VALUE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;

        String action = intent.getAction();
        if (!ACTION.equals(action)) return;

        // canonical boolean extra
        Boolean isNight = null;
        try {
            Object value = intent.hasExtra(EXTRA_AT_NIGHT) ? intent.getExtras().get(EXTRA_AT_NIGHT) : null;
            if (value instanceof Boolean) isNight = (Boolean) value;
            if (value instanceof Integer) isNight = ((Integer) value).intValue() == 1;
        } catch (Throwable ignored) {
        }
        // fallbacks: older builds may use an int enum or a plain name
        if (isNight == null) {
            try {
                if (intent.hasExtra("day_night_mode")) {
                    Object v = intent.getExtras().get("day_night_mode");
                    if (v instanceof Integer) {
                        isNight = ((Integer) v).intValue() == 1;
                    } else if (v instanceof Boolean) {
                        isNight = (Boolean) v;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // backlight brightness hint: 0-ish at night
        if (isNight == null) {
            try {
                if (intent.hasExtra(EXTRA_BRIGHTNESS)) {
                    int b = intent.getIntExtra(EXTRA_BRIGHTNESS, -1);
                    if (b >= 0) isNight = b <= 5;
                }
            } catch (Throwable ignored) {
            }
        }
        if (isNight == null) {
            io.github.ybshayu.ns.diag.FlightLog.get(context).log("DN", "昼夜广播缺少有效值，忽略");
            return;
        }

        Log.i(TAG, "Day/Night mode changed: " + (isNight ? "NIGHT" : "DAY"));
        io.github.ybshayu.ns.diag.FlightLog.get(context).log(
                "DN", "昼夜广播 → " + (isNight ? "夜间" : "日间"));
        ThemeState.setNight(isNight);
        io.github.ybshayu.ns.data.DataHub.get(context)
                .bridgeDayNightToAmap(isNight, "昼夜广播");
    }
}
