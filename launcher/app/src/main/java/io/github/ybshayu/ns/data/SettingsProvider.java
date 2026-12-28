package io.github.ybshayu.ns.data;

import android.os.Handler;

import io.github.ybshayu.ns.ThemeState;
import io.github.ybshayu.ns.binder.SettingsClient;

/**
 * Day/night bridge over IBINDER_SETTINGS (v2.4.0). This is the system's real
 * day/night source - the ACTION_DAY_NIGHT_MODE broadcast never fires on this
 * car (verified 0910/0911/0912) and the vehicle ILL callback never pushes.
 *
 * Polls getDayNightModeIndex every 3 s plus registers the change callback.
 */
public final class SettingsProvider {

    private static final long POLL_MS = 3000;

    private final DataHub hub;
    private final Handler main;
    /** P0-5：轮询与 Binder 取数放后台线程，主线程不再每 3 秒做同步 Binder 调用。 */
    private final Handler bg;
    private volatile SettingsClient client;
    private volatile boolean registered;
    private int lastIndex = -2;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            pollOnce();
            bg.postDelayed(this, POLL_MS);
        }
    };

    public SettingsProvider(DataHub hub, Handler main) {
        this(hub, main, main);
    }

    public SettingsProvider(DataHub hub, Handler main, Handler bg) {
        this.hub = hub;
        this.main = main;
        this.bg = bg == null ? main : bg;
    }

    public void start() {
        bg.post(new Runnable() {
            @Override
            public void run() {
                try {
                    client = SettingsClient.connect(new SettingsClient.Listener() {
                        @Override
                        public void onDayNight(boolean night) {
                            apply(night ? 1 : 0, "push");
                        }

                        @Override
                        public void onVolume(int type, int volume) {
                            hub.onSystemVolume(type, volume);
                        }
                    });
                } catch (Throwable t) {
                    client = null;
                }
                if (client == null) {
                    hub.fl().log("DN", "IBINDER_SETTINGS 不可用");
                    return;
                }
                registered = client.register();
                hub.fl().log("DN", "Settings 注册=" + registered);
                pollOnce();
                bg.postDelayed(poll, POLL_MS);
            }
        });
    }

    private void pollOnce() {
        if (client == null) return;
        try {
            int idx = client.getDayNightIndex();
            if (idx >= 0) apply(idx, "poll");
        } catch (Throwable ignored) {
        }
    }

    private void apply(int index, String via) {
        if (index == lastIndex) return;
        lastIndex = index;
        boolean night = index == 1;
        // v3.3.2: once the car delivers the real light state, that wins - the
        // index is derived from the same light byte but is not available (or
        // not updated) on every firmware, which is why the headlights had no
        // effect before.
        if (hub.lightThemeActive()) {
            hub.fl().log("DN", "车机索引(" + via + ") index=" + index
                    + " 忽略（灯光联动已生效）");
            return;
        }
        hub.fl().log("DN", "昼夜(" + via + ") index=" + index
                + " → " + (night ? "夜间" : "日间"));
        ThemeState.setNight(night);
        hub.bridgeDayNightToAmap(night, "Settings索引");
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
