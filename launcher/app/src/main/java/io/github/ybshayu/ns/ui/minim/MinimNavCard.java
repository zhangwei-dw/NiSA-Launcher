package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.PorterDuff;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.R;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.LaneStripView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.home.NavCard;
import io.github.ybshayu.ns.ui.home.TrafficSignalStrip;

/**
 * 极简模式·导航卡 —— 尺寸与位置按原型 v2（minimalism-mode-prototype.html）实现，
 * 位图资源见 {@link MinimAssets}：
 *
 * <pre>
 * 卡面      theme_minim_item_nav_bg（浅色天光）/ _drak（深色）
 * 车模      MinimCarView（v2.9.0 起路面移除，车模住弹性空档，昼夜双图）
 * 顶部卡    theme_minim_item_nav_top_bg 圆角 18（白天 80% 白 / 夜间 8% 白）
 *   转向箭头 hud_sou1..28（与卡片页/信息页共用映射）
 *   车道      land_N（mm_land_N，40×55，昼夜取图相反）+ 1dp 分隔线
 *   大数字车速 80px（空闲/巡航）
 * 红绿灯    theme_tl_r / theme_tl_g（50×50）
 * 电子眼    theme_widget_nav_camera_speed 限速圆牌 + 车速/距电子眼
 * cj 信息条 theme_minim_item_nav_bottom_bg 胶囊 + nav_jy 路况 + nav_exit 退出
 * 快捷行    v1.1.5 起隐藏高德按钮，改为 回家 / 公司 / 学校（名称可配）
 * 路况条    6dp 色段
 * </pre>
 *
 * 展开时按原型 1.22 倍整体放大（数值近似，非变换）。判据与 {@link NavCard#update} 一致。
 */
public class MinimNavCard extends RoundedCard {

    public interface Listener {
        void onOpenNav();
        void onGoHome();
        void onGoCompany();
        /** v1.1.5：第三个快捷入口（自定义地址 / 学校）。 */
        void onGoCustom();
        /** 导航卡右侧的 X：向高德发 10010，真正结束导航（不是拉起高德）。 */
        void onExitNav();
        /** 极简页左上角的 NiSA：切昼夜（顶栏隐藏后保留这个入口）。 */
        void onBrandClick();
    }

    private final MinimCarView car;
    private final LinearLayout topCard;
    private final LinearLayout nvMain;
    private final ImageView arrow;
    private final LinearLayout textsCol;
    private final TextView dist;
    private final TextView roadName;
    private final LinearLayout spdWrap;
    private final TextView speed;
    private final TextView speedUnit;
    private final LaneStripView laneRow;
    /** v1.9.30：推荐车道提示（“请走第 N 车道”）。 */
    private final TextView laneTip;
    private final TrafficSignalStrip hldRow;
    private DataHub displayHub;
    private final LinearLayout camPanel;
    private final TextView camLimit;
    private final TextView camSpeedVal;
    private final TextView camDistVal;
    private final LinearLayout cjBar;
    private final ImageView cjJy;
    private final TextView cjRemain;
    private final TextView cjEst;
    private final LinearLayout quickRow;
    private final LinearLayout tmcBar;
    /** v1.1.5：第三个快捷按钮文字，名称可在设置里改。 */
    private TextView quickCustomLabel;

    private Listener listener;
    private boolean expanded;
    private float sc = 1f;   // 展开缩放（对齐原型 .cbody scale 1.22）

    /* v1.9.29：增量更新缓存——导航中每秒多次刷新，不能每次都重建车道/路况 View。 */
    private int lastTmcHash = Integer.MIN_VALUE;
    private int lastArrowRes = Integer.MIN_VALUE;

    /** v1.1.1：设置页切换车辆模型后刷新车模图片。 */
    public void refreshCarModel() {
        if (car != null) car.reload();
    }

    public MinimNavCard(Context c) {
        super(c);
        /* 卡底：垂直渐变（昼 210,221,239→244,246,248 / 夜 42,60,89→40,50,69） */
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{MinimSkin.glassTintTop(), MinimSkin.glassTintBottom()});
        bg.setCornerRadius(0f);
        setBackground(bg);

