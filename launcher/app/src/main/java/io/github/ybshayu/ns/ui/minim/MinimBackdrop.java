package io.github.ybshayu.ns.ui.minim;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewParent;

import io.github.ybshayu.ns.ui.WallpaperView;

/**
 * v2.9.8：极简页毛玻璃的「模糊底图」。
 *
 * <p>做法：
 * <ol>
 *   <li>把当前全局壁纸视图（{@link WallpaperView}，由 HomeActivity {@link #setSource} 注入）
 *       按 1/8 缩略画进一张很小的 ARGB_8888 位图（1920×1080 → 240×135，仅 ~126KB）；</li>
 *   <li>按极简页真实合成关系叠一层 14% 的 {@link MinimPaperView} 天空色（与
 *       HomeScreen 给 minimPaper 的 alpha=0.14 一致）；</li>
 *   <li>做两遍可分离 box blur（水平 + 垂直，半径约 bw/40，240 宽时 6px）；</li>
 *   <li>缓存整张底图：壁纸版本（{@link WallpaperView#version()}）、尺寸、昼夜不变就不重算。</li>
 * </ol>
 *
 * <p>卡片绘制时拿自己的相对位置去这张小图里裁对应区域，放大绘制（filterBitmap 双线性），
 * 得到「壁纸被磨砂玻璃糊开」的效果。缩略图很小，模糊+采样一次只要几毫秒，
 * 而且只在换壁纸/昼夜切换/尺寸变化时发生一次，平时每帧只是一次 drawBitmap。
 *
 * <p>纯 UI 线程使用，无锁；缓存位图不做 recycle（避免硬件渲染线程上一帧仍引用时崩）。
 */
public final class MinimBackdrop {

    private MinimBackdrop() {
    }

    /** 缩略比例 1/8。 */
    private static final float SCALE = 1f / 8f;
    /** 与 HomeScreen.setPage 里 minimPaper.setAlpha(0.14f) 保持一致。 */
    private static final int PAPER_TINT_ALPHA = 36;   // round(255 * 0.14)

    private static View source;
    private static Bitmap cache;
    private static int cacheSw, cacheSh, cacheVer;
    private static boolean cacheNight;

    private static final Paint FILL = new Paint();
    private static final Paint PAPER_TINT = new Paint();
    private static final Rect SRC_RECT = new Rect();
    private static final RectF DST_RECT = new RectF();
    private static final int[] TMP_CARD = new int[2];
    private static final int[] TMP_SRC = new int[2];

    /** HomeActivity 注入壁纸层（必须与极简页在同一个父容器坐标系下）。 */
    public static void setSource(View v) {
        if (source == v) return;
        source = v;
        cache = null;
    }

    /** 壁纸/昼夜变化后调用（版本号变化也会自动检测，这里用于主动清缓存）。 */
    public static void invalidate() {
        cache = null;
    }

    /** P0-4/P2：低内存时丢弃模糊底图缓存（下次绘制按需重建，只 ~126KB）。 */
    public static void trimMemory() {
        cache = null;
    }

    /**
     * 把卡片位置的模糊壁纸画到 canvas（0,0,cardW,cardH），失败返回 false 让调用方用纯色兜底。
     * 调用前 canvas 已经 clipPath 成圆角矩形。
     */
    public static boolean drawForCard(Canvas canvas, View card, int cardW, int cardH,
                                      boolean night, Paint filterPaint) {
        View src = source;
        if (src == null || cardW <= 0 || cardH <= 0) return false;
        int sw = src.getWidth(), sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return false;
        Bitmap bmp = get(night, sw, sh);
        if (bmp == null || bmp.isRecycled()) return false;

        origin(card, TMP_CARD);
        origin(src, TMP_SRC);
        float left = TMP_CARD[0] - TMP_SRC[0];
        float top = TMP_CARD[1] - TMP_SRC[1];
        float scaleX = bmp.getWidth() / (float) sw;
        float scaleY = bmp.getHeight() / (float) sh;
        int sl = Math.round(left * scaleX);
        int st = Math.round(top * scaleY);
        int sr = Math.round((left + cardW) * scaleX);
        int sb = Math.round((top + cardH) * scaleY);
        if (sr <= 0 || sb <= 0 || sl >= bmp.getWidth() || st >= bmp.getHeight()) return false;
        SRC_RECT.set(Math.max(0, sl), Math.max(0, st),
                Math.min(bmp.getWidth(), sr), Math.min(bmp.getHeight(), sb));
        if (SRC_RECT.width() <= 0 || SRC_RECT.height() <= 0) return false;
        DST_RECT.set(0f, 0f, cardW, cardH);
        canvas.drawBitmap(bmp, SRC_RECT, DST_RECT, filterPaint);
        return true;
    }

