package io.github.ybshayu.ns.ui.dash;

import android.graphics.drawable.GradientDrawable;

import io.github.ybshayu.ns.ThemeState;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 驾驶舱 2.0（{@code ui/dash}）的设计令牌：颜色 / 字阶 / 圆角 / 间距 / 坐标。
 *
 * <p><b>为什么单独一套而不是直接用 {@code Tokens}</b>：{@code Tokens} 是给旧
 * {@code Canvas} 自绘视图准备的「昼夜恒暗的驾驶舱玻璃」体系（Tier A），字阶只有 9 档
 * （最大 96）。新桌面按重设计稿改成「昼夜两套极性」：夜是深玻璃 + 浅字，昼是白玻璃 +
 * 深字（{@code 开发文档.md} §4.1）。把 120/72 这类字号硬塞进 {@code Tokens} 会打乱旧
 * 视图的字阶依赖，所以这里另立一套。只**借用**旧体系里的「当前是否夜间」
 * （{@link io.github.ybshayu.ns.ThemeState#isNight()}，再被 {@link #setNightOverride(boolean)}
 * 覆盖成与壁纸同一判据），不修改 {@code Tokens}。
 *
 * <p><b>与 {@code Palette} 用户色的关系（已知不一致，明确记在这里）</b>：§4.1 表里
 * {@code --tile} / {@code --acc} 等写的是「{@code Palette.card()} 透传」，但自 2.0.0
 * §5.10 删掉「颜色自定义」之后，{@code Palette} 的 10 个用户色槽位在 UI 上已无入口
 * （只有 {@code --ez resetColors} 调试入口会清）。本类**不代理**用户色：色值按 §4.1 表
 * 写死，所以旧值的残留色块不会漏进驾驶舱 —— 代价是清空 Palette 时驾驶舱配色不变
 * （有意为之：避免"调过色的老用户"在驾驶舱里看到一半旧色一半新色）。
 *
 * <p>坐标一律写 1280×720 设计空间的设计 px，由 {@code ScalingRoot} 统一 ×1.5 放大。
 *
 * <p>字体名沿用 {@link java.lang.String} 常量串（{@code sans-serif-medium}），
 * API 19 没有 {@code Typeface.create(int)}。
 */
public final class DashTokens {

    private DashTokens() {
    }

    private static Boolean sNightOverride;

    /**
     * 由 {@code HomeActivity.applyWallpaper()} 写入"有效昼夜"（{@code effectiveNight()}：
     * 设置模式 &gt; 车灯 &gt; 时段兜底），保证界面极性与壁纸同一判据。
     *
     * <p>不直接用 {@link ThemeState#isNight()} 的原因：车灯通道没数据（手机预览 / 未接诊断线）时
     * 壁纸按「18 点后算夜间」切星空，ThemeState 还停在日间，会出现"夜间壁纸 + 日间白玻璃"。
     *
     * @return 极性是否发生变化（变了调用方要重刷整棵驾驶舱）
     */
    public static boolean setNightOverride(boolean night) {
        boolean changed = sNightOverride == null || sNightOverride.booleanValue() != night;
        sNightOverride = Boolean.valueOf(night);
        return changed;
    }

    public static boolean night() {
        Boolean o = sNightOverride;
        return o != null ? o.booleanValue() : ThemeState.isNight();
    }

    /* ==================== §4.1 语义色（夜 / 昼两套） ==================== */

    /** 主文本：夜 #F4F7FB / 昼 #0F141B。 */
    public static int tx() {
        return night() ? 0xFFF4F7FB : 0xFF0F141B;
    }

    /** 次文本：夜 #A8B3C2 / 昼 #4C5766。 */
    public static int tx2() {
        return night() ? 0xFFA8B3C2 : 0xFF4C5766;
    }

    /** 弱文本：夜 #7C8798 / 昼 #6E7987。 */
    public static int tx3() {
        return night() ? 0xFF7C8798 : 0xFF6E7987;
    }

    /**
     * 直接压在壁纸上的文字（顶栏 / 壁纸页时钟）。
     *
     * <p>为什么不跟 {@link #tx()} 一起翻转：壁纸层（{@code WallpaperView}）沿用旧的
     * 「昼夜恒暗」体系，白天预设顶部也是深色（DAY_SUNSET 顶 0x0A1440），并且
     * {@code HomeActivity.applyTopLuma()} 会保证顶栏那条带子的亮度 ≤ 118。深色字压上去
     * 会直接看不见，所以壁纸上的字恒用浅色（与旧顶栏一致）。
     */
    public static int onWp() {
        return 0xFFF4F7FB;
    }

    /** 壁纸上的次级文字（日期行等）。 */
    public static int onWp2() {
        return 0xCCF4F7FB;
    }

    /** 卡片底：夜 rgba(15,19,26,.62) / 昼 rgba(255,255,255,.80)。 */
    public static int tile() {
        return night() ? 0x9E0F131A : 0xCCFFFFFF;
    }

    /** 内块底：夜 rgba(255,255,255,.055) / 昼 rgba(12,20,32,.05)。 */
    public static int tile2() {
        return night() ? 0x0EFFFFFF : 0x0D0C1420;
    }

    /** 描边：1px 设计 px。 */
    public static int line() {
        return night() ? 0x1AFFFFFF : 0x1A0C1420;
    }

    /** 细描边：分隔线 / 芯片底。 */
    public static int line2() {
        return night() ? 0x0EFFFFFF : 0x0F0C1420;
    }

    /** 强调：夜 #4E8DFF / 昼 #1F6FEB。 */
    public static int acc() {
        return night() ? 0xFF4E8DFF : 0xFF1F6FEB;
    }

    /** 强调浅底：夜 rgba(78,141,255,.16) / 昼 rgba(31,111,235,.10)。 */
    public static int accSoft() {
        return night() ? 0x294E8DFF : 0x1A1F6FEB;
    }

    /** 强调底上的文字：夜 #9EC2FF / 昼 #0B4FBF。 */
    public static int acc2() {
        return night() ? 0xFF9EC2FF : 0xFF0B4FBF;
    }

    /** 畅通：夜 #2FD08A / 昼 #0FA35E。 */
    public static int grn() {
        return night() ? 0xFF2FD08A : 0xFF0FA35E;
    }

    /** 警示：夜 #FF5A5F / 昼 #E0454A。 */
    public static int red() {
        return night() ? 0xFFFF5A5F : 0xFFE0454A;
    }

    /** 琥珀：夜 #FFB020 / 昼 #B86E00。 */
    public static int amb() {
        return night() ? 0xFFFFB020 : 0xFFB86E00;
    }

    /** 托盘底：夜 rgba(10,13,18,.97) / 昼 rgba(247,249,252,.97)。 */
    public static int sheet() {
        return night() ? 0xF70A0D12 : 0xF7F7F9FC;
    }

    /** 分页点：未选中。 */
    public static int pg() {
        return night() ? 0x57FFFFFF : 0x420F1723;
    }

    /** 分页点：当前页胶囊。 */
    public static int pgOn() {
        return night() ? 0xEBFFFFFF : 0xD10F1723;
    }

    /* ==================== 派生工具 ==================== */

    /** 调整 alpha（0..255）。 */
    public static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | ((a & 0xFF) << 24);
    }

    /** 开关关闭态的轨道色：夜 rgba(255,255,255,.20) / 昼 rgba(12,20,32,.15)。 */
    public static int trackOff() {
        return night() ? 0x33FFFFFF : 0x260C1420;
    }

    /** 卡片玻璃底（圆角 + 1px 描边，不叠投影，§10.2-5）。 */
    public static GradientDrawable cardBg(float radius) {
        return Ui.glass(radius, tile(), line());
    }

    /** 内块底（tile2 + 细描边）。 */
    public static GradientDrawable innerBg(float radius) {
        return Ui.glass(radius, tile2(), line2());
    }

    /** 信源芯片 / 胶囊（选中走 accSoft + acc，未选走 tile2 + line2）。 */
    public static GradientDrawable chipBg(boolean on) {
        return Ui.glass(R_CHIP, on ? accSoft() : tile2(), on ? acc() : line2());
    }

    /* ==================== §4.2 字阶（设计 px） ==================== */

    /** 驻车时钟 120 / 行高 0.90。 */
    public static final float T_CLOCK = 120f;
    /** 巡航路名 72 / 行高 1.22（CJK 需上下留 9px，见 StageCruise）。 */
    public static final float T_ROAD = 72f;
    /** 驾驶态距离 96 / 行高 0.95。 */
    public static final float T_DIST = 96f;
    /** 卡标题 22。 */
    public static final float T_CARD_TITLE = 22f;
    /** 正文 15。 */
    public static final float T_BODY = 15f;
    /** 副标 / 说明 12.5。 */
    public static final float T_SUB = 12.5f;
    /** 微型标注 11。 */
    public static final float T_MICRO = 11f;

    /* ==================== §4.3 圆角 / 间距 ==================== */

    /** 主舞台 28。 */
    public static final float R_STAGE = 28f;
    /** 卡片 24。 */
    public static final float R_CARD = 24f;
    /** 内块 18。 */
    public static final float R_INNER = 18f;
    /** 芯片 14。 */
    public static final float R_CHIP = 14f;
    /** 卡内边距 19。 */
    public static final int PAD_CARD = 19;
    /** 舞台内边距 28。 */
    public static final int PAD_STAGE = 28;
    /** 卡片之间的视觉间距（横向 8 + 8）。 */
    public static final int CARD_GAP = 8;

    /* ==================== §9 算法参数 ==================== */

    /** 三态切换去抖（毫秒）。 */
    public static final int STAGE_SWITCH_DEBOUNCE_MS = 260;
    /** 交叉淡入（毫秒）。 */
    public static final int STAGE_FADE_MS = 180;
    /** 翻页位移阈值（设计 px，10% 屏宽）。 */
    public static final float SWIPE_FLIP_PX = 128f;
    /** 翻页速度阈值（设计 px/s）。 */
    public static final float SWIPE_FLIP_V = 600f;
    /** 上滑拉托盘的位移阈值（设计 px）。 */
    public static final float SHEET_PULL_PX = 60f;
    /** 上滑拉托盘的速度阈值（设计 px/s，负值 = 向上）。 */
    public static final float SHEET_PULL_V = -600f;
    /** 下滑关托盘的位移阈值。 */
    public static final float SHEET_CLOSE_PX = 80f;
    /** 下滑关托盘的速度阈值。 */
    public static final float SHEET_CLOSE_V = 800f;
    /** 双击判定的最大间隔（毫秒）。 */
    public static final long DOUBLE_TAP_MS = 300L;
    /** 双击前允许的最大水平位移（px）。 */
    public static final float DOUBLE_TAP_SLOP = 24f;
    /** 判定为拖拽的最小位移（px）。 */
    public static final float DRAG_SLOP = 24f;
    /** 边界橡皮筋阻尼。 */
    public static final float EDGE_DAMP = 0.3f;

    /* ==================== 坐标总表（1280×720 设计空间） ==================== */

    public static final int TB_X = 24, TB_Y = 14, TB_W = 1232, TB_H = 48;
    public static final int ST_X = 24, ST_Y = 76, ST_W = 800, ST_H = 540;
    public static final int TM_X = 840, TM_Y = 76, TM_W = 416, TM_H = 240;
    public static final int TW_X = 840, TW_Y = 332, TW_W = 196, TW_H = 284;
    public static final int TA_X = 1048, TA_Y = 332, TA_W = 208, TA_H = 284;
    public static final int DK_X = 24, DK_Y = 628, DK_W = 1232, DK_H = 72;
    public static final int SH_X = 40, SH_Y = 296, SH_W = 1200, SH_H = 424;
    public static final int PAGE_W = 1280, PAGE_H = 720;

    /** 驻车车模位（屏幕坐标）。 */
    public static final int CAR_X = 52, CAR_Y = 102, CAR_W = 400, CAR_H = 418;

    /**
     * 设置 · 车模内页（§5.10.1）：上传卡高 / 开关卡高 / 开关行高。
     *
     * <p>上传卡 326 是设计稿原值，但设置页内容区受 {@code Page} 固定内边距（顶 72 + 底 20 +
     * Dock 让位 88）限制只有 540 高，按 326 排会顶掉底部说明，所以压到 306（预览 176 +
     * 名称/文件信息 + 按钮 40 + 内边距），整页 538 刚好落在 540 内、不滚动。
     */
    public static final int CAR_CARD_H = 306, OPT_CARD_H = 156, OPT_ROW_H = 52;

    /** 字体族：中等字重（API 19 无 Typeface.create(int)，只能按名字取）。 */
    public static final String FONT_MEDIUM = "sans-serif-medium";
}