        /* ---- 车模（v2.9.0：路面移除；车模住竖向布局流的弹性空档，见 MinimCarView。
         * 放在 col 末尾 spacer 的位置——顶部卡/红绿灯/电子眼/车道行占多少它就让多少，
         * 车底贴向 cj 条/快捷行一侧，结构上永远压不到其它内容。 ---- */

        LinearLayout col = Ui.col(c);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        car = new MinimCarView(c);

        /* ---- 顶部卡（theme_minim_item_nav_top_bg，圆角 18） ---- */
        topCard = Ui.col(c);
        topCard.setBackground(Ui.glass(s(18), MinimSkin.panelFill(), MinimSkin.panelBrd()));

        nvMain = Ui.row(c);
        nvMain.setGravity(Gravity.CENTER_VERTICAL);

        arrow = new ImageView(c);
        arrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
        arrow.setVisibility(GONE);
        nvMain.addView(arrow, Ui.lp(96, 96));

        textsCol = Ui.col(c);
        textsCol.setVisibility(GONE);
        dist = Ui.text(c, "", 34, MinimSkin.tx(), true);
        dist.setSingleLine(true);
        dist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        roadName = Ui.text(c, "", 18, MinimSkin.tx2(), false);
        roadName.setSingleLine(true);
        roadName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        textsCol.addView(dist);
        textsCol.addView(roadName, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        nvMain.addView(textsCol, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 14, 0, 0, 0));

