package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import io.github.ybshayu.ns.ui.Palette;

/**
 * 红绿灯卡（v1.7.2）。
 *
 * 版式：
 * <ul>
 *   <li>左侧两颗竖排灯泡（x = 宽 16%，红 31% / 绿 69% 高度处），亮的带光晕 + 白圈</li>
 *   <li>右侧大数字（x = 宽 63%，y = 高 60%，字号 = 高 58%），3 位数自动缩排不溢出</li>
 *   <li>数字下面一行「红灯 / 绿灯」（字号 = 高 18%）</li>
 * </ul>
 * 卡片尺寸按 220×150 缩放 2/3 = 147×100（本项目设计空间 1280×720）。
 */
public class TrafficLampView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF house = new RectF();

    private boolean red;
    private int seconds;
    private boolean visible;

    public TrafficLampView(Context c) {
        super(c);
    }

    public void setLamp(boolean redLamp, int secondsLeft) {
        red = redLamp;
        seconds = Math.max(0, secondsLeft);
        visible = true;
        invalidate();
    }

    public void hide() {
        visible = false;
        invalidate();
    }

    public boolean isVisible() {
        return visible;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || !visible) return;

        int active = red ? Palette.RED : Palette.GRN2;

        /* 外壳：主题玻璃，不用死黑块。
         * 圆角 28 是 1920 基准空间值，缩放 2/3 → 19。 */
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Palette.card());
        house.set(0, 0, w, h);
        canvas.drawRoundRect(house, 19f, 19f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(Palette.cardBd());
        canvas.drawRoundRect(house, 19f, 19f, paint);
        paint.setStyle(Paint.Style.FILL);

        // 左侧两颗灯泡（cx=16%, r=min(14%h, 9%w), cy=31%/69%）
        float cx = w * 0.16f;
        float r = Math.min(h * 0.14f, w * 0.09f);
        drawBead(canvas, cx, h * 0.31f, r, Palette.RED, red);
        drawBead(canvas, cx, h * 0.69f, r, Palette.GRN2, !red);

        // 右侧数字 + 灯色文字
        paint.setShader(null);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        String num = seconds > 0 ? String.valueOf(seconds) : "--";
        float numSize = h * 0.58f;
        float maxNumW = w - w * 0.32f - w * 0.05f;   // 灯泡右边可用宽度
        paint.setTextSize(numSize);
        float numW = paint.measureText(num);
        if (numW > maxNumW) {
            numSize *= maxNumW / numW;               // 3 位数缩排，绝不溢出
            paint.setTextSize(numSize);
        }
        paint.setColor(active);
        canvas.drawText(num, w * 0.63f, h * 0.60f, paint);
        paint.setTextSize(h * 0.18f);
        canvas.drawText(red ? "红灯" : "绿灯", w * 0.63f, h * 0.90f, paint);
    }

    /** 灯泡：亮的带光晕 + 白圈，灭的压到 20% 亮度。 */
    private void drawBead(Canvas canvas, float cx, float cy, float r, int color, boolean on) {
        paint.setShader(null);
        if (on) {
            paint.setShader(new RadialGradient(cx, cy, r * 2.8f,
                    new int[]{(color & 0x00FFFFFF) | 0x99000000, 0x00000000},
                    new float[]{0.35f, 1f}, Shader.TileMode.CLAMP));
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, r * 2.8f, paint);
            paint.setShader(null);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(on ? color : (color & 0x00FFFFFF) | 0x33000000);
        canvas.drawCircle(cx, cy, r, paint);
        if (on) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(r * 0.16f);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(cx, cy, r * 0.82f, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }
}
