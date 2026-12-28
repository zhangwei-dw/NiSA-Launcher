package io.github.ybshayu.ns.ui.home;

import io.github.ybshayu.ns.data.DataHub;

/**
 * P1-13：原 NavCard 的 View 实现已无任何实例化处（卡片主页改用 {@link NavZone}，
 * 信息页改用 {@link CruiseBoard}），只保留仍被 MinimNavCard / NavZone 引用的两个静态格式化工具。
 */
public final class NavCard {

    private NavCard() {
    }

    /** 距离格式：<1km 用米，≥1km 用公里（v1.8.0 误删过一次，别删）。 */
    public static String fmtDist(int m) {
        if (m < 0) return "—";
        if (m >= 1000) {
            return String.format(java.util.Locale.US, "%.1f 公里", m / 1000f);
        }
        return m + " 米";
    }

    /** 全程剩余：「剩余 59.8 公里 · 预计 58 分钟」；没有数据返回空串。 */
    public static String routeRemainText(DataHub.Guide g) {
        if (g == null || g.routeRemainDis <= 0) return "";
        StringBuilder sb = new StringBuilder("剩余 ").append(fmtDist(g.routeRemainDis));
        if (g.routeRemainTime > 0) {
            sb.append(" · 预计 ").append(Math.max(1, g.routeRemainTime / 60)).append(" 分钟");
        }
        return sb.toString();
    }
}
