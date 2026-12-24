package io.github.ybshayu.ns.ui.minim;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * v2.9.7：极简音乐卡的 5 行滚动歌词（中间一句是当前句、高亮放大）。
 *
 * <p>数据来自 {@code DataHub.Music.lyricWindow}（USB 本地 LRC）：下标 0/1 是上两句、
 * 2 是当前句、3/4 是下两句。当前句用主题强调蓝 + 粗体 + 更大字号，其余行用次要文字色、
 * 0.6 透明度、字号小 20%；换句时做 240ms 的整行上/下滚动画（内容整体平移一行）。
 *
 * <p>没有多行窗口时（蓝牙单句歌词、正在播放/已暂停/未连接等状态）走 {@link #setMessage}：
 * 单行居中显示，内容过长自动缩字号，仍放不下再省略号。
 *
 * <p>性能：每次 {@link #setWindow} 先比较 5 行内容，相同直接返回；字号测量/省略只在
 * 内容或尺寸变化时做一次；绘制就是 5 次 drawText，无子 View 层级。
 */
public class LyricRollView extends View {

    public static final int N = 5;
    public static final int CENTER = 2;
    private static final long ROLL_MS = 240L;

    private final TextPaint curPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint dimPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint msgPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private float basePx = 34f;

    /** 5 行窗口；null = 单行消息模式。 */
    private String[] win;
    /** 已按字号/宽度处理（省略过）的可绘制文本。 */
    private final String[] disp = new String[N];

    private String msg = "";
    private boolean msgHighlight;

    /** 滚动动画的临时行偏移（单位：行高）；0 = 静止。 */
    private float shift;
    private ValueAnimator anim;

    private boolean dirty = true;
    private float rowH;

    public LyricRollView(Context c) {
        super(c);
        curPaint.setTextAlign(Paint.Align.CENTER);
        dimPaint.setTextAlign(Paint.Align.CENTER);
        msgPaint.setTextAlign(Paint.Align.CENTER);
    }

    /** 卡片展开/收起时随 LYRIC_PX 同步缩放基准字号。 */
    public void setBaseSize(float px) {
        if (px <= 0f || Math.abs(px - basePx) < 0.01f) return;
        basePx = px;
        dirty = true;
        refit();
        invalidate();
    }

    /** 设置 5 行歌词窗口（长度必须为 {@link #N}，下标 2 为当前句）。 */
    public void setWindow(String[] window) {
        if (window == null || window.length != N) {
            setMessage("", false);
            return;
        }
        boolean wasWindow = win != null;
        if (wasWindow && sameWindow(win, window)) return;

        float dir = 0f;
        if (wasWindow && isAttachedToWindow() && getHeight() > 0) {
            String oldCur = norm(win[CENTER]);
            if (oldCur.length() > 0) {
                if (oldCur.equals(norm(window[CENTER - 1]))) dir = 1f;        // 走到下一句：向上滚
                else if (oldCur.equals(norm(window[CENTER + 1]))) dir = -1f; // 回到上一句：向下滚
            }
        }
        win = new String[N];
        for (int i = 0; i < N; i++) win[i] = window[i] == null ? "" : window[i];
        msg = "";
        msgHighlight = false;
        dirty = true;
        refit();
        startRoll(dir);
        invalidate();
    }

    /** 单行消息（蓝牙单句歌词 / 正在播放 / 已暂停 / 未连接…）。 */
    public void setMessage(String text, boolean highlight) {
        String t = text == null ? "" : text;
        if (win == null && t.equals(msg) && highlight == msgHighlight) return;
        win = null;
        msg = t;
        msgHighlight = highlight;
        dirty = true;
        cancelAnim();
        shift = 0f;
        refit();
        invalidate();
    }

    private void startRoll(float dir) {
        cancelAnim();
        if (dir == 0f || getHeight() <= 0) {
            shift = 0f;
            return;
        }
        shift = dir;
        anim = ValueAnimator.ofFloat(dir, 0f);
        anim.setDuration(ROLL_MS);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                Object v = a.getAnimatedValue();
                shift = v instanceof Float ? ((Float) v).floatValue() : 0f;
                invalidate();
            }
        });
        anim.start();
    }

    private void cancelAnim() {
        if (anim != null) {
            try {
                anim.cancel();
            } catch (Throwable ignored) {
            }
            anim = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelAnim();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        dirty = true;
        refit();
    }

    private static String norm(String s) {
        return s == null ? "" : s;
    }

    private static boolean sameWindow(String[] a, String[] b) {
        for (int i = 0; i < N; i++) {
            if (!norm(a[i]).equals(norm(b[i]))) return false;
        }
        return true;
    }

    /* ---------- 字号自适应 / 省略 ---------- */

    private void refit() {
        int w = getWidth() - getPaddingLeft() - getPaddingRight();
        int h = getHeight() - getPaddingTop() - getPaddingBottom();
        for (int i = 0; i < N; i++) disp[i] = "";
        if (w <= 0 || h <= 0) {
            dirty = true;
            return;
        }
        dirty = false;
        int curColor = MinimSkin.lyric();
        int dimColor = MinimSkin.tx2();
        if (win != null) {
            rowH = h / (float) N;
            float availW = Math.max(1, w - 4);
            float c = Math.min(basePx, Math.max(11f, rowH * 0.72f));
            float d = c * 0.80f;
            curPaint.setColor(curColor);
            curPaint.setTypeface(Typeface.DEFAULT_BOLD);
            dimPaint.setColor(dimColor);
            dimPaint.setAlpha(150);
            dimPaint.setTypeface(Typeface.DEFAULT);
            while (true) {
                curPaint.setTextSize(c);
                dimPaint.setTextSize(d);
                float maxW = 0f;
                for (int i = 0; i < N; i++) {
                    String s = win[i];
                    if (s.length() == 0) continue;
                    float tw = (i == CENTER ? curPaint : dimPaint).measureText(s);
                    if (tw > maxW) maxW = tw;
                }
                if (maxW <= availW || c <= 11f) break;
                c -= 1.5f;
                if (c < 11f) c = 11f;
                d = c * 0.80f;
            }
            for (int i = 0; i < N; i++) {
                String s = win[i];
                if (s.length() == 0) continue;
                TextPaint p = (i == CENTER ? curPaint : dimPaint);
                disp[i] = p.measureText(s) > availW
                        ? TextUtils.ellipsize(s, p, availW, TextUtils.TruncateAt.END).toString()
                        : s;
            }
            return;
        }
        /* 单行消息 */
        rowH = h;
        float availW = Math.max(1, w - 4);
        msgPaint.setColor(msgHighlight ? curColor : dimColor);
        msgPaint.setTypeface(msgHighlight ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        float c = Math.min(basePx, Math.max(11f, h * 0.46f));
        msgPaint.setTextSize(c);
        String s = msg == null ? "" : msg;
        while (c > 11f && msgPaint.measureText(s) > availW) {
            c -= 2f;
            if (c < 11f) c = 11f;
            msgPaint.setTextSize(c);
        }
        if (s.length() > 0 && msgPaint.measureText(s) > availW) {
            s = TextUtils.ellipsize(s, msgPaint, availW, TextUtils.TruncateAt.END).toString();
        }
        disp[CENTER] = s;
    }

    @Override
    protected void onDraw(Canvas cv) {
        if (dirty) refit();
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        cv.save();
        cv.clipRect(getPaddingLeft(), getPaddingTop(), w - getPaddingRight(), h - getPaddingBottom());
        float cx = w / 2f;
        float centerY = h / 2f;
        if (win != null) {
            float rh = rowH > 0 ? rowH : h / (float) N;
            for (int i = 0; i < N; i++) {
                String s = disp[i];
                if (s == null || s.length() == 0) continue;
                TextPaint p = (i == CENTER ? curPaint : dimPaint);
                float cy = centerY + (i - CENTER + shift) * rh;
                Paint.FontMetrics fm = p.getFontMetrics();
                float baseline = cy - (fm.ascent + fm.descent) / 2f;
                cv.drawText(s, cx, baseline, p);
            }
        } else {
            String s = disp[CENTER];
            if (s != null && s.length() > 0) {
                Paint.FontMetrics fm = msgPaint.getFontMetrics();
                float baseline = centerY - (fm.ascent + fm.descent) / 2f;
                cv.drawText(s, cx, baseline, msgPaint);
            }
        }
        cv.restore();
    }
}
