package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import io.github.ybshayu.ns.binder.SourceClient;
import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.LyricScrollView;
import io.github.ybshayu.ns.ui.Tokens;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.minim.MinimHome;
import io.github.ybshayu.ns.ui.minim.MinimPaperView;

/**
 * 主页三页容器（v1.7.0 双页，v1.9.0 加第三页极简模式）。
 *
 * 三套主页布局**左右滑动切换**：
 * <ul>
 *   <li>页 0 = 卡片式（v5 规范：出行/导航/应用三张卡 + 天气 + Dock 常驻）</li>
 *   <li>页 1 = 信息页（左上大时钟 +
 *       顶部大导航条 + 红绿灯大卡 + 车道卡 + 路况条，全部压在壁纸上）</li>
 *   <li>页 2 = 极简模式（三张全高竖卡 + 把手展开互斥 +
 *       拖卡换槽 + 长按换槽位，见 {@link MinimHome} 与根目录对齐报告）</li>
 * </ul>
 *
 * 为什么多套并存：v5 卡片式是本项目的设计规范成果，信息页式是用户熟悉的
 * 另一套信息密度更高的布局，极简式采用"少即是多"的呈现方式。
 * 滑动切换让用户自己选，不用二选一。
 *
 * 顶栏、壁纸、Dock 都在更上层，三套主页共用。
 */
public class HomeScreen extends FrameLayout {

    public interface Listener {
        /** v2.2.0：顶栏昼夜图标（原品牌文字点击）。 */
        void onToggleDayNight();
        void onHomeLockChanged(boolean locked);
        /** 状态栏开关：WiFi / 热点 / 蓝牙。 */
        void onToggle(int which, boolean on);
        /** v2.2.0：顶栏 4 个页面入口（原底部 Dock 的回调）。 */
        void onOpenHome();
        void onSwitchHomeLayout();
        void onOpenNav();
        void onOpenApps();
        void onOpenWallpaper();
        void onOpenSettings();
        void onOpenApp(String pkg, String label);
        void onSearch();
        void onGoHome();
        void onGoCompany();
        /** v1.1.5：第三个快捷入口（自定义地址 / 学校）。 */
        void onGoCustom();
        void onMusicToggle();
        void onMusicPrev();
        void onMusicNext();
        /** v2.9.11：极简页音源芯片点击切换音源。 */
        void onMusicSource(int src);
        void onSeek(float ratio);
        void onWeatherRefresh();
        /** 极简导航卡的 X：结束高德导航（发 10010）。 */
        void onExitNav();
        /** 双页切换完成（0 卡片式 / 1 信息页式），供 Activity 记 prefs。 */
        void onPageChanged(int index);
    }

    private static final int MARGIN = 26;
    /* v2.3.0：卡片主页不再挂底部 Dock，三卡直接贴底（底距与左右 MARGIN 一致）。
     * 原来 104 = Dock 底距 16 + Dock 高 72 + 间距 16，现在那 78px 还给三卡。 */
    private static final int CARDS_BOTTOM = 26;
    /* v2.0.0：三张卡的标题行已删除，卡片高度相应缩掉 24px，不保留标题占位。 */
    private static final int CARDS_HEIGHT = 188;
    private static final int LYRIC_EXPANSION_GAP = 12;
    private static final int LYRIC_EXPANSION_LINES = 5;
    private static final float LYRIC_EXPANSION_TEXT = 28f;

    /**
     * v2.2.0：顶栏不再挂在 HomeScreen 里（进内页时整个 HomeScreen 会被 GONE，
     * 顶栏跟着消失）。改由 Activity 挂到 stage 层，这里只持引用做数据刷新。
     */
    private final StatusBar statusBar;
    /** v2.4.4：读「导航信息显示」两个开关。 */
    private final Prefs prefs;
    /* 卡片宽度：导航卡有内容（导航中/巡航中）时占 1.25，完全空闲时收窄到 0.85，
     * 让出的宽度给应用卡。三张卡总权重恒为 3.25，所以出行卡宽度不受影响。
     * 目标是让有内容的卡片获得更多宽度，同时保持总权重稳定。 */
    /* v1.8.0（用户要求）：开车时导航卡要一眼看清 —— 给它最宽、应用卡缩到只露 2 个。
     * 空闲时导航卡没什么内容，把宽度让给应用卡（v1.5.0 的原有思路保留）。 */
    private static final float W_TRAVEL = 1.00f;
    /* v2.3.0：宽度动画从导航卡移植到**音乐卡**（用户要求保持同一套逻辑）。
     * 播放中 1.85、无播放 0.85，让出的宽度给应用卡，三卡总权重不变。 */
    private static final float W_MUSIC_ACTIVE = 1.85f;
    private static final float W_APP_ACTIVE = 0.62f;   // ≈2 个应用图标宽
    private static final float W_MUSIC_IDLE = 0.85f;
    private static final float W_APP_IDLE = 1.40f;

