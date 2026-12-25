package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.widget.FrameLayout;

/**
 * 极简页三张卡的统一圆角底座（v1.9.28；v2.9.8 起改为毛玻璃卡面）。
 *
 * <p>v2.9.8 毛玻璃层次（自下而上）：
 * <ol>
 *   <li><b>模糊壁纸</b>：{@link MinimBackdrop#drawForCard} 从低分辨率模糊底图裁出本卡所在区域放大绘制；</li>
 *   <li><b>磨砂霜层</b>：主题色半透明渐变（昼 85%→80% 雾白 / 夜 85% 深灰蓝），既透出模糊壁纸
 *       的明暗层次，又保证深/浅文字对比度不降；</li>
 *   <li><b>顶部高光</b>：白 8%~14% 向下淡出的线性渐变，形成玻璃质感；</li>
 *   <li>子 View（由 dispatchDraw 绘制，跳过原本不透明的卡片背景）；</li>
 *   <li><b>圆角内描边</b>：白色高光边（昼 60% / 夜 18%）。</li>
 * </ol>
 *
 * <p>圆角裁剪仍用 {@link Canvas#clipPath}（API 19 没有 clipToOutline；圆角矩形凸路径硬件加速支持）。
 * 背景 drawable 仍保留在 View 上（构造期设置），只是不再由 draw() 绘制，避免与毛玻璃叠两层。
 */
public class RoundedCard extends FrameLayout {

    /** 设计空间（1280×720）圆角半径：主卡 22（Tokens.R_CARD）。 */
    private static final float RADIUS = io.github.ybshayu.ns.ui.Tokens.R_CARD;

    private final Path clip = new Path();
    private final RectF bounds = new RectF();
    private final RectF edgeRect = new RectF();
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private LinearGradient tintShader, sheenShader;
    private int clipW = -1, clipH = -1;
    private boolean stateNight;
    private boolean shaderReady;

    public RoundedCard(Context c) {
        super(c);
    }

    /**
     * 旧接口（v1.9.x 壁纸透明度）：毛玻璃卡面已自带半透明霜层，这里只触发一次重绘，保留兼容。
     */
    public void applyWallpaperTransparency() {
        invalidate();
    }

    private void ensureGeometry(int w, int h, boolean night) {
        if (w == clipW && h == clipH && night == stateNight && shaderReady) return;
        clipW = w;
        clipH = h;
        stateNight = night;
        clip.reset();
        bounds.set(0f, 0f, w, h);
        clip.addRoundRect(bounds, RADIUS, RADIUS, Path.Direction.CW);

        tintShader = new LinearGradient(0f, 0f, 0f, h,
                MinimSkin.glassTintTop(), MinimSkin.glassTintBottom(), Shader.TileMode.CLAMP);
        sheenShader = new LinearGradient(0f, 0f, 0f, Math.max(1f, h * 0.42f),
                MinimSkin.glassSheen(), 0x00FFFFFF, Shader.TileMode.CLAMP);
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(1.5f);
        edgePaint.setColor(MinimSkin.glassEdge());
        edgeRect.set(1f, 1f, w - 1f, h - 1f);
        shaderReady = true;
    }

    @Override
    public void draw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) {
            super.draw(canvas);
            return;
        }
        boolean night = MinimSkin.night();
        ensureGeometry(w, h, night);

        canvas.save();
        canvas.clipPath(clip);

        /* v2.9.9：关闭毛玻璃时走原逻辑——画卡片自带的不透明渐变背景 + 子 View，
         * 与加入毛玻璃之前的观感完全一致。 */
        if (!MinimSkin.glass()) {
            super.draw(canvas);
            canvas.restore();
            return;
        }

        /* 1) 模糊壁纸 */
        boolean drew = MinimBackdrop.drawForCard(canvas, this, w, h, night, bmpPaint);
        if (!drew) {
            fillPaint.setShader(null);
            fillPaint.setColor(MinimSkin.panelFill());
            canvas.drawRect(0f, 0f, w, h, fillPaint);
        }
        /* 2) 磨砂霜层 */
        fillPaint.setShader(tintShader);
        canvas.drawRect(0f, 0f, w, h, fillPaint);
        /* 3) 顶部玻璃高光 */
        sheenPaint.setShader(sheenShader);
        canvas.drawRect(0f, 0f, w, h, sheenPaint);

        /* 4) 子 View（跳过卡片自身不透明背景） */
        dispatchDraw(canvas);

        /* 5) 圆角内描边高光 */
        edgePaint.setShader(null);
        canvas.drawRoundRect(edgeRect, RADIUS - 1f, RADIUS - 1f, edgePaint);

        canvas.restore();
    }
}
