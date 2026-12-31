package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.WirelessAdb;
import io.github.ybshayu.ns.ui.Ui;

import java.util.Calendar;

/**
 * 驾驶舱 2.0 根容器（§3.2 / §3.4）：两页（信息主页 / 壁纸页）+ 分页条 + 手势 +
 * 顶栏 + 三卡 + 三态主舞台 + 浮动 Dock + 壁纸库托盘。
 *
 * <pre>
 * DashHome (FrameLayout, 1280×720, 背景透明 —— 壁纸由 Activity 的 WallpaperView 铺底)
 * ├─ pager               水平位移的两个页面（translationX 跟手）
 * │   ├─ page0 信息主页：DashTopBar / StageHost / TileMedia / TileWeather / TileApps
 * │   └─ page1 DashWallpaper（左下时钟 + 日期）
 * ├─ PageDots             两页共用
 * ├─ DashDock             两页共用（托盘升起时被托盘盖住）
 * ├─ scrim                托盘可见时的点击关闭层
 * └─ WallpaperSheet       上滑托盘
 * </pre>
 *
 * <p>刷新模型（§3.4）：四个 {@code DataHub} Listener（Nav / Music / Car / Conn）+
 * Air / Weather 各回调一次 {@link #requestRefresh()}，同一帧内合并成一次
 * {@code refresh()}；另外有一个对齐整秒的 1s 节拍（时钟 + 进度）。**不轮询数据**。
 *
 * <p>生命周期：{@link #onAttachedToWindow} 注册监听并启动节拍，
 * {@link #onDetachedFromWindow} 全部反注册 + {@code removeCallbacks}（§10.2）。
 */
public class DashHome extends FrameLayout {

    public interface Listener {
        void onOpenApp(String pkg, String label);

        void onOpenApps();

        void onOpenSettings();

        void onOpenNav();

        void onGoHome();

        void onGoCompany();

        void onGoCustom();

        void onToggleDayNight();

        void onMusicPrev();

        void onMusicPlayPause();

        void onMusicNext();

        /** 信源芯片：原样转发给 {@code hub.selectSource(src, "mediaCard")}。 */
        void onMusicSource(int src);

        void onWeatherRefresh();

        /** 长按天气卡 → 城市选择。 */
        void onWeatherPickCity();

        /** 左下角无线 ADB IP 胶囊（点击切换无线 ADB 开关）。 */
        void onAdbClick();

        void onOpenQuickPanel();

        /** @param index 0 电话 / 1 音乐 / 2 导航 / 3 收音机 / 4 全部应用。 */
        void onDockApp(int index);

        /** 壁纸变了（Activity 走 applyWallpaper(true)）。 */
        void onWallpaperChanged();

        /** 托盘里的「导入」→ Activity 打开既有壁纸选择器。 */
        void onWallpaperImport();

        /** 常用应用空槽 → Activity 打开「更换第 slot 格」选择器。 */
        void onPickQuickApp(int slot);

        void onToast(String msg);

        /** 壁纸页双击 → 换下一张壁纸（交给 Activity 的既有翻页逻辑）。 */
        void onWallpaperNext();
    }

    private final Handler main = new Handler(Looper.getMainLooper());

    private DataHub hub;
    private Prefs prefs;
    private AppRepo appRepo;
    private Listener listener;

    /* ---- 页面 ---- */
    private final FrameLayout pager;
    private final FrameLayout page0;
    private final DashWallpaper page1;
    private int page = 0;

    /* ---- 页 0 ---- */
    private final DashTopBar topBar;
    private final StageHost stageHost;
    private final TileMedia tileMedia;
    private final TileWeather tileWeather;
    private final TileApps tileApps;

    /* ---- 共用层 ---- */
    private final LinearLayout dots;
    private final View dot0, dot1;
    private final DashDock dock;
    private final View scrim;
    private final WallpaperSheet sheet;

    private final DashSwipe swipe;

