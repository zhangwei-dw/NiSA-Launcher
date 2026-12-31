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
 * 顶栏仪表条（§5.0，[24,14,1232,48]，透明无底，直接压壁纸）。
 *
 * <p>左：品牌徽标 + NiSA + 天气迷你；中：车速 + 限速圆牌；右：连接三枚 + 时钟 / 日期。
 *
 * <p>三条空态规则（§5.0 验收）：
 * <ul>
 *   <li>{@code car.speed == -1}（未知）显示 {@code --}，绝不显示 -1；</li>
 *   <li>{@code guide.limitedSpeed == 0} 时圆牌隐藏但**保留 36px 占位**，时钟不位移；</li>
 *   <li>连接三枚各画各的（亮 = 已连接 / alpha 0.4 未连），不做「连接汇总」文字。</li>
 * </ul>
 *
 * <p>为什么文字恒用浅色（{@link DashTokens#onWp()}）：顶栏直接压壁纸，而壁纸层沿用旧的
 * 「昼夜恒暗」体系 + {@code HomeActivity.applyTopLuma()} 的顶部补黑，深色字会直接看不见。
 */
public class DashTopBar extends FrameLayout {

    public interface Listener {
        /** 点连接三枚 → 打开快捷面板（本仓库没有独立的「控制中心」页）。 */
        void onOpenQuickPanel();
    }

    private final TextView weatherText;
    private final IconView weatherIcon;
    private final TextView speedText;
    private final FrameLayout limitBox;
    private final TextView limitText;
    private final IconView wifi;
    private final IconView hotspot;
    private final IconView bt;
    private final TextView clockText;
    private final TextView dateText;

    private Listener listener;

    public DashTopBar(Context c) {
        super(c);

        /* ---- 左：品牌 + 天气 ---- */
        LinearLayout left = Ui.row(c);
        left.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout badge = Ui.frame(c);
        badge.setBackground(Ui.glass(9f, 0xFF2F6FEB, 0));
        TextView n = Ui.text(c, "N", 16f, 0xFFFFFFFF, true);
        n.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        n.setGravity(Gravity.CENTER);
        n.setIncludeFontPadding(false);
        badge.addView(n, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT, Gravity.CENTER));
        left.addView(badge, Ui.lp(28, 28));

        TextView brand = Ui.text(c, "NiSA", 22f, DashTokens.onWp(), true);
        brand.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        brand.setSingleLine(true);
        left.addView(brand, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 9, 0, 0, 0));

        weatherIcon = new IconView(c, IconPaths.SUN, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        weatherIcon.setColor(0xFFFFD479);
        left.addView(weatherIcon, Ui.lpm(15, 15, 0, 16, 0, 0, 0));

        weatherText = Ui.text(c, "", DashTokens.T_SUB, DashTokens.onWp2(), false);
        weatherText.setSingleLine(true);
        weatherText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        left.addView(weatherText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 6, 0, 0, 0));
        addView(left, Ui.flpm(LayoutParams.WRAP_CONTENT, 48, Gravity.TOP | Gravity.START, 0, 0, 0, 0));

        /* ---- 中：车速 + 限速 ---- */
        LinearLayout center = Ui.row(c);
        center.setGravity(Gravity.CENTER_VERTICAL);
        speedText = Ui.text(c, "--", 30f, DashTokens.onWp(), true);
        speedText.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        speedText.setIncludeFontPadding(false);
        speedText.setSingleLine(true);
        speedText.setGravity(Gravity.CENTER);
        center.addView(speedText, Ui.lp(60, 36));
        TextView unit = Ui.text(c, "km/h", DashTokens.T_MICRO, DashTokens.onWp2(), false);
        unit.setSingleLine(true);
        center.addView(unit, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 6, 0, 0, 0));

        limitBox = Ui.frame(c);
        limitBox.setBackground(Ui.oval(0xFFFFFFFF, 0xFFFF3B30));
        limitText = Ui.text(c, "", 15f, 0xFF10151C, true);
        limitText.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        limitText.setGravity(Gravity.CENTER);
        limitText.setIncludeFontPadding(false);
        limitText.setSingleLine(true);
        limitBox.addView(limitText, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT, Gravity.CENTER));
        limitBox.setVisibility(INVISIBLE);   // 占位保留，避免右侧跳动
        center.addView(limitBox, Ui.lpm(36, 36, 0, 12, 0, 0, 0));
        addView(center, Ui.flpm(LayoutParams.WRAP_CONTENT, 48, Gravity.TOP | Gravity.CENTER_HORIZONTAL,
                0, 0, 0, 0));

        /* ---- 右：连接三枚 + 时钟 / 日期 ---- */
        LinearLayout right = Ui.row(c);
        right.setGravity(Gravity.CENTER_VERTICAL);
        wifi = new IconView(c, IconPaths.WIFI, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        hotspot = new IconView(c, IconPaths.HOTSPOT, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        bt = new IconView(c, IconPaths.BT, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        IconView[] conn = {wifi, hotspot, bt};
        /* 连接区整组做成一个可点热区（§5.0：点连接区 → 打开控制中心 → 映射到快捷面板）。
         * 三枚图标 18×18、间距 10，热区补足内边距到 48 高。 */
        LinearLayout connBox = Ui.row(c);
        connBox.setGravity(Gravity.CENTER_VERTICAL);
        connBox.setPadding(6, 0, 6, 0);
        connBox.setClickable(true);
        connBox.setFocusable(true);
        connBox.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenQuickPanel();
            }
        });
        for (int i = 0; i < conn.length; i++) {
            conn[i].setColor(DashTokens.onWp());
            conn[i].setAlpha(0.4f);
            connBox.addView(conn[i], Ui.lpm(18, 18, 0, i == 0 ? 0 : 10, 0, 0, 0));
        }
        right.addView(connBox, Ui.lp(LayoutParams.WRAP_CONTENT, 48));

        clockText = Ui.text(c, "--:--", 30f, DashTokens.onWp(), true);
        clockText.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        clockText.setIncludeFontPadding(false);
        clockText.setSingleLine(true);
        clockText.setGravity(Gravity.END);
        right.addView(clockText, Ui.lpm(96, 36, 0, 16, 0, 0, 0));

        dateText = Ui.text(c, "", DashTokens.T_SUB, DashTokens.onWp2(), false);
        dateText.setSingleLine(true);
        right.addView(dateText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 10, 0, 0, 0));
        addView(right, Ui.flpm(LayoutParams.WRAP_CONTENT, 48, Gravity.TOP | Gravity.END, 0, 0, 0, 0));
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** @param speed 车速；{@code < 0} 表示未知 → 显示 {@code --}。 */
    public void setSpeed(int speed) {
        Ui.setText(speedText, speed >= 0 ? String.valueOf(speed) : "--");
    }

    /** @param limit 限速；{@code <= 0} → 圆牌隐藏（保留占位）。 */
    public void setLimit(int limit) {
        if (limit <= 0) {
            if (limitBox.getVisibility() != INVISIBLE) limitBox.setVisibility(INVISIBLE);
            return;
        }
        Ui.setText(limitText, String.valueOf(limit));
        if (limitBox.getVisibility() != VISIBLE) limitBox.setVisibility(VISIBLE);
    }

    public void setConn(boolean isWifi, boolean isHotspot, boolean isBluetooth) {
        setOn(wifi, isWifi);
        setOn(hotspot, isHotspot);
        setOn(bt, isBluetooth);
    }

    private static void setOn(IconView v, boolean on) {
        float a = on ? 1f : 0.4f;
        if (v.getAlpha() != a) v.setAlpha(a);
    }

    /** 天气迷你行：「☀ 9° 晴 · 北京」；无数据时整块隐藏。 */
    public void setWeather(int code, String text) {
        boolean show = text != null && text.length() > 0;
        weatherIcon.setVisibility(show ? VISIBLE : GONE);
        weatherText.setVisibility(show ? VISIBLE : GONE);
        if (!show) {
            Ui.setText(weatherText, "");
            return;
        }
        weatherIcon.setPath(IconPaths.weather(code), IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        Ui.setText(weatherText, text);
    }

    public void setClock(String hhmm, String date) {
        Ui.setText(clockText, hhmm);
        Ui.setText(dateText, date == null ? "" : date);
    }

    public void applyTheme() {
        clockText.setTextColor(DashTokens.onWp());
        dateText.setTextColor(DashTokens.onWp2());
        speedText.setTextColor(DashTokens.onWp());
        weatherText.setTextColor(DashTokens.onWp2());
        wifi.setColor(DashTokens.onWp());
        hotspot.setColor(DashTokens.onWp());
        bt.setColor(DashTokens.onWp());
    }
}
