package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

public class ScalingRoot extends FrameLayout {

    /**
     * 设计空间按 UI 规范 §1 定为 1280×720。实车 1920×1080 时缩放恰好 1.5×，
     * 手机上横向铺满、宽度按比例外扩（中间带权重的列吸收多余宽度）。
     */
    public static final float DESIGN_W = 1280f;
    public static final float DESIGN_H = 720f;

    /* P2：缓存上次应用的变换值，值没变就不调用 setter，避免每次 onMeasure 都触发
     * RenderNode 失效 / 整树重绘（Android 9 硬件加速下收益明显）。 */
    private float lastScale = Float.NaN;
    private float lastTx = Float.NaN;
    private float lastTy = Float.NaN;
    private boolean pivotSet;

    public ScalingRoot(Context c) {
        super(c);
    }

    @Override
    protected void onMeasure(int wms, int hms) {
        int w = MeasureSpec.getSize(wms);
        int h = MeasureSpec.getSize(hms);
        View child = getChildCount() > 0 ? getChildAt(0) : null;
        if (child != null) {
            float scale;
            int childW;
            if (w * DESIGN_H >= h * DESIGN_W) {
                // Screen at least as wide as the 16:9 design: fill edge to
                // edge - the center column (weight 1) absorbs the extra width.
                scale = h / DESIGN_H;
                childW = Math.round(w / scale);
            } else {
                // Narrower than the design ratio: fit width, letterbox top/
                // bottom (the car machine itself is exactly 1920x1080).
                scale = w / DESIGN_W;
                childW = (int) DESIGN_W;
            }
            child.measure(
                    MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec((int) DESIGN_H, MeasureSpec.EXACTLY));
            if (!pivotSet) {
                child.setPivotX(0);
                child.setPivotY(0);
                pivotSet = true;
            }
            if (scale != lastScale) {
                child.setScaleX(scale);
                child.setScaleY(scale);
                lastScale = scale;
            }
            float tx = (w - childW * scale) / 2f;
            float ty = (h - DESIGN_H * scale) / 2f;
            if (tx != lastTx) {
                child.setTranslationX(tx);
                lastTx = tx;
            }
            if (ty != lastTy) {
                child.setTranslationY(ty);
                lastTy = ty;
            }
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        View child = getChildCount() > 0 ? getChildAt(0) : null;
        if (child != null) {
            // Must match the width chosen in onMeasure, otherwise children
            // measured against the extended width overflow the layout bounds
            // and the right column slides off screen.
            child.layout(0, 0, child.getMeasuredWidth(), (int) DESIGN_H);
        }
    }
}
