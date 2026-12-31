package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.animation.Animation;
import android.view.animation.ScaleAnimation;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.dash.DashTokens;

/**
 * 卡片主页 / 信息页的四应用快捷面板（v1.0.2 规范第 1 项）。
 *
 * <p>从卡片主页左/右两侧上滑唤出（手势在 HomeActivity.dispatchTouchEvent 里），
 * 面板以 2×2 显示在触发侧。四个应用独立保存（Prefs.quickApps），与常用应用无关：
 * <ul>
 *   <li>点应用 = 启动；长按 = 弹出更换面板（从全部应用里选一个）；</li>
 *   <li>点面板外任意区域 = 收起（scrim 消费掉那次点击，不会传给底下的按钮）；</li>
 *   <li>挂在 stage 根层，收起/切页时由 Activity 调 dismiss()。</li>
 * </ul>
 *
 * <p>scrim 必须 setClickable(true)：不消费 DOWN 的话，收起那一下会穿透到
 * 出行卡/应用卡的按钮上（规范里"收起时不触发底下的按钮"就是靠它成立）。
 *
 * <p>2.0.0 换皮（§5.9）：配色 / 圆角 / 字阶改走 {@link DashTokens}（夜 / 昼两套极性）——
 * 面板底 = cardBg(卡片 24)、每格内块 = innerBg(内块 18)、标题 15 / 格名 15 / 提示 11。
 * 本面板在三套旧主页与驾驶舱主页（homePage 3）下都会唤出，所以极性一律取
 * {@code DashTokens.night()}（与壁纸同一判据），不读旧 {@code Palette} 的恒暗色。
 * 只换样式：Listener、点击 / 长按、show / dismiss / openPick / rebuild 行为一行未动，
 * 几何常量（EDGE / BOTTOM / TILE / GAP 与 show() 的宽度算式）也不动。
 */
public class QuickPanel extends FrameLayout implements AppRepo.Listener {

    /** 与 Activity 的对接：点应用启动、长按换应用。 */
    public interface Listener {
        void onQuickApp(String pkg, String label);
        void onQuickPick(int slot);
    }

    /** 面板边缘离屏幕边距（设计坐标 1280×720）。 */
    private static final int EDGE = 26;
    /** 面板底边离卡片底的距离，盖在导航区下半。 */
    private static final int BOTTOM = 230;
    /** 单格尺寸（2×2）。 */
    private static final int TILE = 148;
    private static final int GAP = 14;

    private final AppRepo repo;
    private final Prefs prefs;
    private final LinearLayout grid;
    private final TextView title;
    /** 面板容器（scrim 之上的玻璃卡）。存成字段是为了每次 show() 能按当前极性重刷底色。 */
    private LinearLayout panelBox;

    private Listener listener;
    /** 更换面板打开时记录的槽位，-1 = 未打开。 */
    private int pickingSlot = -1;
    private FrameLayout pickOverlay;

