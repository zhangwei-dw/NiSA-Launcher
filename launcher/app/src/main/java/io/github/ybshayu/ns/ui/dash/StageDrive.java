package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.TrafficSignal;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.LaneStripView;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.home.TmcBarView;
import io.github.ybshayu.ns.ui.home.TrafficSignalStrip;

/**
 * 驾驶态主舞台（§5.1，{@code navState() == NAV_ROUTE}）。
 *
 * <pre>
 *   [28,22]   状态行「● 导航中」「高德」…… 右侧「全程 12.4 km · 18 分」
 *   [28,60]   转弯砖 176×176（圆角 38，蓝→靛渐变）+ 距离 96px + 路名 40px + 「随后 …」19px
 *   [28,252]  车道（弹性）| 灯组（固定 304）
 *   [28,362]  路况：8px 分段条 + 「6.2 km 后拥堵」
 *   [28,470]  页脚：剩余里程 30px + 电子眼胶囊
 * </pre>
 *
 * <p>空态（§5.1 验收）：车道过期 → 车道整块 GONE、灯组右移占满；灯组空 → 灯组 GONE、
 * 车道占满；{@code tmc.enabled == false} → 路况行 GONE、页脚上移；{@code cameraDist < 0}
 * → 电子眼胶囊 GONE。判据全部来自 {@code DataHub}（{@code laneLive / tlVisible /
 * cameraVisible}），UI 不自己算时间也不自己推档位。
 */
public class StageDrive extends FrameLayout {

    private static final int TURN_W = 176, TURN_H = 176;

    private final View statusDot;
    private final TextView statusText;
    private final TextView statusRight;
    private final FrameLayout turnBrick;
    private final IconView turnIcon;
    private final TextView distNum;
    private final TextView distUnit;
    private final TextView roadLine;
    private final TextView nextLine;
    private final LinearLayout laneRow;
    private final FrameLayout laneBox;
    private final LaneStripView lanes;
    private final TextView laneHint;
    private final TrafficSignalStrip lights;
    private final FrameLayout tmcBox;
    private final TextView tmcLabel;
    private final TextView tmcText;
    private final TmcBarView tmcBar;
    private final TextView remainText;
    private final LinearLayout cameraPill;
    private final TextView cameraText;

    private int lastTurnIcon = Integer.MIN_VALUE;
    private boolean lanesShown = true;
    private boolean lightsShown;
    private boolean tmcShown = true;
    private int lastTmcHash = Integer.MIN_VALUE;

