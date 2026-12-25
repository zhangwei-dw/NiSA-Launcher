package io.github.ybshayu.ns.ui;

import android.graphics.Color;

/**
 * 设计语言 v5 色彩令牌（UI设计规范-AI-handoff-v1.0 §3/§4）。
 *
 * 桌面整体是"壁纸上的深色玻璃"，昼夜切换换的是壁纸与强调色，
 * 玻璃本身两种模式下都保持深色——这是原型已拍板的视觉。
 */
public final class Palette {

    private Palette() {
    }

    /* ---------- 主文字 ---------- */
    public static final int TX = 0xFFF2F5F9;   // 主文字
    public static final int TX2 = 0xFF9EA8B8;  // 次要文字
    public static final int TX3 = 0xFF5F6B7D;  // 第三级文字

    /* ---------- 功能色 ---------- */
    public static final int ACC = 0xFF4DA3FF;   // 强调蓝（可交互）
    public static final int GRN = 0xFF34C77B;   // 正常/通过
    public static final int GRN2 = 0xFF4ADE80;  // 正常（亮）
    public static final int RED = 0xFFFF5D5D;   // 警告/电子眼/红灯
    public static final int RED2 = 0xFFEF4444;  // 警告（深）
    public static final int AMB = 0xFFFFB13D;   // 琥珀（提醒）
    public static final int LYRIC = 0xFF9FD0FF; // 歌词蓝

    /* ---------- 质感 ---------- */
    /** 卡片：圆角 22dp，夜间填充 #850D1018，1dp 描边 #21FFFFFF */
    public static final int CARD_BG = 0x850D1018;
    /** 方案 A：白天驾驶层提纯深蓝灰 rgba(12,20,34,.88)，消除浅底冲淡的中灰。 */
    public static final int CARD_BG_DAY_A = 0xE00C1422;
    public static final int CARD_BD = 0x21FFFFFF;
    public static final int CARD_BD_DAY = 0x38FFFFFF;
    public static final float CARD_R = 22f;

    /** 小芯片：圆角 13dp，填充 #17FFFFFF，1dp 描边 #1AFFFFFF */
    public static final int CHIP_BG = 0x17FFFFFF;
    public static final int CHIP_BD = 0x1AFFFFFF;
    public static final float CHIP_R = 13f;

    /** Dock：比卡片稍实，保证在亮壁纸上的可读性 */
    public static final int DOCK_BG = 0x9C0D1018;
    /** 方案 A：白天 Dock 提纯深蓝灰 rgba(12,20,34,.92)。 */
    public static final int DOCK_BG_DAY_A = 0xEB0C1422;

    /**
     * 壁纸之上的文字投影。
     *
     * <p><b>v2.4.8：半径 8 → 2.5，不透明度 55% → 78%。</b>
     * 原来 8px 的大模糊半径会在字周围铺一圈灰雾，浅色壁纸上看着就是"字发虚、发糊"
     * （用户 2026-11-08 反馈）。业界对图片上文字的做法是「小而密的暗边」而不是大范围模糊：
     * 2~3px 的紧凑投影在视觉上接近描边，笔画边缘保持锐利，同时把字的局部对比度抬起来。
     */
    public static final int SHADOW_COLOR = 0xC7000000;
    public static final float SHADOW_DX = 0f;
    public static final float SHADOW_DY = 1.2f;
    public static final float SHADOW_R = 2.5f;

