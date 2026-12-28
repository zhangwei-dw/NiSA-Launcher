package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.PorterDuff;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.TrafficSignal;
import io.github.ybshayu.ns.ui.IconAssets;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 导航卡（规范 §7/§8）。
 *
 * 数据全部来自高德广播：10001 引导 + 60021 巡航路名 + 60073 红绿灯 +
 * 13012 车道 + 13011 路况 + 电子眼字段。**无数据行自动隐藏**，
 * 不留"永久 —"的占位。
 *
 * <p><b>v1.9.19 版式重排</b>：卡片是 667×212 的宽扁形，旧版把 5 行竖着堆，
 * 带权重的引导行只剩 63px → "距离"被压到 13px、"剩余里程"整行被压成 0px（用户
 * 反馈的"文字被遮挡 / 挤在一起"）。现在改成：
 * <pre>
 *   标题 24
 *   引导第一行 64： [箭头 64] 左转  180 米 · 进入 福华三路        [● 14 秒 红灯]
 *   引导第二行 24： 剩余 8.6 公里 · 预计 18 分钟        当前 金田路 · 随后 滨海大道
 *   车道 40：      [道][道][道][道][道]                     请走第 3 车道
 *   底部 28：      [电子眼 210 米 · 限速 60]  [———————— 路况条 ————————]
 * </pre>
 * 横向空间全部用上，字号也整体加大（动作 36 / 距离 20 / 剩余 18 / 车道提示 16）。
 */
public class NavCard extends FrameLayout {

    public interface Listener {
        void onOpen();
    }

    private static final int MAX_LANES = 8;   // 规范 §8：车道最多 8 格

    private final FrameLayout arrowBox;
    private final IconView arrow;
    private final TextView act;
    private final TextView dist;
    /** 引导第一行右侧的红绿灯（v1.9.19：从竖排挪到横向以节省高度）。 */
    private final LinearLayout tlGroup;
    private final TextView tlSec;
    private final TextView tlTxt;
    private final View tlLamp;
    /** 引导第二行：左 = 剩余里程/时间（或车速），右 = 当前路·随后路。 */
    private final TextView remain;
    private final TextView curNext;
    private final LinearLayout lanesRow;
    private final LinearLayout laneRowWrap;
    private final TextView laneTip;
    /** 底部一行：电子眼 chip + 路况条并排。 */
    private final LinearLayout bottomRow;
    private final TextView camRow;
    private final LinearLayout tmcBar;

    private Listener listener;

    /* v1.9.29：增量更新缓存。导航中每秒刷新多次，原实现每次都 removeAllViews
     * 重建车道格和路况段，是主线程过载的主要来源。 */
    private int lastLaneCount = -1;
    private int[] lastLaneIcons = new int[0];
    private boolean[] lastLaneAdv = new boolean[0];
    private int lastTmcHash = Integer.MIN_VALUE;
    private String lastArrowPath;
    private int lastArrowColor = Integer.MIN_VALUE;
    private int lastTlStatus = -99;

    public NavCard(Context c) {
        super(c);
        setBackground(Ui.cardTagged(this));
        setPadding(18, 10, 18, 10);

        LinearLayout col = Ui.col(c);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* v2.0.0：按用户要求去掉“导航”标题行，卡片高度同步收缩。 */

        /* ---- 引导区（weight 1，内容垂直居中） ---- */
        LinearLayout guide = Ui.col(c);
        guide.setGravity(Gravity.CENTER_VERTICAL);

        /* 第一行：箭头 + 动作 + 距离 + 右侧红绿灯 */
        LinearLayout g1 = Ui.row(c);
        g1.setGravity(Gravity.CENTER_VERTICAL);
        arrowBox = Ui.frame(c);
        arrowBox.setBackground(Ui.glass(18f, 0x244DA3FF, 0x4D4DA3FF));
        arrow = Ui.icon(c, IconPaths.M_STRAIGHT, 40, Palette.ACC);
        arrowBox.addView(arrow, Ui.flGravity(40, 40, Gravity.CENTER));
        g1.addView(arrowBox, Ui.lp(64, 64));

        act = Ui.text(c, "—", 36, Palette.TX, true);
        act.setSingleLine(true);
        act.setIncludeFontPadding(false);
        g1.addView(act, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 14, 0, 0, 0));