    /** 当前是不是宽音乐卡；用来避免每秒重排一次。 */
    private boolean musicWide = true;

    private final TravelCard travelCard;
    private final MusicCard musicCard;
    private final AppCard appCard;
    private final LinearLayout cards;
    private final FrameLayout lyricExpansion;
    private final LyricScrollView lyricExpansionView;
    private boolean lyricExpanded;
    private DataHub latestHub;

    private final AppCard appCardRef;

    /* ---- 三页 ---- */
    private final View pageHome;        // 页 0：信息页式导航区 + 三张卡
    private final NavPanels pageNav;    // 页 1：信息页式
    /* P1-8：极简页（MinimHome 三卡 + 应用网格）改为首次切到页 2 时才构造，降低冷启动开销。 */
    private MinimHome pageMinim;
    /** 极简页专用浅色壁纸（只在页 2 可见，见 {@link MinimPaperView}）。 */
    private final MinimPaperView minimPaper;
    private final AppRepo repoRef;
    private boolean dynamicWallpaper;

    public void setDynamicWallpaper(boolean dynamic) {
        dynamicWallpaper = dynamic;
        minimPaper.setVisibility(pageIndex == 2 && !dynamic ? VISIBLE : GONE);
        minimPaper.setAlpha(0.14f);
    }

    public void refreshHomeLock() { if (pageMinim != null) pageMinim.refreshHomeLock(); }

    /** v2.9.8：壁纸/昼夜变化后刷新极简页毛玻璃卡面。 */
    public void refreshMinimGlass() {
        if (pageMinim != null) pageMinim.invalidateGlass();
    }

    public boolean isMinimBrandLongPressed() {
        return pageIndex == 2 && pageMinim != null && pageMinim.isBrandLongPressed();
    }
    /** 0 = 卡片式，1 = 信息页式，2 = 极简模式。 */
    private int pageIndex;

    /** P1-8：惰性创建极简页并挂到本容器最上层（与原 addView 顺序一致：pageHome → pageNav → pageMinim）。 */
    private void ensureMinim() {
        if (pageMinim != null) return;
        pageMinim = new MinimHome(getContext(), repoRef, prefs);
        addView(pageMinim, Ui.flpm(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                Gravity.TOP, 16, 16, 16, 16));
        pageMinim.setVisibility(INVISIBLE);
        if (listener != null) wireMinimListener();
        if (pageIndex == 2) {
            pageMinim.onShown();
            pageMinim.invalidateGlass();
        }
    }

    /** 极简页监听转发（原 setListener 内的匿名块，抽出来供惰性创建后复用）。 */
    private void wireMinimListener() {
        final Listener l = listener;
        pageMinim.setListener(new MinimHome.Listener() {
            public void onOpenNav() {
                l.onOpenNav();
            }

            public void onGoHome() {
                l.onGoHome();
            }

            public void onGoCompany() {
                l.onGoCompany();
            }

            public void onGoCustom() {
                l.onGoCustom();
            }

            public void onOpenApp(AppRepo.Entry e) {
                l.onOpenApp(e.pkg, e.label);
            }

            public void onMusicToggle() {
                l.onMusicToggle();
            }

            public void onMusicPrev() {
                l.onMusicPrev();
            }

            public void onMusicNext() {
                l.onMusicNext();
            }

            public void onMusicSource(int src) {
                l.onMusicSource(src);
            }

            public void onWeatherRefresh() {
                l.onWeatherRefresh();
            }

            public void onExitNav() {
                l.onExitNav();
            }

            /** 极简卡里的品牌点击：同样走昼夜切换。 */
            public void onBrandClick() {
                l.onToggleDayNight();
            }

            public void onHomeLockChanged(boolean locked) {
                l.onHomeLockChanged(locked);
            }
        });
    }