    /* ---------- 常用派生 ---------- */
    /** 按透明度取主文字色（0..255）。 */
    public static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | ((a & 0xFF) << 24);
    }

    /** 轨道/分隔线等中性白。 */
    public static int white(int a) {
        return (a & 0xFF) << 24 | 0x00FFFFFF;
    }

    public static int mix(int a, int b, float t) {
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return Color.rgb(
                (int) (ar + (br - ar) * t),
                (int) (ag + (bg - ag) * t),
                (int) (ab + (bb - ab) * t));
    }

    /* ================= 用户自定义颜色 =================
     * 10 个槽位，0 = 用 v5 默认值（即不做任何改动）。
     *   0/1 页面文字 昼/夜    2/3 首页文字 昼/夜    4/5 卡片底色 昼/夜
     *   6/7 车道箭头 昼/夜    8/9 推荐车道箭头 昼/夜
     * 默认全 0，所以开箱外观就是规范原样；用户改过才生效。 */

    public static final int SLOT_PAGE_DAY = 0;
    public static final int SLOT_PAGE_NIGHT = 1;
    public static final int SLOT_HOME_DAY = 2;
    public static final int SLOT_HOME_NIGHT = 3;
    public static final int SLOT_CARD_DAY = 4;
    public static final int SLOT_CARD_NIGHT = 5;
    public static final int SLOT_LANE_DAY = 6;
    public static final int SLOT_LANE_NIGHT = 7;
    public static final int SLOT_LANE_ADV_DAY = 8;
    public static final int SLOT_LANE_ADV_NIGHT = 9;
    public static final int SLOTS = 10;

    private static final int[] USER = new int[SLOTS];

    public static void setUserColor(int which, int color) {
        if (which >= 0 && which < SLOTS) USER[which] = color;
    }

    public static int getUserColor(int which) {
        return which >= 0 && which < SLOTS ? USER[which] : 0;
    }

    /** 从 Prefs 一次性灌入（启动时调）。 */
    public static void loadUserColors(int[] colors) {
        for (int i = 0; i < SLOTS; i++) {
            USER[i] = colors != null && i < colors.length ? colors[i] : 0;
        }
    }

    private static boolean night() {
        return io.github.ybshayu.ns.ThemeState.isNight();
    }

    /** 首页文字色（壁纸之上）。 */
    public static int homeTxt() {
        int c = USER[night() ? SLOT_HOME_NIGHT : SLOT_HOME_DAY];
        return c == 0 ? TX : c;
    }

    /** 内页文字色。 */
    public static int pageTxt() {
        int c = USER[night() ? SLOT_PAGE_NIGHT : SLOT_PAGE_DAY];
        return c == 0 ? TX : c;
    }

    /** 卡片玻璃底色：只替换 RGB，保留昼夜方案的 alpha（夜 .52 / 昼方案 A .88）。 */
    public static int card() {
        boolean n = night();
        int base = n ? CARD_BG : CARD_BG_DAY_A;
        int c = USER[n ? SLOT_CARD_NIGHT : SLOT_CARD_DAY];
        if (c == 0) return base;
        return (c & 0x00FFFFFF) | (base & 0xFF000000);
    }

    /** 卡片描边：昼间略抬保证玻璃边界清晰。 */
    public static int cardBd() {
        return night() ? CARD_BD : CARD_BD_DAY;
    }

    /** Dock 玻璃底色：夜 0x9C0D1018 / 昼方案 A 0xEB0C1422。 */
    public static int dock() {
        return night() ? DOCK_BG : DOCK_BG_DAY_A;
    }

    /** 普通车道箭头色。 */
    public static int laneColor() {
        return laneColor(night(), TX);
    }

    public static int laneColor(boolean night, int defaultColor) {
        int color = USER[night ? SLOT_LANE_NIGHT : SLOT_LANE_DAY];
        return color == 0 ? defaultColor : color;
    }

    /** 推荐车道箭头色。 */
    public static int laneAdvColor() {
        return laneAdvColor(night(), ACC);
    }

    public static int laneAdvColor(boolean night, int defaultColor) {
        int color = USER[night ? SLOT_LANE_ADV_NIGHT : SLOT_LANE_ADV_DAY];
        return color == 0 ? defaultColor : color;
    }

    /**
     * v2.1.6：给定底色，取一个看得清的前景色。
     *
     * <p>极简卡的推荐车道是「实底 + 箭头」，底色现在跟用户配色走。
     * 用户若把颜色调成白/浅黄，白箭头就彻底看不见了，所以按底色亮度自动反色：
     * 亮底用墨黑箭头，暗底用白箭头。用感知亮度（0.299R+0.587G+0.114B），
     * 阈值 0.62 —— 默认强调蓝 #4DA3FF 算出来约 0.58，仍走白箭头，观感不变。
     */
    public static int onColor(int bg) {
        int r = (bg >> 16) & 0xFF;
        int g = (bg >> 8) & 0xFF;
        int b = bg & 0xFF;
        float lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
        return lum > 0.62f ? 0xFF10151C : 0xFFFFFFFF;
    }
}
