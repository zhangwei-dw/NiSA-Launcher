package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

import io.github.ybshayu.ns.R;

/**
 * 极简导航卡的"车模"（v2.9.0 起路面已按用户要求移除，只留车）。
 *
 * 车模使用两张内置白色轩逸经典后俯视图（mm_car_suv / mm_car_suv_drak，
 * 同一几何：262×420，车尾朝画面下方（与原 SUV 图同视角），车尾车牌「冀BL88Q0」；夜版点亮红色尾灯。
 * MinimHome.rebuild() 重建时按 MinimSkin 选）。
 * 绘制比例由构造期 alpha 包围盒扫描得出，不依赖下面的兜底常量。
 *
 * 布局约定（防遮挡的关键）：本视图由 {@link MinimNavCard} 放进竖向布局流的
 * **弹性空档**（weight=1 的 spacer 位）：顶部卡/红绿灯/电子眼/车道行弹出时，
 * 空档自动变矮，结构上车模永远拿不到能盖住其它内容的空间——
 * 空闲时显得大，信息多时自动让位。
 *
 * v2.9.1（用户反馈"太大 + 下方留白"）：
 *  - 车模缩小到 v2.9.0 的 2/3（实车宽约卡宽 41%）；
 *  - 构造期扫描 alpha 求实车像素包围盒，绘制时只画 bbox 区域——位图四周的
 *    透明边不再参与定位，车底正好贴住视图底缘（cj 信息条上方），
 *    下方不再有大片留白。
 *
 * v2.9.2（个性化，用户反馈车模偏小、车牌字太小）：
 *  - 占比从 41.3%/61.3% 提到 50%/75%（线性 ×1.22），仍受弹性空档高度约束，
 *    信息多时自动缩小让位；
 *  - 素材车牌由 118×30（字号 22）放大到 136×36（字号 27，横向 0.90 压缩），
 *    整屏下车牌与车尾比例协调。
 *
 * v2.9.3（个性化再放大，用户要求车模和车牌都再大一点）：
 *  - 占比 50%/75% → 57%/85%（线性 ×1.14）；车顶与上方电子眼卡仍留约 15% 空档；
 *  - 车牌 136×36 → 150×39（字号 27 → 30，横向 0.88），车尾牌面仍不压尾灯。
 *
 * v2.9.4（个性化第三档，用户再次要求车模和车牌都放大）：
 *  - 占比 57%/85% → 65%/92%（宽 ×1.14、高 ×1.08；相对 v2.9.1 约 ×1.57 / ×1.50）；
 *  - 车牌 150×39 → 158×42（字号 30 → 32，横向 0.88），左右距尾灯仍各留约 10px 牌底边距。
 */
public class MinimCarView extends View {

    /** 位图带透明边时的兜底比例（实车高/实车宽，轩逸经典 420×262 实测）。 */
    private static final float FALLBACK_H_OVER_W = 420f / 262f;

    /** v2.9.4（个性化第三档）：实车宽目标 = 卡内容宽的 65%；高度上限 = 弹性空档高的 92%。
     *  相对 v2.9.3（57% / 85%）宽再 ×1.14、高再 ×1.08；车顶与上方电子眼卡仍留约 8% 空档
     *  （空档高约 290px 时车顶距卡底约 23px），不重叠；弹性空档约束仍在（信息行弹出时
     *  自动缩小让位），车底贴 cj 条上方。配套车牌：158×42、字号 32、横向 0.88。 */
    private static final float CAR_W_FRAC = 0.65f;
    private static final float CAR_H_FRAC = 0.92f;

    private final Bitmap car;
    /** alpha 包围盒（实车像素区域），构造期扫描一次；空 Rect = 用整图兜底。 */
    private final Rect bbox = new Rect();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();

    public MinimCarView(Context c) {
        super(c);
        car = BitmapFactory.decodeResource(getResources(),
                MinimSkin.night() ? R.drawable.mm_car_suv_drak : R.drawable.mm_car_suv);
        scanBbox();
    }

    /** 位图 262×420 带透明边，扫描 alpha>8 的包围盒得到实车区域。 */
    private void scanBbox() {
        if (car == null) return;
        int w = car.getWidth(), h = car.getHeight();
        int[] px = new int[w * h];
        car.getPixels(px, 0, w, 0, 0, w, h);
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) > 8) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) return;   // 全透明兜底：onDraw 用整图
        bbox.set(minX, minY, maxX + 1, maxY + 1);
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight();
        if (w < 10 || h < 10 || car == null) return;

        /* 实车宽 = 卡内容宽的 65%，实车高不超过空档高度的 92%
         *（弹性空档变矮时自动让位）。bbox 裁剪后 carW 就是实车宽，无需还原透明边。 */
        float hOverW = bbox.width() > 0 && bbox.height() > 0
                ? (float) bbox.height() / bbox.width() : FALLBACK_H_OVER_W;
        float carW = Math.min(w * CAR_W_FRAC, (h * CAR_H_FRAC) / hOverW);
        float carH = carW * hOverW;

        if (bbox.width() > 0 && bbox.height() > 0) {
            src.set(bbox);
        } else {
            src.set(0, 0, car.getWidth(), car.getHeight());
        }
        /* 车底贴视图底缘（cj 信息条上方），水平居中。 */
        dst.set((w - carW) / 2f, h - carH, (w + carW) / 2f, h);
        cv.drawBitmap(car, src, dst, paint);
    }
}
