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
 * 三目的地（回家 / 公司 / 学校），§6 组件规范。
 *
 * <p>两种形态共用一套数据：
 * <ul>
 *   <li><b>竖排三行</b>（驻车态，每行 68 高、行间 10，整组 318×224）：图标砖 + 名称 +
 *       右侧地址/说明 + 展开箭头；</li>
 *   <li><b>横排三按钮</b>（巡航态，整组 364×48）：回家是主按钮（强调底 146 宽），
 *       公司 / 学校是玻璃底自适应。</li>
 * </ul>
 *
 * <p>组件不持有 {@code DataHub}：名称与说明由调用方逐个 set 进来（学校地址来自
 * {@code Prefs}，未设置时由调用方传「未设置 · 去设置填写」）。点击只回调
 * {@link Listener#onPick(int)}，真正的导航指令由 Activity 发（UI 层不发广播）。
 */
public class DashDestRow extends LinearLayout {

    public interface Listener {
        /** @param which 0 = 回家 / 1 = 公司 / 2 = 学校（对应 {@code which == 0/1/2}）。 */
        void onPick(int which);
    }

    public static final int HOME = 0;
    public static final int COMPANY = 1;
    public static final int SCHOOL = 2;

    private final boolean horizontal;
    private final FrameLayout[] cells = new FrameLayout[3];
    private final TextView[] titles = new TextView[3];
    private final TextView[] subs = new TextView[3];
    private final IconView[] icons = new IconView[3];
    private Listener listener;

    /** 竖排尺寸。 */
    private static final int ROW_H = 68;
    private static final int ROW_GAP = 10;
    /** 横排尺寸。 */
    private static final int BTN_H = 48;
    private static final int BTN_PRIMARY_W = 146;
    private static final int BTN_GAP = 8;

    public DashDestRow(Context c, boolean horizontal) {
        super(c);
        this.horizontal = horizontal;
        setOrientation(horizontal ? HORIZONTAL : VERTICAL);
        if (horizontal) setGravity(Gravity.CENTER_VERTICAL);

        String[] paths = {IconPaths.HOUSE, IconPaths.CASE, IconPaths.SCHOOL};
        String[] names = {"回家", "公司", "学校"};
        for (int i = 0; i < 3; i++) {
            cells[i] = horizontal ? buildButton(c, i, paths[i], names[i])
                    : buildRow(c, i, paths[i], names[i]);
            if (horizontal) {
                addView(cells[i], cellLp(i));
            } else {
                addView(cells[i], rowLp(i));
            }
        }
    }

    private LinearLayout.LayoutParams rowLp(int i) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, ROW_H);
        if (i < 2) lp.bottomMargin = ROW_GAP;
        return lp;
    }

    private LinearLayout.LayoutParams cellLp(int i) {
        LinearLayout.LayoutParams lp;
        if (i == 0) {
            lp = new LinearLayout.LayoutParams(BTN_PRIMARY_W, BTN_H);
        } else {
            lp = new LinearLayout.LayoutParams(0, BTN_H, 1f);
        }
        if (i > 0) lp.leftMargin = BTN_GAP;
        return lp;
    }

    /** 竖排一行：图标砖 + 名称 + 右侧说明 + 箭头。 */
    private FrameLayout buildRow(Context c, final int which, String path, String name) {
        FrameLayout row = new FrameLayout(c);
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(DashTokens.innerBg(DashTokens.R_INNER));
        row.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onPick(which);
            }
        });

        FrameLayout iconBox = new FrameLayout(c);
        iconBox.setBackground(Ui.oval(DashTokens.tile2(), DashTokens.line2()));
        IconView ico = new IconView(c, path, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        ico.setColor(DashTokens.acc());
        iconBox.addView(ico, Ui.flGravity(22, 22, Gravity.CENTER));
        icons[which] = ico;
        row.addView(iconBox, Ui.flpm(40, 40, Gravity.START | Gravity.CENTER_VERTICAL, 12, 0, 0, 0));

        TextView t = Ui.text(c, name, 17f, DashTokens.tx(), true);
        t.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles[which] = t;
        row.addView(t, Ui.flpm(120, LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL, 62, 0, 0, 0));

        TextView sub = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx3(), false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        subs[which] = sub;
        row.addView(sub, Ui.flpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL, 0, 0, 28, 0));

        IconView chev = new IconView(c, IconPaths.CHEVRON, IconPaths.VB, IconPaths.VB,
                IconPaths.STROKE);
        chev.setColor(DashTokens.alpha(DashTokens.tx3(), 0xB0));
        row.addView(chev, Ui.flpm(14, 14, Gravity.END | Gravity.CENTER_VERTICAL, 0, 0, 12, 0));
        return row;
    }

    /** 横排一个按钮：图标 + 名称（第一个是主按钮）。 */
    private FrameLayout buildButton(Context c, final int which, String path, String name) {
        FrameLayout btn = new FrameLayout(c);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setBackground(Ui.glass(BTN_H / 2f,
                which == 0 ? DashTokens.acc() : DashTokens.tile2(),
                which == 0 ? 0 : DashTokens.line2()));
        btn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onPick(which);
            }
        });

        LinearLayout inner = Ui.row(c);
        inner.setGravity(Gravity.CENTER);
        IconView ico = new IconView(c, path, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        ico.setColor(which == 0 ? 0xFFFFFFFF : DashTokens.tx());
        icons[which] = ico;
        inner.addView(ico, Ui.lp(18, 18));

        TextView t = Ui.text(c, name, DashTokens.T_BODY,
                which == 0 ? 0xFFFFFFFF : DashTokens.tx(), true);
        t.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        t.setSingleLine(true);
        t.setIncludeFontPadding(false);
        titles[which] = t;
        inner.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 7, 0, 0, 0));
        btn.addView(inner, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        /* 横排不显示说明行，占位保持数组长度一致。 */
        subs[which] = null;
        return btn;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 设置某一项的名称与说明（说明只影响竖排形态，空串即不显示）。 */
    public void setDest(int which, String name, String sub) {
        if (which < 0 || which > 2) return;
        if (titles[which] != null) Ui.setText(titles[which], name == null ? "" : name);
        if (subs[which] != null) {
            String s = sub == null ? "" : sub;
            Ui.setText(subs[which], s);
            subs[which].setVisibility(s.length() == 0 ? GONE : VISIBLE);
        }
    }

    /** 昼夜 / 主题变化后重刷配色（DayNight 切换时由 DashHome 调用）。 */
    public void applyTheme() {
        for (int i = 0; i < 3; i++) {
            if (cells[i] == null) continue;
            if (horizontal) {
                cells[i].setBackground(Ui.glass(BTN_H / 2f,
                        i == 0 ? DashTokens.acc() : DashTokens.tile2(),
                        i == 0 ? 0 : DashTokens.line2()));
                if (icons[i] != null) icons[i].setColor(i == 0 ? 0xFFFFFFFF : DashTokens.tx());
                if (titles[i] != null) titles[i].setTextColor(i == 0 ? 0xFFFFFFFF : DashTokens.tx());
            } else {
                cells[i].setBackground(DashTokens.innerBg(DashTokens.R_INNER));
                if (icons[i] != null) icons[i].setColor(DashTokens.acc());
                if (titles[i] != null) titles[i].setTextColor(DashTokens.tx());
                if (subs[i] != null) subs[i].setTextColor(DashTokens.tx3());
            }
        }
    }

    /** 学校未设坐标时的统一文案（§5.3 空态：不静默失败）。 */
    public static String notSetText() {
        return "未设置 · 去设置填写";
    }

    /** 竖排模式下给 TextView 用的设计字号（避免外部再写魔法数）。 */
    public static float subTextSize() {
        return DashTokens.T_SUB;
    }
}
