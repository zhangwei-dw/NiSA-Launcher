package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Typeface;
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
import io.github.ybshayu.ns.ui.home.TrafficSignalStrip;

/**
 * 巡航态主舞台（§5.2，{@code navState() == NAV_CRUISE}）。
 *
 * <p>无路线、只有「当前道路」——**不画**转向指令、TMC 路况、剩余里程，也不留空壳占位。
 *
 * <pre>
 *   [28,22]   徽标行「● 巡航中」+「当前道路」/ 右侧「未开始导航」
 *   [28,62]   图标砖 196×196（ROAD，中性底）+ 路名 72px 单行省略 + 副标 19px
 *   [28,282]  车道（弹性）| 灯组（固定 304；车道隐藏时占满）
 *   [28,464]  三目的地（回家主按钮 + 公司 / 学校）| 右侧电子眼胶囊
 * </pre>
 *
 * <p><b>CJK 72px 裁切的处理</b>（文档 §5.2 明确要求验证）：设计稿实测 CJK 字形会超出
 * 内容盒约 2px，{@code TextView} 上下被切。这里的做法是
 * {@code setIncludeFontPadding(false)} + 上下各留 9px padding + 容器高 104（比字形高
 * 84 + 18 padding 多 2px 余量），而不是用 lineSpacingMultiplier 1.22 —— 后者在
 * API 19 上只影响行距、对单行首行无效，仍然会切顶。
 */
public class StageCruise extends FrameLayout {

    private final View badgeDot;
    private final TextView badgeText;
    private final TextView badgeRight;
    private final FrameLayout roadTile;
    private final IconView roadIcon;
    private final TextView roadName;
    private final TextView roadSub;
    private final LinearLayout laneRow;
    private final FrameLayout laneBox;
    private final LaneStripView lanes;
    private final TextView laneHint;
    private final TrafficSignalStrip lights;
    private final DashDestRow dests;
    private final LinearLayout cameraPill;
    private final TextView cameraText;

    private boolean lanesShown = true;
    private boolean lightsShown;

