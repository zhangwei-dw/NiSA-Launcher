package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Ui;

import java.util.Locale;

/**
 * 天气卡（§5.5，[840,332,196,284]）。
 *
 * <p>空态（必须遵守）：{@code weather.ok() == false} → 整卡显示「天气不可用」+
 * {@code unavailableHint()} 提示，**不显示 0°**；{@code loading} → 温度位显示「…」。
 * 温度未知（{@code Integer.MIN_VALUE}）显示 {@code --}。
 *
 * <p>交互：点卡 → 刷新天气；长按 → 城市选择（沿用设置页的「天气城市」浮层）。
 */
public class TileWeather extends FrameLayout {

    public interface Listener {
        void onRefresh();

        void onPickCity();
    }

    private final TextView city;
    private final IconView icon;
    private final TextView tempNum;
    private final TextView tempUnit;
    private final TextView text;
    private final TextView highLow;
    private final TextView windLabel;
    private final TextView windValue;
    private final TextView update;

    private Listener listener;

    public TileWeather(Context c) {
        super(c);
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        setClickable(true);
        setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onRefresh();
            }
        });
        setOnLongClickListener(new OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (listener != null) listener.onPickCity();
                return true;
            }
        });

        city = Ui.text(c, "", 14f, DashTokens.tx2(), true);
        city.setSingleLine(true);
        city.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(city, Ui.flpm(120, 20, Gravity.TOP | Gravity.START, 19, 19, 0, 0));

        icon = new IconView(c, IconPaths.W_CLOUD, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        icon.setColor(DashTokens.amb());
        addView(icon, Ui.flpm(44, 44, Gravity.TOP | Gravity.END, 0, 19, 19, 0));

        LinearLayout tempRow = Ui.row(c);
        tempRow.setGravity(Gravity.TOP);
        tempNum = Ui.text(c, "--", 56f, DashTokens.tx(), true);
        tempNum.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        tempNum.setIncludeFontPadding(false);
        tempNum.setSingleLine(true);
        tempRow.addView(tempNum, Ui.lp(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        tempUnit = Ui.text(c, "°", 26f, DashTokens.tx2(), true);
        tempUnit.setIncludeFontPadding(false);
        tempUnit.setSingleLine(true);
        tempRow.addView(tempUnit, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, -2, 4, 0));
        addView(tempRow, Ui.flpm(158, 70, Gravity.TOP | Gravity.START, 19, 48, 0, 0));

        text = Ui.text(c, "", 13f, DashTokens.tx(), false);
        text.setSingleLine(true);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(text, Ui.flpm(158, 20, Gravity.TOP | Gravity.START, 19, 118, 0, 0));

        highLow = Ui.text(c, "", 12f, DashTokens.tx3(), false);
        highLow.setSingleLine(true);
        addView(highLow, Ui.flpm(158, 18, Gravity.TOP | Gravity.START, 19, 140, 0, 0));

        windLabel = Ui.text(c, "风向", 12f, DashTokens.tx3(), false);
        windLabel.setSingleLine(true);
        addView(windLabel, Ui.flpm(60, 18, Gravity.TOP | Gravity.START, 19, 198, 0, 0));

        windValue = Ui.text(c, "", 12f, DashTokens.tx2(), false);
        windValue.setSingleLine(true);
        windValue.setGravity(Gravity.END);
        addView(windValue, Ui.flpm(98, 18, Gravity.TOP | Gravity.END, 0, 198, 19, 0));

        update = Ui.text(c, "", 12f, DashTokens.tx3(), false);
        update.setSingleLine(true);
        addView(update, Ui.flpm(158, 18, Gravity.TOP | Gravity.START, 19, 232, 0, 0));

        applyTheme();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 数据刷新（WeatherListener 驱动）。 */
    public void refresh(DataHub hub) {
        DataHub.Weather w = hub.weather;
        if (w == null) {
            showEmpty("天气不可用", "暂无天气 · 点此重试", "");
            return;
        }
        if (!w.ok()) {
            if (w.loading) {
                showEmpty(w.city == null ? "" : w.city, "天气获取中…", "…");
            } else {
                String hint = w.unavailableHint();
                showEmpty(w.city == null || w.city.length() == 0 ? "天气不可用" : w.city,
                        hint == null || hint.length() == 0 ? "暂无天气 · 点此重试" : hint, "--");
            }
            return;
        }

        Ui.setText(city, w.city == null ? "" : w.city);
        icon.setVisibility(VISIBLE);
        icon.setPath(IconPaths.weather(w.code), IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        icon.setColor(DashTokens.amb());

        if (w.temp == Integer.MIN_VALUE) {
            Ui.setText(tempNum, "--");
            tempUnit.setVisibility(GONE);
        } else {
            Ui.setText(tempNum, String.valueOf(w.temp));
            tempUnit.setVisibility(VISIBLE);
        }
        Ui.setText(text, w.text == null ? "" : w.text);

        boolean hasRange = w.tempMax != Integer.MIN_VALUE || w.tempMin != Integer.MIN_VALUE;
        if (hasRange) {
            String hi = w.tempMax == Integer.MIN_VALUE ? "--" : String.valueOf(w.tempMax);
            String lo = w.tempMin == Integer.MIN_VALUE ? "--" : String.valueOf(w.tempMin);
            Ui.setText(highLow, hi + "° / " + lo + "°");
            highLow.setVisibility(VISIBLE);
        } else {
            highLow.setVisibility(GONE);
        }

        StringBuilder wind = new StringBuilder();
        if (w.windDir != null && w.windDir.length() > 0) wind.append(w.windDir);
        if (w.windPower != null && w.windPower.length() > 0) {
            if (wind.length() > 0) wind.append(' ');
            wind.append(w.windPower);
        }
        if (wind.length() > 0) {
            windLabel.setVisibility(VISIBLE);
            windValue.setVisibility(VISIBLE);
            Ui.setText(windValue, wind.toString());
        } else {
            windLabel.setVisibility(GONE);
            windValue.setVisibility(GONE);
        }

        String t = w.reportTime != null && w.reportTime.length() >= 16
                ? w.reportTime.substring(11, 16) : "";
        Ui.setText(update, t.length() > 0 ? "更新 " + t : (w.cached ? "上次定位的数据" : ""));
    }

    private void showEmpty(String cityText, String hint, String tempText) {
        Ui.setText(city, cityText == null ? "" : cityText);
        Ui.setText(text, hint == null ? "" : hint);
        Ui.setText(tempNum, tempText);
        tempUnit.setVisibility(GONE);
        highLow.setVisibility(GONE);
        windLabel.setVisibility(GONE);
        windValue.setVisibility(GONE);
        Ui.setText(update, "");
        icon.setPath(IconPaths.W_CLOUD, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        icon.setColor(DashTokens.tx3());
        icon.setVisibility(VISIBLE);
    }

    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        city.setTextColor(DashTokens.tx2());
        tempNum.setTextColor(DashTokens.tx());
        tempUnit.setTextColor(DashTokens.tx2());
        text.setTextColor(DashTokens.tx());
        highLow.setTextColor(DashTokens.tx3());
        windLabel.setTextColor(DashTokens.tx3());
        windValue.setTextColor(DashTokens.tx2());
        update.setTextColor(DashTokens.tx3());
        icon.setColor(DashTokens.amb());
    }

    /** 调试用：格式化温度（避免 Locale 相关的隐式拼接）。 */
    static String fmtTemp(int t) {
        return String.format(Locale.US, "%d", t);
    }
}
