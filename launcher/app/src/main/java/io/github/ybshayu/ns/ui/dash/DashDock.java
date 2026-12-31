package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 浮动 Dock（§5.7，[24,628,1232,72]）。
 *
 * <pre>
 *   左：无线 ADB IP 胶囊（v2.0.1 起替换原空调胶囊）—— 显示本机局域网 IP[:5555] + ADB 开/关标签，
 *       点击切换无线 ADB 开关（由 Activity 走 {@code WirelessAdb}，需 root）
 *   中：5 个应用（电话 / 音乐 / 导航 / 收音机 / 全部应用），热区 44×44
 *   右：昼夜切换（SUN/MOON）+ 快捷面板（滑杆图标）
 * </pre>
 *
 * <p>Dock 挂在两页共用层（{@code DashHome}），壁纸页也显示；壁纸库托盘升起时被托盘盖住
 * （层级：托盘 &gt; Dock）。
 */
public class DashDock extends FrameLayout {

    public interface Listener {
        /** 左下角无线 ADB 胶囊。 */
        void onAdbClick();

        /** @param index 0 电话 / 1 音乐 / 2 导航 / 3 收音机 / 4 全部应用。 */
        void onDockApp(int index);

        void onToggleDayNight();

        void onOpenQuickPanel();
    }

    private static final String[] APP_ICONS = {IconPaths.PHONE, IconPaths.NOTE, IconPaths.NAVI,
            IconPaths.RADIO, IconPaths.GRID_FILL};

    private final LinearLayout adbPill;
    private final IconView adbIcon;
    private final TextView adbText;
    private final TextView adbTag;
    private final LinearLayout apps;
    private final IconView[] appIcons = new IconView[5];
    private final IconView themeIcon;
    private final FrameLayout themeBtn;
    private final FrameLayout panelBtn;
    private final IconView panelIcon;

    private Listener listener;
    private boolean nightShown;
    private boolean adbOnShown;

