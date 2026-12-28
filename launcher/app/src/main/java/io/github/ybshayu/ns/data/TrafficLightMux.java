package io.github.ybshayu.ns.data;

public final class TrafficLightMux {
    public static final long MAX_AGE_MS = 10000;
    static final int STANDARD_LEAD_SECONDS = 3;
    static final long SETTLE_MS = 250;

    public static final class Selection {
        public final boolean patched;
        public final TrafficSignal[] signals;
        public final long receivedMs;
        public final boolean routeBacked;
        public final int waitRound;
        public final int rawDirection;
        public final int greenLast;
        final long countdownAt;
        final long settleUntil;

        private Selection(boolean patched, TrafficSignal[] signals, long receivedMs,
                          boolean routeBacked, int waitRound, int rawDirection, int greenLast,
                          long countdownAt, long settleUntil) {
            this.patched = patched;
            this.signals = signals.clone();
            this.receivedMs = receivedMs;
            this.routeBacked = routeBacked;
            this.waitRound = waitRound;
            this.rawDirection = rawDirection;
            this.greenLast = greenLast;
            this.countdownAt = countdownAt;
            this.settleUntil = settleUntil;
        }
    }

    private Selection patched;
    private Selection standard;
    private boolean managed;

    public synchronized void updatePatched(TrafficSignal[] signals, long receivedMs,
                                           boolean routeBacked, int waitRound) {
        if (olderThanCurrent(receivedMs)) return;
        TrafficSignal[] visible = TrafficSignal.visible(signals);
        patched = visible.length == 0 ? null
                : new Selection(true, visible, receivedMs, routeBacked, waitRound, 0, 0, receivedMs, 0);
        if (patched != null) standard = null;
        managed = true;
    }

    public synchronized void updateStandard(int status, int redLeft, int greenLast,
                                            int direction, int waitRound, long receivedMs,
                                            boolean routeBacked, int navigationDirection) {
        if (olderThanCurrent(receivedMs)) return;
        int seconds = status == 4 && redLeft <= 0 ? greenLast : redLeft;
        if ((status != 1 && status != 4) || seconds <= STANDARD_LEAD_SECONDS) {
            standard = null;
        } else {
            boolean samePhase = standard != null && receivedMs - standard.receivedMs < MAX_AGE_MS
                    && standard.signals[0].status == status
                    && standard.routeBacked == routeBacked && standard.rawDirection == direction
                    && standard.waitRound == waitRound;
            long countdownAt = receivedMs;
            long settleUntil = 0;
            if (samePhase) {
                int previous = standard.signals[0].seconds;
                int drop = previous - seconds;
                long gap = receivedMs - standard.receivedMs;
                if (drop == 0) {
                    countdownAt = standard.countdownAt;
                    settleUntil = standard.settleUntil;
                } else if (drop < 0 || drop * 1000L - gap > 800 || standard.settleUntil > receivedMs) {
                    settleUntil = receivedMs + SETTLE_MS;
                }
            }
            TrafficSignal signal = new TrafficSignal(TrafficSignal.UNKNOWN, status, seconds);
            standard = new Selection(false, new TrafficSignal[]{signal}, receivedMs, routeBacked,
                    waitRound, direction, greenLast, countdownAt, settleUntil);
        }
        managed = true;
        if (!live(standard, receivedMs) || !live(patched, receivedMs)) return;
        if (patched.signals.length == 1 || patched.routeBacked != routeBacked) {
            patched = null;
            return;
        }
        if (!routeBacked || navigationDirection == TrafficSignal.UNKNOWN) return;
        for (int index = 0; index < patched.signals.length; index++) {
            TrafficSignal signal = patched.signals[index];
            if (signal.direction != navigationDirection || signal.status == status) continue;
            TrafficSignal[] others = new TrafficSignal[patched.signals.length - 1];
            System.arraycopy(patched.signals, 0, others, 0, index);
            System.arraycopy(patched.signals, index + 1, others, index, others.length - index);
            patched = new Selection(true, others, patched.receivedMs, true, patched.waitRound, 0, 0, patched.receivedMs, 0);
            return;
        }
    }

    private boolean olderThanCurrent(long receivedMs) {
        return (standard != null && receivedMs < standard.receivedMs)
                || (patched != null && receivedMs < patched.receivedMs);
    }

    public synchronized void clearPatched() {
        patched = null;
        managed = true;
    }

    public synchronized void reset() {
        patched = null;
        standard = null;
        managed = false;
    }

    public synchronized boolean managed() {
        return managed;
    }

    public synchronized Selection select(long now) {
        if (live(patched, now)) return patched;
        if (live(standard, now)) return standard;
        return null;
    }

    private static boolean live(Selection selection, long now) {
        if (selection == null || selection.receivedMs <= 0) return false;
        long age = now - selection.receivedMs;
        if (age < 0 || age >= MAX_AGE_MS) return false;
        long elapsedSeconds = (now - selection.countdownAt) / 1000;
        for (TrafficSignal signal : selection.signals) {
            if (signal == null || !signal.valid()) continue;
            if (selection.patched && signal.seconds == -1) return true;
            if (signal.seconds - elapsedSeconds - (selection.patched ? 0 : STANDARD_LEAD_SECONDS) > 0) return true;
        }
        return false;
    }
}
