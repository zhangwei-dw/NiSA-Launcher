package io.github.ybshayu.ns.ui.minim;

import io.github.ybshayu.ns.R;


/**
 * 极简页素材资源表与昼夜取图规则。
 */
public final class MinimAssets {

    private MinimAssets() {
    }

    /** 按当前昼夜取图（白天使用默认资源，夜间使用 _drak 资源）。 */
    public static int pick(int dayRes, int nightRes) {
        return MinimSkin.night() ? nightRes : dayRes;
    }

    /* ==================== 转向箭头：hud_sou1..28（与卡片页/信息页共用） ==================== */
    /* 高德 ICON -> hud_souK 恒等映射（与 IconAssets 同表），极简页不再用独立的 mm_turn 系。 */

    private static final int[] TURN = new int[29];

    static {
        for (int i = 1; i <= 28; i++) TURN[i] = res("hud_sou" + i, R.drawable.hud_sou9);
    }

    /** 高德 ICON -> 转向箭头（越界回落直行 9）。 */
    public static int turn(int icon) {
        /* v3.6.2：撤回「ICON=8 → 直行」的改写。8 就是掉头，
         * 证据见 IconAssets.hero 注释（ICON=8 有 69% 紧跟 180° 掉头）。 */
        if (icon >= 1 && icon < TURN.length && TURN[icon] != 0) return TURN[icon];
        return TURN[9];
    }


    /** 车道分隔线颜色（随车道图标一起反着来：白天深、夜间浅）。 */
    public static int laneSep() {
        return MinimSkin.night() ? 0xFFE6E6E6 : 0xFF181E29;
    }


    /* ==================== 反射查表 ==================== */

    private static int res(String name, int fallback) {
        try {
            return R.drawable.class.getField(name).getInt(null);
        } catch (Throwable t) {
            return fallback;
        }
    }
}