        spdWrap = Ui.row(c);
        spdWrap.setGravity(Gravity.CENTER);
        speed = Ui.text(c, "0", 80, MinimSkin.tx(), true);
        speed.setSingleLine(true);
        spdWrap.addView(speed);
        speedUnit = Ui.text(c, "km/h", 16, MinimSkin.tx2(), false);
        spdWrap.addView(speedUnit, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 6, 0, 0, 0));
        nvMain.addView(spdWrap, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        topCard.addView(nvMain, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* ---- 车道行（v1.9.30：推荐车道蓝色高亮 + 下方“请走第 N 车道”） ---- */
        laneRow = new LaneStripView(c);
        laneRow.setIconSize(50f, 1f);
        laneRow.setVisibility(GONE);
        topCard.addView(laneRow, Ui.lp(LayoutParams.MATCH_PARENT, 58));
        laneTip = Ui.text(c, "", 18, MinimSkin.acc(), true);
        laneTip.setGravity(Gravity.CENTER);
        laneTip.setSingleLine(true);
        laneTip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        laneTip.setVisibility(GONE);
        topCard.addView(laneTip, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        col.addView(topCard, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 24, 50, 24, 0));

        /* ---- 红绿灯（theme_tl_r / theme_tl_g） ---- */
        hldRow = new TrafficSignalStrip(c);
        hldRow.setVisibility(GONE);
        col.addView(hldRow, Ui.lpm(LayoutParams.MATCH_PARENT, 58, 0, 24, 14, 24, 0));

        /* ---- 电子眼面板（v1.9.25：横向大号，当前车速/距电子眼距离一眼可读） ---- */
        camPanel = Ui.row(c);
        camPanel.setGravity(Gravity.CENTER_VERTICAL);
        camPanel.setPadding(12, 8, 16, 8);
        camPanel.setBackground(Ui.glass(16f, MinimSkin.panelFill(), MinimSkin.panelBrd()));
        camPanel.setVisibility(GONE);
        camLimit = Ui.text(c, "60", 24, 0xFF222222, true);
        camLimit.setGravity(Gravity.CENTER);
        camLimit.setBackgroundResource(R.drawable.mm_speed_sign);
        camPanel.addView(camLimit, Ui.lp(64, 64));

        LinearLayout camSpeedCol = Ui.col(c);
        camSpeedCol.setGravity(Gravity.CENTER_HORIZONTAL);
        camSpeedCol.addView(Ui.text(c, "当前车速", 12, MinimSkin.tx3(), false));
        LinearLayout camSpeedRow = Ui.row(c);
        camSpeedRow.setGravity(Gravity.CENTER_VERTICAL);
        camSpeedVal = Ui.text(c, "--", 28, MinimSkin.tx(), true);
        camSpeedRow.addView(camSpeedVal);
        camSpeedRow.addView(Ui.text(c, "km/h", 11, MinimSkin.tx3(), false),
                Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 4, 0, 0, 0));
        camSpeedCol.addView(camSpeedRow);
        camPanel.addView(camSpeedCol, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));

        LinearLayout camDistCol = Ui.col(c);
        camDistCol.setGravity(Gravity.CENTER_HORIZONTAL);
        camDistCol.addView(Ui.text(c, "距电子眼", 12, MinimSkin.tx3(), false));
        LinearLayout camDistRow = Ui.row(c);
        camDistRow.setGravity(Gravity.CENTER_VERTICAL);
        camDistVal = Ui.text(c, "--", 28, MinimSkin.tx(), true);
        camDistRow.addView(camDistVal);
        camDistRow.addView(Ui.text(c, "m", 11, MinimSkin.tx3(), false),
                Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 4, 0, 0, 0));
        camDistCol.addView(camDistRow);
        camPanel.addView(camDistCol, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 20, 0, 0, 0));

        /* v2.1.0：相机面板以前是 FrameLayout 绝对定位 top=275，v1.9.30 加了车道行后
         * 顶部卡变高，红绿灯行被往下推到 275 附近，相机面板正好盖住红绿灯倒计时
         * （2026-10-20 实车照片）。改成放进竖向 col，排在红绿灯行后面，彻底避免重叠。 */
        col.addView(camPanel, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 24, 10, 0, 0));

        /* 车模住弹性空档（weight=1）：信息面板多占一分它就矮一分，空闲时吃满。 */
        col.addView(car, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        /* ---- cj 信息条（导航中；与快捷行互斥，t() 实证） ---- */
        cjBar = Ui.row(c);
        cjBar.setGravity(Gravity.CENTER_VERTICAL);
        cjBar.setVisibility(GONE);
        cjBar.setBackground(new android.graphics.drawable.GradientDrawable());
        {
            android.graphics.drawable.GradientDrawable gd = (android.graphics.drawable.GradientDrawable) cjBar.getBackground();
            gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            gd.setColor(MinimSkin.panelFill());
            gd.setCornerRadius(s(50));
        }
        cjJy = new ImageView(c);
        cjJy.setImageBitmap(io.github.ybshayu.ns.ui.Vec.stroked(
                    io.github.ybshayu.ns.ui.IconPaths.PREV, 40,
                    MinimSkin.tx()));
        cjJy.setScaleType(ImageView.ScaleType.FIT_CENTER);
        cjBar.addView(cjJy, Ui.lpm(22, 22, 0, 0, 0, 0, 0));
        cjRemain = Ui.text(c, "", 20, MinimSkin.tx(), true);
        cjBar.addView(cjRemain, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 10, 0, 0, 0));
        cjBar.addView(Ui.spacer(c));
        cjEst = Ui.text(c, "", 20, MinimSkin.tx(), true);
        cjBar.addView(cjEst);
        ImageView exitIco = new ImageView(c);
        exitIco.setImageBitmap(io.github.ybshayu.ns.ui.Vec.minim(
                    io.github.ybshayu.ns.ui.IconPaths.CLOSE, 40,
                    MinimSkin.tx2(), MinimSkin.tx2()));
        exitIco.setScaleType(ImageView.ScaleType.FIT_CENTER);
        exitIco.setPadding(s(8), s(8), s(8), s(8));
        exitIco.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onExitNav();   // 发 10010 结束高德导航
            }
        });
        cjBar.addView(exitIco, Ui.lpm(34, 34, 0, 12, 0, 0, 0));
        col.addView(cjBar, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 24, 14, 24, 0));

        /* ---- 快捷行（v1.1.5：隐藏高德按钮，显示 回家 / 公司 / 学校） ---- */
        quickRow = Ui.row(c);
        quickRow.addView(quickBtn(c, io.github.ybshayu.ns.ui.IconPaths.HOUSE, "回家", 1), Ui.lp(0, 52, 1f));
        quickRow.addView(quickBtn(c, io.github.ybshayu.ns.ui.IconPaths.OFFICE, "公司", 2), Ui.lpm(0, 52, 1f, 12, 0, 0, 0));
        quickRow.addView(quickBtn(c, io.github.ybshayu.ns.ui.IconPaths.SCHOOL,
                new Prefs(c).getCustomAddrName(), 3), Ui.lpm(0, 52, 1f, 12, 0, 0, 0));
        col.addView(quickRow, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 20, 14, 20, 22));

        /* ---- 路况条（6dp 色段，贴底） ---- */
        tmcBar = Ui.row(c);
        tmcBar.setVisibility(GONE);
        tmcBar.setBackground(Ui.glass(3f, MinimSkin.chipFill(false), 0));
        col.addView(tmcBar, Ui.lpm(LayoutParams.MATCH_PARENT, 6, 0, 35, 8, 35, 10));

        applySizes();
    }

    private View quickBtn(Context c, String path, String label, final int which) {
        LinearLayout b = Ui.row(c);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.glass(14f, MinimSkin.panelFill(), MinimSkin.panelBrd()));
        ImageView ico = new ImageView(c);
        ico.setImageBitmap(io.github.ybshayu.ns.ui.Vec.minim(path, 22,
                MinimSkin.tx2(), MinimSkin.tx2()));
        ico.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.addView(ico, Ui.lp(22, 22));
        TextView t = Ui.text(c, label, 13, MinimSkin.tx(), false);
        if (which == 3) quickCustomLabel = t;
        b.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 7, 0, 0, 0));
        b.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener == null) return;
                if (which == 0) listener.onOpenNav();
                else if (which == 1) listener.onGoHome();
                else if (which == 2) listener.onGoCompany();
                else listener.onGoCustom();
            }
        });
        return b;
    }

    /** v1.1.5：设置页改了常用地址名称后刷新第三个快捷按钮文字。 */
    public void setCustomLabel(String label) {
        if (quickCustomLabel == null) return;
        String s = (label == null || label.trim().length() == 0) ? "学校" : label.trim();
        if (!s.equals(quickCustomLabel.getText().toString())) quickCustomLabel.setText(s);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    private int s(float base) {
        return (int) (base * sc + 0.5f);
    }

    /** 展开时整体放大 1.22（对齐原型 .cbody scale；数值近似）。 */
    public void setExpanded(boolean exp) {
        if (expanded == exp) return;
        expanded = exp;
        sc = exp ? 1.22f : 1f;
        applySizes();
        requestLayout();
    }

    private void applySizes() {
        /* v1.9.20：极简页铺满整屏后卡片变高，整体放大并减少顶部留白 */
        arrow.setLayoutParams(Ui.lp(s(108), s(108)));
        nvMain.setMinimumHeight(s(140));
        speed.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(96));
        speedUnit.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(18));
        dist.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(40));
        roadName.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(18));
        uiSize(hldRow, LayoutParams.MATCH_PARENT, s(58));
        Ui.margin(hldRow, s(24), s(14), s(24), 0);
        laneTip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(18));
        cjRemain.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(20));
        cjEst.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(20));
        uiSize(cjJy, s(24), s(24));
        camLimit.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(24));
        uiSize(camLimit, s(64), s(64));
        camSpeedVal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(28));
        camDistVal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s(28));
        /* 顶部卡从 50 上移到 20：去掉原来顶栏 66 + 卡内 50 的双重留白 */
        Ui.margin(topCard, s(24), s(20), s(24), 0);
        Ui.margin(cjBar, s(24), s(14), s(24), 0);
        Ui.margin(quickRow, s(20), s(14), s(20), s(22));
        Ui.margin(tmcBar, s(35), s(8), s(35), s(10));
        Ui.margin(camPanel, s(24), s(10), 0, 0);
        for (int i = 0; i < quickRow.getChildCount(); i++) {
            View b = quickRow.getChildAt(i);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
            if (lp != null) {
                lp.height = s(52);
                b.setLayoutParams(lp);
            }
        }
        updateLaneSizes();
    }

    private void updateLaneSizes() {
        boolean compact = laneRow.getLaneCount() > 5;
        int rowHeight = s(compact ? 48 : 58);
        android.view.ViewGroup.LayoutParams params = laneRow.getLayoutParams();
        if (params.height != rowHeight) {
            params.height = rowHeight;
            laneRow.setLayoutParams(params);
        }
        laneRow.setIconSize(s(compact ? 40 : 50), sc);
    }

    private static void uiSize(View v, int w, int h) {
        android.view.ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null) {
            lp.width = w;
            lp.height = h;
            v.setLayoutParams(lp);
        }
    }

    /** 每秒由 HomeScreen.updateNav 驱动。 */
    public void update(DataHub hub) {
        displayHub = hub;
        DataHub.Guide g = hub.guide;
        /* v2.1.6：导航/巡航状态改由 DataHub 统一判定（原先与卡片页各写一份）。 */
        boolean nav = hub.navigating();
        boolean cruise = hub.cruising();
        int sp = hub.car.speed >= 0 ? hub.car.speed : (g.fresh() ? g.curSpeed : -1);

        if (nav) {
            arrow.setVisibility(VISIBLE);
            textsCol.setVisibility(VISIBLE);
            spdWrap.setVisibility(GONE);
            int icon = g.newIcon >= 0 ? g.newIcon : g.icon;
            /* 环岛：ICON 11/12/17/18 且有 ROUNG_ABOUT_NUM 时使用带出口数字的图标 */
            int rb = io.github.ybshayu.ns.ui.IconAssets.roundabout(icon, g.roundaboutNum);
            if (rb != 0) {
                /* 环岛出口:RoundaboutPainter 绘制(三页同源) */
                int sz = arrow.getWidth() > 0 ? arrow.getWidth() : s(200);
                arrow.setImageBitmap(io.github.ybshayu.ns.ui.RoundaboutPainter.bitmap(
                        g.roundaboutNum, sz, MinimSkin.tx()));
                lastArrowRes = -1;
            } else {
                int res = MinimAssets.turn(icon);
                if (res != lastArrowRes) {
                    lastArrowRes = res;
                    arrow.setImageResource(res);
                    /* v1.0.2 补：hud_sou* 是给深色底设计的**白色**位图，
                     * 白天压在雾灰卡上等于白底白图（用户：'箭头还是白色看不清'）。
                     * 按昼夜正文色 SRC_IN 重着色——白天深色、夜间白色。
                     * 只设一次会漏掉昼夜切换，所以每次换图后都套。 */
                    tintArrow();
                }
            }
            Ui.setText(dist, NavCard.fmtDist(g.segRemainDis) + " 后");
            String rbTxt = io.github.ybshayu.ns.ui.IconPaths.roundaboutText(icon, g.roundaboutNum);
            StringBuilder sb = new StringBuilder();
            if (rbTxt.length() > 0) sb.append(rbTxt).append(" · ");
            if (g.nextRoad != null && g.nextRoad.length() > 0) sb.append(g.nextRoad);
            if (sb.length() == 0) sb.append(io.github.ybshayu.ns.ui.IconPaths.turnText(icon));
            Ui.setText(roadName, sb.toString());
        } else if (cruise) {
            /* v1.9.29：巡航态与卡片页/信息页对齐——
             * 通用直行箭头 + 大字巡航路名 + 小字「巡航中 · 车速」。 */
            arrow.setVisibility(VISIBLE);
            textsCol.setVisibility(VISIBLE);
            spdWrap.setVisibility(GONE);
            int res = MinimAssets.turn(9);
            if (res != lastArrowRes) {
                lastArrowRes = res;
                arrow.setImageResource(res);
                tintArrow();
            }
            String road = g.currentRoad();
            Ui.setText(dist, road.length() > 0 ? road : "巡航中");
            String speedText = sp >= 0 ? sp + " km/h" : "";
            Ui.setText(roadName, road.length() == 0 ? speedText
                    : sp >= 0 ? "巡航中 · " + speedText : "巡航中");
        } else {
            arrow.setVisibility(GONE);
            textsCol.setVisibility(GONE);
            spdWrap.setVisibility(VISIBLE);
            Ui.setText(speed, sp >= 0 ? String.valueOf(sp) : "0");
        }

        updateLanes(hub);
        updateHld(hub);
        updateCam(hub);
        updateTmc(hub, nav);

        /* ch ⇄ cj 互斥（t() 实证）：导航中快捷行整排换成信息条 */
        cjBar.setVisibility(nav ? VISIBLE : GONE);
        quickRow.setVisibility(nav ? GONE : VISIBLE);
        if (nav) {
            Ui.setText(cjRemain, "剩余 " + NavCard.fmtDist(g.routeRemainDis));
            int min = g.routeRemainTime > 0 ? Math.max(1, g.routeRemainTime / 60) : -1;
            Ui.setText(cjEst, min > 0 ? "预计 " + min + " 分钟" : "");
        }
    }

    /**
     * 导航箭头按昼夜正文色重着色（v1.0.2 补）。
     *
     * <p>hud_sou1..28 是白色的 140×140 线性图标，按深色底设计。
     * 极简页昼间卡面是雾灰/浅色，白箭头直接贴上去等于看不见——用户实机反馈
     * "极简页白天导航箭头还是白色的，不好看清"。用 SRC_IN 把整枚位图
     * 统一染成昼夜正文色：白天深灰、夜间近白，观感与其它文字/图标一致。
     */
    private void tintArrow() {
        arrow.setColorFilter(MinimSkin.tx(), android.graphics.PorterDuff.Mode.SRC_IN);
    }

    private void updateLanes(DataHub hub) {
        int recommendedColor = Palette.laneAdvColor(MinimSkin.night(), MinimSkin.acc());
        laneRow.setColors(Palette.laneColor(MinimSkin.night(), MinimSkin.tx2()),
                recommendedColor, Palette.alpha(MinimSkin.tx(), 0x24));
        laneRow.setLanes(hub.laneVisible() ? hub.lanes : null);
        updateLaneSizes();
        laneRow.setVisibility(laneRow.getLaneCount() > 0 ? VISIBLE : GONE);
        String recommendation = laneRow.getRecommendation();
        Ui.setText(laneTip, recommendation);
        laneTip.setTextColor(recommendedColor);
        laneTip.setVisibility(recommendation.length() > 0 ? VISIBLE : GONE);
    }

    @Override
    protected void dispatchDraw(android.graphics.Canvas canvas) {
        super.dispatchDraw(canvas);
        hldRow.logDisplay(displayHub, "极简", true, laneRow);
    }

    private void updateHld(DataHub hub) {
        hldRow.setColors(MinimSkin.panelFill(), MinimSkin.panelBrd(),
                MinimSkin.tx(), MinimSkin.tx2(), MinimSkin.acc());
        hldRow.update(hub);
    }

    private void updateCam(DataHub hub) {
        DataHub.Guide g = hub.guide;
        /* v2.1.6：门控收到 DataHub.cameraVisible()（行驶中 + 帧新鲜）。 */
        if (!hub.cameraVisible()) {
            camPanel.setVisibility(GONE);
            return;
        }
        camPanel.setVisibility(VISIBLE);
        if (g.cameraSpeed > 0) {
            camLimit.setVisibility(VISIBLE);
            Ui.setText(camLimit, String.valueOf(g.cameraSpeed));
        } else {
            camLimit.setVisibility(GONE);
        }
        Ui.setText(camSpeedVal, g.curSpeed >= 0 ? String.valueOf(g.curSpeed) : "--");
        Ui.setText(camDistVal, g.cameraDist >= 0 ? String.valueOf(g.cameraDist) : "--");
    }

    private void updateTmc(DataHub hub, boolean nav) {
        DataHub.Tmc t = hub.tmc;
        if (!nav || !t.fresh() || !t.enabled || t.segs == null || t.segs.length == 0) {
            if (tmcBar.getVisibility() != GONE) {
                tmcBar.setVisibility(GONE);
                tmcBar.removeAllViews();
            }
            lastTmcHash = Integer.MIN_VALUE;
            return;
        }
        int h = 17;
        for (DataHub.TmcSeg seg : t.segs) {
            h = h * 31 + seg.status * 7 + seg.percent * 13 + seg.number;
        }
        if (h == lastTmcHash) {
            tmcBar.setVisibility(VISIBLE);
            return;
        }
        lastTmcHash = h;
        tmcBar.setVisibility(VISIBLE);
        tmcBar.removeAllViews();
        for (int i = 0; i < t.segs.length; i++) {
            DataHub.TmcSeg seg = t.segs[i];
            View v = new View(getContext());
            // v1.9.11：高德语义 0未知/1畅通/2缓行/3拥堵/4严重（依据见 TmcBarView 注释）
            // v1.9.15：s10 哨兵段（实车每帧都有）落灰，不能按 ">=4" 画成深红
            v.setBackgroundColor(seg.status == 1 ? Palette.GRN : seg.status == 2 ? Palette.AMB
                    : seg.status == 3 ? Palette.RED : seg.status == 4 ? 0xFF8B1A1A : 0xFF9AA4B2);
            tmcBar.addView(v, Ui.lp(0, 6, Math.max(1f, seg.percent)));
        }
    }
}
