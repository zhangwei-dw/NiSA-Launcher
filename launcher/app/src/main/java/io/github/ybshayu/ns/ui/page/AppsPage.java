package io.github.ybshayu.ns.ui.page;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.dash.DashTokens;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 应用抽屉（规范 §9/§12）。
 *
 * - 应用清单来自 PackageManager 动态查询（装了什么显示什么），规范 §12 的 17 个只决定排序与图标语义
 * - 安装/卸载/更新广播实时同步列表
 * - 点按打开；**长按弹出操作菜单**（设为常用 / 禁用 APK / 卸载；已禁用的应用点一下即可启用）
 * - 顶部搜索框真过滤
 *
 * <p>2.0.0 换皮（§5.9）：卡片圆角 / 玻璃底 / 字阶改走 {@link DashTokens}（夜 / 昼两套极性）——
 * 卡片 24、内块 18、芯片 14；卡名 15 / 副标 11；底 = tile() + line()。**只换样式**：
 * 排序、隐藏、长按禁用 / 启用、搜索、场景助手内置瓦片与覆盖层等业务分支一行未动。
 *
 * <p>浮层（长按菜单 / 已隐藏 / 场景助手）仍是深色遮罩 + {@code Palette} 浅字（与 SettingsPage
 * 同一口径）：它们是压暗全屏的模态，不是昼夜翻转的卡片面。
 */
public class AppsPage extends Page implements AppRepo.Listener {

    public interface Listener {
        void onApp(String pkg, String label);
        /** 常用应用改了，首页应用卡要重排。 */
        void onFavChanged();
    }

    private static final int COLS = 6;

    private final LinearLayout grid;
    private final AppRepo repo;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Listener listener;
    private View uninstallOverlay;
    private Runnable uninstallAutoHide;
    private String filter = "";

    /* v1.0.2 第 2 项：应用分类。0 全部 / 1 用户应用 / 2 系统应用，默认全部。
     * 判定走 AppRepo.Entry.system（PackageManager 的 FLAG_SYSTEM），系统预装
     * 应用商店更新过后 flag 仍是 system，天然满足"更新过仍归系统应用"。 */
    private int category = 0;

    /* v2.5.2：视口底边渐隐（还有内容就显示，滚到底淡出）。 */
    private ScrollView svScroll;
    private View svFade;

    /* ---------- P3-16 排序 / 隐藏 ---------- */
    /** 编辑（排序）模式：点图标是换位而不是启动，长按也不再卸载。 */
    private boolean arrangeMode;
    /** 编辑模式下已选中的第一个应用（等第二下换位）。 */
    private String selectedPkg;
    /** 编辑模式顶部的操作条。 */
    private LinearLayout arrangeBar;
    private TextView arrangeHint;
    /** 右下角「编辑」入口（编辑模式下文字变「完成」）。 */
    private TextView arrangeFab;
    /** 「已隐藏」全屏浮层。 */
    private View hiddenOverlay;
    /** 2.0.0：内置「场景助手」入口打开后压在这里的浮层（§5.9 方案①：入口从设置挪到应用抽屉）。 */
    private View scenarioOverlay;
    /**
     * 上次绘制用的昼夜极性（{@link DashTokens#night()}）。
     *
     * <p>换皮后页面颜色是构造期写死的（令牌是函数式配色，取一次就固化进 GradientDrawable），
     * 而内页实例是缓存复用的：车灯 / 壁纸模式翻夜昼后回到本页会停在旧极性。所以回页时对一次
     * 极性，变了就按新令牌整页重画（见 {@link #refreshPolarity()}）。
     */
    private Boolean paintedNight;

    /** 视口底边渐隐：还有内容可滚就显示，滚到底就淡出。 */
    private void updateFade() {
        if (svScroll == null || svFade == null) return;
        View child = svScroll.getChildAt(0);
        if (child == null || child.getHeight() <= 0) return;   // 还没量到，保持原状
        int remain = child.getBottom() - svScroll.getHeight() - svScroll.getScrollY();
        svFade.setAlpha(remain > 8 ? 1f : 0f);
    }