    public StageCruise(Context c) {
        super(c);

        /* ---- 徽标行 ---- */
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        badgeDot = new View(c);
        badgeDot.setBackground(Ui.oval(DashTokens.grn(), 0));
        head.addView(badgeDot, Ui.lp(8, 8));
        badgeText = Ui.text(c, "巡航中", DashTokens.T_BODY, DashTokens.tx(), true);
        badgeText.setSingleLine(true);
        head.addView(badgeText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 7, 0, 0, 0));
        badgeRight = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx3(), false);
        badgeRight.setSingleLine(true);
        head.addView(badgeRight, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 14, 0, 0, 0));
        addView(head, Ui.flpm(744, 28, Gravity.TOP | Gravity.START, 28, 22, 0, 0));

        /* ---- 图标砖 + 路名 ---- */
        roadTile = Ui.frame(c);
        roadTile.setBackground(Ui.glass(38f, DashTokens.tile2(), DashTokens.line2()));
        roadIcon = new IconView(c, IconPaths.ROAD, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        roadIcon.setColor(DashTokens.tx2());
        roadTile.addView(roadIcon, Ui.flGravity(92, 92, Gravity.CENTER));
        addView(roadTile, Ui.flpm(196, 196, Gravity.TOP | Gravity.START, 28, 62, 0, 0));

        roadName = Ui.text(c, "开启巡航", DashTokens.T_ROAD, DashTokens.tx(), true);
        roadName.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        roadName.setIncludeFontPadding(false);
        roadName.setSingleLine(true);
        roadName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        /* 9px 上下余量 → 字形不会被切顶（见类注释）。 */
        roadName.setPadding(0, 9, 0, 9);
        roadName.setGravity(Gravity.CENTER_VERTICAL);
        addView(roadName, Ui.flpm(528, 104, Gravity.TOP | Gravity.START, 244, 92, 0, 0));

        roadSub = Ui.text(c, "无导航路线 · 只提示红绿灯与电子眼", 19f, DashTokens.tx2(), false);
        roadSub.setSingleLine(true);
        roadSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(roadSub, Ui.flpm(528, 28, Gravity.TOP | Gravity.START, 244, 200, 0, 0));

        /* ---- 车道 / 灯组 ---- */
        laneRow = Ui.row(c);
        laneRow.setGravity(Gravity.CENTER_VERTICAL);

        laneBox = Ui.frame(c);
        lanes = new LaneStripView(c);
        lanes.setColors(DashTokens.tx2(), DashTokens.acc(), DashTokens.alpha(DashTokens.tx3(), 0x66));
        lanes.setIconSize(52f, 1f);
        laneBox.addView(lanes, Ui.flpm(LayoutParams.MATCH_PARENT, 76, Gravity.TOP | Gravity.START,
                0, 8, 0, 0));
        laneHint = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx2(), false);
        laneHint.setSingleLine(true);
        laneBox.addView(laneHint, Ui.flpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START, 4, 0, 0, 10));
        laneRow.addView(laneBox, new LinearLayout.LayoutParams(0, 130, 1f));

        lights = new TrafficSignalStrip(c);
        lights.setColors(DashTokens.tile2(), DashTokens.line2(), DashTokens.tx(),
                DashTokens.tx3(), DashTokens.acc());
        laneRow.addView(lights, new LinearLayout.LayoutParams(304, 130));
        addView(laneRow, Ui.flpm(744, 130, Gravity.TOP | Gravity.START, 28, 282, 0, 0));

        /* ---- 页脚：三目的地 + 电子眼 ---- */
        dests = new DashDestRow(c, true);
        addView(dests, Ui.flpm(364, 48, Gravity.TOP | Gravity.START, 28, 464, 0, 0));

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
                Gravity.TOP | Gravity.END, 0, 471, 28, 0));

        applyTheme();
    }

    public void setDestListener(DashDestRow.Listener l) {
        dests.setListener(l);
    }

    /** 左侧路牌 + 路名区域点按（DashHome 接上「打开高德」）。 */
    void setNavClickListener(OnClickListener l) {
        roadTile.setClickable(true);
        roadTile.setFocusable(true);
        roadTile.setOnClickListener(l);
        roadName.setClickable(true);
        roadName.setOnClickListener(l);
    }

    public void setDest(int which, String name, String sub) {
        dests.setDest(which, name, sub);
    }

    /** 数据刷新：文本与可见性增量更新，不重建 View。 */
    public void refresh(DataHub hub) {
        DataHub.Guide g = hub.guide;

        Ui.setText(badgeText, "巡航中");
        Ui.setText(badgeRight, g.cruiseActive() ? "当前道路" : "未开始导航");

        /* 路名：cruiseRoad → curRoad → nextRoad → 兜底「开启巡航」 */
        String road = nz(g.currentRoad());
        if (road.length() == 0) road = nz(g.cruiseRoad);
        if (road.length() == 0) road = nz(g.curRoad);
        if (road.length() == 0) road = nz(g.nextRoad);
        if (road.length() == 0) road = "开启巡航";
        Ui.setText(roadName, road);
        Ui.setText(roadSub, "无导航路线 · 只提示红绿灯与电子眼");

        /* 车道：门控收在 DataHub.laneLive(false)，UI 不自己判过期。 */
        boolean showLanes = hub.laneLive(false);
        applyLaneVisibility(showLanes);
        if (showLanes) {
            lanes.setLanes(hub.lanes);
            String hint = lanes.getRecommendation();
            Ui.setText(laneHint, hint == null ? "" : hint);
            laneHint.setVisibility(hint == null || hint.length() == 0 ? GONE : VISIBLE);
        }

        /* 灯组：tlVisible() + trafficSignals() 都空就整块 GONE。 */
        TrafficSignal[] sig = hub.trafficSignals();
        boolean showLights = hub.tlVisible() && sig != null && sig.length > 0;
        applyLightVisibility(showLights);
        if (showLights) {
            int icon = g.newIcon >= 0 ? g.newIcon : g.icon;
            int dir = g.fresh() && icon > 0 && icon != 15
                    ? TrafficSignal.navigationDirection(icon) : TrafficSignal.UNKNOWN;
            lights.setSignals(sig, dir);
            lights.setVisibility(VISIBLE);
        } else {
            lights.hide();
            lights.setVisibility(GONE);
        }

        /* 电子眼：cameraDist < 0 或不可见 → 胶囊 GONE。 */
        boolean cam = hub.cameraVisible() && g.cameraDist >= 0;
        if (cam) {
            Ui.setText(cameraText, "电子眼 " + fmtDist(g.cameraDist));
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
        if (show) {
            lp.width = 304;
            lp.weight = 0f;
        } else {
            lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            lp.weight = 0f;
        }
        lights.setLayoutParams(lp);
    }

    private void applyLightVisibility(boolean show) {
        if (lightsShown == show) return;
        lightsShown = show;
        if (show) {
            lights.setVisibility(VISIBLE);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) lights.getLayoutParams();
            lp.width = lanesShown ? 304 : LinearLayout.LayoutParams.MATCH_PARENT;
            lights.setLayoutParams(lp);
        }
    }

    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_STAGE));
        badgeText.setTextColor(DashTokens.tx());
        badgeRight.setTextColor(DashTokens.tx3());
        badgeDot.setBackground(Ui.oval(DashTokens.grn(), 0));
        roadTile.setBackground(Ui.glass(38f, DashTokens.tile2(), DashTokens.line2()));
        roadIcon.setColor(DashTokens.tx2());
        roadName.setTextColor(DashTokens.tx());
        roadSub.setTextColor(DashTokens.tx2());
        laneHint.setTextColor(DashTokens.tx2());
        lanes.setColors(DashTokens.tx2(), DashTokens.acc(), DashTokens.alpha(DashTokens.tx3(), 0x66));
        lights.setColors(DashTokens.tile2(), DashTokens.line2(), DashTokens.tx(),
                DashTokens.tx3(), DashTokens.acc());
        cameraPill.setBackground(Ui.glass(17f, DashTokens.tile2(), DashTokens.line2()));
        cameraText.setTextColor(DashTokens.amb());
        dests.applyTheme();
        invalidate();
    }

    static String fmtDist(int meters) {
        if (meters < 0) return "--";
        if (meters < 1000) return meters + " m";
        return String.format(java.util.Locale.US, "%.1f km", meters / 1000f);
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }
}