    public HomeScreen(Context c, AppRepo repo, Prefs prefs) {
        this(c, repo, prefs, new StatusBar(c));
    }

    /** v2.2.0：由 Activity 传入挂在 stage 层的顶栏实例。 */
    public HomeScreen(Context c, AppRepo repo, Prefs prefs, StatusBar bar) {
        super(c);
        statusBar = bar;
        this.prefs = prefs;
        this.repoRef = repo;

        /* ---- 极简页专用浅色壁纸：垫在最底层（顶栏之下）----
         * 全局壁纸昼间默认是暗调「日落」，白卡压上去对比生硬；极简页按原型
         * 单独画一张"晴空 + 远山"（夜间是深蓝夜空），只在本页显示。 */
        minimPaper = new MinimPaperView(c);
        minimPaper.setVisibility(GONE);
        addView(minimPaper, Ui.flpm(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                Gravity.TOP, 0, 0, 0, 0));

        /* v2.2.0：顶栏由 Activity 挂到 stage 层（全页面常驻），这里不再 addView。 */

        /* ---- 页 0：信息页式导航区 + 三张卡（v2.3.0）---- */
        cards = Ui.row(c);
        travelCard = new TravelCard(c);
        musicCard = new MusicCard(c);
        appCard = new AppCard(c, repo, prefs);
        appCardRef = appCard;

        // 权重：音乐卡播放时最宽（原导航卡那套宽度动画原样移植过来）；
        // 应用卡是横滑列表，窄一点也能滑。
        cards.addView(travelCard, Ui.lp(0, LayoutParams.MATCH_PARENT, W_TRAVEL));
        cards.addView(musicCard, Ui.lpm(0, LayoutParams.MATCH_PARENT, W_MUSIC_ACTIVE, 18, 0, 0, 0));
        cards.addView(appCard, Ui.lpm(0, LayoutParams.MATCH_PARENT, W_APP_ACTIVE, 18, 0, 0, 0));

        /* v1.1.4：卡片页隐藏导航/巡航信息（导航区保留在信息页与极简页），
         * 页面只留底部三卡；应用卡为横滑列表。 */
        FrameLayout homeBox = new FrameLayout(c);
        homeBox.addView(cards, Ui.flpm(LayoutParams.MATCH_PARENT, CARDS_HEIGHT, Gravity.BOTTOM,
                MARGIN, 0, MARGIN, CARDS_BOTTOM));

        lyricExpansion = Ui.frame(c);
        lyricExpansion.setVisibility(GONE);
        lyricExpansionView = new LyricScrollView(c, Tokens.lyric(), Tokens.tx3(),
                LYRIC_EXPANSION_TEXT);
        lyricExpansion.addView(lyricExpansionView,
                new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT));
        lyricExpansionView.setTapListener(new OnClickListener() {
            public void onClick(View v) {
                collapseLyricExpansion(true);
            }
        });
        homeBox.addView(lyricExpansion, Ui.flpm(0, 0, Gravity.BOTTOM | Gravity.START,
                0, 0, 0, 0));
        pageHome = homeBox;

        /* ---- 页 1：信息页 ---- */
        pageNav = new NavPanels(c);

        /* ---- 页 2：极简模式（v1.9.0，三卡横排） ----
         * P1-8：不在构造期创建，首次切到页 2 时由 ensureMinim() 惰性构造。 */

        addView(pageHome, Ui.flpm(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                Gravity.TOP, 0, 0, 0, 0));
        addView(pageNav, Ui.flpm(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                Gravity.TOP, 0, 0, 0, 0));
        pageNav.setVisibility(INVISIBLE);
        pageIndex = 0;
        statusBar.setClockVisible(true);