    /** 取（必要时重建）整张模糊底图。 */
    private static Bitmap get(boolean night, int sw, int sh) {
        int ver = WallpaperView.version();
        if (cache != null && !cache.isRecycled() && cacheSw == sw && cacheSh == sh
                && cacheVer == ver && cacheNight == night) {
            return cache;
        }
        int bw = Math.max(1, Math.round(sw * SCALE));
        int bh = Math.max(1, Math.round(sh * SCALE));
        Bitmap bmp;
        try {
            bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            return null;
        }
        Canvas c = new Canvas(bmp);
        boolean ok = false;
        if (source != null) {
            try {
                c.save();
                c.scale(bw / (float) sw, bh / (float) sh);
                source.draw(c);
                c.restore();
                ok = true;
            } catch (Throwable t) {
                try {
                    c.restore();
                } catch (Throwable ignored) {
                }
                ok = false;
            }
        }
        if (!ok) {
            bmp.eraseColor(MinimPaperView.skyColor(night));
        }
        /* 极简页背景真实合成：壁纸 + 14% 的 MinimPaperView 天光色 */
        int sky = MinimPaperView.skyColor(night);
        PAPER_TINT.setStyle(Paint.Style.FILL);
        PAPER_TINT.setColor((sky & 0x00FFFFFF) | (PAPER_TINT_ALPHA << 24));
        c.drawRect(0, 0, bw, bh, PAPER_TINT);

        try {
            int[] px = new int[bw * bh];
            bmp.getPixels(px, 0, bw, 0, 0, bw, bh);
            int r = Math.max(2, Math.round(bw / 40f));
            boxBlur(px, bw, bh, r);
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh);
        } catch (Throwable ignored) {
            /* 模糊失败就用未模糊的缩略图，也比没有强 */
        }
        cache = bmp;
        cacheSw = sw;
        cacheSh = sh;
        cacheVer = ver;
        cacheNight = night;
        return cache;
    }

    /** 视图在整棵视图树布局坐标里的左上角（累加 left/top 直到根）。 */
    private static void origin(View v, int[] out) {
        int x = 0, y = 0;
        View cur = v;
        int guard = 0;
        while (cur != null && guard++ < 32) {
            x += cur.getLeft();
            y += cur.getTop();
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        out[0] = x;
        out[1] = y;
    }

    /** 可分离 box blur（水平 + 垂直），滑动窗口 O(n)，边缘 clamp。 */
    static void boxBlur(int[] px, int w, int h, int r) {
        if (px == null || w < 1 || h < 1 || r < 1) return;
        int[] tmp = new int[w * h];
        int win = r * 2 + 1;
        /* 水平：px → tmp */
        for (int y = 0; y < h; y++) {
            int base = y * w;
            int sa = 0, sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int p = px[base + clamp(k, 0, w - 1)];
                sa += (p >>> 24) & 0xFF;
                sr += (p >> 16) & 0xFF;
                sg += (p >> 8) & 0xFF;
                sb += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                tmp[base + x] = ((sa / win) << 24) | ((sr / win) << 16)
                        | ((sg / win) << 8) | (sb / win);
                int pOut = px[base + clamp(x - r, 0, w - 1)];
                int pIn = px[base + clamp(x + r + 1, 0, w - 1)];
                sa += ((pIn >>> 24) & 0xFF) - ((pOut >>> 24) & 0xFF);
                sr += ((pIn >> 16) & 0xFF) - ((pOut >> 16) & 0xFF);
                sg += ((pIn >> 8) & 0xFF) - ((pOut >> 8) & 0xFF);
                sb += (pIn & 0xFF) - (pOut & 0xFF);
            }
        }
        /* 垂直：tmp → px */
        for (int x = 0; x < w; x++) {
            int sa = 0, sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int p = tmp[clamp(k, 0, h - 1) * w + x];
                sa += (p >>> 24) & 0xFF;
                sr += (p >> 16) & 0xFF;
                sg += (p >> 8) & 0xFF;
                sb += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                px[y * w + x] = ((sa / win) << 24) | ((sr / win) << 16)
                        | ((sg / win) << 8) | (sb / win);
                int pOut = tmp[clamp(y - r, 0, h - 1) * w + x];
                int pIn = tmp[clamp(y + r + 1, 0, h - 1) * w + x];
                sa += ((pIn >>> 24) & 0xFF) - ((pOut >>> 24) & 0xFF);
                sr += ((pIn >> 16) & 0xFF) - ((pOut >> 16) & 0xFF);
                sg += ((pIn >> 8) & 0xFF) - ((pOut >> 8) & 0xFF);
                sb += (pIn & 0xFF) - (pOut & 0xFF);
            }
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
