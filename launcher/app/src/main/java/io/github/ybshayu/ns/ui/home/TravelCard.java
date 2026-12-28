package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 出行卡（规范 §7）：标题 / 天气 / 三个快捷 chip。
 *
 * <p>v1.6.0 改版（用户要求）：时间、日期、星期搬去顶栏，这里换成**天气**
 * ——规范 §7 本来就写了"天气行 13sp"，当时没有数据源所以空着。
 * 现在数据源是高德官网的天气服务（无 key，见 {@code data/WeatherProvider}）。
 *
 * <p>没网 / 没定位到城市时**整段隐藏天气区**，只留一句可点的提示，
 * 不留 `--°` 这种占位（车机上的规矩：没有的数据不要装作有）。
 */
public class TravelCard extends FrameLayout {

    public interface Listener {
        void onSearch();
        void onHome();
        void onCompany();
        void onWeatherRefresh();
    }

    private final LinearLayout weatherBox;
    private final IconView weatherIcon;
    private final TextView temp;
    private final TextView cond;
    private final TextView detail;
    private final TextView weatherHint;

    private Listener listener;

    public TravelCard(Context c) {
        super(c);
        setBackground(Ui.cardTagged(this));
        setPadding(20, 16, 20, 16);

        LinearLayout col = Ui.col(c);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* v2.0.0：按用户要求去掉“出行”标题行，城市改到顶栏显示，卡片高度同步收缩。 */

        /* 天气区（占满中间，垂直居中）：图标 + 大温度 + 天气/风 */
        weatherBox = Ui.row(c);
        weatherBox.setGravity(Gravity.CENTER_VERTICAL);
        weatherIcon = Ui.icon(c, IconPaths.W_CLOUD, 40, Palette.TX);
        weatherBox.addView(weatherIcon, Ui.lp(40, 40));

        temp = Ui.text(c, "", 46, Palette.TX, true);
        weatherBox.addView(temp, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));

        LinearLayout wt = Ui.col(c);
        wt.setGravity(Gravity.CENTER_VERTICAL);
        cond = Ui.text(c, "", 15, Palette.TX, true);
        wt.addView(cond);
        detail = Ui.text(c, "", 11, Palette.TX, false);
        detail.setAlpha(0.55f);
        detail.setSingleLine(true);
        detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        wt.addView(detail, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 3, 0, 0));
        weatherBox.addView(wt, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 12, 0, 0, 0));

        col.addView(weatherBox, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 2, 0, 0));

        /* 没有天气时的提示（整块可点，点了立即重取） */
        weatherHint = Ui.text(c, "", 12, Palette.TX, false);
        weatherHint.setAlpha(0.5f);
        weatherHint.setGravity(Gravity.CENTER_VERTICAL);
        weatherHint.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onWeatherRefresh();
            }
        });
        col.addView(weatherHint, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 2, 0, 0));

        /* 三个 chip（回家/公司与 Dock 重复，但用户明确要求保留） */
        LinearLayout chips = Ui.row(c);
        chips.addView(chip(c, IconPaths.SEARCH, "搜索", new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onSearch();
            }
        }), Ui.lp(0, 42, 1f));
        chips.addView(chip(c, IconPaths.HOUSE, "回家", new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onHome();
            }
        }), Ui.lpm(0, 42, 1f, 10, 0, 0, 0));
        chips.addView(chip(c, IconPaths.CASE, "公司", new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onCompany();
            }
        }), Ui.lpm(0, 42, 1f, 10, 0, 0, 0));
        col.addView(chips, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private View chip(Context c, String icon, String label, OnClickListener l) {
        LinearLayout box = Ui.row(c);
        box.setGravity(Gravity.CENTER);
        box.setBackground(Ui.chip());
        box.setOnClickListener(l);
        box.addView(Ui.icon(c, icon, 17, Palette.TX));
        TextView t = Ui.text(c, label, 14, Palette.TX, false);
        box.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 7, 0, 0, 0));
        return box;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /* ================= 天气 ================= */

    /* P1-11：每秒 refresh 时天气没变就不重建 Path / 字符串。 */
    private int lastWeatherCode = Integer.MIN_VALUE;
    private String lastCond = "";
    private String lastDetail = "";

    /** 按 DataHub 快照刷新；没有可用数据时退化成提示。 */
    public void update(DataHub hub) {
        DataHub.Weather w = hub.weather;
        if (w.usable()) {
            weatherBox.setVisibility(VISIBLE);
            weatherHint.setVisibility(GONE);
            if (w.code != lastWeatherCode) {
                lastWeatherCode = w.code;
                weatherIcon.setPath(io.github.ybshayu.ns.ui.IconPaths.weather(w.code),
                        IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
                weatherIcon.setColor(Palette.TX);
            }

            String t = w.temp + "°";
            if (!t.equals(temp.getText().toString())) temp.setText(t);
            if (!w.text.equals(lastCond)) {
                lastCond = w.text;
                cond.setText(w.text);
            }

            StringBuilder sb = new StringBuilder();
            if (w.tempMin != Integer.MIN_VALUE && w.tempMax != Integer.MIN_VALUE) {
                sb.append(w.tempMin).append("°~").append(w.tempMax).append('°');
            }
            if (w.windDir != null && w.windDir.length() > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(w.windDir);
                if (w.windPower != null && w.windPower.length() > 0) {
                    sb.append(' ').append(w.windPower).append("级");
                }
            }
            String upd = updateTime(w.reportTime);
            if (upd.length() > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(upd);
            }
            String detailStr = sb.toString();
            if (!detailStr.equals(lastDetail)) {
                lastDetail = detailStr;
                detail.setText(detailStr);
            }
            return;
        }

        /* 没有可用数据 */
        weatherBox.setVisibility(GONE);
        weatherHint.setVisibility(VISIBLE);
        weatherHint.setText(w.unavailableHint());
    }

    /** "2026-10-14 19:20:00" → "19:20 更新"。 */
    private static String updateTime(String reportTime) {
        if (reportTime == null || reportTime.length() < 16) return "";
        return reportTime.substring(11, 16) + " 更新";
    }
}
