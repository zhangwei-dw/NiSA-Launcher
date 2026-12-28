package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

import io.github.ybshayu.ns.data.CarModelStore;

/**
 * 极简导航卡的"车模"（v2.9.0 起路面已按用户要求移除，只留车）。
 *
 * 车模候选：内置 mm_car_suv / mm_car_suv_drak 在 v1.1.3 起已换成 1×1 透明占位图
 * （原 262×420 白色/夜间亮灯车模已备份到本机），实际车模由设置页从存储导入的自定义图提供
 * （存车机内部目录，见 CarModelStore）。
 * 具体用哪张由 {@link CarModelStore#load} 决定（按设置档位 + 解码缓存）。
 *
 * 布局约定（防遮挡的关键）：本视图由 {@link MinimNavCard} 放进竖向布局流的
 * **弹性空档**（weight=1 的 spacer 位）：顶部卡/红绿灯/电子眼/车道行弹出时，
 * 空档自动变矮，结构上车模永远拿不到能盖住其它内容的空间——
 * 空闲时显得大，信息多时自动让位。
 *
 * 绘制比例由 {@link CarModelStore.Loaded#bbox}（alpha 包围盒，随解码缓存复用，
 * 不再每次构造都重扫）得出：车宽占卡内容宽 65%、车高不超过空档高度 92%，
 * 车底贴视图底缘（cj 信息条上方），位图四周透明边不参与定位。
 */
public class MinimCarView extends View {

    /** 位图带透明边时的兜底比例（实车高/实车宽，轩逸经典 420×262 实测）。 */
    private static final float FALLBACK_H_OVER_W = 420f / 262f;

    /** 实车宽目标 = 卡内容宽的 65%；高度上限 = 弹性空档高的 92%。 */
    private static final float CAR_W_FRAC = 0.65f;
    private static final float CAR_H_FRAC = 0.92f;

    private CarModelStore.Loaded loaded;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();

    public MinimCarView(Context c) {
        super(c);
        reload();
    }

    /**
     * v1.1.2：从 {@link CarModelStore} 取当前档位的车模。
     * 命中解码缓存时零读盘；仅在缓存未命中（首次/换了自定义图）才解码并扫描包围盒。
     */
    public void reload() {
        loaded = CarModelStore.load(getContext(), MinimSkin.night());
        invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight();
        CarModelStore.Loaded l = loaded;
        if (w < 10 || h < 10 || l == null || l.bitmap == null) return;
        Bitmap car = l.bitmap;
        Rect bbox = l.bbox;

        /* 实车宽 = 卡内容宽的 65%，实车高不超过空档高度的 92%
         *（弹性空档变矮时自动让位）。bbox 裁剪后 carW 就是实车宽，无需还原透明边。 */
        float hOverW = bbox != null && bbox.width() > 0 && bbox.height() > 0
                ? (float) bbox.height() / bbox.width() : FALLBACK_H_OVER_W;
        float carW = Math.min(w * CAR_W_FRAC, (h * CAR_H_FRAC) / hOverW);
        float carH = carW * hOverW;

        if (bbox != null && bbox.width() > 0 && bbox.height() > 0) {
            src.set(bbox);
        } else {
            src.set(0, 0, car.getWidth(), car.getHeight());
        }
        /* 车底贴视图底缘（cj 信息条上方），水平居中。 */
        dst.set((w - carW) / 2f, h - carH, (w + carW) / 2f, h);
        cv.drawBitmap(car, src, dst, paint);
    }
}
