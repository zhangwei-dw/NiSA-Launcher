package io.github.ybshayu.ns.ui.minim;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 极简页的昼夜配色与"天光+远山"面板底。
 *
 * 色值直接对齐原型 v2 的 CSS 变量（minimalism-mode-prototype.html）：
 * <pre>
 *   昼 面板 #D9E5F4 → #EDF3FA → #FFFFFF   文字 #2B3442 / #7C8798
 *   夜 面板 #141B27 → #121824 → #0F141E   文字 #F2F5F9 / #9EA8B8
 * </pre>
 * 面板顶部的远山剪影对应原型 {@code .card::after}。
 *
 * 为什么独立一套、不走项目 Palette：极简页是完整皮肤
 * （浅色卡面 + 深色文字），v5 深色玻璃那套套上去会完全不像，用户已就此纠偏。
 */
public final class MinimSkin {

    private MinimSkin() {
    }

    /** 由 HomeActivity.applyWallpaper 写入（= effectiveNight()），保证与壁纸同源；
     *  不能直接读 ThemeState——时段兜底的夜间不会经过 ThemeState。 */
    private static boolean night = false;
    /** v2.9.9：极简页毛玻璃开关（Prefs.minimGlass，默认开；设置页「桌面」面板可切）。 */
    private static boolean glass = true;

    public static void setNight(boolean n) {
        night = n;
    }

    public static boolean night() {
        return night;
    }

    public static void setGlass(boolean on) {
        glass = on;
    }

    public static boolean glass() {
        return glass;
    }

    /* ---------- 文字 ---------- */

    /*
     * v1.0.2 第 7 项：极简页昼夜配色定稿。
     * 昼 = 柔和雾灰（v2.8.2 的 #D8DFE6 乘色 + 雾白面板保持不变）；
     * 夜 = 深灰蓝（原 #141B27 近黑蓝抬到 #202A38 一带的灰蓝，卡片/纸底同步）。
     * 只改页面配色与视觉亮度，沿用原昼夜判断，不加任何屏幕亮度调节。
     */

    /* 色值对齐 Phase 1 Tier B 令牌：
     * 昼 tx #232D3B / tx2 #4A5668 / tx3 #5A6577；夜 #F2F5F9 / #A2ADBD / #8A96A8。 */
    public static int tx() {
        return night() ? 0xFFF2F5F9 : 0xFF232D3B;
    }

    public static int tx2() {
        return night() ? 0xFFA2ADBD : 0xFF4A5668;
    }

    public static int tx3() {
        return night() ? 0xFF8A96A8 : 0xFF5A6577;
    }

    public static int lyric() {
        return night() ? 0xFF9FD0FF : 0xFF2062C4;
    }

    /* ---------- 强调色 ---------- */

    /**
     * 昼间 Tier B 强调色 = Phase 1 令牌 #2062C4（5.36:1 on 雾白 0xD1E4EAF2）；
     * 夜间仍是 #4DA3FF，跟全局强调色一致。
     */
    public static int acc() {
        return night() ? 0xFF4DA3FF : 0xFF2062C4;
    }

    /** 强调色的淡底（选中芯片、图标底）。 */
    public static int accBg() {
        return night() ? 0x2E4DA3FF : 0x242062C4;
    }

    /* ---------- 玻璃层（顶部卡 / cj 条 / 快捷按钮） ---------- */

    /**
     * v2.8.2：昼间从 88% 纯白改成 82% 雾白（#E4EAF2）。
     *
     * <p>带 alpha 是故意的 —— 卡片后面就是 {@link MinimPaperView} 的天空，透一点上来
     * 才有「玻璃浮在壁纸上」的层次，而不是一块死白的板子。
     */
    public static int panelFill() {
        return night() ? 0xD9202A38 : 0xD1E4EAF2;
    }

    public static int panelBrd() {
        return night() ? 0x21FFFFFF : 0x33FFFFFF;
    }

    /* ---------- v2.9.8 毛玻璃卡面 ---------- */

    /** 卡片磨砂霜层渐变（盖在模糊壁纸上：昼约 80%→76% / 夜约 85%→83%，透出模糊壁纸又保住对比度）。 */
    public static int glassTintTop() {
        return night() ? 0xD9233043 : 0xCCF6F9FD;
    }

    public static int glassTintBottom() {
        return night() ? 0xD41C2635 : 0xC2EAEFF6;
    }

    /** 顶部玻璃高光（白 9%~18% 向下淡出）。 */
    public static int glassSheen() {
        return night() ? 0x16FFFFFF : 0x2EFFFFFF;
    }

    /** 圆角内描边高光。 */
    public static int glassEdge() {
        return night() ? 0x38FFFFFF : 0xB3FFFFFF;
    }

    /** 应用图标的白色底座：比卡面亮一档，彩色图标才不会糊在雾灰上。 */
    public static int iconFill() {
        return night() ? 0xD91A2230 : 0xE2FFFFFF;
    }

    /* ---------- 小格（车道 / 源标签 / 应用格） ---------- */

