package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.ui.Ui;

/**
 * 第 2 页 · 壁纸页（§5.8）：整屏壁纸，只有左下角时钟（56px）与日期（16px）。
 *
 * <p><b>没有卡片、没有返回键、没有模糊层</b>——它是与信息主页并列的一页，不是内页。
 * 壁纸本身由 {@code HomeActivity} 的 {@code WallpaperView} 铺底，本类只画文字
 * （因此背景透明，Dock 与分页条由 {@code DashHome} 共用层绘制）。
 */
public class DashWallpaper extends FrameLayout {

    private final TextView clock;
    private final TextView date;

    public DashWallpaper(Context c) {
        super(c);
        setBackground(null);

        clock = Ui.shadowText(c, "--:--", 56f, DashTokens.onWp(), true);
        clock.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        clock.setIncludeFontPadding(false);
        clock.setSingleLine(true);
        addView(clock, Ui.flpm(360, 70, Gravity.TOP | Gravity.START, 64, 520, 0, 0));

        date = Ui.shadowText(c, "", 16f, DashTokens.onWp2(), false);
        date.setSingleLine(true);
        addView(date, Ui.flpm(360, 24, Gravity.TOP | Gravity.START, 64, 594, 0, 0));
    }

    public void setClock(String hhmm, String dateLine) {
        Ui.setText(clock, hhmm);
        Ui.setText(date, dateLine == null ? "" : dateLine);
    }

    public void applyTheme() {
        clock.setTextColor(DashTokens.onWp());
        date.setTextColor(DashTokens.onWp2());
    }
}
