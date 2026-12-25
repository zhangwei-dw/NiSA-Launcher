package io.github.ybshayu.ns.ui;

import io.github.ybshayu.ns.ThemeState;

/**
 * 统一设计令牌（Phase 1 视觉方向 + 方案 A 白天提纯深蓝灰）。
 *
 * <p>「同一驾驶舱，两层光环境」：
 * <ul>
 *   <li><b>Tier A 驾驶舱玻璃</b>（转向/车道/灯组/车速/限速/电子眼/顶栏/Dock/导航主卡）：
 *       昼夜恒暗，白天采用方案 A 提纯深蓝灰 alpha .88，消除浅底冲淡的中灰。
 *   <li><b>Tier B 环境面板</b>（极简页三卡/内页面板）：随昼夜翻转极性，
 *       昼雾白 / 夜深灰蓝，由 MinimSkin 负责。
 * </ul>
 *
 * <p>10 槽用户自定义颜色通过 {@link Palette} 透传，CruiseBoard 等自绘视图
 * 一律从本类取色，从而昼夜、自定义配色与全局设计系统保持一致。API 19 兼容，
 * 纯静态常量/方法，零依赖。
 */
public final class Tokens {

    private Tokens() {
    }

    public static boolean night() {
        return ThemeState.isNight();
    }

    /* ---------- 字号阶梯（9 档封顶，驾驶视图仅 20/24/30/40/56/96） ---------- */
    public static final float T_DISPLAY = 96f;
    public static final float T_HERO = 56f;
    public static final float T_NAV = 40f;
    public static final float T_TITLE = 30f;
    public static final float T_HEAD = 24f;
    public static final float T_BODY = 20f;
    public static final float T_LABEL = 18f;
    public static final float T_CAPTION = 14f;
    public static final float T_MICRO = 12f;

    /* ---------- 圆角 / 间距（8px 栅格，4px 微调） ---------- */
    public static final float R_CARD = 22f;
    public static final float R_SUB = 18f;
    public static final float R_CHIP = 12f;
    public static final float R_TAG = 8f;
    public static final float MARGIN = 24f;
    public static final float GAP = 16f;

    /* ---------- 整屏背景渐变（替换旧紫蓝 #141A31→#3B2340） ---------- */
    public static int bgTop() {
        return night() ? 0xFF101726 : 0xFFDCE8F5;
    }

    public static int bgBottom() {
        return night() ? 0xFF1A2233 : 0xFFC3D4E6;
    }

    public static int silhouette1() {
        return night() ? 0x332B3F72 : 0x2AA0BDD9;
    }

    public static int silhouette2() {
        return night() ? 0x261B2852 : 0x1A90B0D0;
    }

    public static int scrimTop() {
        return night() ? 0xD60B0F18 : 0x99F2F6FA;
    }

    public static int scrimBottom() {
        return night() ? 0x000B0F18 : 0x00F2F6FA;
    }

    /* ---------- Tier A 玻璃（透传 Palette 10 槽自定义） ---------- */
    /** 主卡玻璃：夜 0x850D1018 / 昼方案 A 0xE00C1422。 */
    public static int surfaceGlass() {
        return Palette.card();
    }

    /** 强底玻璃（Dock / 状态胶囊）：夜 0x9C0D1018 / 昼方案 A 0xEB0C1422。 */
    public static int surfaceGlassStrong() {
        return Palette.dock();
    }

    /** 大面积轻分区（车速区等）：夜间轻一档；白天同方案 A 主卡深蓝灰，
     *  避免浅底上叠半透明蓝灰发灰、与 ①②③ 主卡割裂（并跟随 10 槽自定义色）。 */
    public static int surfaceGlassLight() {
        return night() ? 0x66101A2C : surfaceGlass();
    }

    /* ---------- 描边 / 高光（仅 1 / 1.5px，禁止 2/3/7px 混用） ---------- */
    public static int stroke() {
        return night() ? 0x21FFFFFF : 0x38FFFFFF;
    }

    public static int strokeStrong() {
        return night() ? 0x38FFFFFF : 0x61FFFFFF;
    }

    public static int sheen() {
        return night() ? 0x16FFFFFF : 0x38FFFFFF;
    }

    public static int edge() {
        return night() ? 0x38FFFFFF : 0x6BFFFFFF;
    }

    public static int chipBg() {
        return night() ? 0x1AFFFFFF : 0x1AFFFFFF;
    }

    public static int chipBd() {
        return night() ? 0x2AFFFFFF : 0x38FFFFFF;
    }

    /* ---------- Tier A 文字（昼夜恒浅，透传 Palette.homeTxt） ---------- */
    public static int tx() {
        return Palette.homeTxt();
    }

    public static int tx2() {
        return night() ? 0xFFA2ADBD : 0xFFCFDEF0;
    }

    public static int tx3() {
        return night() ? 0xFF8A96A8 : 0xFFA3B6CE;
    }

    /* ---------- 强调与功能色 ---------- */
    /** 全项目单一蓝，替换旧 #5AB6FF。 */
    public static final int NAV_ACC = 0xFF4DA3FF;
    /** 暗玻璃上的强调文字（#4DA3FF 仅作填充/边框，不作暗玻璃文字）。 */
    public static final int ACC_TEXT = 0xFFA7DAFF;

    public static int acc() {
        return Palette.ACC;
    }

    public static int accText() {
        return ACC_TEXT;
    }

    public static int lyric() {
        return night() ? 0xFF9FD0FF : 0xFFBFE3FF;
    }

    public static int grn() {
        return night() ? 0xFF34C77B : 0xFF5BE09A;
    }

    public static int red() {
        return night() ? 0xFFFF5D5D : 0xFFFF8A8A;
    }

    public static int amb() {
        return night() ? 0xFFFFB13D : 0xFFFFC766;
    }

    /* ---------- 灯组胶囊渐变（夜降饱和 10% 防眩光） ---------- */
    public static int lampRedHi() {
        return night() ? 0xFFF56246 : 0xFFFF6A4A;
    }

    public static int lampRedLo() {
        return night() ? 0xFFC8322A : 0xFFD63026;
    }

    public static int lampGrnHi() {
        return night() ? 0xFF43D186 : 0xFF49DD8D;
    }

    public static int lampGrnLo() {
        return night() ? 0xFF159A56 : 0xFF12A15A;
    }

    public static int lampDimHi() {
        return 0xFF39415E;
    }

    public static int lampDimLo() {
        return 0xFF282E48;
    }

    /** 车道箭头色：透传 10 槽自定义。 */
    public static int laneColor() {
        return Palette.laneColor();
    }

    public static int laneAdvColor() {
        return Palette.laneAdvColor();
    }

    /** 给定底色取可读前景（用户把推荐车道调成浅色时反色）。 */
    public static int onColor(int bg) {
        return Palette.onColor(bg);
    }
}