    public StageDrive(Context c) {
        super(c);

        /* ---- 状态行 ---- */
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(c);
        statusDot.setBackground(Ui.oval(DashTokens.grn(), 0));
        head.addView(statusDot, Ui.lp(8, 8));
        statusText = Ui.text(c, "导航中", DashTokens.T_BODY, DashTokens.tx(), true);
        statusText.setSingleLine(true);
        head.addView(statusText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 7, 0, 0, 0));
        TextView amap = Ui.text(c, "高德", DashTokens.T_SUB, DashTokens.tx3(), false);
        amap.setSingleLine(true);
        head.addView(amap, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 14, 0, 0, 0));
        head.addView(Ui.spacer(c));
        statusRight = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx2(), false);
        statusRight.setSingleLine(true);
        head.addView(statusRight);
        addView(head, Ui.flpm(744, 28, Gravity.TOP | Gravity.START, 28, 22, 0, 0));

        /* ---- 转弯砖 ---- */
        turnBrick = Ui.frame(c);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF4E8DFF, 0xFF7B61FF});
        g.setCornerRadius(38f);
        turnBrick.setBackground(g);
        turnIcon = new IconView(c, IconPaths.M_STRAIGHT, IconPaths.VB, IconPaths.VB,
                IconPaths.STROKE * 1.5f);
        turnIcon.setColor(0xFFFFFFFF);
        turnBrick.addView(turnIcon, Ui.flGravity(96, 96, Gravity.CENTER));
        addView(turnBrick, Ui.flpm(TURN_W, TURN_H, Gravity.TOP | Gravity.START, 28, 60, 0, 0));

        /* ---- 距离（96px + 单位 30px） ---- */
        LinearLayout distRow = Ui.row(c);
        distRow.setGravity(Gravity.BOTTOM);
        distNum = Ui.text(c, "--", DashTokens.T_DIST, DashTokens.tx(), true);
        distNum.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        distNum.setIncludeFontPadding(false);
        distNum.setSingleLine(true);
        distRow.addView(distNum, Ui.lp(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        distUnit = Ui.text(c, "", 30f, DashTokens.tx2(), false);
        distUnit.setIncludeFontPadding(false);
        distUnit.setSingleLine(true);
        distRow.addView(distUnit, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 0, 0, 12));
        addView(distRow, Ui.flpm(552, 104, Gravity.TOP | Gravity.START, 220, 62, 0, 0));

        /* ---- 路名 / 随后 ---- */
        roadLine = Ui.text(c, "", 40f, DashTokens.tx(), true);
        roadLine.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        roadLine.setSingleLine(true);
        roadLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        roadLine.setIncludeFontPadding(false);
        addView(roadLine, Ui.flpm(552, 52, Gravity.TOP | Gravity.START, 220, 172, 0, 0));

        nextLine = Ui.text(c, "", 19f, DashTokens.tx2(), false);
        nextLine.setSingleLine(true);
        nextLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(nextLine, Ui.flpm(552, 28, Gravity.TOP | Gravity.START, 220, 226, 0, 0));

        /* ---- 车道 / 灯组 ---- */
        laneRow = Ui.row(c);
        laneRow.setGravity(Gravity.CENTER_VERTICAL);
        laneBox = Ui.frame(c);
        lanes = new LaneStripView(c);
        lanes.setColors(DashTokens.tx2(), DashTokens.acc(), DashTokens.alpha(DashTokens.tx3(), 0x66));
        lanes.setIconSize(44f, 1f);
        laneBox.addView(lanes, Ui.flpm(LayoutParams.MATCH_PARENT, 64, Gravity.TOP | Gravity.START,
                0, 4, 0, 0));
        laneHint = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx2(), false);
        laneHint.setSingleLine(true);
        laneBox.addView(laneHint, Ui.flpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START, 4, 0, 0, 6));
        laneRow.addView(laneBox, new LinearLayout.LayoutParams(0, 104, 1f));

        lights = new TrafficSignalStrip(c);
        lights.setColors(DashTokens.tile2(), DashTokens.line2(), DashTokens.tx(),
                DashTokens.tx3(), DashTokens.acc());
        laneRow.addView(lights, new LinearLayout.LayoutParams(304, 104));
        addView(laneRow, Ui.flpm(744, 104, Gravity.TOP | Gravity.START, 28, 252, 0, 0));

        /* ---- 路况 ---- */
        tmcBox = Ui.frame(c);
        tmcLabel = Ui.text(c, "路况", DashTokens.T_SUB, DashTokens.tx3(), false);
        tmcLabel.setSingleLine(true);
        tmcBox.addView(tmcLabel, Ui.flpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START, 2, 0, 0, 0));
        tmcText = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx2(), false);
        tmcText.setSingleLine(true);
        tmcBox.addView(tmcText, Ui.flpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END, 0, 0, 2, 0));
        tmcBar = new TmcBarView(c);
        tmcBox.addView(tmcBar, Ui.flpm(LayoutParams.MATCH_PARENT, 16, Gravity.BOTTOM | Gravity.START,
                0, 0, 0, 0));
        addView(tmcBox, Ui.flpm(744, 44, Gravity.TOP | Gravity.START, 28, 362, 0, 0));

        /* ---- 页脚 ---- */
        remainText = Ui.text(c, "", 30f, DashTokens.tx(), true);
        remainText.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        remainText.setSingleLine(true);
        remainText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(remainText, Ui.flpm(420, 45, Gravity.TOP | Gravity.START, 28, 470, 0, 0));

        cameraPill = Ui.row(c);
        cameraPill.setGravity(Gravity.CENTER_VERTICAL);
        cameraPill.setBackground(Ui.glass(17f, DashTokens.tile2(), DashTokens.line2()));
        cameraPill.setPadding(12, 0, 14, 0);
        IconView camIco = new IconView(c, IconPaths.CAMERA, IconPaths.VB, IconPaths.VB,
                IconPaths.STROKE);
        camIco.setColor(DashTokens.amb());
        cameraPill.addView(camIco, Ui.lp(15, 15));
        cameraText = Ui.text(c, "", DashTokens.T_SUB, DashTokens.amb(), false);
        cameraText.setSingleLine(true);
        cameraPill.addView(cameraText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 7, 0, 0, 0));
        cameraPill.setVisibility(GONE);
        addView(cameraPill, Ui.flpm(LayoutParams.WRAP_CONTENT, 34,
                Gravity.TOP | Gravity.END, 0, 476, 28, 0));

        applyTheme();
    }

    /** 左上主视觉区（转弯砖 + 路名 / 随后两行）点按 → 打开高德。 */
    void setNavClickListener(OnClickListener l) {
        turnBrick.setClickable(true);
        turnBrick.setFocusable(true);
        turnBrick.setOnClickListener(l);
        roadLine.setClickable(true);
        roadLine.setOnClickListener(l);
        nextLine.setClickable(true);
        nextLine.setOnClickListener(l);
    }

    /** 数据刷新：文本与可见性增量更新；不重建任何 View。 */
    public void refresh(DataHub hub) {
        DataHub.Guide g = hub.guide;

        /* ---- 状态行：全程 ---- */
        String total = "";
        if (g.routeRemainDis > 0) {
            total = "全程 " + StageCruise.fmtDist(g.routeRemainDis);
            if (g.routeRemainTime > 0) total += " · " + g.routeRemainTime / 60 + " 分";
        }
        Ui.setText(statusRight, total);
        statusRight.setVisibility(total.length() == 0 ? GONE : VISIBLE);

        /* ---- 转弯块：icon <= 0 时整块隐藏（§7 空态） ---- */
        int icon = g.icon > 0 ? g.icon : g.newIcon;
        boolean hasTurn = icon > 0;
        turnBrick.setVisibility(hasTurn ? VISIBLE : GONE);
        if (hasTurn && icon != lastTurnIcon) {
            lastTurnIcon = icon;
            turnIcon.setPath(IconPaths.turn(icon), IconPaths.VB, IconPaths.VB,
                    IconPaths.STROKE * 1.5f);
            String rb = IconPaths.roundaboutText(icon, g.roundaboutNum);
            if (rb.length() > 0) {
                turnIcon.setVisibility(GONE);
            } else {
                turnIcon.setVisibility(VISIBLE);
            }
        }

        /* ---- 距离 + 单位 ---- */
        if (g.segRemainDis >= 0) {
            if (g.segRemainDis < 1000) {
                Ui.setText(distNum, String.valueOf(g.segRemainDis));
                Ui.setText(distUnit, "米");
            } else {
                Ui.setText(distNum, String.format(java.util.Locale.US, "%.1f", g.segRemainDis / 1000f));
                Ui.setText(distUnit, "公里");
            }
        } else {
            Ui.setText(distNum, "--");
            Ui.setText(distUnit, "");
        }

        /* ---- 路名行：「左转进入 深南大道」 ---- */
        String act = IconPaths.turnText(icon);
        String road = StageCruise.nz(g.curRoad);
        String line;
        if (road.length() == 0) {
            line = hasTurn ? act : "";
        } else {
            line = hasTurn ? act + "进入 " + road : road;
        }
        Ui.setText(roadLine, line);
        roadLine.setVisibility(line.length() == 0 ? GONE : VISIBLE);

        /* ---- 随后 ---- */
        String next = StageCruise.nz(g.nextRoad);
        String nextNext = StageCruise.nz(g.nextNextRoad);
        String nl = "";
        if (next.length() > 0) {
            nl = "随后 " + next;
            if (g.roundaboutNum > 0) nl += " · 第 " + g.roundaboutNum + " 出口";
            if (nextNext.length() > 0) nl += " · " + nextNext;
        } else if (nextNext.length() > 0) {
            nl = "随后 " + nextNext;
        }
        Ui.setText(nextLine, nl);
        nextLine.setVisibility(nl.length() == 0 ? GONE : VISIBLE);

        /* ---- 车道 ---- */
        boolean showLanes = hub.laneLive(true);
        applyLaneVisibility(showLanes);
        if (showLanes) {
            lanes.setLanes(hub.lanes);
            String hint = lanes.getRecommendation();
            Ui.setText(laneHint, hint == null ? "" : hint);
            laneHint.setVisibility(hint == null || hint.length() == 0 ? GONE : VISIBLE);
        }

        /* ---- 灯组 ---- */
        TrafficSignal[] sig = hub.trafficSignals();
        boolean showLights = hub.tlVisible() && sig != null && sig.length > 0;
        applyLightVisibility(showLights);
        if (showLights) {
            int dir = TrafficSignal.navigationDirection(icon);
            lights.setSignals(sig, dir);
            lights.setVisibility(VISIBLE);
        } else {
            lights.hide();
            lights.setVisibility(GONE);
        }

        /* ---- 路况 ---- */
        DataHub.Tmc tmc = hub.tmc;
        boolean showTmc = tmc.enabled && tmc.segs != null && tmc.segs.length > 0;
        applyTmcVisibility(showTmc);
        if (showTmc) {
            int hash = 1;
            for (int i = 0; i < tmc.segs.length; i++) {
                DataHub.TmcSeg s = tmc.segs[i];
                hash = hash * 31 + s.status * 7 + s.percent * 13 + s.distance;
            }
            if (hash != lastTmcHash) {
                lastTmcHash = hash;
                int[] st = new int[tmc.segs.length];
                float[] ra = new float[tmc.segs.length];
                for (int i = 0; i < tmc.segs.length; i++) {
                    st[i] = tmc.segs[i].status;
                    ra[i] = Math.max(0.01f, tmc.segs[i].percent);
                }
                tmcBar.setSegments(st, ra, "");
            }
            String tip = tmc.finishDis > 0
                    ? StageCruise.fmtDist(tmc.finishDis) + " 后拥堵"
                    : "前方路况";
            Ui.setText(tmcText, tip);
        }

        /* ---- 页脚：剩余里程 / 时间 ---- */
        if (g.routeRemainDis > 0) {
            String remain = StageCruise.fmtDist(g.routeRemainDis);
            if (g.routeRemainTime > 0) {
                remain += " · 预计 " + Math.max(1, g.routeRemainTime / 60) + " 分钟到达";
            }
            Ui.setText(remainText, remain);
        } else {
            Ui.setText(remainText, "");
        }

        /* ---- 电子眼 ---- */
        boolean cam = hub.cameraVisible() && g.cameraDist >= 0;
        if (cam) {
            Ui.setText(cameraText, "电子眼 " + StageCruise.fmtDist(g.cameraDist));
            cameraPill.setVisibility(VISIBLE);
        } else {
            cameraPill.setVisibility(GONE);
        }
    }

    private void applyLaneVisibility(boolean show) {
        if (lanesShown == show) return;
        lanesShown = show;
        laneBox.setVisibility(show ? VISIBLE : GONE);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) lights.getLayoutParams();
        lp.width = show ? 304 : LinearLayout.LayoutParams.MATCH_PARENT;
        lp.weight = 0f;
        lights.setLayoutParams(lp);
    }

    private void applyLightVisibility(boolean show) {
        if (lightsShown == show) return;
        lightsShown = show;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) lights.getLayoutParams();
        lp.width = lanesShown ? 304 : LinearLayout.LayoutParams.MATCH_PARENT;
        lp.weight = 0f;
        lights.setLayoutParams(lp);
        lights.setVisibility(show ? VISIBLE : GONE);
    }

    /** 路况关闭 → 整行 GONE，页脚上移（§5.1）。 */
    private void applyTmcVisibility(boolean show) {
        if (tmcShown == show) return;
        tmcShown = show;
        tmcBox.setVisibility(show ? VISIBLE : GONE);
        int y = show ? 470 : 420;
        FrameLayout.LayoutParams a = (FrameLayout.LayoutParams) remainText.getLayoutParams();
        a.topMargin = y;
        remainText.setLayoutParams(a);
        FrameLayout.LayoutParams b = (FrameLayout.LayoutParams) cameraPill.getLayoutParams();
        b.topMargin = y + 6;
        cameraPill.setLayoutParams(b);
    }

    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_STAGE));
        statusText.setTextColor(DashTokens.tx());
        statusRight.setTextColor(DashTokens.tx2());
        statusDot.setBackground(Ui.oval(DashTokens.grn(), 0));
        distNum.setTextColor(DashTokens.tx());
        distUnit.setTextColor(DashTokens.tx2());
        roadLine.setTextColor(DashTokens.tx());
        nextLine.setTextColor(DashTokens.tx2());
        laneHint.setTextColor(DashTokens.tx2());
        lanes.setColors(DashTokens.tx2(), DashTokens.acc(), DashTokens.alpha(DashTokens.tx3(), 0x66));
        lights.setColors(DashTokens.tile2(), DashTokens.line2(), DashTokens.tx(),
                DashTokens.tx3(), DashTokens.acc());
        tmcLabel.setTextColor(DashTokens.tx3());
        tmcText.setTextColor(DashTokens.tx2());
        remainText.setTextColor(DashTokens.tx());
        cameraPill.setBackground(Ui.glass(17f, DashTokens.tile2(), DashTokens.line2()));
        cameraText.setTextColor(DashTokens.amb());
        lastTmcHash = Integer.MIN_VALUE;
        invalidate();
    }
}