    public AppsPage(Context c, AppRepo repo, Prefs prefs) {
        super(c, "应用", "点按打开 · 长按禁用/卸载");
        this.repo = repo;
        this.prefs = prefs;

        /* v2.4.4：搜索框整块去掉（用户要求），应用页只保留网格。 */

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        grid = Ui.col(c);
        /* v2.5.2：网格底部留呼吸位 —— 滚到底时最后一行不会贴着 Dock。
         * P3-16：从 18 加到 60，给右下角「编辑」胶囊（高 52、离底 96）让位。
         * 原来 18 时滚到底，最后一行会被胶囊压住一半（实测截图确认过）。 */
        grid.setPadding(0, 0, 0, 60);
        sv.addView(grid, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        svScroll = sv;

        /* v2.5.2：视口底边加一层渐隐。原来最后一排卡片会被视口硬切一半、又紧贴 Dock，
         * 看着像"被 Dock 压坏了"。现在切成"往下渐隐"，读起来是"下面还有"，滚到底则自动消失。 */
        FrameLayout svBox = Ui.frame(c);
        svBox.addView(sv, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        svFade = new View(c);
        svFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x0005070A, 0x6605070A, 0xE605070A}));
        svFade.setClickable(false);
        svFade.setFocusable(false);
        svBox.addView(svFade, Ui.flpm(LayoutParams.MATCH_PARENT, 56, Gravity.BOTTOM, 0, 0, 0, 0));
        sv.getViewTreeObserver().addOnScrollChangedListener(
                new ViewTreeObserver.OnScrollChangedListener() {
                    public void onScrollChanged() {
                        updateFade();
                    }
                });
        /* 布局完成后再算一次：构造里 post 的那次可能早于第一次测量，remain 会被算成负数。 */
        sv.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    public void onGlobalLayout() {
                        updateFade();
                    }
                });
        sv.post(new Runnable() {
            public void run() {
                updateFade();
            }
        });
        body.addView(svBox, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        repo.addListener(this);
        buildGrid();
        buildArrangeBar();
        buildArrangeFab();
        buildCategoryRow();
        paintedNight = Boolean.valueOf(DashTokens.night());
    }

    /* ---------- 2.0.0 换皮：昼夜极性对齐（只重画，不动业务） ---------- */

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && grid != null) refreshPolarity();
    }

    /**
     * 回页时对一次极性：{@link DashTokens#night()} 与上次绘制不同 → 按新令牌整页重画
     * （芯片底色 / 编辑胶囊 / 网格卡片）。极性没变则直接返回，不重建任何 View。
     */
    private void refreshPolarity() {
        boolean night = DashTokens.night();
        if (paintedNight != null && paintedNight.booleanValue() == night) return;
        paintedNight = Boolean.valueOf(night);
        paintCategoryChips();
        updateArrangeFab();
        buildGrid();
    }

    /* ---------- v1.0.2 第 2 项：分类行（全部/用户应用/系统应用） ---------- */

    private void buildCategoryRow() {
        Context c = getContext();
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = {"全部", "用户应用", "系统应用"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView chip = Ui.text(c, names[i], DashTokens.T_SUB, DashTokens.tx(), true);
            chip.setTag("cat" + i);
            chip.setPadding(20, 9, 20, 9);
            chip.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (category == idx) return;
                    category = idx;
                    paintCategoryChips();
                    buildGrid();
                }
            });
            row.addView(chip, Ui.lpm(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT, 0, i == 0 ? 0 : 10, 0, 0, 0));
        }
        row.addView(Ui.spacer(c));
        body.addView(row, 0, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 8, 0));
        paintCategoryChips();
    }

    /** 选中芯片高亮（2.0.0 换皮：芯片圆角 14；选中 acc 实底 + 白字，未选 tile 底 + line 描边）。 */
    private void paintCategoryChips() {
        for (int i = 0; i < 3; i++) {
            View v = findViewWithTag("cat" + i);
            if (v == null) continue;
            boolean on = category == i;
            /* 芯片直接压在页面深色遮罩上，所以用 tile()（昼 = 白玻璃）而不是 tile2()，
             * 否则白昼极性下是"深字压深底"。 */
            v.setBackground(Ui.glass(DashTokens.R_CHIP,
                    on ? DashTokens.acc() : DashTokens.tile(),
                    on ? DashTokens.acc() : DashTokens.line()));
            if (v instanceof TextView) {
                ((TextView) v).setTextColor(on ? 0xFFFFFFFF : DashTokens.tx2());
            }
        }
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /**
     * 页面离开时收起浮层（防误长按跨页残留）。
     *
     * <p>2.0.0：从设置页挪过来的「场景助手」入口也开在这里，一起收（HomeActivity 切页时会调本方法）。
     */
    public void dismissUninstallOverlay() {
        dismissUninstallOnly();
        closeScenarioOverlay();
    }

    /** 只收卸载确认浮层（网格刷新时用，不要连带关掉正在看的场景助手）。 */
    private void dismissUninstallOnly() {
        if (uninstallAutoHide != null) {
            main.removeCallbacks(uninstallAutoHide);
            uninstallAutoHide = null;
        }
        if (uninstallOverlay != null) {
            ViewGroup p = (ViewGroup) uninstallOverlay.getParent();
            if (p != null) p.removeView(uninstallOverlay);
            uninstallOverlay = null;
        }
    }

    /* ---------- 2.0.0：内置「场景助手」入口（§5.9 默认方案①） ----------
     * 设置页按 §5.10 删掉入口后，ScenarioPage 与 6 个场景开关的 Prefs 值照旧生效，
     * 只是司机没地方改了。这里在应用抽屉里给一个内置瓦片（不是应用包，不参与排序 / 隐藏 /
     * 长按卸载；编辑模式下不显示，免得跟换位逻辑打架）。
     * 点开把 ScenarioPage 压在本页上面 + 一个「‹ 返回应用列表」胶囊，返回路径清晰。 */

    private View scenarioItem(Context c) {
        FrameLayout tile = Ui.frame(c);
        tile.setTag(Ui.TAG_CARD);
        tile.setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        tile.setPadding(8, 16, 8, 16);

        LinearLayout col = Ui.col(c);
        col.setGravity(Gravity.CENTER);
        tile.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout iconWrap = Ui.frame(c);
        iconWrap.setBackground(DashTokens.innerBg(DashTokens.R_INNER));
        IconView iv = Ui.icon(c, IconPaths.FLAG2, 34, DashTokens.tx());
        iconWrap.addView(iv, Ui.flGravity(34, 34, Gravity.CENTER));
        col.addView(iconWrap, Ui.lp(50, 50));

        TextView n = Ui.text(c, "场景助手", DashTokens.T_BODY, DashTokens.tx(), true);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setGravity(Gravity.CENTER);
        col.addView(n, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

        TextView d = Ui.text(c, "上车欢迎 · 下班回家…", DashTokens.T_MICRO, DashTokens.tx3(), false);
        d.setGravity(Gravity.CENTER);
        d.setSingleLine(true);
        d.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(d, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 3, 0, 0));

        tile.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                openScenarioOverlay();
            }
        });
        return tile;
    }

    /** 打开内置「场景助手」（ScenarioPage 原样复用，只加一层返回胶囊）。 */
    private void openScenarioOverlay() {
        if (scenarioOverlay != null) return;
        Context c = getContext();
        FrameLayout box = Ui.frame(c);
        box.setBackgroundColor(0xF705070A);   // 盖住下面的应用网格，避免两页文字叠在一起
        box.setClickable(true);

        ScenarioPage sp = new ScenarioPage(c);
        if (prefs != null) sp.bind(prefs);
        box.addView(sp, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        TextView back = Ui.text(c, "‹ 返回应用列表", 14, Palette.TX, false);
        back.setBackground(Ui.glass(DashTokens.R_CHIP, 0x260C0F14, 0x33FFFFFF));
        back.setPadding(16, 8, 16, 8);
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                closeScenarioOverlay();
            }
        });
        box.addView(back, Ui.flpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START, 30, 76, 0, 0));

        addView(box, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        box.bringToFront();
        scenarioOverlay = box;
    }

    private void closeScenarioOverlay() {
        if (scenarioOverlay == null) return;
        ViewGroup p = (ViewGroup) scenarioOverlay.getParent();
        if (p != null) p.removeView(scenarioOverlay);
        scenarioOverlay = null;
    }

    @Override
    public void onAppsChanged() {
        buildGrid();
    }

    /* ---------- 网格 ---------- */

    private void buildGrid() {
        dismissUninstallOnly();   // 任何刷新都清掉卸载浮层（不连带关掉正在看的场景助手）
        grid.removeAllViews();
        Context c = getContext();

        List<AppRepo.Entry> all = repo.allWithDisabled();
        int disabledCnt = 0;
        for (AppRepo.Entry e : all) if (!e.enabled) disabledCnt++;
        /* P3-16：先滤掉隐藏的，再按用户保存的顺序排。 */
        List<String> hidden = prefs != null ? prefs.getHiddenApps() : new ArrayList<String>();
        List<AppRepo.Entry> visible = new ArrayList<AppRepo.Entry>();
        for (AppRepo.Entry e : all) {
            if (hidden.contains(e.pkg)) continue;
            /* v1.0.2 第 2 项：分类过滤（沿用隐藏/排序/常用设置——都作用在它前面）。 */
            if (category == 1 && e.system) continue;
            if (category == 2 && !e.system) continue;
            visible.add(e);
        }
        sortByOrder(visible, prefs != null ? prefs.getAppOrder() : null);

        List<AppRepo.Entry> shown = new ArrayList<AppRepo.Entry>();
        String f = filter.toLowerCase();
        for (AppRepo.Entry e : visible) {
            if (f.length() == 0
                    || e.label.toLowerCase().contains(f)
                    || e.pkg.toLowerCase().contains(f)) {
                shown.add(e);
            }
        }

        /* v1.0.2 第 2 项：副标带上当前分类（隐藏数对"全部"才有意义，分类下省略）。 */
        StringBuilder chipSb = new StringBuilder();
        if (category == 0 && hidden.size() > 0) {
            chipSb.append("共 ").append(visible.size()).append(" 个应用 · 已隐藏 ").append(hidden.size()).append(" 个");
        } else {
            chipSb.append(category == 1 ? "用户应用 " : category == 2 ? "系统应用 " : "")
                    .append("共 ").append(visible.size()).append(" 个 · 点按打开 · 长按禁用/卸载");
        }
        if (disabledCnt > 0) chipSb.append(" · 已禁用 ").append(disabledCnt);
        setChip(chipSb.toString());
        updateArrangeBar();
        /* 2.0.0：应用抽屉里追一个内置「场景助手」瓦片（§5.9 方案①）。它不是一个应用包：
         * 编辑（排序）模式下不显示、不参与排序 / 隐藏 / 长按卸载；搜索或系统应用分类下也不出现。 */
        boolean showScenario = !arrangeMode && f.length() == 0 && category != 2;
        if (shown.isEmpty() && !showScenario) {
            String msg;
            if (filter.length() > 0) {
                msg = "没有匹配的应用";
            } else if (category == 1) {
                msg = "没有用户应用";
            } else if (category == 2) {
                msg = "没有系统应用";
            } else if (hidden.size() > 0) {
                msg = "应用都被隐藏了 · 点右下角「编辑」，再用顶部「已隐藏」恢复";
            } else {
                msg = "没有找到可启动的应用";
            }
            /* 空态文字直接压在页面深色遮罩上 → 用 onWp2()（恒浅色）而不是 tx()：
             * 白昼极性下 tx() 是深字，压深底会看不见。 */
            TextView empty = Ui.text(c, msg, DashTokens.T_BODY, DashTokens.onWp2(), false);
            empty.setGravity(Gravity.CENTER);
            grid.addView(empty, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, 60, 0, 0));
            return;
        }

        int total = shown.size() + (showScenario ? 1 : 0);
        for (int i = 0; i < total; i += COLS) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < COLS; j++) {
                int idx = i + j;
                if (idx < shown.size()) {
                    row.addView(item(c, shown.get(idx)),
                            Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, j == 0 ? 0 : 14, 0, 0, 0));
                } else if (showScenario && idx == shown.size()) {
                    row.addView(scenarioItem(c),
                            Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, j == 0 ? 0 : 14, 0, 0, 0));
                } else {
                    row.addView(Ui.spacer(c), Ui.lpm(0, 1, 1f, j == 0 ? 0 : 14, 0, 0, 0));
                }
            }
            grid.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, i == 0 ? 0 : 14, 0, 0));
        }
    }

    private View item(Context c, final AppRepo.Entry e) {
        FrameLayout tile = Ui.frame(c);
        tile.setTag(Ui.TAG_CARD);
        /* 编辑模式：全部加浅描边表示"可操作"；已选中的那个换蓝色实描边。
         * 2.0.0 换皮：底 / 描边一律走 DashTokens（夜 tile+line，昼 白玻璃 + 深描边）。 */
        boolean sel = arrangeMode && e.pkg.equals(selectedPkg);
        int fill;
        int stroke;
        if (!e.enabled) {
            /* 已禁用：卡片压到半透（还是卡形，不至于融进底色），描边走琥珀警示色。 */
            fill = DashTokens.alpha(DashTokens.tile(), 0x80);
            stroke = DashTokens.alpha(DashTokens.amb(), 0x99);
        } else if (sel) {
            fill = DashTokens.accSoft();
            stroke = DashTokens.acc();
        } else if (arrangeMode) {
            fill = DashTokens.tile();
            stroke = DashTokens.alpha(DashTokens.acc(), 0x80);
        } else {
            fill = DashTokens.tile();
            stroke = DashTokens.line();
        }
        tile.setBackground(Ui.glass(DashTokens.R_CARD, fill, stroke));
        tile.setPadding(8, 16, 8, 16);

        LinearLayout col = Ui.col(c);
        col.setGravity(Gravity.CENTER);
        tile.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 图标：系统图标优先，没有则用规范 §12 的线条图标 */
        FrameLayout iconWrap = Ui.frame(c);
        iconWrap.setBackground(DashTokens.innerBg(DashTokens.R_INNER));
        Drawable sysIcon = repo.iconOf(e);   // 未命中先返回 null，后台加载完会重刷
        if (sysIcon != null) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(sysIcon);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconWrap.addView(iv, Ui.flpm(34, 34, Gravity.CENTER, 0, 0, 0, 0));
        } else {
            IconView iv = Ui.icon(c, e.iconPath != null ? e.iconPath : IconPaths.GRID,
                    34, DashTokens.tx());
            iconWrap.addView(iv, Ui.flGravity(34, 34, Gravity.CENTER));
        }
        if (!e.enabled) iconWrap.setAlpha(0.38f);
        col.addView(iconWrap, Ui.lp(50, 50));

        TextView n = Ui.text(c, e.label, DashTokens.T_BODY,
                e.enabled ? DashTokens.tx() : DashTokens.tx3(), true);
        if (!e.enabled) n.setAlpha(0.5f);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setGravity(Gravity.CENTER);
        col.addView(n, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

        TextView d = Ui.text(c, !e.enabled ? "已禁用 · 点击启用"
                        : (e.desc != null && e.desc.length() > 0 ? e.desc : shortPkg(e.pkg)),
                DashTokens.T_MICRO, e.enabled ? DashTokens.tx3() : DashTokens.amb(), !e.enabled);
        if (!e.enabled) d.setAlpha(0.9f);
        d.setGravity(Gravity.CENTER);
        d.setSingleLine(true);
        d.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(d, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 3, 0, 0));

        /* 编辑模式：右上角红色 × 直接隐藏。它是子 View，自己消费点击，不会触发换位。 */
        if (arrangeMode) {
            TextView x = Ui.text(c, "×", 15, 0xFFFFFFFF, true);
            x.setGravity(Gravity.CENTER);
            x.setBackground(Ui.oval(DashTokens.red(), DashTokens.alpha(DashTokens.tx(), 0x22)));
            x.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    hideApp(e.pkg);
                }
            });
            tile.addView(x, Ui.flpm(24, 24, Gravity.END | Gravity.TOP, 0, 0, 0, 0));
        }

        tile.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (arrangeMode) {
                    onTileClick(e.pkg);
                    return;
                }
                if (!e.enabled) {
                    performToggleDisabled(e, false);
                    return;
                }
                if (listener != null) listener.onApp(e.pkg, e.label);
            }
        });
        tile.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (arrangeMode) return true;   // 编辑模式不弹卸载，避免误删
                showUninstallOverlay(e);
                return true;
            }
        });
        return tile;
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) return "";
        int i = pkg.lastIndexOf('.');
        return i >= 0 && i + 1 < pkg.length() ? pkg.substring(i + 1) : pkg;
    }

    /* ---------- 长按浮层（内嵌 View，不用 PopupWindow —— 车机 ROM 上会渲染成黑块） ---------- */

    private void showUninstallOverlay(final AppRepo.Entry e) {
        dismissUninstallOverlay();
        Context c = getContext();

        final FrameLayout scrim = new FrameLayout(c);
        scrim.setBackgroundColor(0x99000000);
        scrim.setClickable(true);   // 吞掉点击，防误启动底下的应用

        LinearLayout bar = Ui.row(c);
        bar.setGravity(Gravity.CENTER);

        /* 「设为常用」——落到首页应用卡排序 */
        final boolean fav = prefs != null && prefs.isFav(e.pkg);
        LinearLayout favBtn = menuBtn(c, fav ? IconPaths.CHECK : IconPaths.PIN,
                fav ? "取消常用" : "设为常用", fav ? 0xE52E6BF0 : 0xE53A4450, 0xFFFFFFFF);
        favBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissUninstallOverlay();
                if (prefs == null) return;
                boolean nowFav = prefs.toggleFav(e.pkg);
                if (host != null) {
                    host.toast(nowFav ? e.label + " 已设为常用" : e.label + " 已取消常用");
                }
                if (listener != null) listener.onFavChanged();
            }
        });
        if (e.enabled) {
            bar.addView(favBtn, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));

            /* v1.1.7：「禁用」APK（系统级 pm disable，停用后不在桌面启动；可在应用列表恢复） */
            LinearLayout disBtn = menuBtn(c, IconPaths.DISABLE, "禁用", 0xE5B45309, 0xFFFFFFFF);
            disBtn.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    dismissUninstallOverlay();
                    performToggleDisabled(e, true);
                }
            });
            bar.addView(disBtn, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));
        } else {
            /* 已禁用的应用：提供「启用」 */
            LinearLayout enBtn = menuBtn(c, IconPaths.ENABLE, "启用应用", 0xE516A34A, 0xFFFFFFFF);
            enBtn.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    dismissUninstallOverlay();
                    performToggleDisabled(e, false);
                }
            });
            bar.addView(enBtn, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));
        }

        /* 「卸载」 */
        LinearLayout delBtn = menuBtn(c, IconPaths.TRASH, "卸载", 0xE5B3261E, 0xFFFFFFFF);
        delBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissUninstallOverlay();
                performUninstall(e);
            }
        });
        bar.addView(delBtn);

        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissUninstallOverlay();
            }
        });

        scrim.addView(bar, Ui.flGravity(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        // 浮层挂在页面级而不是 tile 内：6 列网格的 tile 只有约 190 设计px 宽，
        // 两个按钮并排放不下。
        addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        uninstallOverlay = scrim;

        uninstallAutoHide = new Runnable() {
            public void run() {
                dismissUninstallOverlay();
            }
        };
        main.postDelayed(uninstallAutoHide, 10000);  // v1.1.7：5s → 10s，三个操作按钮留足阅读与点击时间
    }

    /** 浮层里的一个按钮：图标 + 文字，圆角实底。 */
    private static LinearLayout menuBtn(Context c, String icon, String label,
                                        int fill, int fg) {
        LinearLayout btn = Ui.row(c);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(20f);
        bg.setColor(fill);
        bg.setStroke(2, 0x33FFFFFF);
        btn.setBackground(bg);
        btn.setPadding(24, 13, 24, 13);
        btn.addView(Ui.icon(c, icon, 20, fg), Ui.lpm(20, 20, 0, 0, 0, 8, 0));
        btn.addView(Ui.text(c, label, 19, fg, true));
        return btn;
    }

    private void performUninstall(final AppRepo.Entry e) {
        if (host != null) host.toast("正在卸载 " + e.label);
        final Context app = getContext().getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                final boolean triedRoot = AppRepo.uninstallSilently(app, e.pkg);
                final boolean gone = triedRoot && AppRepo.isGone(app, e.pkg);
                main.post(new Runnable() {
                    public void run() {
                        if (gone) {
                            if (host != null) host.toast("已卸载 " + e.label);
                            repo.reload();
                            buildGrid();
                        } else if (!triedRoot) {
                            // 没有 root：降级到系统卸载确认页
                            try {
                                AppRepo.openSystemUninstaller(getContext(), e.pkg);
                                if (host != null) host.toast("请在弹出的页面确认卸载");
                            } catch (Throwable t) {
                                if (host != null) host.toast("无法卸载该应用");
                            }
                        } else {
                            if (host != null) host.toast("root 卸载失败：" + e.label);
                        }
                    }
                });
            }
        }, "uninstall").start();
    }

    /**
     * v1.1.7：禁用 / 启用 APK。后台执行 pm / API 调用，主线程刷新列表与首页应用卡。
     * v2.0.2：只走 root（{@link AppRepo#setAppDisabled} 依次尝试 pm disable / disable-user
     * 等写法），失败也不再跳系统「应用详情」页，改为 toast 引导到 设置 → 高级 → Root 权限
     * 检测 / 授权后重试。
     */
    private void performToggleDisabled(final AppRepo.Entry e, final boolean disable) {
        if (host != null) host.toast((disable ? "正在禁用 " : "正在启用 ") + e.label + "…");
        final Context app = getContext().getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                final boolean ok = AppRepo.setAppDisabled(app, e.pkg, disable);
                main.post(new Runnable() {
                    public void run() {
                        repo.reload();
                        buildGrid();
                        if (listener != null) listener.onFavChanged();
                        if (ok) {
                            if (host != null) host.toast(disable
                                    ? "已禁用 " + e.label + "（在应用列表点灰色图标可启用）"
                                    : "已启用 " + e.label);
                        } else {
                            if (host != null) host.toast((disable ? "禁用失败：" : "启用失败：")
                                    + e.label + "（需要 root 权限，请在 设置 → 高级 → Root 权限 "
                                    + "检测 / 授权后重试）");
                        }
                    }
                });
            }
        }, "toggle-app").start();
    }

    /* ================= P3-16 排序 / 隐藏 ================= */

    /**
     * 进入 / 退出编辑模式。
     *
     * <p>编辑模式下点图标是「换位」而不是「启动」，长按也不再弹卸载 ——
     * 三件事（启动 / 卸载 / 排序）共用同一个 tile，必须靠模式区分，否则一定误触。
     *
     * <p>也用作调试入口（`--ei arrangeMode 1`）：这台测试机的 `input tap` 被系统吞掉，
     * 只能靠 intent 直接进编辑态截图核对。
     */
    public void setArrangeMode(boolean on) {
        if (arrangeMode == on) return;
        arrangeMode = on;
        selectedPkg = null;
        updateArrangeFab();
        if (arrangeBar != null) arrangeBar.setVisibility(on ? VISIBLE : GONE);
        buildGrid();
    }

    /** 离开页面时收起编辑态与浮层（防跨页残留，和卸载浮层一个道理）。 */
    public void exitArrange() {
        dismissHiddenOverlay();
        setArrangeMode(false);
    }

    private void buildArrangeFab() {
        Context c = getContext();
        arrangeFab = Ui.text(c, "编辑", DashTokens.T_BODY, DashTokens.tx(), true);
        arrangeFab.setGravity(Gravity.CENTER);
        arrangeFab.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                setArrangeMode(!arrangeMode);
            }
        });
        /* 挂在 Page 自己身上：切页时随页面一起隐藏，不需要额外清理。
         * 底边 96 = Dock(16 + 72) + 8，不会压到常驻 Dock。 */
        addView(arrangeFab, Ui.flpm(86, 52, Gravity.END | Gravity.BOTTOM, 0, 0, 34, 96));
        updateArrangeFab();
    }

    private void updateArrangeFab() {
        if (arrangeFab == null) return;
        arrangeFab.setText(arrangeMode ? "完成" : "编辑");
        /* 换皮：未编辑 = tile 玻璃胶囊（tx 字），编辑中 = acc 实底 + 白字（同设计稿分段选中态）。 */
        arrangeFab.setTextColor(arrangeMode ? 0xFFFFFFFF : DashTokens.tx());
        arrangeFab.setBackground(Ui.glass(26f,
                arrangeMode ? DashTokens.acc() : DashTokens.tile(),
                arrangeMode ? DashTokens.acc() : DashTokens.line()));
    }

    private void buildArrangeBar() {
        if (arrangeBar != null) return;
        Context c = getContext();
        arrangeBar = Ui.row(c);
        arrangeBar.setGravity(Gravity.CENTER_VERTICAL);
        arrangeBar.setBackground(Ui.glass(DashTokens.R_INNER, DashTokens.tile(),
                DashTokens.alpha(DashTokens.acc(), 0x66)));
        arrangeBar.setPadding(16, 10, 12, 10);

        arrangeHint = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx2(), false);
        arrangeBar.addView(arrangeHint);
        arrangeBar.addView(Ui.spacer(c));

        TextView hid = Ui.text(c, "已隐藏 0", DashTokens.T_SUB, DashTokens.tx(), true);
        hid.setTag("hid");
        hid.setBackground(Ui.glass(19f, DashTokens.tile2(), DashTokens.line2()));
        hid.setPadding(14, 7, 14, 7);
        hid.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showHiddenOverlay();
            }
        });
        arrangeBar.addView(hid, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 0, 0, 10));

        TextView done = Ui.text(c, "完成", DashTokens.T_SUB, 0xFFFFFFFF, true);
        done.setBackground(Ui.glass(19f, DashTokens.acc(), 0));
        done.setPadding(16, 7, 16, 7);
        done.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                setArrangeMode(false);
            }
        });
        arrangeBar.addView(done);

        arrangeBar.setVisibility(GONE);
        body.addView(arrangeBar, 0, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 8, 0));
    }

    private void updateArrangeBar() {
        if (arrangeBar == null) return;
        int n = prefs != null ? prefs.getHiddenApps().size() : 0;
        if (arrangeHint != null) {
            arrangeHint.setText(selectedPkg != null
                    ? "已选中一个 · 再点另一个换位"
                    : "点两个图标交换位置 · 点 × 隐藏");
        }
        TextView hid = (TextView) arrangeBar.findViewWithTag("hid");
        if (hid != null) hid.setText("已隐藏 " + n);
    }

    /** 稳定排序：order 里有的按 order 排，没有的（新装的）保持原顺序整体靠后。 */
    private static void sortByOrder(List<AppRepo.Entry> list, final List<String> ord) {
        if (ord == null || ord.isEmpty()) return;
        Collections.sort(list, new Comparator<AppRepo.Entry>() {
            public int compare(AppRepo.Entry a, AppRepo.Entry b) {
                int ia = ord.indexOf(a.pkg);
                int ib = ord.indexOf(b.pkg);
                if (ia < 0 && ib < 0) return 0;
                if (ia < 0) return 1;
                if (ib < 0) return -1;
                return ia < ib ? -1 : (ia == ib ? 0 : 1);
            }
        });
    }

    /** 当前**可见**应用的实际显示顺序（用户没排过时就是默认顺序）。 */
    private ArrayList<String> currentOrderList() {
        ArrayList<String> out = new ArrayList<String>();
        List<String> hidden = prefs != null ? prefs.getHiddenApps() : new ArrayList<String>();
        List<AppRepo.Entry> vis = new ArrayList<AppRepo.Entry>();
        for (AppRepo.Entry e : repo.apps()) {
            if (!hidden.contains(e.pkg)) vis.add(e);
        }
        sortByOrder(vis, prefs != null ? prefs.getAppOrder() : null);
        for (AppRepo.Entry e : vis) out.add(e.pkg);
        return out;
    }

    private void onTileClick(String pkg) {
        if (selectedPkg == null) {
            selectedPkg = pkg;
            buildGrid();
            return;
        }
        if (selectedPkg.equals(pkg)) {
            selectedPkg = null;
            buildGrid();
            return;
        }
        swapOrder(selectedPkg, pkg);
        selectedPkg = null;
        buildGrid();
    }

    private void swapOrder(String a, String b) {
        if (prefs == null) return;
        ArrayList<String> ord = currentOrderList();
        int ia = ord.indexOf(a);
        int ib = ord.indexOf(b);
        if (ia < 0 || ib < 0) return;
        ord.set(ia, b);
        ord.set(ib, a);
        prefs.setAppOrder(ord);
        if (host != null) host.toast("已交换位置");
    }

    private void hideApp(String pkg) {
        if (prefs == null) return;
        ArrayList<String> ord = currentOrderList();
        ord.remove(pkg);
        prefs.setAppOrder(ord);

        ArrayList<String> hid = prefs.getHiddenApps();
        if (!hid.contains(pkg)) hid.add(pkg);
        prefs.setHiddenApps(hid);

        if (pkg.equals(selectedPkg)) selectedPkg = null;
        buildGrid();
        if (hiddenOverlay != null) buildHiddenList();   // 浮层开着就同步
        if (host != null) host.toast("已隐藏 " + labelOf(pkg));
    }

    private void restoreApp(String pkg) {
        if (prefs == null) return;
        ArrayList<String> hid = prefs.getHiddenApps();
        hid.remove(pkg);
        prefs.setHiddenApps(hid);

        /* 恢复的追加到末尾，不插回原位 —— 用户能预期"它出现在最后"。 */
        ArrayList<String> ord = prefs.getAppOrder();
        if (!ord.contains(pkg)) ord.add(pkg);
        prefs.setAppOrder(ord);

        buildGrid();
        buildHiddenList();
    }

    private String labelOf(String pkg) {
        for (AppRepo.Entry e : repo.allWithDisabled()) {
            if (pkg.equals(e.pkg)) return e.label;
        }
        return pkg;
    }

    /* ---------- 「已隐藏」浮层 ---------- */

    private void showHiddenOverlay() {
        if (hiddenOverlay != null) return;
        Context c = getContext();
        FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xFA05070A);
        scrim.setClickable(true);
        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissHiddenOverlay();
            }
        });
        hiddenOverlay = scrim;
        buildHiddenList();   // 内容直接填进 scrim
        /* 必须挂到 stage 根层：Page 这一层在**顶栏和 Dock 下面**，
         * 挂在 Page 里会出现"浮层被顶栏和 Dock 切成三层"的观感（v2.7.16 实测截图确认）。
         * 挂 stage + bringToFront 后才是真正的全屏模态。
         * 代价是切页不会自动收起 —— 已由 exitArrange() 在离开应用页时清掉。 */
        ViewGroup root = (host != null && host.overlayHost() != null) ? host.overlayHost() : this;
        root.addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        scrim.bringToFront();
    }

    private void dismissHiddenOverlay() {
        if (hiddenOverlay == null) return;
        ViewGroup p = (ViewGroup) hiddenOverlay.getParent();
        if (p != null) p.removeView(hiddenOverlay);
        hiddenOverlay = null;
    }

    /** 重建浮层内容（隐藏 / 恢复之后也要刷）。 */
    private void buildHiddenList() {
        if (!(hiddenOverlay instanceof FrameLayout)) return;
        FrameLayout scrim = (FrameLayout) hiddenOverlay;
        scrim.removeAllViews();
        Context c = getContext();

        LinearLayout wrap = Ui.col(c);
        /* 浮层要盖住顶栏，所以标题不能挤在 0 附近 —— 留出视觉边距。 */
        wrap.setPadding(64, 56, 64, 48);

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "已隐藏的应用", 20, Palette.TX, true));
        ArrayList<String> hid = prefs != null ? prefs.getHiddenApps() : new ArrayList<String>();
        TextView cnt = Ui.text(c, hid.size() + " 个 · 恢复后放回网格末尾", 13, Palette.TX, false);
        cnt.setAlpha(0.5f);
        head.addView(cnt, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        head.addView(Ui.spacer(c));
        TextView close = Ui.text(c, "关闭", 14, Palette.TX, true);
        close.setBackground(Ui.glass(14f, 0x22FFFFFF, 0x33FFFFFF));
        close.setPadding(18, 8, 18, 8);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissHiddenOverlay();
            }
        });
        head.addView(close);
        wrap.addView(head, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 0, 0, 18));

        LinearLayout list = Ui.col(c);
        if (hid.isEmpty()) {
            TextView empty = Ui.text(c, "没有隐藏的应用", 14, Palette.TX, false);
            empty.setAlpha(0.5f);
            list.addView(empty, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, 24, 0, 0));
        } else {
            for (String pkg : hid) {
                list.addView(hiddenRow(c, pkg), Ui.lpm(LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 10));
            }
        }
        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        sv.addView(list, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 0, 0, 0));

        scrim.addView(wrap, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private View hiddenRow(Context c, final String pkg) {
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.glass(12f, 0x14FFFFFF, 0x22FFFFFF));
        row.setPadding(18, 12, 14, 12);

        row.addView(Ui.text(c, labelOf(pkg), 15, Palette.TX, true));
        TextView sub = Ui.text(c, pkg, 11, Palette.TX, false);
        sub.setAlpha(0.35f);
        row.addView(sub, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        row.addView(Ui.spacer(c));

        TextView restore = Ui.text(c, "恢复", 13, 0xFF7EE2A0, true);
        restore.setBackground(Ui.glass(13f, 0x1A22C55E, 0x6622C55E));
        restore.setPadding(16, 7, 16, 7);
        restore.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                restoreApp(pkg);
            }
        });
        row.addView(restore);
        return row;
    }
}
