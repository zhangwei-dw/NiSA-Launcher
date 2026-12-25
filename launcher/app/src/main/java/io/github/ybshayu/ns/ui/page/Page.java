package io.github.ybshayu.ns.ui.page;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 内页基类（规范 §9）：统一的头部（返回 + 标题 + 副标 + 时钟）+ 渐变压暗底。
 *
 * 内页压在壁纸之上，用一层 55%→82% 的竖向渐变保证文字可读，
 * 卡片仍是同一套玻璃质感。
 *
 * v1.6.0：Dock 常驻在 Activity 的 stage 层（页面之上），所以这里底部要给 Dock
 * 让出位置（Dock 离底 16 + 高 72 = 88），否则滚动到底的内容会被 Dock 压住。
 */
public abstract class Page extends FrameLayout {

    public interface Host {
        void onBack();

        void toast(String msg);

        /**
         * v2.7.10：全屏浮层（更新记录 / 城市选择这类模态）挂到这一层，
         * 而不是挂到 Page 自己身上。
         *
         * <p>原因：Page 是 stage 里的一层，`showPage()` 切页时会把整页 GONE 并清理浮层；
         * 挂在页面内部的浮层会跟着一起消失，表现为「点了没反应、内容空白」。
         * 挂到 stage 根层后，浮层在顶栏/ Dock 之上，切页也不受影响（切页时主动移除）。
         */
        android.view.ViewGroup overlayHost();
    }

    /** 底部留给常驻 Dock 的空间（Dock 高 72 + 离底 16）。 */
    public static final int DOCK_SPACE = 88;

    protected final LinearLayout body;
    private final TextView title;
    private final TextView chip;

    public Page(Context c, String titleText, String subText) {
        super(c);

        GradientDrawable scrim = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x8C05070A, 0xD105070A});
        setBackground(scrim);

        LinearLayout wrap = Ui.col(c);
        /* v2.4.4：内页头部（返回 + 标题 + 副标）整行去掉，内容直接贴到顶栏下面。
         * 60 = 顶栏高度，再留 12 的呼吸位；原来 136 会空出 76 的空白。 */
        wrap.setPadding(30, 72, 30, 20 + DOCK_SPACE);
        addView(wrap, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* 头部 */
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView back = Ui.text(c, "‹ 返回", 14, Palette.TX, false);
        back.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        back.setPadding(16, 8, 16, 8);
        back.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (host != null) host.onBack();
            }
        });
        head.addView(back);

        title = Ui.text(c, titleText, 22, Palette.TX, true);
        head.addView(title, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 14, 0, 0, 0));

        TextView sub = Ui.text(c, subText, 12, Palette.TX, false);
        sub.setAlpha(0.5f);
        head.addView(sub, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));

        head.addView(Ui.spacer(c));

        chip = Ui.text(c, "", 12, Palette.TX, false);
        chip.setAlpha(0.6f);
        chip.setVisibility(GONE);
        head.addView(chip, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 14, 0));

        /* v2.2.0：顶栏常驻，内页头部不再放第二个时钟。
         * v2.4.4：整行隐藏（用户要求去掉"‹ 返回 壁纸 壁纸与配色"那一行）。
         * 组件仍保留，setTitle()/setChip() 调用不会崩，只是不显示。 */
        head.setVisibility(GONE);
        wrap.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 内容区 */
        body = Ui.col(c);
        wrap.addView(body, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));
    }

    protected Host host;

    public void setHost(Host h) {
        host = h;
    }

    /** 头部右侧的状态文字（应用页显示"共 N 个应用"之类）。 */
    public void setChip(String s) {
        if (s == null || s.length() == 0) {
            chip.setVisibility(GONE);
            return;
        }
        chip.setText(s);
        chip.setVisibility(VISIBLE);
    }

    /** v2.2.0：时钟统一由顶栏显示，这里保留空实现兼容 Activity 的调用。 */
    public void setClock(String hhmm) { }

    public void setTitle(String s) {
        title.setText(s);
    }

    /* ---------- 常用小件 ---------- */

    /** 一行"键 — 值"。 */
    protected View prow(Context c, String key, String value, int valueColor) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        TextView k = Ui.text(c, key, 14, Palette.TX, false);
        k.setAlpha(0.75f);
        r.addView(k);
        r.addView(Ui.spacer(c));
        TextView v = Ui.text(c, value, 14, valueColor, true);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(v);
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** 面板（内页里的玻璃卡）。 */
    protected FrameLayout panel(Context c) {
        FrameLayout f = Ui.frame(c);
        f.setTag(Ui.TAG_CARD);
        f.setBackground(Ui.glass(20f, Palette.card(), Palette.cardBd()));
        f.setPadding(20, 18, 20, 18);
        return f;
    }

    /** 面板小标题。 */
    protected TextView panelTitle(Context c, String s) {
        TextView t = Ui.text(c, s, 14, Palette.TX, true);
        t.setAlpha(0.6f);
        return t;
    }

    /** 开关。 */
    protected View toggle(Context c, boolean on, View.OnClickListener l) {
        final FrameLayout sw = Ui.frame(c);
        sw.setBackground(Ui.glass(13f, on ? Palette.GRN : 0x28FFFFFF, 0));
        final View knob = new View(c);
        knob.setBackground(Ui.oval(0xFFFFFFFF, 0));
        sw.addView(knob, Ui.flpm(20, 20, Gravity.START | Gravity.CENTER_VERTICAL, 3, 0, 0, 0));
        sw.setTag(on);
        if (l != null) sw.setOnClickListener(l);
        return sw;
    }

    /** 刷新开关外观。 */
    public static void setToggleState(View sw, boolean on) {
        sw.setBackground(Ui.glass(13f, on ? Palette.GRN : 0x28FFFFFF, 0));
        View knob = ((FrameLayout) sw).getChildAt(0);
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) knob.getLayoutParams();
        p.gravity = (on ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL;
        p.leftMargin = on ? 0 : 3;
        p.rightMargin = on ? 3 : 0;
        knob.setLayoutParams(p);
        sw.setTag(on);
    }

    public static boolean toggleOn(View sw) {
        Object t = sw.getTag();
        return t instanceof Boolean && (Boolean) t;
    }

    /** 通用 chip。 */
    protected View chip(Context c, String label, View.OnClickListener l) {
        TextView t = Ui.text(c, label, 14, Palette.TX, false);
        t.setBackground(Ui.chip());
        t.setPadding(18, 11, 18, 11);
        t.setOnClickListener(l);
        return t;
    }
}