        /* v2.4.4：按设置里的开关初始化两个主页的导航信息显示。 */
        applyNavInfoSwitches();
    }

    public void setListener(final Listener l) {
        listener = l;
        pageNav.setListener(new NavPanels.Listener() {
            public void onOpenNav() {
                l.onOpenNav();
            }
            /** v2.9.19：巡航信息板左下三个快捷按钮 + 音乐卡点击。 */
            public void onSearch() { l.onSearch(); }
            public void onGoHome() { l.onGoHome(); }
            public void onGoCompany() { l.onGoCompany(); }
            public void onMusicToggle() { l.onMusicToggle(); }
        });
        if (pageMinim != null) wireMinimListener();
        statusBar.setListener(new StatusBar.Listener() {
            public void onHome() { l.onOpenHome(); }
            public void onApps() { l.onOpenApps(); }
            public void onWallpaper() { l.onOpenWallpaper(); }
            public void onSettings() { l.onOpenSettings(); }
            public void onSwitchHomeLayout() { l.onSwitchHomeLayout(); }
            public void onToggleDayNight() { l.onToggleDayNight(); }
            public void onToggle(int which, boolean on) { l.onToggle(which, on); }
        });
        travelCard.setListener(new TravelCard.Listener() {
            public void onSearch() {
                l.onSearch();
            }

            public void onHome() {
                l.onGoHome();
            }

            public void onCompany() {
                l.onGoCompany();
            }

            public void onWeatherRefresh() {
                l.onWeatherRefresh();
            }
        });
        musicCard.setListener(new MusicCard.Listener() {
            public void onMusicPrev() {
                l.onMusicPrev();
            }

            public void onMusicToggle() {
                l.onMusicToggle();
            }

            public void onMusicNext() {
                l.onMusicNext();
            }

            public void onToggleLyrics() {
                toggleLyricExpansion();
            }
        });
        appCard.setListener(new AppCard.Listener() {
            public void onAll() {
                l.onOpenApps();
            }

            public void onApp(AppRepo.Entry e) {
                l.onOpenApp(e.pkg, e.label);
            }
        });
    }

    /* ---------- 数据驱动 ---------- */

    public StatusBar status() {
        return statusBar;
    }

    /** v2.5.0：壁纸上半屏偏亮 → 信息页的导航区大字切深色。 */
    public void setNavTextLight(boolean light) {
        pageNav.setNavTextLight(light);
    }

    /**
     * v1.1.4：卡片页固定隐藏导航/巡航信息，本开关只控制信息页。
     * @see io.github.ybshayu.ns.data.Prefs#getNavInfoOn(int)
     */
    public void applyNavInfoSwitches() {
        if (prefs == null) return;
        pageNav.setNavInfoEnabled(prefs.getNavInfoOn(1));    // 信息页
    }

    /** 常用应用改了之后重排首页应用卡（卡片主页 + 极简主页都要）。 */
    public void refreshApps() {
        if (appCardRef != null) appCardRef.refresh();
        if (pageMinim != null) pageMinim.refreshApps();
    }

    /** v1.1.5：设置页改了常用地址名称后刷新极简导航卡快捷按钮（未创建则创建时自然读到新值）。 */
    public void refreshCustomLabel() {
        if (pageMinim != null) pageMinim.setCustomLabel(prefs.getCustomAddrName());
    }

    /** v1.1.1：设置页切换车辆模型后刷新极简页车模。 */
    public void refreshMinimCarModel() {
        if (pageMinim != null) pageMinim.refreshCarModel();
    }

    /** 昼夜切换后重刷极简页（MinimSkin 色值在构造期读取，需要重建）。 */
    public void refreshMinimTheme() {
        if (pageMinim == null) return;   // 尚未创建：创建时会直接用最新 MinimSkin 色值
        pageMinim.rebuild();
        if (pageIndex == 2) pageMinim.onShown();
        minimPaper.invalidate();
    }

    /** v2.3.0：宽度动画的判据从"导航中有内容"改成"有没有音乐在放"。
     *  用户要求保持原来那套逻辑一致：有内容 → 1.85，没内容 → 0.85。 */
    private boolean musicActive(DataHub hub) {
        /* v2.8.0：改读 hub.now（当前音源槽），并排除音源为空的情况。
         * 只看 hasData() 的话，接线 USB 槽之后即使正在听 FM 也会误判"有音乐在放"，
         * 导致音乐卡的宽度动画被白白触发。 */
        DataHub.Music m = hub.now;
        return m != null && m.hasData() && hub.currentSource() != 0;
    }

    /**
     * 切换音乐卡/应用卡的宽度分配（原 applyNavWidth，逻辑一字未改）。
     *
     * 只在状态真的变了才动——updateNav 是每秒调一次的，
     * 不加这道判断会变成每秒重排一次布局。
     */
    private void applyMusicWidth(boolean wide) {
        if (wide == musicWide) return;
        musicWide = wide;
        musicCard.setCompact(!wide);
        setWeight(musicCard, wide ? W_MUSIC_ACTIVE : W_MUSIC_IDLE);
        setWeight(appCard, wide ? W_APP_ACTIVE : W_APP_IDLE);
    }

    private static void setWeight(View v, float w) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.weight = w;
        v.setLayoutParams(lp);
    }

    /**
     * 顶栏时间 + 完整日期星期；信息页式主页的时钟用 date/week 分开传，
     * 免得"周四"在日期串里再出现一次。
     */
    public void updateClock(String hhmm, String dateOnly, String week) {
        statusBar.setClock(hhmm, dateOnly + " " + week);
        /* v1.9.29：只更新当前可见页，隐藏页在切页时由 onPageChanged 的 refresh 补齐。 */
        if (pageIndex == 1) pageNav.setClock(hhmm, week, dateOnly);
        else if (pageIndex == 2 && pageMinim != null) pageMinim.updateClock(hhmm, dateOnly, week);
    }

    /**
     * 车况：
     *
     * <ul>
     *   <li><b>档位是推导出来的</b>，不读 `car.gear`——本车那个字段不可靠。
     *       规则：驻车→P(0)；车速≥3→D(3)；ACC 上电→N(2)；否则未知(-1)。</li>
     *   <li><b>车速回落</b>：车辆总线没数据时用高德 10001 的 CUR_SPEED。
     *       没有这道回落，实车上高德在跑的时候顶栏却显示"-- km/h"。</li>
     * </ul>
     */
    public void updateCar(DataHub hub) {
        DataHub.Car c = hub.car;
        int gear;
        if (c.parkState == 1) gear = 0;              // P
        else if (c.speed >= 3) gear = 3;             // D
        else if (c.acc) gear = 2;                    // N
        else gear = -1;                              // 未知
        int sp = c.speed >= 0 ? c.speed
                : (hub.guide.fresh() ? hub.guide.curSpeed : -1);
        statusBar.setSpeed(sp);
        statusBar.setGear(gear);
        bindConn(hub);
    }

    /**
     * 连接状态：三个开关按真实状态点亮。
     * 蓝牙额外看"有没有音乐数据在流"——本车 isEnabled() 在蓝牙音乐播放时会报 false。
     * v2.1.2：手机连接胶囊已删（本车蓝牙连接状态上报不可信，恒显"未连接"）。
     */
    private void bindConn(DataHub hub) {
        DataHub.Conn c = hub.conn;
        boolean btConnected = c.phoneConnected || hub.isBtMusicConnected();
        statusBar.setToggle(StatusBar.TOGGLE_WIFI, c.wifi);
        statusBar.setToggle(StatusBar.TOGGLE_HOTSPOT, c.hotspot);
        statusBar.setToggle(StatusBar.TOGGLE_BLUETOOTH, c.bluetooth || btConnected);
    }

    /** 出行卡 + 极简天气应用卡的天气（Dock 的音乐在 Activity 里，不在这里）。 */
    public void updateWeather(DataHub hub) {
        /* v2.1.0：信息主页左上角的大时钟块换成天气（顶栏时间/日期保持原样）。 */
        pageNav.setWeather(hub.weather);
        if (pageIndex == 0) travelCard.update(hub);
        else if (pageIndex == 2 && pageMinim != null) pageMinim.updateWeather(hub);
    }

    /** 极简音乐卡（Activity 的 refresh 每秒驱动，与 Dock 同源数据）。 */
    public void updateMusic(DataHub hub) {
        latestHub = hub;
        /* v2.3.0：卡片主页的音乐卡也在这里刷新（Dock 在主页已隐藏）。 */
        if (pageIndex == 0) {
            musicCard.update(hub);
            applyMusicWidth(musicActive(hub));
            updateLyricExpansionContent(hub);
        } else if (pageIndex == 2 && pageMinim != null) {
            pageMinim.updateMusic(hub);
        }
    }

    /** v2.0.0：顶栏 km/h 后面的定位城市（跟随天气城市）。 */
    public void updateLocation(DataHub hub) {
        DataHub.Weather w = hub.weather;
        statusBar.setLocation(w.usable() ? w.city : "");
    }

    /** 状态胶囊（规范 §11）：导航中绿 / 巡航中蓝 / 无状态隐藏。
     *  v2.1.6：判据收到 DataHub，不再自己写一份。 */
    public void updateCapsule(DataHub hub) {
        statusBar.setCapsule(hub.navigating() ? 1 : hub.cruising() ? 2 : 0);
    }

    public void updateNav(DataHub hub) {
        /* v1.9.29：只刷新当前可见主页。原来三套主页的导航卡每秒全部更新，
         * 两张 NavCard/MinimNavCard 每次还重建车道/路况 View，是导航卡顿的主因。
         * v2.3.0：卡片主页改用与信息页同一个 NavZone。 */
        if (pageIndex == 1) {
            pageNav.updateNav(hub);
        } else if (pageIndex == 2 && pageMinim != null) {
            pageMinim.updateNav(hub);
        }
    }

    /* ================= 三页切换 ================= */
    /* 手势在 HomeActivity.dispatchTouchEvent 里做（那里一定收得到事件）。
     * 原来放在本类的 onInterceptTouchEvent 里，会被子 View 挡住——
     * 信息页那片铺满的 NavPanels 尤其明显，实测"左滑进得去、右滑回不来"。 */

    public int pageIndex() {
        return pageIndex;
    }

    /**
     * 极简页是否正在"长按拾起某张卡"。
     *
     * 拾起之后横向拖动 = 换槽位，这时 Activity 的翻页手势必须让路：翻页阈值
     * （10% 屏宽）比换卡阈值（56px）大，不让路的话一次横滑会"既翻页又换卡"
     * （2026-10-16 在测试机上实测到，测试时误把音乐卡和天气卡换了位置）。
     */
    public boolean isPickingUpCard() {
        return pageIndex == 2 && pageMinim != null && pageMinim.isPickingUp();
    }

    /**
     * v2.9.2：触点是否落在卡片页的应用条里、且该方向还能继续滑 app。
     * 翻页手势在 Activity 的 dispatchTouchEvent 里全屏监听，应用条横滑选 app
     * 会被它抢走翻页（用户实测"选 app 变翻页"）——让路判断见 {@link AppCard#canSwipeAppsAt}。
     */
    public boolean canSwipeAppsAt(float rawX, float rawY, int dir) {
        return pageIndex == 0 && appCard.canSwipeAppsAt(rawX, rawY, dir);
    }

    /** 页序：0 卡片式（导航区+三卡）/ 1 信息页式 / 2 极简模式。 */
    private View pageAt(int i) {
        return i == 2 ? pageMinim : i == 1 ? pageNav : pageHome;
    }

    /** 切到指定页（0..2）。v1.9.29 起为**即时切换**，不再做交叉淡入淡出。 */
    public void setPage(int index, boolean animate) {
        if (index < 0 || index > 2) index = 0;
        if (index != 0) collapseLyricExpansion(false);
        /* P1-8：切到极简页才惰性构造（首次进入会有一次构造成本，之后复用）。 */
        if (index == 2) ensureMinim();
        boolean changed = index != pageIndex
                || pageAt(index).getVisibility() != VISIBLE;

        /* v1.9.29：确定性状态切换。
         * 原实现给每个被隐藏的页面挂 withEndAction(lambda 捕获 keep)，连续滑动时
         * 旧动画的 endAction 会把新的目标页设成 GONE，或留下 alpha=0 的页面盖在上面，
         * 表现就是"有概率显示不全 / 点了没反应"。这里先 cancel 所有动画、alpha 归一化，
         * 再一次性定最终可见性；不做双页叠画，i.MX6 上切页也轻得多。
         *
         * 隐藏页用 INVISIBLE 而不是 GONE：保持已测量/已布局，切回来第一帧就是完整的，
         * 不会再在动画开始的那一帧才做全量 measure/layout。 */
        for (int i = 0; i < 3; i++) {
            View v = pageAt(i);
            if (v == null) continue;
            v.animate().cancel();
            v.setAlpha(1f);
            v.setVisibility(i == index ? VISIBLE : INVISIBLE);
        }
        pageIndex = index;

        /* v2.2.0：顶栏常驻所有页面。极简页浅色纸底的深浅切换由 Activity 在
         * showPage/onPageChanged 里调 statusBar.setLightMode()。 */
        minimPaper.setVisibility(index == 2 && !dynamicWallpaper ? VISIBLE : GONE);
        minimPaper.setAlpha(0.14f);

        /* v2.0.0：用户要求信息主页的顶栏也和卡片主页一致，时间不再隐藏。 */
        statusBar.setClockVisible(true);

        /* 极简页的应用网格在页面不可见时不会重建，显示时补一次。 */
        if (index == 2) {
            pageMinim.onShown();
            pageMinim.invalidateGlass();
        }

        if (listener != null && changed) listener.onPageChanged(pageIndex);
    }

    /** 供外部（Dock/手势）调用：三页循环。 */
    public void togglePage() {
        setPage((pageIndex + 1) % 3, true);
    }

    /* ---- USB 歌词：卡片页原地 5 行展开（上游 v1.0.7 融合） ---- */

    private boolean usbLyricsReady(DataHub hub) {
        if (hub == null) return false;
        DataHub.Music m = hub.now;
        return m != null && m.source == SourceClient.SRC_USB_MUSIC
                && m.lyricDoc != null && m.lyricDoc.hasLines();
    }

    public void toggleLyricExpansion() {
        if (lyricExpanded) collapseLyricExpansion(true);
        else expandLyricExpansion();
    }

    private void expandLyricExpansion() {
        if (!usbLyricsReady(latestHub)) return;
        lyricExpanded = true;
        musicCard.setLyricsExpanded(true);
        musicCard.update(latestHub);
        lyricExpansion.animate().cancel();
        updateLyricExpansionContent(latestHub);
        positionLyricExpansion();
        lyricExpansion.setVisibility(VISIBLE);
        lyricExpansion.setAlpha(0f);
        lyricExpansion.setTranslationY(16f);
        lyricExpansion.animate().alpha(1f).translationY(0f).setDuration(160).start();
    }

    public void collapseLyricExpansion(boolean animate) {
        if (!lyricExpanded && lyricExpansion.getVisibility() != VISIBLE) return;
        lyricExpanded = false;
        musicCard.setLyricsExpanded(false);
        if (latestHub != null) musicCard.update(latestHub);
        lyricExpansion.animate().cancel();
        if (!animate || lyricExpansion.getVisibility() != VISIBLE) {
            lyricExpansion.setVisibility(GONE);
            lyricExpansion.setAlpha(1f);
            lyricExpansion.setTranslationY(0f);
            return;
        }
        lyricExpansion.animate().alpha(0f).translationY(14f).setDuration(120)
                .withEndAction(new Runnable() {
                    public void run() {
                        if (!lyricExpanded) {
                            lyricExpansion.setVisibility(GONE);
                            lyricExpansion.setAlpha(1f);
                            lyricExpansion.setTranslationY(0f);
                        }
                    }
                }).start();
    }

    private void updateLyricExpansionContent(DataHub hub) {
        if (!lyricExpanded) return;
        if (!usbLyricsReady(hub)) {
            collapseLyricExpansion(false);
            return;
        }
        DataHub.Music m = hub.now;
        int idx = m.lyricIndex;
        if (idx < 0) {
            idx = m.lyricDoc.indexAt(m.realPosMs >= 0 ? m.realPosMs : 0,
                    m.lyricOffsetMs);
        }
        lyricExpansionView.setDocument(m.lyricDoc, idx);
    }

    private void positionLyricExpansion() {
        if (lyricExpansion == null || musicCard == null || cards == null) return;
        int width = musicCard.getWidth();
        if (width <= 0) return;
        lyricExpansionView.setTextSize(LYRIC_EXPANSION_TEXT);
        int lineHeight = lyricExpansionView.getLineHeightPx();
        int height = lineHeight > 0
                ? lineHeight * LYRIC_EXPANSION_LINES : 170;
        int left = cards.getLeft() + musicCard.getLeft();
        int bottom = CARDS_BOTTOM + CARDS_HEIGHT + LYRIC_EXPANSION_GAP;
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) lyricExpansion.getLayoutParams();
        if (lp == null) {
            lp = new FrameLayout.LayoutParams(width, height);
            lyricExpansion.setLayoutParams(lp);
        }
        if (lp.width != width || lp.height != height || lp.leftMargin != left
                || lp.bottomMargin != bottom
                || lp.gravity != (Gravity.BOTTOM | Gravity.START)) {
            lp.width = width;
            lp.height = height;
            lp.setMargins(left, 0, 0, bottom);
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            lyricExpansion.setLayoutParams(lp);
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        positionLyricExpansion();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (changedView == this && visibility != VISIBLE && lyricExpanded) {
            collapseLyricExpansion(false);
        }
    }

    private Listener listener;

}