    public static int chipFill(boolean on) {
        if (on) return accBg();
        return night() ? 0x0FFFFFFF : 0x0F232D3B;
    }

    public static int chipBrd(boolean on) {
        if (on) return acc();
        return night() ? 0x21FFFFFF : 0x33FFFFFF;
    }

    /* ---------- 卡面资源染色 ---------- */

    /**
     * 昼间把卡面位图乘成雾灰用的颜色（{@link android.graphics.PorterDuff.Mode#MULTIPLY}）。
     *
     * <p>由 #D8DFE6 乘卡面的白点 (244,246,250) 得 (207,215,226)，正是 v2.8.2 的目标卡面。
     */
    private static final int CARD_TINT = 0xFFD8DFE6;

    /**
     * v2.8.2：昼间给卡面位图乘一层雾灰，夜间不处理。
     *
     * <p><b>为什么不是改 MinimSkin.panel()</b>：三张卡的底是
     * {@code mm_nav_bg.png} / {@code mm_music_bg.png} 这类 642×1018 的<b>不透明</b>
     * 642×1018 不透明位图，{@code panel()} 是没人调用的死代码。
     * 所以降亮度只能作用在图上 —— 要么换一套图，要么运行时染色，这里选了后者：
     * 卡面渐变、四角淡蓝边全部保留，白点精确落到目标色，且可随着色板一处改。
     *
     * <p>MULTIPLY 在 API 19 的 {@code BitmapDrawable} 上正常（软/硬渲染都支持）。
     */
    public static void tintCardBg(android.view.View v) {
        if (night()) return;
        android.graphics.drawable.Drawable d = v.getBackground();
        if (d == null) return;
        /* mutate()：Drawable 的 ConstantState 是跨实例共享的，不改的话
         * 夜间那份（同名资源的另一个实例）会一起被乘暗。 */
        d.mutate().setColorFilter(new android.graphics.PorterDuffColorFilter(
                CARD_TINT, android.graphics.PorterDuff.Mode.MULTIPLY));
        v.invalidate();
    }

    /** 把手胶囊。 */
    public static int pill() {
        return night() ? 0x8CDCE4F0 : 0xC4DDE4ED;
    }

    /** 分隔线。 */
    public static int divider() {
        return night() ? 0x14FFFFFF : 0x14232D3B;
    }

    /* ---------- 面板底 ---------- */

    public static Drawable panel() {
        return new Panel();
    }

    /** 天光渐变 + 两道远山剪影（原型 .card 的 before/after）。 */
    private static final class Panel extends Drawable {

        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint m = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        @Override
        public void draw(Canvas cv) {
            Rect b = getBounds();
            float w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            boolean n = night();

            /* 天光渐变（0% / 24% / 55% 三个停止点，55% 以后 clamp） */
            /* v2.8.2：昼间由「不透明 → #FFFFFF」改成「半透明雾白 78%→85%」。
             * 原来卡面一路白到纯白，整页平均亮度 240，另两页只有 100，滑过去像换了
             * 个 App；现在 82% 左右透出下面的天空，亮度降到 220 出头并有了层次。
             * 不再出现 100% 白 —— Material You 的浅色面也只到 tonal-95。 */
            p.setShader(new LinearGradient(0, b.top, 0, b.top + h,
                    new int[]{
                            n ? 0xFF141B27 : 0xC7E4EAF2,
                            n ? 0xFF121824 : 0xD1E4EAF2,
                            n ? 0xFF0F141E : 0xD9E4EAF2},
                    new float[]{0f, 0.24f, 0.55f},
                    Shader.TileMode.CLAMP));
            cv.drawRect(b.left, b.top, b.right, b.bottom, p);
            p.setShader(null);

            float mh = h * 0.26f;

            /* 远山一（白 35%：昼实、夜淡） */
            m.setColor(n ? 0x1FFFFFFF : 0x38FFFFFF);
            path.reset();
            path.moveTo(b.left, b.top + mh * 0.56f);
            path.quadTo(b.left + w * 0.19f, b.top + mh * 0.28f,
                    b.left + w * 0.41f, b.top + mh * 0.49f);
            path.quadTo(b.left + w * 0.66f, b.top + mh * 0.72f,
                    b.right, b.top + mh * 0.41f);
            path.lineTo(b.right, b.top);
            path.lineTo(b.left, b.top);
            path.close();
            cv.drawPath(path, m);

            /* 远山二（青灰 16%） */
            m.setColor(n ? 0x0FA0B9D7 : 0x1AA0B9D7);
            path.reset();
            path.moveTo(b.left, b.top + mh * 0.78f);
            path.quadTo(b.left + w * 0.28f, b.top + mh * 0.52f,
                    b.left + w * 0.56f, b.top + mh * 0.68f);
            path.quadTo(b.left + w * 0.80f, b.top + mh * 0.84f,
                    b.right, b.top + mh * 0.58f);
            path.lineTo(b.right, b.top);
            path.lineTo(b.left, b.top);
            path.close();
            cv.drawPath(path, m);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
