package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import java.util.Random;

/**
 * 全屏壁纸（规范 §5）：昼夜双槽，SVG 渐变风格，全部程序化绘制。
 *
 * 昼间 3 张（日落暖调 / 晴空 / 晨雾），夜间 2 张（深夜 / 紫夜）。
 * 用户从 U 盘导入的图片以 {@link #setCustom} 覆盖当前槽位。
 */
public class WallpaperView extends View {

    public static final int DAY_SUNSET = 0;
    public static final int DAY_CLEAR = 1;
    public static final int DAY_DAWN = 2;
    public static final int NIGHT_DEEP = 3;
    public static final int NIGHT_PURPLE = 4;

    public static final String[] NAMES = {"日落", "晴空", "晨雾", "深夜", "紫夜"};

    /** 昼间槽位可选的预设。 */
    public static final int[] DAY_PRESETS = {DAY_SUNSET, DAY_CLEAR, DAY_DAWN};
    /** 夜间槽位可选的预设。 */
    public static final int[] NIGHT_PRESETS = {NIGHT_DEEP, NIGHT_PURPLE};

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private boolean dynamicWallpaper;

    /** v2.9.8：壁纸内容版本号——极简页毛玻璃模糊底图据此判断要不要重拍。 */
    private static int sVersion = 1;

    public static int version() {
        return sVersion;
    }

    public boolean isDynamic() { return dynamicWallpaper; }

    public void setDynamic(boolean dynamic) {
        if (dynamicWallpaper == dynamic) return;
        dynamicWallpaper = dynamic;
        sVersion++;
    }

    private int preset = DAY_SUNSET;
    private Bitmap custom;
    /**
     * v2.7.4：顶栏补黑强度（0~1）。壁纸顶部太亮时由 {@code HomeActivity} 算出来，
     * 保证顶栏那一条的合成亮度 ≤ 118，白字因此永远过 4.5:1。
     */
    private float topScrim;
    private final Paint scrimP = new Paint();
    private final Matrix bmpM = new Matrix();
    private final RectF dst = new RectF();

    /* 星星只在夜间绘制；固定种子保证每次布局一致（不闪烁）。 */
    private float[] starX, starY, starR;
    private static final int STARS = 90;

    public WallpaperView(Context c) {
        super(c);
        Random r = new Random(20261014L);
        starX = new float[STARS];
        starY = new float[STARS];
        starR = new float[STARS];
        for (int i = 0; i < STARS; i++) {
            starX[i] = r.nextFloat();
            starY[i] = r.nextFloat() * 0.62f;   // 只在上 62% 天空
            starR[i] = 0.9f + r.nextFloat() * 1.9f;
        }
    }

    /** 设置预设；传 -1 表示保持当前。 */
    public void setPreset(int which) {
        if (which < 0 || which > NIGHT_PURPLE) return;
        if (preset == which && custom == null) return;
        preset = which;
        custom = null;
        sVersion++;
        invalidate();
    }

    public int preset() {
        return preset;
    }

    /** 用户导入的图片；null 恢复预设渐变。 */
    public void setCustom(Bitmap b) {
        if (custom == b) return;
        custom = b;
        sVersion++;
        invalidate();
    }

    public boolean isCustom() {
        return custom != null;
    }

    /**
     * v2.7.4：顶栏那条（设计坐标 y 0~96）压一层黑渐变。
     *
     * <p>这是业界对"文字压在任意图片上"的标准解法（scrim）：**先保证背景够暗，
     * 再用固定的白字**。比"按亮度猜字色"稳得多 —— 猜错的代价是深字糊在深底上。
     *
     * <p>为什么画在壁纸里而不是另加一个 View 层：这台 i.MX6 上多一个全宽图层要多吃一次合成，
     * 换壁纸是低频操作，画在同一个 canvas 上零额外开销（v2.6.5 实测过这条路径可靠）。
     *
     * @param a 0 = 不压；0.55 = 最深的补黑（纯白壁纸也就需要 0.41）
     */
    public void setTopScrim(float a) {
        if (a < 0f) a = 0f;
        if (a > 0.6f) a = 0.6f;
        if (Math.abs(a - topScrim) < 0.005f) return;
        topScrim = a;
        sVersion++;
        invalidate();
    }