    private boolean sheetOpen;
    private boolean refreshPending;
    private boolean clockRunning;
    private boolean attached;
    private boolean carModelDirty = true;
    private final Calendar cal = Calendar.getInstance();

    /* ---- 合并刷新（同一帧只跑一次） ---- */
    private final Runnable refreshTask = new Runnable() {
        public void run() {
            refreshPending = false;
            refresh();
        }
    };

    /* ---- 1s 节拍（对齐整秒，§9.7） ---- */
    private final Runnable clockTask = new Runnable() {
        public void run() {
            if (!attached) return;
            updateClock();
            requestRefresh();
            long now = SystemClock.uptimeMillis();
            main.postDelayed(this, Math.max(16L, 1000L - (now % 1000L)));
        }
    };

    /* ---- DataHub 监听（保存引用以便反注册） ---- */
    private DataHub.NavListener navListener;
    private DataHub.MusicListener musicListener;
    private DataHub.CarListener carListener;
    private DataHub.ConnListener connListener;
    private DataHub.AirListener airListener;
    private DataHub.WeatherListener weatherListener;

    public DashHome(Context c, DataHub hub, Prefs prefs, AppRepo appRepo) {
        super(c);
        this.hub = hub;
        this.prefs = prefs;
        this.appRepo = appRepo;

        /* ---- 两页 ---- */
        pager = Ui.frame(c);
        page0 = Ui.frame(c);

        topBar = new DashTopBar(c);
        page0.addView(topBar, at(DashTokens.TB_X, DashTokens.TB_Y, DashTokens.TB_W, DashTokens.TB_H));
        topBar.setListener(new DashTopBar.Listener() {
            public void onOpenQuickPanel() {
                if (listener != null) listener.onOpenQuickPanel();
            }
        });

        stageHost = new StageHost(c);
        page0.addView(stageHost, at(DashTokens.ST_X, DashTokens.ST_Y, DashTokens.ST_W,
                DashTokens.ST_H));
        stageHost.setListener(new StageHost.Listener() {
            public void onStageChanged(int state) {
                requestRefresh();
            }
        });
        stageHost.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenNav();
            }
        });
        /* 左侧车模 / 路牌 / 转弯砖区域同样点按进高德（三态通用，与整块舞台点击同一条出口）。 */
        stageHost.setNavClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenNav();
            }
        });
        stageHost.setDestListener(new DashDestRow.Listener() {
            public void onPick(int which) {
                pickDest(which);
            }
        });

        tileMedia = new TileMedia(c);
        page0.addView(tileMedia, at(DashTokens.TM_X, DashTokens.TM_Y, DashTokens.TM_W,
                DashTokens.TM_H));
        tileMedia.setListener(new TileMedia.Listener() {
            public void onPrev() {
                if (listener != null) listener.onMusicPrev();
            }

            public void onPlayPause() {
                if (listener != null) listener.onMusicPlayPause();
            }

            public void onNext() {
                if (listener != null) listener.onMusicNext();
            }

            public void onSource(int src) {
                if (listener != null) listener.onMusicSource(src);
            }
        });

        tileWeather = new TileWeather(c);
        page0.addView(tileWeather, at(DashTokens.TW_X, DashTokens.TW_Y, DashTokens.TW_W,
                DashTokens.TW_H));
        tileWeather.setListener(new TileWeather.Listener() {
            public void onRefresh() {
                if (listener != null) listener.onWeatherRefresh();
            }

            public void onPickCity() {
                if (listener != null) listener.onWeatherPickCity();
            }
        });

        tileApps = new TileApps(c, appRepo, prefs);
        page0.addView(tileApps, at(DashTokens.TA_X, DashTokens.TA_Y, DashTokens.TA_W,
                DashTokens.TA_H));
        tileApps.setListener(new TileApps.Listener() {
            public void onAll() {
                if (listener != null) listener.onOpenApps();
            }

            public void onApp(String pkg, String label) {
                if (listener != null) listener.onOpenApp(pkg, label);
            }

            public void onPick(int slot) {
                if (listener != null) listener.onPickQuickApp(slot);
            }
        });

        page1 = new DashWallpaper(c);

        pager.addView(page0, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        pager.addView(page1, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        /* 两页并排：页 1 必须自己向右让出一整屏，否则两页重叠在同一坐标上 ——
         * 滑到页 1 时整块内容被 pager 的 translationX 一起推走，屏幕只剩空白壁纸，
         * 且空白处没有子 View 消费 DOWN，DashHome 收不到后续 MOVE/UP，手势直接失效。 */
        page1.setTranslationX(DashTokens.PAGE_W);
        addView(pager, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));

        /* ---- 分页条（[624,706,32,6]，两点居中，当前项 20×6 胶囊） ---- */
        dots = Ui.row(c);
        dots.setGravity(Gravity.CENTER_VERTICAL);
        dot0 = new View(c);
        dot1 = new View(c);
        dots.addView(dot0, Ui.lp(20, 6));
        dots.addView(dot1, Ui.lpm(6, 6, 0, 6, 0, 0, 0));
        addView(dots, Ui.flpm(60, 6, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 706, 0, 0));

        /* ---- Dock（两页共用） ---- */
        dock = new DashDock(c);
        addView(dock, at(DashTokens.DK_X, DashTokens.DK_Y, DashTokens.DK_W, DashTokens.DK_H));
        dock.setListener(new DashDock.Listener() {
            public void onAdbClick() {
                if (listener != null) listener.onAdbClick();
            }

            public void onDockApp(int index) {
                if (listener != null) listener.onDockApp(index);
            }

            public void onToggleDayNight() {
                if (listener != null) listener.onToggleDayNight();
            }

            public void onOpenQuickPanel() {
                if (listener != null) listener.onOpenQuickPanel();
            }
        });

        /* ---- 托盘关闭层 ---- */
        scrim = new View(c);
        scrim.setBackgroundColor(0x66000000);
        scrim.setVisibility(GONE);
        scrim.setClickable(true);
        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                hideSheet();
            }
        });
        addView(scrim, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));

        /* ---- 壁纸库托盘 ---- */
        sheet = new WallpaperSheet(c, prefs);
        addView(sheet, at(DashTokens.SH_X, DashTokens.SH_Y, DashTokens.SH_W, DashTokens.SH_H));
        sheet.setTranslationY(DashTokens.SH_H);
        sheet.setVisibility(GONE);
        sheet.setListener(new WallpaperSheet.Listener() {
            public void onWallpaperChanged() {
                if (listener != null) listener.onWallpaperChanged();
            }

            public void onToast(String msg) {
                if (listener != null) listener.onToast(msg);
            }

            public void onImport() {
                hideSheet();
                if (listener != null) listener.onWallpaperImport();
            }
        });

        /* ---- 手势 ---- */
        swipe = new DashSwipe(new DashSwipe.Callback() {
            public void onDrag(float dx) {
                applyOffset(dx);
            }

            public void onFlip(int toPage) {
                setPage(toPage, true);
            }

            public void onSettle(int p) {
                animateTo(p);
            }

            public void onSheetDrag(float dy) {
                if (dy <= 0f) {
                    animateSheet(0f, 160);
                } else {
                    sheet.setTranslationY(Math.min(dy, DashTokens.SH_H));
                }
            }

            public void onSheetOpen() {
                showSheet();
            }

            public void onSheetClose() {
                hideSheet();
            }

            public void onDoubleTap() {
                if (page == 1) nextWallpaper();
            }
        });

        setPage(0, false);
        updateDots();
        applyTheme();
    }

    private FrameLayout.LayoutParams at(int x, int y, int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setMargins(x, y, 0, 0);
        return lp;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /* ==================== 生命周期与数据订阅 ==================== */

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (hub != null && navListener == null) {
            navListener = new DataHub.NavListener() {
                public void onNav() {
                    requestRefresh();
                }
            };
            musicListener = new DataHub.MusicListener() {
                public void onMusic() {
                    requestRefresh();
                }
            };
            carListener = new DataHub.CarListener() {
                public void onCar() {
                    requestRefresh();
                }
            };
            connListener = new DataHub.ConnListener() {
                public void onConn() {
                    requestRefresh();
                }
            };
            airListener = new DataHub.AirListener() {
                public void onAir() {
                    requestRefresh();
                }
            };
            weatherListener = new DataHub.WeatherListener() {
                public void onWeather() {
                    requestRefresh();
                }
            };
            hub.addNavListener(navListener);
            hub.addMusicListener(musicListener);
            hub.addCarListener(carListener);
            hub.addConnListener(connListener);
            hub.addAirListener(airListener);
            hub.addWeatherListener(weatherListener);
        }
        startClock();
        requestRefresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        stopClock();
        main.removeCallbacksAndMessages(null);
        if (hub != null) {
            hub.removeNavListener(navListener);
            hub.removeMusicListener(musicListener);
            hub.removeCarListener(carListener);
            hub.removeConnListener(connListener);
            hub.removeAirListener(airListener);
            hub.removeWeatherListener(weatherListener);
        }
        navListener = null;
        musicListener = null;
        carListener = null;
        connListener = null;
        airListener = null;
        weatherListener = null;
        swipe.release();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            if (attached) startClock();
            requestRefresh();
        } else {
            stopClock();
        }
    }

    private void startClock() {
        if (clockRunning) return;
        clockRunning = true;
        main.removeCallbacks(clockTask);
        long now = SystemClock.uptimeMillis();
        main.postDelayed(clockTask, Math.max(16L, 1000L - (now % 1000L)));
        updateClock();
    }

    private void stopClock() {
        clockRunning = false;
        main.removeCallbacks(clockTask);
    }

    /** 合并同一帧内的多次刷新请求（§3.4）。 */
    public void requestRefresh() {
        if (refreshPending || !attached) return;
        /* 被内页整屏盖住时（GONE）不刷：导航中 DataHub 每秒十来条回调，
         * 看不见的界面没必要跟着重建文本。回桌面时 Activity 的 showPage 会补一拍。 */
        if (getVisibility() != VISIBLE) return;
        refreshPending = true;
        main.post(refreshTask);
    }

    /** 节拍用的时钟（与 Activity 同一份 CarClock 快照）。 */
    private void updateClock() {
        if (hub == null) return;
        long wall = System.currentTimeMillis();
        long t = hub.clock.displayTime(wall, SystemClock.elapsedRealtime());
        String hhmm;
        String dateLine;
        if (t == 0L) {
            hhmm = "--:--";
            dateLine = "正在校时";
        } else {
            cal.setTimeInMillis(t);
            hhmm = pad(cal.get(Calendar.HOUR_OF_DAY)) + ":" + pad(cal.get(Calendar.MINUTE));
            dateLine = (cal.get(Calendar.MONTH) + 1) + "月" + cal.get(Calendar.DAY_OF_MONTH)
                    + "日 " + week(cal);
        }
        topBar.setClock(hhmm, dateLine);
        page1.setClock(hhmm, dateLine);
        stageHost.setClock(hhmm, dateLine);
    }

    private static String week(Calendar c) {
        String[] W = {"日", "一", "二", "三", "四", "五", "六"};
        return "周" + W[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    private static String pad(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    /* ==================== 数据刷新 ==================== */

    private void refresh() {
        if (hub == null) return;

        /* ---- 顶栏 ---- */
        DataHub.Car car = hub.car;
        int sp = car.speed;
        topBar.setSpeed(sp < 0 ? -1 : sp);
        topBar.setLimit(hub.guide.limitedSpeed);
        DataHub.Conn conn = hub.conn;
        topBar.setConn(conn.wifi, conn.hotspot,
                conn.bluetooth || hub.isBtMusicConnected());

        DataHub.Weather w = hub.weather;
        String wmini = "";
        if (w != null && w.ok()) {
            String city = w.city == null ? "" : w.city;
            wmini = w.temp + "° " + (w.text == null ? "" : w.text)
                    + (city.length() > 0 ? " · " + city : "");
        }
        topBar.setWeather(w == null ? -1 : w.code, wmini);

        /* ---- 三态主舞台 ---- */
        stageHost.setNavState(hub.navState());
        boolean night = DashTokens.night();
        stageHost.refresh(hub, night, carModelDirty);
        carModelDirty = false;

        /* ---- 三卡 ---- */
        tileMedia.refresh(hub);
        tileWeather.refresh(hub);
        tileApps.refresh();

        /* ---- Dock 左下：无线 ADB IP（v2.0.1 起替换原空调胶囊） ---- */
        boolean adbOn = prefs != null && prefs.getAdbWifi();
        dock.setAdb(WirelessAdb.endpoint(getContext()), adbOn);
        dock.setNight(night);

        /* ---- 目的地文案（学校地址来自 Prefs） ---- */
        syncDestinations();
    }

    /** 三目的地的名称与说明（学校未设坐标 → 明确提示，不静默失败）。 */
    private void syncDestinations() {
        if (prefs == null) return;
        String schoolName = prefs.getCustomAddrName();
        boolean hasGeo = prefs.hasCustomAddrGeo();
        String text = prefs.getCustomAddrText();
        String sub;
        if (!hasGeo) {
            sub = DashDestRow.notSetText();
        } else if (text != null && text.length() > 0) {
            sub = text;
        } else {
            sub = "一键导航";
        }
        stageHost.setDest(DashDestRow.HOME, "回家", "一键导航");
        stageHost.setDest(DashDestRow.COMPANY, "公司", "一键导航");
        stageHost.setDest(DashDestRow.SCHOOL, schoolName == null ? "学校" : schoolName, sub);
    }

    private void pickDest(int which) {
        if (listener == null) return;
        if (which == DashDestRow.HOME) {
            listener.onGoHome();
        } else if (which == DashDestRow.COMPANY) {
            listener.onGoCompany();
        } else {
            if (prefs != null && prefs.hasCustomAddrGeo()) {
                listener.onGoCustom();
            } else {
                /* 学校未设坐标 → 引导去设置页填写（§5.3 空态）。 */
                listener.onToast("未设置「" + (prefs == null ? "学校" : prefs.getCustomAddrName())
                        + "」地址：请到 设置 → 常用地址 填写");
                listener.onOpenSettings();
            }
        }
    }

    /* ==================== 主题 ==================== */

    /** 昼夜切换后重刷全部配色（HomeActivity.onToggleDayNight 调用）。 */
    public void refreshTheme() {
        applyTheme();
        requestRefresh();
    }

    private void applyTheme() {
        /* 卡片底色/字色都是构造期定的，这里逐个重刷。 */
        stageHost.applyTheme();
        topBar.applyTheme();
        tileMedia.applyTheme();
        tileWeather.applyTheme();
        tileApps.applyTheme();
        dock.applyTheme();
        page1.applyTheme();
        sheet.applyTheme();
        updateDots();
    }

    /* ==================== 翻页 ==================== */

    public int pageIndex() {
        return page;
    }

    private int pageWidth() {
        int w = getWidth();
        return w > 0 ? w : DashTokens.PAGE_W;
    }

    public void setPage(int index, boolean animate) {
        if (index < 0) index = 0;
        if (index > 1) index = 1;
        if (page == index && Math.abs(pager.getTranslationX() + index * pageWidth()) < 1f) {
            updateDots();
            return;
        }
        page = index;
        swipe.setPage(index);
        if (animate) animateTo(index);
        else pager.setTranslationX(-index * pageWidth());
        updateDots();
    }

    private void animateTo(int index) {
        float target = -index * pageWidth();
        pager.animate().cancel();
        pager.animate().translationX(target).setDuration(180)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private void applyOffset(float dx) {
        float base = -page * pageWidth();
        pager.setTranslationX(base + dx);
    }

    private void updateDots() {
        if (dot0 == null || dot1 == null) return;
        styleDot(dot0, page == 0);
        styleDot(dot1, page == 1);
    }

    private void styleDot(View v, boolean on) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        int w = on ? 20 : 6;
        if (lp.width != w) {
            lp.width = w;
            v.setLayoutParams(lp);
        }
        v.setBackground(Ui.oval(on ? DashTokens.pgOn() : DashTokens.pg(), 0));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0) {
            swipe.setWidth(w);
            page1.setTranslationX(w);   // 页 1 的横向偏移始终跟随实际宽度
            if (!sheetOpen) pager.setTranslationX(-page * w);
        }
    }

    /* ==================== 壁纸库托盘 ==================== */

    public boolean isSheetOpen() {
        return sheetOpen;
    }

    public void showSheet() {
        if (sheetOpen) return;
        sheetOpen = true;
        swipe.setSheetOpen(true);
        sheet.setVisibility(VISIBLE);
        sheet.onOpen(DashTokens.night());
        sheet.setTranslationY(DashTokens.SH_H);
        sheet.animate().cancel();
        sheet.animate().translationY(0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        scrim.setVisibility(VISIBLE);
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(220).start();
    }

    public void hideSheet() {
        if (!sheetOpen) return;
        sheetOpen = false;
        swipe.setSheetOpen(false);
        sheet.animate().cancel();
        animateSheet(DashTokens.SH_H, 220);
        scrim.animate().cancel();
        scrim.animate().alpha(0f).setDuration(180).start();
    }

    private void animateSheet(float to, int duration) {
        sheet.animate().cancel();
        sheet.animate().translationY(to).setDuration(duration)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    public void run() {
                        if (!sheetOpen && sheet != null) {
                            sheet.setVisibility(GONE);
                            scrim.setVisibility(GONE);
                        }
                    }
                }).start();
    }

    /** 壁纸页双击 → 下一张（交给 WallpaperPage 的既有逻辑，不自己维护索引）。 */
    private void nextWallpaper() {
        if (listener == null) return;
        listener.onWallpaperNext();
    }

    /* ==================== 手势分发 ==================== */

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (swipe.dispatch(ev)) return true;
        return super.dispatchTouchEvent(ev);
    }

    /**
     * 空白区域（壁纸页整屏、卡片间隙）也要能起手滑：DOWN 落在没有子 View 消费的地方时，
     * 这里必须回 true，父容器才会把后续 MOVE/UP 继续派发到本容器 —— 否则父 ViewGroup
     * 一旦发现 DOWN 没人接，之后的事件就只走它自己的 onTouchEvent，永远到不了 DashSwipe
     * （表现为「能滑到壁纸页、在壁纸页上怎么滑都滑不回来」）。
     */
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        return true;
    }

    /* ==================== 对外刷新钩子 ==================== */

    /** 常用应用变了（选择器关闭后）→ 立刻重读。 */
    public void refreshApps() {
        tileApps.refresh();
        requestRefresh();
    }

    /** 车模换了（导入 / 恢复默认后）→ 下一拍强制重新 load。 */
    public void refreshCarModel() {
        carModelDirty = true;
        requestRefresh();
    }

    /** 学校地址改了（设置页返回）→ 立刻重刷目的地文案。 */
    public void refreshDestinations() {
        syncDestinations();
    }

    /** 壁纸变了 → 托盘里的「当前项」可能变了。 */
    public void refreshWallpaperSheet() {
        if (sheetOpen) sheet.rebuild();
    }
}
