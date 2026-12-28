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
    }

    /* ---------- v1.0.2 第 2 项：分类行（全部/用户应用/系统应用） ---------- */

    private void buildCategoryRow() {
        Context c = getContext();
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = {"全部", "用户应用", "系统应用"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView chip = Ui.text(c, names[i], 14, Palette.TX, true);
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

    /** 选中芯片高亮（与 arrangeFab 同款玻璃底语言）。 */
    private void paintCategoryChips() {
        for (int i = 0; i < 3; i++) {
            View v = findViewWithTag("cat" + i);
            if (v == null) continue;
            boolean on = category == i;
            v.setBackground(Ui.glass(15f, on ? 0xFF2E6BF0 : 0x1FFFFFFF,
                    on ? 0x802E6BF0 : 0x33FFFFFF));
            v.setAlpha(on ? 1f : 0.75f);
        }
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 页面离开时收起卸载浮层（防误长按跨页残留）。 */
    public void dismissUninstallOverlay() {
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

    @Override
    public void onAppsChanged() {
        buildGrid();
    }

    /* ---------- 网格 ---------- */

    private void buildGrid() {
        dismissUninstallOverlay();   // 任何刷新都清掉浮层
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
        if (shown.isEmpty()) {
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
            TextView empty = Ui.text(c, msg, 14, Palette.TX, false);
            empty.setAlpha(0.5f);
            empty.setGravity(Gravity.CENTER);
            grid.addView(empty, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, 60, 0, 0));
            return;
        }

        for (int i = 0; i < shown.size(); i += COLS) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < COLS; j++) {
                int idx = i + j;
                if (idx < shown.size()) {
                    row.addView(item(c, shown.get(idx)),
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
        /* 编辑模式：全部加浅描边表示"可操作"；已选中的那个换蓝色实描边。 */
        boolean sel = arrangeMode && e.pkg.equals(selectedPkg);
        tile.setBackground(Ui.glass(18f,
                !e.enabled ? 0x141B2230 : (sel ? 0x552E6BF0 : Palette.card()),
                sel ? 0xFF2E6BF0 : (!e.enabled ? 0x66F59E0B
                        : (arrangeMode ? 0x66FFFFFF : Palette.cardBd()))));
        tile.setPadding(8, 16, 8, 16);

        LinearLayout col = Ui.col(c);
        col.setGravity(Gravity.CENTER);
        tile.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 图标：系统图标优先，没有则用规范 §12 的线条图标 */
        FrameLayout iconWrap = Ui.frame(c);
        iconWrap.setBackground(Ui.glass(14f, 0x1FFFFFFF, 0x14FFFFFF));
        Drawable sysIcon = repo.iconOf(e);   // 未命中先返回 null，后台加载完会重刷
        if (sysIcon != null) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(sysIcon);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconWrap.addView(iv, Ui.flpm(34, 34, Gravity.CENTER, 0, 0, 0, 0));
        } else {
            IconView iv = Ui.icon(c, e.iconPath != null ? e.iconPath : IconPaths.GRID,
                    34, Palette.TX);
            iconWrap.addView(iv, Ui.flGravity(34, 34, Gravity.CENTER));
        }
        if (!e.enabled) iconWrap.setAlpha(0.38f);
        col.addView(iconWrap, Ui.lp(50, 50));

        TextView n = Ui.text(c, e.label, 13, Palette.TX, true);
        if (!e.enabled) n.setAlpha(0.5f);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setGravity(Gravity.CENTER);
        col.addView(n, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

        TextView d = Ui.text(c, !e.enabled ? "已禁用 · 点击启用"
                        : (e.desc != null && e.desc.length() > 0 ? e.desc : shortPkg(e.pkg)),
                11, e.enabled ? Palette.TX : 0xFFFBBF24, !e.enabled);
        d.setAlpha(e.enabled ? 0.45f : 0.9f);
        d.setGravity(Gravity.CENTER);
        d.setSingleLine(true);
        d.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(d, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 3, 0, 0));

        /* 编辑模式：右上角红色 × 直接隐藏。它是子 View，自己消费点击，不会触发换位。 */
        if (arrangeMode) {
            TextView x = Ui.text(c, "×", 15, 0xFFFFFFFF, true);
            x.setGravity(Gravity.CENTER);
            x.setBackground(Ui.oval(0xFFB3261E, 0xFF05070A));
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
     * v1.1.7：禁用 / 启用 APK。后台执行 pm / API 调用（最多约 4s），主线程刷新列表与首页应用卡。
     * 无 root 且非系统特权签名时自动降级打开系统「应用详情」页，引导在系统页手动停用/启用。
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
                            try {
                                AppRepo.openAppDetails(app, e.pkg);
                                if (host != null) host.toast("无 root 权限：请在「应用详情」页手动"
                                        + (disable ? "停用" : "启用"));
                            } catch (Throwable t) {
                                if (host != null) host.toast("禁用失败且无 root 权限：" + e.label);
                            }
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
        arrangeFab = Ui.text(c, "编辑", 15, Palette.TX, true);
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
        arrangeFab.setBackground(Ui.glass(26f,
                arrangeMode ? 0xE52E6BF0 : 0xCC141A22,
                arrangeMode ? 0x802E6BF0 : 0x40FFFFFF));
    }

    private void buildArrangeBar() {
        if (arrangeBar != null) return;
        Context c = getContext();
        arrangeBar = Ui.row(c);
        arrangeBar.setGravity(Gravity.CENTER_VERTICAL);
        arrangeBar.setBackground(Ui.glass(12f, 0x382E6BF0, 0x552E6BF0));
        arrangeBar.setPadding(16, 10, 12, 10);

        arrangeHint = Ui.text(c, "", 13, Palette.TX, false);
        arrangeHint.setAlpha(0.85f);
        arrangeBar.addView(arrangeHint);
        arrangeBar.addView(Ui.spacer(c));

        TextView hid = Ui.text(c, "已隐藏 0", 13, Palette.TX, true);
        hid.setTag("hid");
        hid.setBackground(Ui.glass(13f, 0x22FFFFFF, 0x33FFFFFF));
        hid.setPadding(14, 7, 14, 7);
        hid.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showHiddenOverlay();
            }
        });
        arrangeBar.addView(hid, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 0, 0, 10));

        TextView done = Ui.text(c, "完成", 13, 0xFFFFFFFF, true);
        done.setBackground(Ui.glass(13f, 0xFF2E6BF0, 0));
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