    public static boolean isNightPreset(int which) {
        return which >= NIGHT_DEEP;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        drawBg(canvas);
        int w = getWidth(), h = getHeight();
        if (topScrim > 0.015f && w > 0 && h > 0) {
            /* 顶部 96 设计 px 内保持满强度（顶栏 0~60 + 呼吸位），之后渐隐到 0。
             * 渐变收尾是为了不留一条硬边（v2.6.x 试过硬切，画面上能看到横线）。 */
            float bandH = h * 96f / 720f;
            int full = Math.round(255 * topScrim);
            scrimP.setShader(new LinearGradient(0, 0, 0, bandH,
                    new int[]{Color.argb(full, 0, 0, 0), Color.argb(full, 0, 0, 0),
                            Color.argb(0, 0, 0, 0)},
                    new float[]{0f, 0.62f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, bandH, scrimP);
            scrimP.setShader(null);
        }
    }

    /** 画背景（自定义图或预设渐变）。 */
    private void drawBg(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;

        if (custom != null && !custom.isRecycled()) {
            drawCustom(canvas, w, h);
            return;
        }

        switch (preset) {
            case DAY_CLEAR:
                drawSky(canvas, w, h, new int[]{0xFF1B4F8A, 0xFF4A8FD0, 0xFF9CCBEE, 0xFFE6F2FF},
                        new float[]{0f, 0.42f, 0.74f, 1f});
                drawSun(canvas, w, h, 0.24f, 0.26f, 0.075f, 0xFFFFF6D8, 0x66FFE9A8, false);
                drawRidge(canvas, w, h, 0.62f, 0.14f, 0xFF2E5C86, 1f);
                drawRidge(canvas, w, h, 0.72f, 0.10f, 0xFF1F4368, 1f);
                drawScrim(canvas, w, h, 0.10f);
                break;
            case DAY_DAWN:
                drawSky(canvas, w, h, new int[]{0xFF2B2B3D, 0xFF5D5D7A, 0xFFA9A9C4, 0xFFD8D8E8},
                        new float[]{0f, 0.40f, 0.72f, 1f});
                drawSun(canvas, w, h, 0.70f, 0.52f, 0.055f, 0xFFFFFFFF, 0x44FFFFFF, false);
                drawRidge(canvas, w, h, 0.68f, 0.09f, 0xFF4A4A63, 1f);
                drawScrim(canvas, w, h, 0.10f);
                break;
            case NIGHT_DEEP:
                drawSky(canvas, w, h, new int[]{0xFF05070F, 0xFF0D1526, 0xFF16233D, 0xFF1B2B4A},
                        new float[]{0f, 0.45f, 0.78f, 1f});
                drawStars(canvas, w, h);
                drawSun(canvas, w, h, 0.78f, 0.20f, 0.045f, 0xFFEAF2FF, 0x33AFC8FF, false);
                drawRidge(canvas, w, h, 0.70f, 0.10f, 0xFF0A1222, 1f);
                drawScrim(canvas, w, h, 0.12f);
                break;
            case NIGHT_PURPLE:
                drawSky(canvas, w, h, new int[]{0xFF0A0A18, 0xFF1E1B3E, 0xFF3A2E5E, 0xFF4A3A6B},
                        new float[]{0f, 0.42f, 0.76f, 1f});
                drawStars(canvas, w, h);
                drawSun(canvas, w, h, 0.30f, 0.24f, 0.040f, 0xFFF2E8FF, 0x33B48CFF, false);
                drawRidge(canvas, w, h, 0.72f, 0.11f, 0xFF150F26, 1f);
                drawScrim(canvas, w, h, 0.12f);
                break;
            case DAY_SUNSET:
            default:
                drawSky(canvas, w, h, new int[]{
                        0xFF0A1440, 0xFF2A2A6E, 0xFF7C4483, 0xFFD96A5E, 0xFFF2A45E, 0xFF3A2C52, 0xFF141A33},
                        new float[]{0f, 0.34f, 0.55f, 0.68f, 0.74f, 0.78f, 1f});
                drawSun(canvas, w, h, 0.648f, 0.701f, 0.102f, 0xFFFFE6AD, 0xCCFFCF7D, true);
                drawSea(canvas, w, h, 0.757f, 0xFF8A4A63, 0xFF4A3060, 0xFF10142A);
                drawRidgeOverSea(canvas, w, h, 0xFF232A4D);
                drawSunReflection(canvas, w, h, 0.648f, 0.701f, 0.83f);
                drawScrim(canvas, w, h, 0.18f);
                break;
        }
    }

    /* ---------- 绘制基元 ---------- */

    private void drawSky(Canvas c, int w, int h, int[] colors, float[] pos) {
        p.setShader(new LinearGradient(0, 0, 0, h, colors, pos, Shader.TileMode.CLAMP));
        p.setStyle(Paint.Style.FILL);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    /** 海面：从 seaTop 到底部的竖向渐变。 */
    private void drawSea(Canvas c, int w, int h, float seaTop, int c0, int c1, int c2) {
        float y = seaTop * h;
        p.setShader(new LinearGradient(0, y, 0, h, new int[]{c0, c1, c2},
                new float[]{0f, 0.30f, 1f}, Shader.TileMode.CLAMP));
        p.setStyle(Paint.Style.FILL);
        c.drawRect(0, y, w, h, p);
        p.setShader(null);
    }

    /** 山脊剪影：一条折线，起伏用确定性伪随机保证稳定。 */
    private void drawRidge(Canvas c, int w, int h, float baseY, float amp, int color, float alpha) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        p.setAlpha((int) (255 * alpha));
        int n = 9;
        path.reset();
        path.moveTo(0, h * (baseY + amp));
        for (int i = 0; i < n; i++) {
            float x = w * (i + 0.5f) / n;
            float y = h * (baseY - amp * (((i * 7) % 5) - 2) / 2f);
            path.lineTo(x, y);
        }
        path.lineTo(w, h * (baseY + amp));
        path.lineTo(w, h);
        path.lineTo(0, h);
        path.close();
        c.drawPath(path, p);
        p.setAlpha(255);
    }

    /** 日落预设专用：海面之上的两段山脊（原型 SVG 的轮廓）。 */
    private void drawRidgeOverSea(Canvas c, int w, int h, int color) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        path.reset();
        path.moveTo(0, h * 0.701f);
        path.lineTo(w * 0.141f, h * 0.528f);
        path.lineTo(w * 0.266f, h * 0.653f);
        path.lineTo(w * 0.406f, h * 0.500f);
        path.lineTo(w * 0.547f, h * 0.667f);
        path.lineTo(w * 0.688f, h * 0.556f);
        path.lineTo(w * 0.828f, h * 0.681f);
        path.lineTo(w, h * 0.583f);
        path.lineTo(w, h * 0.778f);
        path.lineTo(0, h * 0.778f);
        path.close();
        c.drawPath(path, p);
    }

    private void drawSun(Canvas c, int w, int h, float cx, float cy, float rw, int core, int halo, boolean glow) {
        float x = cx * w, y = cy * h, r = rw * w;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        if (glow) {
            p.setShader(new RadialGradient(x, y, r * 3.8f,
                    new int[]{halo, (halo & 0x00FFFFFF), 0x00000000},
                    new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(x, y, r * 3.8f, p);
            p.setShader(null);
        } else {
            p.setColor(halo);
            c.drawCircle(x, y, r * 2.6f, p);
        }
        p.setColor(core);
        c.drawCircle(x, y, r * (glow ? 0.26f : 1f), p);
    }

    private void drawSunReflection(Canvas c, int w, int h, float cx, float sunY, float seaTop) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        float x = cx * w;
        p.setColor(0x59FFBF78);
        rect.set(x - w * 0.070f, h * seaTop + (h * sunY - h * seaTop) * 0.45f,
                x + w * 0.070f, h * (seaTop + 0.06f));
        c.drawOval(rect, p);
        p.setColor(0x2EFF9D5C);
        rect.set(x - w * 0.102f, h * (seaTop + 0.09f), x + w * 0.102f, h * (seaTop + 0.15f));
        c.drawOval(rect, p);
    }

    private void drawStars(Canvas c, int w, int h) {
        // 星星半径按视图高度缩放，缩略图里才不会变成一坨光斑。
        float k = Math.max(0.35f, h / 720f);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < STARS; i++) {
            float x = starX[i] * w, y = starY[i] * h, r = starR[i] * k;
            p.setColor(0x28FFFFFF);
            c.drawCircle(x, y, r * 2.4f, p);
            p.setColor(0xA0FFFFFF);
            c.drawCircle(x, y, r, p);
        }
    }

    private void drawScrim(Canvas c, int w, int h, float alpha) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.BLACK);
        p.setAlpha((int) (255 * alpha));
        c.drawRect(0, 0, w, h, p);
        p.setAlpha(255);
    }

    /** 用户图片：等比 center-crop 铺满。 */
    private void drawCustom(Canvas c, int w, int h) {
        int bw = custom.getWidth(), bh = custom.getHeight();
        float s = Math.max(w / (float) bw, h / (float) bh);
        float dw = bw * s, dh = bh * s;
        dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
        p.setShader(null);
        p.setFilterBitmap(true);
        c.drawBitmap(custom, null, dst, p);
        drawScrim(c, w, h, 0.22f);
    }
}