    public QuickPanel(Context c, AppRepo repo, Prefs prefs) {
        super(c);
        this.repo = repo;
        this.prefs = prefs;

        /* 全屏 scrim：可见时消费面板外的一切点击 = 点哪都是收起 */
        setBackgroundColor(0x6605070A);
        setClickable(true);
        setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismiss();
            }
        });

        LinearLayout box = Ui.col(c);
        box.setTag("panelBox");
        box.setGravity(Gravity.CENTER);
        box.setPadding(18, 14, 18, 12);
        panelBox = box;

        title = Ui.text(c, "快捷应用", DashTokens.T_BODY, DashTokens.tx2(), true);
        title.setGravity(Gravity.CENTER);
        box.addView(title, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        paintTheme();

        grid = Ui.col(c);
        box.addView(grid, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        addView(box, Ui.flpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, 0));
        setVisibility(GONE);
        repo.addListener(this);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /**
     * 2.0.0 换皮：面板卡底 = cardBg（卡片圆角 24，tile + 1px line）、标题色 = tx2()。
     *
     * <p>面板是常驻单例、颜色又是构造期固化进 GradientDrawable 的，所以每次 show() 都按
     * 当前极性重刷一次（换昼夜后唤出不会停在旧极性）。只重刷底色，不动任何布局 / 业务。
     */
    private void paintTheme() {
        if (panelBox != null) panelBox.setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        if (title != null) title.setTextColor(DashTokens.tx2());
    }

    /**
     * 在触发侧显示面板。side = 1 左边缘上滑 / 2 右边缘上滑，
     * 仅用于把面板贴到对应侧（规范：显示在触发侧）。
     */
    public void show(int side) {
        pickingSlot = -1;
        dismissPickOverlay();
        Ui.setText(title, "快捷应用");
        paintTheme();
        rebuild();
        /* box = 内容容器（scrim 是 QuickPanel 自身背景）。
         * 用 findViewWithTag 定位：选择器 overlay 打开时它是 child 1，平时是 child 0。 */
        View box = findViewWithTag("panelBox");
        if (box instanceof LinearLayout) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
            lp.gravity = Gravity.BOTTOM | (side == 1 ? Gravity.START : Gravity.END);
            lp.leftMargin = side == 1 ? EDGE : 0;
            lp.rightMargin = side == 2 ? EDGE : 0;
            lp.bottomMargin = BOTTOM;
            lp.width = TILE * 2 + GAP + 36;
            box.setLayoutParams(lp);

            /* 从触发侧横向长出：pivot 贴屏幕边缘、底边贴底 */
            box.setPivotX(side == 1 ? 0f : lp.width);
            box.setPivotY(box.getHeight() > 0 ? box.getHeight() : 1f);
            ScaleAnimation sa = new ScaleAnimation(
                    0.72f, 1f, 0.82f, 1f,
                    Animation.RELATIVE_TO_SELF, side == 1 ? 0f : 1f,
                    Animation.RELATIVE_TO_SELF, 1f);
            sa.setDuration(150);
            box.startAnimation(sa);
        }
        setVisibility(VISIBLE);
        bringToFront();
    }

    public void dismiss() {
        setVisibility(GONE);
    }

    public boolean isShowing() {
        return getVisibility() == VISIBLE;
    }

    @Override
    public void onAppsChanged() {
        /* 面板开着时应用列表/图标变了（装/卸载、图标异步加载完）就重刷一格 */
        if (isShowing()) rebuild();
        else if (pickOverlay != null) buildPickList();
    }

    /* ---------- 2×2 主面板 ---------- */

    private void rebuild() {
        grid.removeAllViews();
        Context c = getContext();
        ArrayList<String> quick = prefs != null ? prefs.getQuickApps() : new ArrayList<String>();
        for (int row = 0; row < 2; row++) {
            LinearLayout r = Ui.row(c);
            for (int colIdx = 0; colIdx < 2; colIdx++) {
                int slot = row * 2 + colIdx;
                String pkg = slot < quick.size() ? quick.get(slot) : "";
                r.addView(tile(c, slot, pkg),
                        Ui.lpm(TILE, TILE, 0, 0, colIdx == 0 ? 0 : GAP, 0, 0));
            }
            LinearLayout.LayoutParams lp = Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, row == 0 ? 0 : GAP, 0, 0);
            grid.addView(r, lp);
        }
    }

    private View tile(Context c, final int slot, String pkg) {
        FrameLayout cell = Ui.frame(c);
        cell.setTag(Ui.TAG_CARD);
        cell.setBackground(DashTokens.innerBg(DashTokens.R_INNER));

        AppRepo.Entry e = findByPkg(pkg);
        if (e == null) {
            /* 空槽：虚位提示"长按设置" */
            TextView empty = Ui.text(c, "+", 34, DashTokens.tx3(), false);
            empty.setGravity(Gravity.CENTER);
            cell.addView(empty, Ui.flGravity(LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT, Gravity.CENTER));
            TextView hint = Ui.text(c, "长按设置", DashTokens.T_MICRO, DashTokens.tx3(), false);
            hint.setGravity(Gravity.CENTER);
            cell.addView(hint, Ui.flpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                    0, 0, 0, 10));
        } else {
            LinearLayout col = Ui.col(c);
            col.setGravity(Gravity.CENTER);
            cell.addView(col, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            FrameLayout iconWrap = Ui.frame(c);
            iconWrap.setBackground(DashTokens.innerBg(DashTokens.R_INNER));
            Drawable d = repo.iconOf(e);
            if (d != null) {
                ImageView iv = new ImageView(c);
                iv.setImageDrawable(d);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconWrap.addView(iv, Ui.flGravity(52, 52, Gravity.CENTER));
            } else {
                IconView iv = Ui.icon(c,
                        e.iconPath != null ? e.iconPath : IconPaths.GRID, 40, DashTokens.tx());
                iconWrap.addView(iv, Ui.flGravity(52, 52, Gravity.CENTER));
            }
            col.addView(iconWrap, Ui.lp(64, 64));

            TextView n = Ui.text(c, e.label, DashTokens.T_BODY, DashTokens.tx(), true);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            n.setGravity(Gravity.CENTER);
            n.setPadding(4, 6, 4, 0);
            col.addView(n, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        }

        cell.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                AppRepo.Entry entry = findByPkg(slotPkg(slot));
                if (listener == null) return;
                if (entry != null) {
                    listener.onQuickApp(entry.pkg, entry.label);
                    dismiss();
                } else {
                    /* 空槽点击 = 直接进更换 */
                    listener.onQuickPick(slot);
                }
            }
        });
        cell.setOnLongClickListener(new OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (listener != null) listener.onQuickPick(slot);
                return true;
            }
        });
        return cell;
    }

    private String slotPkg(int slot) {
        ArrayList<String> quick = prefs != null ? prefs.getQuickApps() : new ArrayList<String>();
        return slot < quick.size() ? quick.get(slot) : "";
    }

    private AppRepo.Entry findByPkg(String pkg) {
        if (pkg == null || pkg.length() == 0) return null;
        for (AppRepo.Entry e : repo.apps()) {
            if (pkg.equals(e.pkg)) return e;
        }
        return null;
    }

    /* ---------- 更换面板（选择器） ---------- */

    /** 由 Activity 打开更换面板（规范第 1 项"长按更换"）。 */
    public void openPick(int slot) {
        pickingSlot = slot;
        Ui.setText(title, "更换 · 第 " + (slot + 1) + " 格");
        dismissPickOverlay();
        Context c = getContext();

        FrameLayout overlay = Ui.frame(c);
        overlay.setBackgroundColor(0xF205070A);
        overlay.setClickable(true);

        LinearLayout wrap = Ui.col(c);
        wrap.setPadding(48, 40, 48, 32);

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "选择应用（第 " + (slot + 1) + " 格）", 18, Palette.TX, true));
        head.addView(Ui.spacer(c));
        TextView close = Ui.text(c, "取消", 14, Palette.TX, true);
        close.setBackground(Ui.glass(14f, 0x22FFFFFF, 0x33FFFFFF));
        close.setPadding(18, 8, 18, 8);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                closePick();
            }
        });
        head.addView(close);
        wrap.addView(head, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 14, 0));

        LinearLayout list = Ui.col(c);
        list.setTag("pickList");
        buildPickListInto(list);
        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(list, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 0, 0, 0));

        overlay.addView(wrap, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(overlay, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        overlay.bringToFront();
        pickOverlay = overlay;
    }

    private void buildPickListInto(LinearLayout list) {
        list.removeAllViews();
        Context c = getContext();

        /* v1.0.2 补：用户可在选择器里**删除**该格已设的应用（原版只能替换不能清空）。
         * 用户反馈：原清空行太矮太小不醒目、文字靠左。现在做成与下方应用行同高的
         * 大按钮——图标+文字整体居中（gravity CENTER），行高对齐应用行（40 图标槽+20 内边距）。 */
        String curPkg = slotPkg(pickingSlot);
        if (curPkg != null && curPkg.length() > 0) {
            LinearLayout rm = Ui.row(c);
            rm.setGravity(Gravity.CENTER);
            rm.setPadding(14, 0, 14, 0);
            rm.setBackground(Ui.glass(DashTokens.R_CHIP, 0x2EB3261E, 0x66B3261E));

            LinearLayout inner = Ui.row(c);
            inner.setGravity(Gravity.CENTER_VERTICAL);
            inner.addView(Ui.icon(c, IconPaths.TRASH, 26, 0xFFFF9A90), Ui.lp(28, 28));
            TextView rmTxt = Ui.text(c, "清空第 " + (pickingSlot + 1) + " 格（删除快捷应用）",
                    16, 0xFFFF9A90, true);
            inner.addView(rmTxt, Ui.lpm(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));
            rm.addView(inner, Ui.lpm(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 0));

            rm.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (prefs != null) {
                        ArrayList<String> quick = prefs.getQuickApps();
                        while (quick.size() < 4) quick.add("");
                        quick.set(pickingSlot, "");
                        prefs.setQuickApps(quick);
                    }
                    closePick();
                    rebuild();
                }
            });
            /* 固定 60 设计px 行高 = 与应用行（图标 40 + 上下 padding 20）同高，
             * 不再依赖 setMinimumHeight 在 WRAP_CONTENT 行上的不可靠表现。 */
            list.addView(rm, Ui.lpm(LayoutParams.MATCH_PARENT, 60, 0, 0, 0, 14, 10));
        }

        List<AppRepo.Entry> all = repo.apps();
        if (all.isEmpty()) {
            TextView empty = Ui.text(c, "没有可选的应用", 14, Palette.TX, false);
            empty.setAlpha(0.5f);
            list.addView(empty, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 24, 0, 0));
            return;
        }
        for (int i = 0; i < all.size(); i++) {
            final AppRepo.Entry e = all.get(i);
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(14, 10, 14, 10);
            row.setBackground(Ui.glass(DashTokens.R_CHIP, 0x14FFFFFF, 0x22FFFFFF));

            FrameLayout iconWrap = Ui.frame(c);
            Drawable d = repo.iconOf(e);
            if (d != null) {
                ImageView iv = new ImageView(c);
                iv.setImageDrawable(d);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconWrap.addView(iv, Ui.flGravity(36, 36, Gravity.CENTER));
            } else {
                IconView iv = Ui.icon(c,
                        e.iconPath != null ? e.iconPath : IconPaths.GRID, 26, Palette.TX);
                iconWrap.addView(iv, Ui.flGravity(36, 36, Gravity.CENTER));
            }
            row.addView(iconWrap, Ui.lp(40, 40));

            TextView n = Ui.text(c, e.label, 15, Palette.TX, true);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(n, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 12, 0, 0, 0));

            if (e.pkg.equals(slotPkg(pickingSlot))) {
                row.addView(Ui.icon(c, IconPaths.CHECK, 18, 0xFF2E6BF0), Ui.lp(20, 20));
            }

            row.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (prefs != null) {
                        ArrayList<String> quick = prefs.getQuickApps();
                        while (quick.size() < 4) quick.add("");
                        quick.set(pickingSlot, e.pkg);
                        prefs.setQuickApps(quick);
                    }
                    closePick();
                    rebuild();
                }
            });
            list.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 10));
        }
    }

    /** 应用列表刷新时同步选择器内容（装/卸载、图标加载完）。 */
    private void buildPickList() {
        if (!(pickOverlay instanceof FrameLayout)) return;
        LinearLayout list = ((FrameLayout) pickOverlay)
                .findViewWithTag("pickList") instanceof LinearLayout
                ? (LinearLayout) ((FrameLayout) pickOverlay).findViewWithTag("pickList")
                : null;
        if (list != null) buildPickListInto(list);
    }

    private void closePick() {
        pickingSlot = -1;
        Ui.setText(title, "快捷应用");
        dismissPickOverlay();
        rebuild();
    }

    private void dismissPickOverlay() {
        if (pickOverlay == null) return;
        removeView(pickOverlay);
        pickOverlay = null;
    }

    private static class ScrollView extends android.widget.ScrollView {
        ScrollView(Context c) {
            super(c);
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
        }
    }
}
