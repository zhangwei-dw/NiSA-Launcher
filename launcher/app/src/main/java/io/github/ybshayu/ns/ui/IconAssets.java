package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

/**
 * 位图资源表：转向箭头与车道箭头。
 *
 * <p><b>转向箭头</b>：使用项目内置的 `hud_sou1..hud_sou28` 位图，
 * 按兼容协议中的 ICON 值一一对应（ICON K → hud_souK）。
 *
 * <p><b>车道箭头</b>：使用 `land_0..land_83`，与 `drive_way_lane_Back_icon` 一一对应。
 * 图标自带颜色在复杂壁纸上不易辨认，因此运行时按用途重着色；形状与抗锯齿保持不变。
 * 普通和推荐车道通过颜色区分，不再额外叠加 alpha。
 */
public final class IconAssets {

    private IconAssets() {
    }

    /* ---------- 转向箭头（高德 ICON → hud_souK，恒等映射） ---------- */

    private static final int[] HERO = new int[29];

    static {
        for (int i = 0; i < HERO.length; i++) HERO[i] = hudId(i == 0 ? 9 : i);
    }

    private static int hudId(int k) {
        try {
            return io.github.ybshayu.ns.R.drawable.class.getField("hud_sou" + k).getInt(null);
        } catch (Throwable t) {
            try {
                return io.github.ybshayu.ns.R.drawable.hud_sou9;
            } catch (Throwable t2) {
                return 0;
            }
        }
    }

    /** 高德 ICON → 转向箭头位图（越界回落直行）。 */
    public static int hero(int icon) {
        /* v3.6.2：撤掉 v1.9.15 的「ICON=8 → 直行」改写。
         *
         * v1.9.15 当年只看到「ICON=8 连续几百帧出现在直路」，就判定 8=直行，
         * 于是把 8 强行改成 9（直行图标）——这一改正好把**掉头**吞掉了：
         * 用户实车反馈「掉头时中间大箭头不变，但车道引导有掉头」，就是这个。
         *
         * 六份实车日志重新统计（判定标准：这一帧距动作 <=60 m，之后 40 s 内
         * 车头朝向翻转 >140°）：
         *   ICON=2 → 584 帧里 20 次真掉头 = 3.4%
         *   ICON=3 →  65 帧里  3 次真掉头 = 4.6%
         *   ICON=8 →  29 帧里 20 次真掉头 = 69.0%
         * 8 是唯一「高比例紧跟 180° 掉头」的编号，2/3 只是左转右转的噪声。
         *
         * 单次最硬的证据 11-07 14:19:45.579：
         *   ICON=8、距离 18 m、航向 103°
         *   → 1.1 s 后 ICON=2、航向 312°（翻转 151°），段距离从 18 m 跳到 745 m。
         * 车真的掉了个头，而掉头前高德发的就是 8。
         *
         * 另外高德自带位图 sou8 画的就是掉头箭头（sou19 是反向那个方向的掉头），
         * 也说明 8 的语义本来就是掉头。 */
        if (icon >= 1 && icon < HERO.length) return HERO[icon];
        return HERO[9];
    }

    /* ---------- 车道箭头（drive_way_lane_Back_icon → land_N，恒等） ---------- */

    private static final int[] LANE = new int[84];

    static {
        for (int i = 0; i < LANE.length; i++) LANE[i] = landId(i);
    }

    private static int landId(int i) {
        try {
            return io.github.ybshayu.ns.R.drawable.class.getField("land_" + i).getInt(null);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** backIcon 无效或资源缺失时返回 0，交给车道组件显示未知占位。 */
    public static int lane(int backIcon) {
        if (backIcon >= 0 && backIcon < LANE.length) return LANE[backIcon];
        return 0;
    }

    /* ---------- 环岛出口图标（v1.9.11） ----------
     * turnType 11/12 表示逆时针环岛，17/18 表示顺时针；
     * 出口号来自兼容协议中的 ROUNG_ABOUT_NUM。 */

    /**
     * 环岛出口图已改 RoundaboutPainter 绘制（三页同源）；
     * 本方法保留签名返回 0，调用方据此走绘制分支。
     */
    public static int roundabout(int turnType, int num) {
        return 0;
    }

    private static int id(String name) {
        try {
            return io.github.ybshayu.ns.R.drawable.class.getField(name).getInt(null);
        } catch (Throwable t) {
            return 0;
        }
    }

    /* ---------- 推荐车道样式识别 ----------
     * 部分 land 图标用红色系表示推荐、深蓝灰表示普通。
     * 这里在**后台线程**扫一遍（每张 <1KB），扫完前一律返回 false（先按普通色渲染）。
     * 在主线程懒加载扫描会让车机卡 8~10 秒并触发看门狗，所以必须预热。 */

    private static boolean[] recStyle;
    private static volatile boolean recStyleReady;

    /** 启动时调一次（后台线程扫描，完成后回调主线程）。 */
    public static void warmUp(final Context c, final Runnable onDone) {
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                ensureClassified(app);
                if (onDone != null) new Handler(Looper.getMainLooper()).post(onDone);
            }
        }, "icons-warmup").start();
    }

    public static boolean isClassified() {
        return recStyleReady;
    }

    /** 这张图本身是否使用推荐红样式；扫描没完成前返回 false。 */
    public static boolean isRecommendedStyle(int backIcon) {
        if (!recStyleReady) return false;
        return backIcon >= 0 && backIcon < LANE.length && recStyle[backIcon];
    }

    private static synchronized void ensureClassified(Context c) {
        if (recStyleReady) return;
        boolean[] out = new boolean[LANE.length];
        for (int i = 0; i < LANE.length; i++) {
            try {
                Bitmap b = BitmapFactory.decodeResource(c.getResources(), LANE[i]);
                if (b != null) {
                    out[i] = redDominant(b);
                    b.recycle();
                }
            } catch (Throwable ignored) {
            }
        }
        recStyle = out;
        recStyleReady = true;
    }

    private static boolean redDominant(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int step = Math.max(1, Math.min(w, h) / 24);
        int red = 0, opaque = 0;
        for (int y = 0; y < h; y += step) {
            for (int x = 0; x < w; x += step) {
                int px = bmp.getPixel(x, y);
                if ((px >>> 24) < 128) continue;
                opaque++;
                int r = (px >> 16) & 0xFF, g = (px >> 8) & 0xFF, bl = px & 0xFF;
                if (r > 120 && r > g * 3 / 2 && r > bl * 3 / 2) red++;
            }
        }
        return opaque > 0 && red * 10 >= opaque * 4;
    }
}