        dist = Ui.text(c, "", 20, Palette.TX, false);
        dist.setAlpha(0.8f);
        dist.setSingleLine(true);
        dist.setIncludeFontPadding(false);
        dist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        g1.addView(dist, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 10, 0, 10, 0));

        tlGroup = Ui.row(c);
        tlGroup.setGravity(Gravity.CENTER_VERTICAL);
        tlGroup.setBackground(Ui.glass(12f, 0x1AFFFFFF, 0x2EFFFFFF));
        tlGroup.setPadding(12, 5, 14, 5);
        tlGroup.setVisibility(GONE);
        tlLamp = new View(c);
        tlLamp.setBackground(Ui.oval(Palette.RED, 0));
        tlGroup.addView(tlLamp, Ui.lp(20, 20));
        tlSec = Ui.text(c, "", 26, Palette.TX, true);
        tlSec.setIncludeFontPadding(false);
        tlGroup.addView(tlSec, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 9, 0, 0, 0));
        tlTxt = Ui.text(c, "", 13, Palette.TX, false);
        tlTxt.setAlpha(0.75f);
        tlGroup.addView(tlTxt, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 6, 0, 0, 0));
        g1.addView(tlGroup);
        guide.addView(g1, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 第二行：剩余里程/时间（左） + 当前路·随后路（右） */
        LinearLayout g2 = Ui.row(c);
        g2.setGravity(Gravity.CENTER_VERTICAL);
        remain = Ui.text(c, "", 18, Palette.TX, false);
        remain.setAlpha(0.85f);
        remain.setSingleLine(true);
        remain.setIncludeFontPadding(false);
        remain.setEllipsize(android.text.TextUtils.TruncateAt.END);
        remain.setVisibility(GONE);
        g2.addView(remain, Ui.lp(0, LayoutParams.WRAP_CONTENT, 2f));
        curNext = Ui.text(c, "", 13, Palette.TX, false);
        curNext.setAlpha(0.6f);
        curNext.setSingleLine(true);
        curNext.setIncludeFontPadding(false);
        curNext.setEllipsize(android.text.TextUtils.TruncateAt.END);
        curNext.setVisibility(GONE);
        g2.addView(curNext, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        guide.addView(g2, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        col.addView(guide, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        /* ---- 车道行 40（车道 + 右侧提示） ---- */
        LinearLayout laneLine = Ui.row(c);
        laneLine.setGravity(Gravity.CENTER_VERTICAL);
        laneLine.setVisibility(GONE);
        laneRowWrap = laneLine;
        lanesRow = Ui.row(c);
        lanesRow.setGravity(Gravity.CENTER_VERTICAL);
        lanesRow.setVisibility(GONE);
        laneLine.addView(lanesRow);
        laneLine.addView(Ui.spacer(c));
        laneTip = Ui.text(c, "", 16, Palette.TX, true);
        laneTip.setAlpha(0.85f);
        laneTip.setSingleLine(true);
        laneTip.setIncludeFontPadding(false);
        laneLine.addView(laneTip);
        col.addView(laneLine, Ui.lpm(LayoutParams.MATCH_PARENT, 40, 0, 0, 4, 0, 0));

        /* ---- 底部 28：电子眼 + 路况条并排 ---- */
        bottomRow = Ui.row(c);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        bottomRow.setVisibility(GONE);
        camRow = Ui.text(c, "", 16, 0xFFFFB3B3, false);
        camRow.setVisibility(GONE);
        camRow.setGravity(Gravity.CENTER_VERTICAL);
        camRow.setBackground(Ui.glass(10f, 0x14FF3C3C, 0x73FF5A5A));
        camRow.setPadding(12, 3, 12, 3);
        camRow.setSingleLine(true);
        camRow.setIncludeFontPadding(false);
        camRow.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bottomRow.addView(camRow, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 12, 0));
        tmcBar = Ui.row(c);
        tmcBar.setVisibility(GONE);
        tmcBar.setBackground(Ui.glass(4f, 0x14FFFFFF, 0));
        bottomRow.addView(tmcBar, Ui.lp(0, 8, 1f));
        col.addView(bottomRow, Ui.lpm(LayoutParams.MATCH_PARENT, 28, 0, 0, 4, 0, 0));

        setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onOpen();
            }
        });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 按状态切字号：导航/巡航大卡用 36/20；空闲态卡片会收窄到约 327px，用 26/16。 */
    private void setTextSize(float actPx, float distPx) {
        if (act.getTextSize() != actPx) {
            act.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, actPx);
        }
        if (dist.getTextSize() != distPx) {
            dist.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, distPx);
        }
    }

    /** 由 HomeActivity 在导航/巡航/车况回调里统一驱动。 */
    public void update(DataHub hub) {
        DataHub.Guide g = hub.guide;
        /* v2.1.6：导航/巡航状态改由 DataHub 统一判定（原先三个主页各写一份，
         * 判据一飘就会出现「这个页面显示、那个页面不显示」）。 */
        boolean nav = hub.navigating();
        boolean cruise = hub.cruising();
        /* v2.1.6：巡航车速与顶栏/极简对齐——导航帧过期就不再用旧的 curSpeed。 */
        int speed = hub.car.speed >= 0 ? hub.car.speed : (g.fresh() ? g.curSpeed : -1);

        if (nav) {
            setTextSize(36, 20);
            arrowBox.setVisibility(VISIBLE);
            int actIcon = g.newIcon >= 0 ? g.newIcon : g.icon;
            String path = IconPaths.turn(actIcon);
            if (!path.equals(lastArrowPath)) {
                lastArrowPath = path;
                arrow.setPath(path, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
            }
            if (lastArrowColor != Palette.ACC) {
                lastArrowColor = Palette.ACC;
                arrow.setColor(Palette.ACC);
            }
            String rbTxt = IconPaths.roundaboutText(actIcon, g.roundaboutNum);
            Ui.setText(act, IconPaths.turnText(actIcon) + (rbTxt.length() > 0 ? " · " + rbTxt : ""));

            StringBuilder sb = new StringBuilder();
            String dis = fmtDist(g.segRemainDis);
            sb.append(dis);
            if (g.nextRoad != null && g.nextRoad.length() > 0) {
                sb.append(dis.length() > 0 ? " · 进入 " : "进入 ").append(g.nextRoad);
            }
            Ui.setText(dist, sb.toString());

            /* 全程剩余里程 + 预计时间（ROUTE_REMAIN_DIS/TIME），v1.9.14 补的 */
            String rt = routeRemainText(g);
            if (g.routeAllDis > 0) {
                rt = rt + (rt.length() > 0 ? " · " : "") + "全程 " + fmtDist(g.routeAllDis);
            }
            Ui.setText(remain, rt);
            remain.setVisibility(rt.length() > 0 ? VISIBLE : GONE);

            String cn = roadLine(g.curRoad, g.nextNextRoad);
            Ui.setText(curNext, cn);
            curNext.setVisibility(cn.length() > 0 ? VISIBLE : GONE);
        } else if (cruise) {
            /* 巡航态（v1.7.5/v1.8.0 定的）：大字=巡航路名，小字=「巡航中 · 车速」；
             * 不显示全程剩余、不显示路况条；车道仍按新鲜度门控显示。 */
            setTextSize(36, 20);
            arrowBox.setVisibility(VISIBLE);
            if (!IconPaths.NAV.equals(lastArrowPath)) {
                lastArrowPath = IconPaths.NAV;
                arrow.setPath(IconPaths.NAV, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
            }
            if (lastArrowColor != Palette.ACC) {
                lastArrowColor = Palette.ACC;
                arrow.setColor(Palette.ACC);
            }
            String road = g.cruiseRoad != null && g.cruiseRoad.length() > 0 ? g.cruiseRoad : "";
            Ui.setText(act, road.length() > 0 ? road : "巡航中");
            Ui.setText(dist, speed >= 0 ? "巡航中 · " + speed + " km/h" : "巡航中");
            remain.setVisibility(GONE);
            curNext.setVisibility(GONE);
        } else {
            /* 空闲态：卡片收窄到约 327px，字号收小、车道/电子眼/路况都不显示，
             * 只留「未在导航 / 点击进入导航」——避免窄卡里挤到卡外。 */
            setTextSize(26, 16);
            /* 空闲态连箭头一起收起：窄卡里"箭头+未在导航+点击进入导航"会挤到省略号，
             * 去掉箭头后两行文字有充足宽度（也正好和导航/巡航态明显不同）。 */
            arrowBox.setVisibility(GONE);
            if (!IconPaths.NAV.equals(lastArrowPath)) {
                lastArrowPath = IconPaths.NAV;
                arrow.setPath(IconPaths.NAV, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
            }
            if (lastArrowColor != Palette.TX2) {
                lastArrowColor = Palette.TX2;
                arrow.setColor(Palette.TX2);
            }
            Ui.setText(act, "未在导航");
            Ui.setText(dist, "点击进入导航");
            remain.setVisibility(GONE);
            curNext.setVisibility(GONE);
        }

        updateLanes(hub);
        updateTrafficLight(hub);
        updateTmc(hub, nav);
        updateCamera(hub);
    }

    /** "当前 X · 随后 Y"，两端都可能为空。 */
    private static String roadLine(String cur, String nextNext) {
        StringBuilder sb = new StringBuilder();
        if (cur != null && cur.length() > 0) sb.append("当前 ").append(cur);
        if (nextNext != null && nextNext.length() > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("随后 ").append(nextNext);
        }
        return sb.toString();
    }

    /* ---------- 车道 ---------- */

    private void updateLanes(DataHub hub) {
        DataHub.Lane[] lanes = hub.lanes;
        /* v1.9.29：车道生命周期改由 DataHub.laneLive 统一判断——
         * 导航中跟随当前引导段最多 5 分钟，巡航/退出导航后最多 120 秒。
         * v2.1.6：外层「行驶中」门控也收到 DataHub，三主页同一份判据。 */
        boolean laneLive = hub.laneVisible();
        int n = laneLive ? Math.min(lanes.length, MAX_LANES) : 0;
        if (n == 0) {
            lanesRow.setVisibility(GONE);
            laneRowWrap.setVisibility(GONE);
            lastLaneCount = -1;
            return;
        }

        boolean changed = n != lastLaneCount;
        if (!changed) {
            for (int i = 0; i < n; i++) {
                if (lanes[i].backIcon != lastLaneIcons[i]
                        || lanes[i].advised != lastLaneAdv[i]) {
                    changed = true;
                    break;
                }
            }
        }
        if (changed) {
            lastLaneCount = n;
            lastLaneIcons = new int[n];
            lastLaneAdv = new boolean[n];
            lanesRow.removeAllViews();
            for (int i = 0; i < n; i++) {
                DataHub.Lane lane = lanes[i];
                lastLaneIcons[i] = lane.backIcon;
                lastLaneAdv[i] = lane.advised;
                FrameLayout cell = Ui.frame(getContext());
                cell.setBackground(Ui.glass(8f,
                        lane.advised ? 0x2E4DA3FF : 0x0FFFFFFF,
                        lane.advised ? Palette.ACC : 0x24FFFFFF));
                ImageView iv = new ImageView(getContext());
                iv.setImageResource(IconAssets.lane(lane.backIcon));
                /* v2.1.0：只信高德 13012 的 trafficLaneAdvised。
                 * 旧逻辑用 land_N 图片的红色占比当兜底，但 b15/b30/b32/b34 本身
                 * 就是红色系，导致没有推荐标记的帧也被高亮（2026-10-20 实车日志
                 * 17:22:48 / 17:23:55 两帧就是反例）。 */
                boolean adv = lane.advised;
                iv.setColorFilter(adv ? Palette.laneAdvColor() : Palette.laneColor(),
                        PorterDuff.Mode.SRC_IN);
                cell.addView(iv, Ui.flGravity(30, 34, Gravity.CENTER));
                lanesRow.addView(cell, Ui.lpm(42, 40, 0, i == 0 ? 0 : 6, 0, 0, 0));
            }

            /* v2.1.0：高德推荐几条就写几条。高亮本身逐条用 advised，
             * 不是只亮一条；这里把提示也改成“第 2、3、4 车道”。 */
            StringBuilder advised = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (lanes[i].advised) {
                    if (advised.length() > 0) advised.append("、");
                    advised.append(i + 1);
                }
            }
            Ui.setText(laneTip, advised.length() > 0
                    ? "请走第 " + advised + " 车道" : "按高德路线方向行驶");
        }
        lanesRow.setVisibility(VISIBLE);
        laneRowWrap.setVisibility(VISIBLE);
    }

    /* ---------- 红绿灯（10s 无帧隐藏 + 灯灭后 8s 冷却） ---------- */

    private void updateTrafficLight(DataHub hub) {
        TrafficSignal[] signals = hub.tlVisible() ? hub.trafficSignals() : TrafficSignal.EMPTY;
        if (signals.length == 0) {
            tlGroup.setVisibility(GONE);
            return;
        }
        TrafficSignal signal = signals[0];
        boolean red = signal.status == 1;
        tlGroup.setVisibility(VISIBLE);
        Ui.setText(tlSec, signal.seconds < 0 ? "—" : String.valueOf(signal.seconds));
        Ui.setText(tlTxt, red ? "秒 · 红灯" : "秒 · 绿灯");
        if (lastTlStatus != signal.status) {
            lastTlStatus = signal.status;
            tlLamp.setBackground(Ui.oval(red ? Palette.RED : Palette.GRN2, 0));
        }
    }

    /* ---------- 路况条（底部一行，与电子眼并排；**只在导航中显示**） ---------- */

    private void updateTmc(DataHub hub, boolean navigating) {
        DataHub.Tmc t = hub.tmc;
        if (!navigating || !t.fresh() || !t.enabled || t.segs == null || t.segs.length == 0) {
            if (tmcBar.getVisibility() != GONE) tmcBar.setVisibility(GONE);
            lastTmcHash = Integer.MIN_VALUE;
            updateBottomRow();
            return;
        }
        int h = 17;
        for (DataHub.TmcSeg s : t.segs) {
            h = h * 31 + s.status * 7 + s.percent * 13 + s.number;
        }
        if (h == lastTmcHash) {
            tmcBar.setVisibility(VISIBLE);
            updateBottomRow();
            return;
        }
        lastTmcHash = h;
        tmcBar.removeAllViews();
        tmcBar.setVisibility(VISIBLE);
        for (int i = 0; i < t.segs.length; i++) {
            DataHub.TmcSeg s = t.segs[i];
            View seg = new View(getContext());
            // v1.9.11 高德语义 0未知/1畅通/2缓行/3拥堵/4严重；v1.9.15 s10 哨兵段落灰
            int color = s.status == 1 ? Palette.GRN : s.status == 2 ? Palette.AMB
                    : s.status == 3 ? Palette.RED : s.status == 4 ? 0xFF8B1A1A : 0xFF9AA4B2;
            seg.setBackgroundColor(color);
            tmcBar.addView(seg, Ui.lp(0, 8, Math.max(1f, s.percent)));
        }
        updateBottomRow();
    }

    /* ---------- 电子眼 ---------- */

    private void updateCamera(DataHub hub) {
        DataHub.Guide g = hub.guide;
        /* v2.1.6：门控收到 DataHub.cameraVisible()（行驶中 + 帧新鲜）。 */
        if (!hub.cameraVisible()) {
            camRow.setVisibility(GONE);
            updateBottomRow();
            return;
        }
        StringBuilder sb = new StringBuilder("电子眼 ");
        sb.append(fmtDist(g.cameraDist));
        if (g.cameraSpeed > 0) sb.append(" · 限速 ").append(g.cameraSpeed);
        Ui.setText(camRow, sb.toString());
        camRow.setVisibility(VISIBLE);
        updateBottomRow();
    }

    /** 电子眼和路况条都没有时，整行收起，把高度让给引导区。 */
    private void updateBottomRow() {
        boolean any = camRow.getVisibility() == VISIBLE || tmcBar.getVisibility() == VISIBLE;
        int want = any ? VISIBLE : GONE;
        if (bottomRow.getVisibility() != want) bottomRow.setVisibility(want);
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
