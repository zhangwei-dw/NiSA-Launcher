package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 造控件的小工厂。所有尺寸单位都是"设计像素"——即 1280×720 设计空间里的 px，
 * 由 {@link ScalingRoot} 统一缩放到真实屏幕。
 */
public final class Ui {

    private Ui() {
    }

    /* ---------- 文字 ---------- */

    public static TextView text(Context c, String s, float px, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
        t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 带投影的文字——壁纸上的顶栏与桌面文字用这个保证可读（规范 §4）。 */
    public static TextView shadowText(Context c, String s, float px, int color, boolean bold) {
        TextView t = text(c, s, px, color, bold);
        t.setShadowLayer(Palette.SHADOW_R, Palette.SHADOW_DX, Palette.SHADOW_DY, Palette.SHADOW_COLOR);
        return t;
    }

    public static TextView ellipsize(TextView t, int maxWidthPx) {
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setMaxWidth(maxWidthPx);
        return t;
    }

    /**
     * v1.9.29：只有内容真的变了才 setText。
     * 导航/车况每秒刷新多次，原样 setText 会无条件 requestLayout+invalidate。
     */
    public static void setText(TextView t, CharSequence s) {
        if (t == null) return;
        if (s == null) s = "";
        CharSequence old = t.getText();
        /* P1-11：原为 s.toString().contentEquals(old)，每次调用都复制一份字符串。 */
        if (old == null || !android.text.TextUtils.equals(s, old)) t.setText(s);
    }

    /**
     * 字距：API 19 没有 TextView.setLetterSpacing（API 21 才有），
     * 短标签改用细空格（U+2009）撑开，视觉接近原型的 letter-spacing。
     */
    public static String spaced(String s) {
        if (s == null || s.length() < 2) return s;
        StringBuilder sb = new StringBuilder(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            if (i > 0) sb.append('\u2009');
            sb.append(s.charAt(i));
        }
        return sb.toString();
    }

    /* ---------- 图标 ---------- */

    public static IconView icon(Context c, String path, float sizePx, int color) {
        IconView v = new IconView(c, path, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        v.setColor(color);
        v.setLayoutParams(new ViewGroup.LayoutParams((int) sizePx, (int) sizePx));
        return v;
    }

    public static IconView iconFill(Context c, String path, float sizePx, int color) {
        IconView v = new IconView(c, path, IconPaths.VB, IconPaths.VB, 0f);
        v.setFillMode(true);
        v.setColor(color);
        v.setLayoutParams(new ViewGroup.LayoutParams((int) sizePx, (int) sizePx));
        return v;
    }

    /* ---------- 背景 ---------- */

    /** 圆角玻璃底：卡片 card_bg / 芯片 chip_bg。 */
    public static GradientDrawable glass(float radius, int fill, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(radius);
        d.setColor(fill);
        if (strokeColor != 0) d.setStroke(1, strokeColor);
        return d;
    }

    /** 卡片底（规范 §4）。 */
    public static GradientDrawable card() {
        return glass(Palette.CARD_R, Palette.card(), Palette.cardBd());
    }

    /** 芯片底（规范 §4）。 */
    public static GradientDrawable chip() {
        return glass(Palette.CHIP_R, Palette.CHIP_BG, Palette.CHIP_BD);
    }

    public static GradientDrawable oval(int fill, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        if (strokeColor != 0) d.setStroke(1, strokeColor);
        return d;
    }

    /* ---------- 容器 ---------- */

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static FrameLayout frame(Context c) {
        return new FrameLayout(c);
    }

    /** 卡片容器：自带 card_bg 底 + 内边距。 */
    public static FrameLayout cardBox(Context c, float padH, float padV) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(card());
        f.setPadding((int) padH, (int) padV, (int) padH, (int) padV);
        return f;
    }

    /* ---------- 布局参数 ---------- */

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams lpm(int w, int h, float weight, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(l, t, r, b);
        return p;
    }

    public static FrameLayout.LayoutParams flp(int w, int h) {
        return new FrameLayout.LayoutParams(w, h);
    }

    public static FrameLayout.LayoutParams flpm(int w, int h, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
        p.gravity = gravity;
        p.setMargins(l, t, r, b);
        return p;
    }

    public static FrameLayout.LayoutParams flGravity(int w, int h, int gravity) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
        p.gravity = gravity;
        return p;
    }

    public static void margin(View v, int l, int t, int r, int b) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) p).setMargins(l, t, r, b);
        }
    }

    public static void size(View v, int w, int h) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p == null) {
            p = new ViewGroup.LayoutParams(w, h);
        } else {
            p.width = w;
            p.height = h;
        }
        v.setLayoutParams(p);
    }

    /** 居中用的 weight-1 占位。 */
    public static View spacer(Context c) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return v;
    }

    public static View divider(Context c, int widthPx, int heightPx, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(widthPx, heightPx));
        return v;
    }

    public static int dp(Context c, float dp) {
        return (int) (dp * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /* ---------- 换色（用户自定义颜色用） ---------- */

    /** 玻璃卡片的标记 tag：换卡片底色时靠它找回所有卡片。 */
    public static final int TAG_CARD = "nisa.card".hashCode();

    /**
     * 递归把颜色为 from 的文字改成 to。
     *
     * v5 的文字色是构造期写死的，没有主题对象可查；用户改色时用这个
     * 把"原本是默认色"的文字刷成新色，其它语义色（强调蓝/红/绿）不动。
     */
    public static void retintText(View root, int from, int to) {
        if (root == null || from == to) return;
        if (root instanceof TextView) {
            TextView t = (TextView) root;
            if (t.getCurrentTextColor() == from) t.setTextColor(to);
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                retintText(g.getChildAt(i), from, to);
            }
        }
    }

    /** 递归把打了卡片 tag 的 View 换成新的玻璃底色。 */
    public static void retintCards(View root, int fill, int stroke) {
        if (root == null) return;
        Object tag = root.getTag();
        if (tag instanceof Integer && (Integer) tag == TAG_CARD) {
            root.setBackground(glass(Palette.CARD_R, fill, stroke));
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                retintCards(g.getChildAt(i), fill, stroke);
            }
        }
    }

    /** 造一张打了 tag 的卡片底，方便后续换色。 */
    public static GradientDrawable cardTagged(View v) {
        v.setTag(TAG_CARD);
        return card();
    }
}
