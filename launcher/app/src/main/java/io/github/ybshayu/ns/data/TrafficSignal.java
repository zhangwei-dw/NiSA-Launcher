package io.github.ybshayu.ns.data;

import java.util.ArrayList;

public final class TrafficSignal {
    public static final int UNKNOWN = 0;
    public static final int LEFT = 1;
    public static final int STRAIGHT = 2;
    public static final int RIGHT = 3;
    public static final TrafficSignal[] EMPTY = new TrafficSignal[0];

    public final int direction;
    public final int status;
    public final int seconds;

    public TrafficSignal(int direction, int status, int seconds) {
        this.direction = direction >= LEFT && direction <= RIGHT ? direction : UNKNOWN;
        this.status = status;
        this.seconds = seconds;
    }

    public boolean valid() {
        return (status == 1 || status == 4) && (seconds > 0 || seconds == -1);
    }

    public String label() {
        if (direction == LEFT) return "左转";
        if (direction == STRAIGHT) return "直行";
        if (direction == RIGHT) return "右转";
        return "当前信号";
    }

    public boolean emphasized(int navigationDirection) {
        return direction != UNKNOWN && direction == navigationDirection;
    }

    public static int navigationDirection(int icon) {
        if (icon == 2) return LEFT;
        if (icon == 3) return RIGHT;
        /* v3.6.2：8 是掉头（不是直行，见 IconAssets.hero 证据）。
         * 掉头灯不属于左/直/右任何一栏，返回 UNKNOWN 不参与灯牌强调，
         * 否则掉头时会把"直行灯"错标成本次方向。 */
        if (icon == 9) return STRAIGHT;
        return UNKNOWN;
    }

    public static TrafficSignal[] visible(TrafficSignal[] snapshot) {
        if (snapshot == null || snapshot.length == 0) return EMPTY;
        TrafficSignal[] byDirection = new TrafficSignal[4];
        for (TrafficSignal signal : snapshot) {
            if (signal != null) byDirection[signal.direction] = signal;
        }
        ArrayList<TrafficSignal> result = new ArrayList<TrafficSignal>(3);
        for (int direction = LEFT; direction <= RIGHT; direction++) {
            TrafficSignal signal = byDirection[direction];
            if (signal != null && signal.valid()) result.add(signal);
        }
        TrafficSignal current = byDirection[UNKNOWN];
        if (result.isEmpty() && current != null && current.valid()) result.add(current);
        return result.isEmpty() ? EMPTY : result.toArray(new TrafficSignal[result.size()]);
    }
}
