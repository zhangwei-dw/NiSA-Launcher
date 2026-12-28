package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.TrafficSignal;
import io.github.ybshayu.ns.preview.TrafficReplay;
import io.github.ybshayu.ns.ui.LaneStripView;
import io.github.ybshayu.ns.ui.Palette;

public class TrafficSignalStrip extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final RectF badge = new RectF();
    private final Path arrow = new Path();
    private TrafficSignal[] signals = TrafficSignal.EMPTY;
    private int navigationDirection;
    private boolean cruise;
    private String lastDisplay;
    private long lastDisplayAt;
    private boolean customColors;
    private int backgroundColor, borderColor, textColor, secondaryColor, emphasisColor;

    public TrafficSignalStrip(Context context) {
        super(context);
        setVisibility(GONE);
    }

    public void setColors(int background, int border, int text, int secondary, int emphasis) {
        if (customColors && backgroundColor == background && borderColor == border
                && textColor == text && secondaryColor == secondary && emphasisColor == emphasis) return;
        customColors = true;
        backgroundColor = background;
        borderColor = border;
        textColor = text;
        secondaryColor = secondary;
        emphasisColor = emphasis;
        invalidate();
    }

    public void update(DataHub hub) {
        TrafficSignal[] preview = TrafficReplay.signalSnapshot(hub);
        if (preview != null) {
            setCruise(false);
            DataHub.Guide guide = hub.guide;
            int icon = guide.newIcon >= 0 ? guide.newIcon : guide.icon;
            setSignals(preview, hub.navigating()
                    ? TrafficSignal.navigationDirection(icon) : TrafficSignal.UNKNOWN);
            return;
        }
        synchronized (hub.tl) {
            if (!hub.tlVisible()) {
                hide();
                return;
            }
            DataHub.Guide guide = hub.guide;
            int icon = guide.newIcon >= 0 ? guide.newIcon : guide.icon;
            /* v3.6.0：巡航态也带方向。
             *
             * 旧代码只在 navigating() 时把转向图标翻成方向，巡航时一律 UNKNOWN，
             * 于是同一条灯在导航里带箭头、在巡航里变成无名圆点。
             *
             * 这里改成「引导帧新鲜就用它的转向图标」——有路线时高德照样在推
             * 10001（实测每分钟 48~60 帧），图标字段一样可用，所以巡航也能
             * 显示方向。**不用 60073 的 dir 字段**：六份日志交叉统计里
             * dir=4 在左转(807)、右转(476)、直行(133) 下都出现过，语义未证实，
             * 拿它当方向会把右转画成直行。 */
            int direction = guide.fresh() && guide.icon > 0 && guide.icon != 15
                    ? TrafficSignal.navigationDirection(icon) : TrafficSignal.UNKNOWN;
            setCruise(hub.cruising());
            setSignals(hub.trafficSignals(), direction);
        }
    }

    public void setSignals(TrafficSignal[] snapshot, int direction) {
        TrafficSignal[] next = TrafficSignal.visible(snapshot);
        boolean changed = navigationDirection != direction || next.length != signals.length;
        if (!changed) {
            for (int index = 0; index < next.length; index++) {
                TrafficSignal before = signals[index], after = next[index];
                if (before.direction != after.direction || before.status != after.status
                        || before.seconds != after.seconds) {
                    changed = true;
                    break;
                }
            }
        }
        if (!changed) return;
        signals = next;
        navigationDirection = direction;
        setVisibility(signals.length == 0 ? GONE : VISIBLE);
        StringBuilder description = new StringBuilder();
        for (TrafficSignal signal : signals) {
            if (description.length() > 0) description.append("；");
            description.append(signal.label()).append(signal.status == 1 ? "，红灯" : "，绿灯");
            if (signal.seconds > 0) description.append('，').append(signal.seconds).append('秒');
            else description.append("，秒数未提供");
            if (signal.emphasized(direction)) description.append("，本次导航方向");
        }
        setContentDescription(description.toString());
        invalidate();
    }

    private void setCruise(boolean value) {
        if (cruise == value) return;
        cruise = value;
        invalidate();
    }

    public void hide() {
        if (signals.length == 0 && getVisibility() == GONE) return;
        signals = TrafficSignal.EMPTY;
        cruise = false;
        setVisibility(GONE);
        setContentDescription(null);
        invalidate();
    }

    public boolean isVisible() {
        return signals.length > 0;
    }

    public int getSignalCount() {
        return signals.length;
    }

    public void logDisplay(DataHub hub, String page, boolean enabled, LaneStripView lanes) {
        if (hub == null || !hub.loggingEnabled() || getWindowVisibility() != VISIBLE) return;
        long now = android.os.SystemClock.elapsedRealtime();
        int lamps = isShown() && getGlobalVisibleRect(new android.graphics.Rect()) ? getSignalCount() : 0;
        int laneCount = lanes.isShown() && lanes.getGlobalVisibleRect(new android.graphics.Rect())
                ? lanes.getLaneCount() : 0;
        String display = "主页=" + page + " 导航开关=" + enabled + " 灯数=" + lamps
                + " 车道数=" + laneCount + (lamps > 0 ? " 灯=" + getContentDescription() : "")
                + (laneCount > 0 ? " 车道=" + lanes.getContentDescription() : "");
        if (display.equals(lastDisplay) && now - lastDisplayAt < 60000) return;
        hub.logPublic("NAV_DRAW", display);
        lastDisplay = display;
        lastDisplayAt = now;
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        lastDisplay = null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth(), height = getHeight();
        if (width <= 0 || height <= 0 || signals.length == 0) return;
        int foreground = customColors ? textColor : Palette.TX;
        int secondary = customColors ? secondaryColor : Palette.TX2;
        int accent = customColors ? emphasisColor : Palette.ACC;
        float padding = height * 0.075f;
        float gap = height * 0.085f;
        float badgeWidth = cruise ? height * 0.56f : 0f;
        float contentWidth = width - padding * 2 - (cruise ? badgeWidth + gap : 0f);
        float tileWidth = (contentWidth - gap * (signals.length - 1)) / signals.length;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(customColors ? backgroundColor : Palette.card());
        bounds.set(0, 0, width, height);
        canvas.drawRoundRect(bounds, height * 0.2f, height * 0.2f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, height * 0.014f));
        paint.setColor(customColors ? borderColor : Palette.CARD_BD);
        bounds.inset(paint.getStrokeWidth() * 0.5f, paint.getStrokeWidth() * 0.5f);
        canvas.drawRoundRect(bounds, height * 0.2f, height * 0.2f, paint);
        for (int index = 0; index < signals.length; index++) {
            TrafficSignal signal = signals[index];
            boolean active = signal.emphasized(navigationDirection);
            float left = padding + index * (tileWidth + gap);
            bounds.set(left, padding, left + tileWidth, height - padding);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Palette.alpha(active ? accent : foreground, active ? 0x26 : 0x12));
            canvas.drawRoundRect(bounds, height * 0.14f, height * 0.14f, paint);
            if (active) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(height * 0.032f);
                paint.setColor(accent);
                canvas.drawRoundRect(bounds, height * 0.14f, height * 0.14f, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            if (signals.length == 1) drawSingle(canvas, signal, active, foreground, secondary, accent, height);
            else drawGrouped(canvas, signal, active, foreground, secondary, accent, height);
        }
        if (cruise) {
            float right = width - padding;
            badge.set(right - badgeWidth, height * 0.34f, right, height * 0.66f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Palette.alpha(secondary, 0x2A));
            canvas.drawRoundRect(badge, height * 0.05f, height * 0.05f, paint);
            drawText(canvas, "巡航", badge.centerX(), badge.centerY(), height * 0.20f,
                    badgeWidth - padding, secondary, false);
        }
    }

    private void drawSingle(Canvas canvas, TrafficSignal signal, boolean active,
                            int foreground, int secondary, int accent, float height) {
        float diameter = height * 0.48f;
        float gap = height * 0.13f;
        String number = signal.seconds > 0 ? String.valueOf(signal.seconds) : "—";
        String label = signal.direction == TrafficSignal.UNKNOWN
                ? signal.label() + (signal.status == 1 ? " · 红灯" : " · 绿灯") : signal.label();
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(height * (active ? 0.65f : 0.61f));
        float available = Math.max(1f, bounds.width() - diameter - gap * 3);
        float numberWidth = Math.min(paint.measureText(number), available * 0.42f);
        float labelWidth = Math.max(1f, available - numberWidth);
        float labelSize = height * 0.23f;
        paint.setTypeface(Typeface.DEFAULT);
        paint.setTextSize(labelSize);
        labelWidth = Math.min(labelWidth, paint.measureText(label) + (active ? height * 0.46f : 0));
        float total = diameter + numberWidth + labelWidth + gap * 2;
        float left = bounds.centerX() - total * 0.5f;
        drawLamp(canvas, signal, left + diameter * 0.5f, bounds.centerY(), diameter);
        drawText(canvas, number, left + diameter + gap + numberWidth * 0.5f,
                bounds.centerY(), height * (active ? 0.65f : 0.61f), numberWidth, foreground, true);
        drawCaption(canvas, label, active, left + diameter + gap * 2 + numberWidth + labelWidth * 0.5f,
                bounds.centerY(), labelSize, labelWidth, foreground, secondary, accent, height);
    }

    private void drawGrouped(Canvas canvas, TrafficSignal signal, boolean active,
                             int foreground, int secondary, int accent, float height) {
        float diameter = height * (signals.length == 2 ? 0.38f : 0.31f);
        float gap = height * 0.065f;
        String number = signal.seconds > 0 ? String.valueOf(signal.seconds) : "—";
        float numberSize = height * (signals.length == 2 ? 0.48f : 0.40f) * (active ? 1.10f : 1f);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(numberSize);
        float numberWidth = Math.min(paint.measureText(number), Math.max(1f, bounds.width() - diameter - gap - height * 0.12f));
        float total = diameter + gap + numberWidth;
        float left = bounds.centerX() - total * 0.5f;
        float bodyY = bounds.top + bounds.height() * 0.36f;
        drawLamp(canvas, signal, left + diameter * 0.5f, bodyY, diameter);
        drawText(canvas, number, left + diameter + gap + numberWidth * 0.5f,
                bodyY, numberSize, numberWidth, foreground, true);
        drawCaption(canvas, signal.label(), active, bounds.centerX(), bounds.top + bounds.height() * 0.80f,
                height * 0.19f, bounds.width() - height * 0.12f, foreground, secondary, accent, height);
    }

    private void drawCaption(Canvas canvas, String label, boolean active, float centerX, float centerY,
                             float size, float maxWidth, int foreground, int secondary, int accent, float height) {
        float badgeWidth = active ? height * 0.39f : 0;
        float gap = active ? height * 0.04f : 0;
        paint.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        paint.setTextSize(size);
        float labelWidth = Math.min(paint.measureText(label), Math.max(1f, maxWidth - badgeWidth - gap));
        float total = labelWidth + gap + badgeWidth;
        float left = centerX - total * 0.5f;
        drawText(canvas, label, left + labelWidth * 0.5f, centerY, size, labelWidth,
                active ? foreground : secondary, active);
        if (!active) return;
        badge.set(left + labelWidth + gap, centerY - height * 0.105f,
                left + total, centerY + height * 0.105f);
        paint.setColor(Palette.alpha(accent, 0x24));
        canvas.drawRoundRect(badge, height * 0.04f, height * 0.04f, paint);
        drawText(canvas, "本次", badge.centerX(), centerY, height * 0.145f,
                badge.width() - height * 0.035f, accent, true);
    }

    private void drawText(Canvas canvas, String text, float centerX, float centerY,
                          float size, float maxWidth, int color, boolean bold) {
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        paint.setTextSize(size);
        float measured = paint.measureText(text);
        if (measured > maxWidth) paint.setTextSize(size * maxWidth / measured);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setColor(color);
        Paint.FontMetrics metrics = paint.getFontMetrics();
        canvas.drawText(text, centerX, centerY - (metrics.ascent + metrics.descent) * 0.5f, paint);
    }

    private void drawLamp(Canvas canvas, TrafficSignal signal, float centerX, float centerY, float diameter) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(signal.status == 1 ? Palette.RED : Palette.GRN2);
        canvas.drawCircle(centerX, centerY, diameter * 0.5f, paint);
        if (signal.direction == TrafficSignal.UNKNOWN) return;
        canvas.save();
        canvas.translate(centerX - diameter * 0.34f, centerY - diameter * 0.34f);
        canvas.scale(diameter * 0.68f / 40f, diameter * 0.68f / 40f);
        arrow.reset();
        if (signal.direction == TrafficSignal.STRAIGHT) {
            arrow.moveTo(20, 35); arrow.lineTo(20, 5);
            arrow.moveTo(9, 16); arrow.lineTo(20, 5); arrow.lineTo(31, 16);
        } else {
            if (signal.direction == TrafficSignal.RIGHT) canvas.scale(-1f, 1f, 20f, 20f);
            arrow.moveTo(27, 35); arrow.lineTo(27, 21); arrow.quadTo(27, 12, 18, 12); arrow.lineTo(5, 12);
            arrow.moveTo(14, 3); arrow.lineTo(5, 12); arrow.lineTo(14, 21);
        }
        paint.setColor(0xFFFFFFFF);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(5f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        canvas.drawPath(arrow, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
    }
}