    public DashDock(Context c) {
        super(c);
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));

        /* ---- 左：无线 ADB IP 胶囊（原空调位） ---- */
        adbPill = Ui.row(c);
        adbPill.setGravity(Gravity.CENTER_VERTICAL);
        adbPill.setBackground(Ui.glass(19f, DashTokens.tile2(), DashTokens.line2()));
        adbPill.setPadding(12, 0, 10, 0);
        adbPill.setClickable(true);
        adbPill.setFocusable(true);
        adbPill.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onAdbClick();
            }
        });
        adbIcon = new IconView(c, IconPaths.WIFI, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        adbIcon.setColor(DashTokens.tx3());
        adbPill.addView(adbIcon, Ui.lp(16, 16));
        adbText = Ui.text(c, "--", DashTokens.T_BODY, DashTokens.tx(), true);
        adbText.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        adbText.setSingleLine(true);
        adbPill.addView(adbText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 8, 0, 0, 0));
        adbTag = Ui.text(c, "ADB 关", 10f, DashTokens.tx3(), false);
        adbTag.setSingleLine(true);
        adbTag.setBackground(Ui.glass(9f, DashTokens.tile2(), DashTokens.line2()));
        adbTag.setPadding(8, 3, 8, 3);
        adbPill.addView(adbTag, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 8, 0, 0, 0));
        addView(adbPill, Ui.flpm(LayoutParams.WRAP_CONTENT, 38, Gravity.TOP | Gravity.START,
                18, 17, 0, 0));

        /* ---- 中：5 个应用 ---- */
        apps = Ui.row(c);
        apps.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            FrameLayout btn = Ui.frame(c);
            btn.setBackground(Ui.glass(14f, DashTokens.tile2(), DashTokens.line2()));
            IconView ico = new IconView(c, APP_ICONS[i], IconPaths.VB, IconPaths.VB,
                    i == 4 ? 0f : IconPaths.STROKE);
            if (i == 4) ico.setFillMode(true);
            ico.setColor(DashTokens.tx());
            appIcons[i] = ico;
            btn.addView(ico, Ui.flGravity(22, 22, Gravity.CENTER));
            btn.setClickable(true);
            btn.setFocusable(true);
            btn.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (listener != null) listener.onDockApp(idx);
                }
            });
            apps.addView(btn, Ui.lpm(44, 44, 0, i == 0 ? 0 : 8, 0, 0, 0));
        }
        addView(apps, Ui.flpm(LayoutParams.WRAP_CONTENT, 44, Gravity.TOP | Gravity.CENTER_HORIZONTAL,
                0, 14, 0, 0));

        /* ---- 右：昼夜 + 快捷面板 ---- */
        themeBtn = Ui.frame(c);
        themeBtn.setBackground(Ui.glass(22f, DashTokens.tile2(), DashTokens.line2()));
        themeIcon = new IconView(c, IconPaths.MOON, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        themeIcon.setColor(DashTokens.tx());
        themeBtn.addView(themeIcon, Ui.flGravity(20, 20, Gravity.CENTER));
        themeBtn.setClickable(true);
        themeBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onToggleDayNight();
            }
        });
        addView(themeBtn, Ui.flpm(44, 44, Gravity.TOP | Gravity.END, 0, 14, 102, 0));

        panelBtn = Ui.frame(c);
        panelBtn.setBackground(Ui.glass(22f, DashTokens.tile2(), DashTokens.line2()));
        panelIcon = new IconView(c, IconPaths.SLIDERS, IconPaths.VB, IconPaths.VB,
                IconPaths.STROKE);
        panelIcon.setColor(DashTokens.tx());
        panelBtn.addView(panelIcon, Ui.flGravity(20, 20, Gravity.CENTER));
        panelBtn.setClickable(true);
        panelBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenQuickPanel();
            }
        });
        addView(panelBtn, Ui.flpm(44, 44, Gravity.TOP | Gravity.END, 0, 14, 18, 0));
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /**
     * 左下角无线 ADB IP 胶囊。
     *
     * @param ipPort 形如 {@code 192.168.1.23:5555}；无网络传 null/空 → 显示「无网络」
     * @param on     无线 ADB 是否已开启（标签「ADB 开 / ADB 关」+ 图标强调色）
     */
    public void setAdb(String ipPort, boolean on) {
        String text = (ipPort == null || ipPort.length() == 0) ? "无网络" : ipPort;
        Ui.setText(adbText, text);
        Ui.setText(adbTag, on ? "ADB 开" : "ADB 关");
        if (adbOnShown != on || adbIcon.getTag() == null) {
            adbOnShown = on;
            adbIcon.setTag(on ? "on" : "off");
            adbIcon.setColor(on ? DashTokens.acc2() : DashTokens.tx3());
        }
    }

    public void setNight(boolean night) {
        if (nightShown == night && themeIcon.getTag() != null) return;
        nightShown = night;
        themeIcon.setTag(night ? "n" : "d");
        themeIcon.setPath(night ? IconPaths.MOON : IconPaths.SUN, IconPaths.VB, IconPaths.VB,
                IconPaths.STROKE);
    }

    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        adbPill.setBackground(Ui.glass(19f, DashTokens.tile2(), DashTokens.line2()));
        adbIcon.setColor(adbOnShown ? DashTokens.acc2() : DashTokens.tx3());
        adbText.setTextColor(DashTokens.tx());
        adbTag.setTextColor(DashTokens.tx3());
        adbTag.setBackground(Ui.glass(9f, DashTokens.tile2(), DashTokens.line2()));
        adbIcon.setTag(null);   // 强制下一拍重设开关图标颜色
        for (int i = 0; i < apps.getChildCount(); i++) {
            View v = apps.getChildAt(i);
            v.setBackground(Ui.glass(14f, DashTokens.tile2(), DashTokens.line2()));
        }
        for (int i = 0; i < appIcons.length; i++) {
            if (appIcons[i] != null) appIcons[i].setColor(DashTokens.tx());
        }
        themeBtn.setBackground(Ui.glass(22f, DashTokens.tile2(), DashTokens.line2()));
        panelBtn.setBackground(Ui.glass(22f, DashTokens.tile2(), DashTokens.line2()));
        themeIcon.setColor(DashTokens.tx());
        panelIcon.setColor(DashTokens.tx());
        themeIcon.setTag(null);   // 强制下一拍重设昼夜图标
        invalidate();
    }
}
