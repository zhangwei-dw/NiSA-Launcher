package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.TextPaint;
import android.widget.TextView;

/**
 * 实心描边文字（Google Maps 标注风格，v1.0.2 方案 B）。
 *
 * <p>TextView 原生只有 setShadowLayer（模糊光晕），没有描边。这里用**偏移描边法**：
 * 先把文字用描边色在 8 个方向各画一遍（便宜、纯填充绘制），再把正文色画在中间，
 * 合起来就是一圈实心锐边轮廓——没有光晕扩散，任何壁纸上字都是脆的。
 *
 * <p><b>为什么不用 Paint.STROKE 描边遍（2026-12-13 实测两个坑）</b>：
 * ① 走 super.onDraw() 画描边遍时，TextView 内部会把 Paint 颜色重置回正文色，
 *    结果画出来是"白色描边"，轮廓完全隐形（K40 实测：白芯旁边直接是壁纸灰）；
 * ② 即便绕过 super 直接 layout.draw()，Paint.Style.STROKE 的文字在
 *    <b>Android 5.0 以下的硬件加速画布上不渲染</b>——本项目 targetSdk 19，
 *    车机是 i.MX6 / API 19，STROKE 描边在老车机上会直接消失。
 * 偏移描边法两坑都绕开：只画纯填充文字，所有 API 级别表现一致。
 *
 * <p>用法与普通 TextView 完全一致；字号、颜色（fill）照常 setTextSize/setTextColor，
 * 描边色和线宽用 {@link #setStroke(int, float)}。
 */
public class StrokeTextView extends TextView {

    private int strokeColor = 0xFF080C12;
    private float strokeWidth = 2f;

    public StrokeTextView(Context c) {
        super(c);
    }

    /**
     * @param color 描边颜色（建议不透明深色）
     * @param width 描边线宽（设计空间 px；该控件随 ScalingRoot 一起缩放）
     */
    public void setStroke(int color, float width) {
        strokeColor = color;
        strokeWidth = width;
        invalidate();
    }

    /** 8 方向单位偏移（含对角，归一化到 1）。 */
    private static final float[][] DIRS = {
            {-1, 0}, {1, 0}, {0, -1}, {0, 1},
            {-0.7071f, -0.7071f}, {0.7071f, -0.7071f},
            {-0.7071f, 0.7071f}, {0.7071f, 0.7071f},
    };

    @Override
    protected void onDraw(Canvas canvas) {
        Layout layout = getLayout();
        if (layout == null) {
            super.onDraw(canvas);
            return;
        }
        TextPaint tp = getPaint();
        /* 坑 ③（K40 实测）：不能用 tp.getColor() 当正文色——TextView 的字色存在
         * ColorStateList 里，paint 颜色在 onDraw 内部才被同步，这里取到的往往是
         * 默认黑色，导致"整段字都画成描边色"（白芯像素数 = 0）。必须走
         * getCurrentTextColor() 拿解析后的真实字色。 */
        int fillColor = getCurrentTextColor();

        /* 复刻 TextView.onDraw 的内边距平移（否则文字整体偏移左上角）。 */
        int save = canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());

        if (android.os.Build.VERSION.SDK_INT >= 21) {
            /* P1-10：API 21+ 的硬件加速画布支持 Paint.Style.STROKE 文字。
             * 一遍描边 + 一遍正文（2 遍）替代 8 方向偏移（9 遍），Android 9 车机上
             * 三处 StrokeTextView 每帧从 27 遍降到 6 遍。 */
            if (strokeWidth > 0f) {
                tp.setStyle(android.graphics.Paint.Style.STROKE);
                tp.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                tp.setStrokeWidth(strokeWidth * 2f);
                tp.setColor(strokeColor);
                layout.draw(canvas);
                tp.setStyle(android.graphics.Paint.Style.FILL);
            }
            tp.setColor(fillColor);
            layout.draw(canvas);
            canvas.restoreToCount(save);
            return;
        }

        /* 第一遍：8 方向偏移画描边色（纯填充，兼容所有 API/硬件加速）。 */
        if (strokeWidth > 0f) {
            tp.setColor(strokeColor);
            float r = strokeWidth;
            for (float[] d : DIRS) {
                int s2 = canvas.save();
                canvas.translate(d[0] * r, d[1] * r);
                layout.draw(canvas);
                canvas.restoreToCount(s2);
            }
        }

        /* 第二遍：正文。 */
        tp.setColor(fillColor);
        layout.draw(canvas);

        canvas.restoreToCount(save);
    }
}
