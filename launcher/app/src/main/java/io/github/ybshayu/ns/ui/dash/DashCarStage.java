package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 驻车态车模位：透明车模 + 接触阴影 + 夜档尾灯辉光（§5.3 / §6.7 / §9.1）。
 *
 * <p>三条硬约束：
 * <ul>
 *   <li><b>不用模糊遮罩类绘制</b>：硬件加速下它直接失效（文档 §9.1 明确）。
 *       接触阴影与辉光都用 {@link RadialGradient} 画椭圆，靠 {@link Matrix} 把单位圆
 *       拉成椭圆，得到等价的柔和边缘。</li>
 *   <li><b>不叠层级投影 / 阴影 API</b>（车载 GPU 弱，§10.2-5 门禁：本包内这些调用 0 处）。</li>
 *   <li>{@code onDraw} 零分配：Paint / Rect / RectF / Shader 全部是字段，Shader 只在
 *       尺寸或昼夜变化时重建。</li>
 * </ul>
 *
 * <p>尺寸（设计 px）：车模底对齐居中、高上限 388，宽按 alpha 包围盒比例反算（约 242）；
 * 接触阴影 250×28；夜档辉光 300×150。
 */
public class DashCarStage extends View {

    /** 车模高度上限（设计 px）。 */
    private static final float CAR_H_MAX = 388f;
    private static final float CAR_W_MAX = 242f;
    /** 包围盒兜底比例（实车 420/262，与 MinimCarView 一致）。 */
    private static final float FALLBACK_H_OVER_W = 420f / 262f;

    private static final float SHADOW_W = 250f, SHADOW_H = 28f;
    private static final float GLOW_W = 300f, GLOW_H = 150f;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final Matrix matrix = new Matrix();

    private Bitmap car;
    private final Rect bbox = new Rect();
    private boolean night;
    private int builtW = -1, builtH = -1;
    private boolean builtNight;

    public DashCarStage(Context c) {
        super(c);
        setWillNotDraw(false);
    }

    /**
     * @param b    车模位图（可为 null，调用方据此隐藏本视图）
     * @param box  alpha 包围盒（决定车模宽高比，可空）
     * @param isNight 夜间档 → 叠尾灯辉光
     */
    public void setCar(Bitmap b, Rect box, boolean isNight) {
        boolean changed = car != b || night != isNight;
        car = b;
        night = isNight;
        bbox.setEmpty();
        if (box != null && box.width() > 0 && box.height() > 0) bbox.set(box);
        if (changed) invalidate();
    }

    public void setNight(boolean isNight) {
        if (night == isNight) return;
        night = isNight;
        builtNight = !isNight;   // 触发 shader 重建
        invalidate();
    }

    private void buildShaders(int w, int h) {
        builtW = w;
        builtH = h;
        builtNight = night;

        /* 接触阴影：夜 0.55 / 昼 0.22（§9.1）。中心略深、边缘透明。 */
        int a = night ? 0x8C000000 : 0x38000000;
        RadialGradient sg = new RadialGradient(0f, 0f, 1f,
                new int[]{a, a & 0x00FFFFFF | 0x30000000, 0x00000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        matrix.reset();
        matrix.setScale(SHADOW_W / 2f, SHADOW_H / 2f);
        matrix.postTranslate(w / 2f, h - SHADOW_H / 2f - 4f);
        sg.setLocalMatrix(matrix);
        shadowPaint.setShader(sg);

        /* 夜档尾灯辉光：rgba(255,70,80,.34) 的径向渐变，白天不画。 */
        int g = night ? 0x57FF4650 : 0x00FF4650;
        RadialGradient gg = new RadialGradient(0f, 0f, 1f,
                new int[]{g, (g & 0x00FFFFFF) | 0x24FF4650, 0x00FF4650},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        matrix.reset();
        matrix.setScale(GLOW_W / 2f, GLOW_H / 2f);
        matrix.postTranslate(w / 2f, h - GLOW_H / 2f - 30f);
        gg.setLocalMatrix(matrix);
        glowPaint.setShader(gg);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) buildShaders(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (builtW != w || builtH != h || builtNight != night) buildShaders(w, h);

        float sc = scale();
        if (sc <= 0f) sc = 1f;

        if (car != null && !car.isRecycled()) {
            /* 辉光与阴影都画在车**下面**（车挡住中间，露出来的部分才是接地阴影 / 尾灯泛光）。 */
            if (night) {
                glowPaint.setAlpha((int) (255f * Math.min(1f, sc)));
                canvas.drawRect(0f, 0f, w, h, glowPaint);
            }
            canvas.drawRect(0f, 0f, w, h, shadowPaint);
            drawCar(canvas, w, h);
        }
        /* 无车模时两样都不画：避免留下一块孤立的红斑 / 黑斑（§5.3 空态）。 */
    }

    /** 按实际视图高度与车模宽高比算缩放（远小于设计高时整体等比收小，防止溢出）。 */
    private float scale() {
        /* 注意是 float 除法：getHeight() 与 CAR_H 都是 int，写成 int/int 时高度 < 418 会得到 0，
         * 又被上面的 if (sc <= 0f) sc = 1f 兜回 1 —— 夜档辉光就永远满亮、不随高度衰减。 */
        float want = Math.min(1f, getHeight() / (float) DashTokens.CAR_H);
        return want;
    }

    private void drawCar(Canvas canvas, int w, int h) {
        Bitmap bmp = car;
        float hOverW = bbox.width() > 0 && bbox.height() > 0
                ? (float) bbox.height() / bbox.width() : FALLBACK_H_OVER_W;
        float carH = Math.min(CAR_H_MAX, h);
        float carW = Math.min(CAR_W_MAX, carH / hOverW);
        carH = carW * hOverW;
        if (bbox.width() > 0 && bbox.height() > 0) {
            src.set(bbox);
        } else {
            src.set(0, 0, bmp.getWidth(), bmp.getHeight());
        }
        dst.set((w - carW) / 2f, h - carH, (w + carW) / 2f, h);
        canvas.drawBitmap(bmp, src, dst, bmpPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        shadowPaint.setShader(null);
        glowPaint.setShader(null);
    }
}
