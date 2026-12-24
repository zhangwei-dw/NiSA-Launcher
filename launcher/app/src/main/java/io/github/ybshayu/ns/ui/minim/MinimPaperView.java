package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * 极简模式专用壁纸（原型 v2 的 {@code #wall}）。
 *
 * <p>为什么必须单独一层：全局壁纸的昼间默认是「日落」暖暗调，而极简页的卡面是
 * 浅色天光（#D9E5F4→#FFF）。白卡压在暗紫壁纸上对比过于生硬——用户 2026-10-17
 * 反馈"白天颜色对比很奇怪"。这里按原型重画一张浅色"晴空 + 远山"，昼夜两套：
 *
 * <pre>
 *   昼 #BCD3EE → #E3EDF8 → #F4F8FC + 太阳 + 两道远山
 *   夜 #0B1220 → #141F33 → #1D2C47 + 月亮 + 星星 + 山影
 * </pre>
 *
 * <p>只在本页可见（HomeScreen.setPage 切页时显隐）；顶部叠一层淡黑渐变，
 * 让顶栏的浅色文字压在浅色天空上仍然可读。
 */
public class MinimPaperView extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    /**
     * v2.8.2：天空底色从「LinearGradient + drawRect」改成 {@link Canvas#drawColor(int)}。
     *
     * <p><b>为什么</b>：原实现的渐变填充在本机（i.MX6 / API 19 / 硬件加速）上<b>根本画不出来</b>
     * ——同一次 onDraw 里 drawColor 能铺满、drawRect + shader 一点都画不上，也不抛异常。
     * 后果是这层壁纸等于透明的，极简页背景一直直接露着全局壁纸（用户换成照片后，
     * 白卡压在照片上，就是"跟别的页完全不搭"的主因之一）。
     *
     * <p>这层只在卡片之间的 45px 缝隙里可见，纯色和渐变肉眼没有区别，所以直接铺纯色。
     * 太阳与远山仍用 drawPath/drawCircle，能画就画，画不出也不影响底色。
     */
    private static final int SKY_DAY = 0xFFB4BFCE;
    /* v1.0.2 第 7 项：夜从近黑蓝 #141F33 抬成深灰蓝 #1B2534
     * （页面整体亮度抬一档、蓝味收敛，与卡片 #22-28 系同调）。 */
    private static final int SKY_NIGHT = 0xFF1B2534;

    /** v2.9.8：毛玻璃背景合成用（HomeScreen 给本层 alpha=0.14）。 */
    public static int skyColor(boolean night) {
        return night ? SKY_NIGHT : SKY_DAY;
    }

    public MinimPaperView(Context c) {
        super(c);
    }

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        try {
            if (MinimSkin.night()) drawNight(cv, w, h);
            else drawDay(cv, w, h);
        } catch (Throwable t) {
            android.util.Log.e("MMPAPER", "draw fail w=" + w + " h=" + h, t);
            cv.drawColor(0xFFC2CCD9);
        }
    }

    /* ---------- 昼：晴空 + 太阳 + 两道远山 ---------- */

    private void drawDay(Canvas cv, int w, int h) {
        cv.drawColor(SKY_DAY);

        /* 太阳（原型 cx 1020/1280, cy 120/720, r 60/720） */
        p.setColor(0x73FFF6DF);
        cv.drawCircle(w * 0.797f, h * 0.167f, h * 0.0833f, p);

        /* 远山一 rgba(150,178,210,.28) */
        p.setColor(0x2E96A6BA);
        path.reset();
        path.moveTo(0, h * 0.653f);
        path.quadTo(w * 0.203f, h * 0.556f, w * 0.406f, h * 0.622f);
        path.quadTo(w * 0.609f, h * 0.688f, w, h * 0.597f);
        path.lineTo(w, h);
        path.lineTo(0, h);
        path.close();
        cv.drawPath(path, p);

        /* 远山二 rgba(120,150,190,.22) */
        p.setColor(0x1F7896BE);
        path.reset();
        path.moveTo(0, h * 0.778f);
        path.quadTo(w * 0.297f, h * 0.681f, w * 0.594f, h * 0.757f);
        path.quadTo(w * 0.891f, h * 0.833f, w, h * 0.722f);
        path.lineTo(w, h);
        path.lineTo(0, h);
        path.close();
        cv.drawPath(path, p);
    }

    /* ---------- 夜：深蓝渐变 + 弯月 + 星 + 山影 ---------- */

    private void drawNight(Canvas cv, int w, int h) {
        cv.drawColor(SKY_NIGHT);

        /* 弯月：亮圆 + 同色挖掉一块（挖色必须等于 SKY_NIGHT） */
        p.setColor(0xE6DFE8F5);
        cv.drawCircle(w * 0.7695f, h * 0.2014f, h * 0.0583f, p);
        p.setColor(SKY_NIGHT);
        cv.drawCircle(w * 0.7563f, h * 0.1833f, h * 0.0472f, p);

        /* 三颗星（原型 160/540/1120 x 90/80/60） */
        p.setColor(0xCCFFFFFF);
        cv.drawCircle(w * 0.125f, h * 0.125f, h * 0.0022f, p);
        cv.drawCircle(w * 0.422f, h * 0.111f, h * 0.0025f, p);
        cv.drawCircle(w * 0.875f, h * 0.083f, h * 0.0021f, p);

        /* 山影 #0D1526 80% */
        p.setColor(0xCC0D1526);
        path.reset();
        path.moveTo(0, h * 0.778f);
        path.quadTo(w * 0.25f, h * 0.694f, w * 0.5f, h * 0.757f);
        path.quadTo(w * 0.75f, h * 0.819f, w, h * 0.736f);
        path.lineTo(w, h);
        path.lineTo(0, h);
        path.close();
        cv.drawPath(path, p);
    }
}
