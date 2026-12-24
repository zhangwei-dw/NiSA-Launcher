package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.R;
import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.Vec;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 极简模式·天气应用卡 —— 结构对齐原型 v2（.waTop / .waDiv / .waPager / .waDots）：
 *
 * <pre>
 * 上半：日期 19 bold（居中）→ 天气行（图标 36 琥珀 + 温度 46 bold + 天气 15）→ 说明 11
 * 分隔线 1px
 * 下半：应用网格横滑翻页（收起 2 列×3 行 = 6/页，展开 3 列×3 行 = 9/页，底部圆点）
 * </pre>
 *
 * 排序沿用首页应用卡的常用优先规则（AppCard 同款 DEFAULT_FAV 兜底）。
 * 翻页区改成**上下滑动**（v1.9.16），横滑交还给主页翻页，不再抢手势。
 */
public class MinimAppCard extends RoundedCard implements AppRepo.Listener {

    public interface Listener {
        void onApp(AppRepo.Entry e);
        void onWeatherRefresh();
    }

    private static final String[] DEFAULT_FAV = {
            "com.autonavi.amapauto", "cn.kuwo.kwmusiccar",
            "com.iflytek.cutefly.speechclient", "com.hsae.d531mc.airconditioner"};

    private final TextView clock;
    private final TextView date;
    /** v2.0.0：定位城市（跟随天气城市）。 */
    private final TextView location;
    private final ImageView wxIco;
    private final TextView temp;
    private final TextView tempUnit;
    private final TextView wx;
    private final TextView meta;
    private final TextView update;
    private final FrameLayout pager;
    private final LinearLayout strip;
    private final LinearLayout dots;

    private final AppRepo repo;
    private final Prefs prefs;
    private Listener listener;

    private int cols = 2;
    /** v2.9.12：每页行数由 3 改 2 —— 右侧应用区每页 2×2=4 个图标，上下滑动翻页。 */
    private static final int ROWS = 2;
    /** v2.9.12：图标双击才打开（380ms 内同图标两击），避免行车中误触。 */
    private static final long DOUBLE_TAP_MS = 380L;
    private String lastTapPkg;
    private long lastTapAt;
    private int page;
    private int builtW = -1;
    private int builtH = -1;
    private float sc = 1f;
    /** v1.9.29：页面不可见时应用列表/尺寸变化先记脏，显示时再重建。 */
    private boolean dirty = true;
    /** v1.9.30：已构建的应用列表签名，onShown 时兜底检查通知是否漏掉。 */
    private String builtAppKey;
    /** v1.9.30：图标未加载完时的有限重试次数。 */
    private int iconRetry;
    /** v1.9.29：天气增量更新缓存（每秒刷新，内容没变就不 setText/setImageResource）。 */
    private String lastWeatherKey;

    public MinimAppCard(Context c, AppRepo repo, Prefs prefs) {
        super(c);
        this.repo = repo;
        this.prefs = prefs;
        setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                io.github.ybshayu.ns.ui.minim.MinimSkin.night()
                        ? new int[]{0xFF202A38, 0xFF263140}
                        : new int[]{0xFFFFFFFF, 0xFFFBFAFA}));
        MinimSkin.tintCardBg(this);   // v2.8.2 昼间雾灰

        LinearLayout col = Ui.col(c);
        col.setPadding(20, 16, 20, 12);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* ---- 上半：时间在上、天气在下，两块各自撑满（v1.9.27） ---- */
        LinearLayout info = Ui.col(c);

        /* 时间块：大时钟 + 日期，整体居中，纵向撑满上半区 */
        LinearLayout timeBlock = Ui.col(c);
        timeBlock.setGravity(Gravity.CENTER);
        clock = Ui.text(c, "--:--", 96, MinimSkin.tx(), true);
        clock.setIncludeFontPadding(false);
        clock.setGravity(Gravity.CENTER);   // v1.9.27：该 View 是整行宽，必须自己居中
        timeBlock.addView(clock);
        date = Ui.text(c, "", 28, MinimSkin.tx(), true);
        date.setSingleLine(true);
        date.setEllipsize(android.text.TextUtils.TruncateAt.END);
        /* v2.0.0：定位城市和日期同一行，避免在时间块里再加一行把卡片挤爆。 */
        LinearLayout dateRow = Ui.row(c);
        dateRow.setGravity(Gravity.CENTER_VERTICAL);
        dateRow.addView(date);
        location = Ui.text(c, "", 18, MinimSkin.tx2(), false);
        location.setSingleLine(true);
        location.setEllipsize(android.text.TextUtils.TruncateAt.END);
        location.setMaxWidth(100);
        dateRow.addView(location, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 10, 0, 0, 0));
        timeBlock.addView(dateRow, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 6, 0, 0));
        info.addView(timeBlock, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1.1f));

        /* 天气块：图标+温度+天气（居中一行），风向/更新时间（左右顶边） */
        LinearLayout weatherBlock = Ui.col(c);
        weatherBlock.setGravity(Gravity.CENTER);
        LinearLayout wrow = Ui.row(c);
        wrow.setGravity(Gravity.CENTER);
        wxIco = new ImageView(c);
        wxIco.setScaleType(ImageView.ScaleType.FIT_CENTER);
        wrow.addView(wxIco, Ui.lp(72, 72));
        temp = Ui.text(c, "--", 84, MinimSkin.tx(), true);
        temp.setIncludeFontPadding(false);
        wrow.addView(temp, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));
        tempUnit = Ui.text(c, "℃", 24, MinimSkin.tx2(), false);
        wrow.addView(tempUnit);
        wx = Ui.text(c, "", 30, MinimSkin.tx2(), false);
        wx.setSingleLine(true);
        wx.setIncludeFontPadding(false);
        wrow.addView(wx, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));
        weatherBlock.addView(wrow, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout mrow = Ui.row(c);
        mrow.setGravity(Gravity.CENTER_VERTICAL);
        meta = Ui.text(c, "点天气可手动刷新", 18, MinimSkin.tx3(), false);
        meta.setSingleLine(true);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        meta.setPadding(0, 4, 0, 4);
        meta.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onWeatherRefresh();
            }
        });
        /* v1.9.29：左侧风向占剩余宽度，右侧更新时间固定右对齐。
         * 原来用“meta + spacer + update”，卡片稍窄时 meta 会被挤出卡片左缘
         * （换槽后看到的“北”字缺失就是这条路径）。 */
        mrow.addView(meta, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        update = Ui.text(c, "", 18, MinimSkin.tx3(), false);
        update.setSingleLine(true);
        update.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mrow.addView(update);
        weatherBlock.addView(mrow, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        info.addView(weatherBlock, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        col.addView(info, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 0, 0, 0));

        col.addView(Ui.divider(c, LayoutParams.MATCH_PARENT, 1, MinimSkin.divider()),
                Ui.lpm(LayoutParams.MATCH_PARENT, 1, 0, 0, 10, 0, 10));

        /* ---- 下半：应用翻页（weight 1，与上半各占一半） ----
         * v1.9.16：改**上下翻页**——左右翻页会和主页横滑抢手势。 */
        pager = new PagerFrame(c);
        strip = Ui.col(c);
        pager.addView(strip, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(pager, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 2, 0, 0));

        dots = Ui.row(c);
        dots.setGravity(Gravity.CENTER);
        col.addView(dots, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 2));

        repo.addListener(this);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    @Override
    public void onAppsChanged() {
        iconRetry = 0;
        rebuild();
    }

    /** 常用应用改了（应用页图钉）时由 HomeScreen.refreshApps 驱动。 */
    public void refresh() {
        iconRetry = 0;
        rebuild();
    }

    /** 换主题时颜色重刷（MinimHome.rebuild 会重建整页，这里兜底）。 */
    public void setDate(String text) {
        date.setText(text);
    }

    /** 极简页的大时钟（顶栏隐藏后由这里补时间）。 */
    public void setClock(String hhmm) {
        clock.setText(hhmm);
    }

    public void setExpanded(boolean exp) {
        /* v2.9.12：列数固定 2 列（每页 4 个图标，滑动翻页）；展开只放大图标/文字，
         * 依旧 post 到下一帧等卡宽稳定后重建网格。 */
        float want = exp ? 1.22f : 1f;
        if (Math.abs(sc - want) < 0.01f) return;
        sc = want;
        post(new Runnable() {
            public void run() {
                rebuild();
            }
        });
    }

    /** 天气刷新（HomeScreen.updateWeather 驱动）。 */
    public void update(DataHub hub) {
        DataHub.Weather w = hub.weather;
        StringBuilder wind = new StringBuilder();
        if (w.usable()) {
            if (w.windDir != null && w.windDir.length() > 0) {
                wind.append(w.windDir);
                if (!w.windDir.endsWith("风")) wind.append("风");
                wind.append(" ");
            }
            if (w.windPower != null && w.windPower.length() > 0) wind.append(w.windPower).append(" 级");
        }
        String key = w.usable()
                ? w.temp + "|" + w.text + "|" + wind + "|" + w.city + "|" + w.reportTime
                : (w.loading ? "loading" : "none");
        if (key.equals(lastWeatherKey)) return;   // v1.9.29：内容没变就不碰 View
        lastWeatherKey = key;

        /* 天气图标：IconPaths 矢量（高德 weather_code 映射，与其它页同源）。
         * 走 Vec.minim（1.7 描边 + 昼夜取色），与其它主页渲染参数一致；
         * 早先手写版本线宽被缩放系数二次放大、颜色缺失，看起来又黑又粗。 */
        wxIco.setImageBitmap(Vec.minim(io.github.ybshayu.ns.ui.IconPaths.weather(w.usable() ? w.code : -1),
                72, MinimSkin.tx(), MinimSkin.tx()));
        if (w.usable()) {
            Ui.setText(temp, String.valueOf(w.temp));
            tempUnit.setVisibility(VISIBLE);
            Ui.setText(wx, w.text);
            Ui.setText(location, w.city);
            Ui.setText(meta, wind.length() > 0 ? wind.toString() : (w.city + " · 点击刷新"));
            Ui.setText(update, w.reportTime != null && w.reportTime.length() >= 16
                    ? w.reportTime.substring(11, 16) + " 更新" : "");
        } else if (w.loading) {
            Ui.setText(temp, "--");
            tempUnit.setVisibility(GONE);
            Ui.setText(wx, "");
            Ui.setText(location, "");
            Ui.setText(meta, "天气获取中…");
            Ui.setText(update, "");
        } else {
            Ui.setText(temp, "--");
            tempUnit.setVisibility(GONE);
            Ui.setText(wx, "");
            Ui.setText(location, "");
            Ui.setText(meta, "天气暂无 · 点击重试");
            Ui.setText(update, "");
        }
    }

    /** 页面重新可见时调用（v1.9.29）。 */
    public void onShown() {
        if (dirty || strip.getChildCount() == 0
                || builtW != pager.getWidth() || builtH != pager.getHeight()
                || builtAppKey == null || !builtAppKey.equals(appKey(ordered()))) {
            rebuild();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        /* v1.0.2 第 5 项：换槽/展开导致卡片尺寸变化时按新尺寸重建网格。
         * post 到下一帧而不是在 layout 回调里直接增删子 View，
         * 避免布局过程中 requestLayout 的新一轮时序问题（空白网格的来源之一）。 */
        if (w > 0 && h > 0 && (w != builtW || h != builtH) && isAttachedToWindow()) {
            post(new Runnable() {
                public void run() {
                    rebuild();
                }
            });
        }
    }

    /** 应用翻页区是否覆盖该坐标（MinimHome 决定要不要拦截横滑）。 */
    /** v1.9.16：翻页已改成上下滑动，横滑不再由应用卡拦截（交还主页翻页）。 */
    public boolean handlesHorizontal(int x, int y) {
        return false;
    }

    private int pageCount() {
        int per = cols * ROWS;
        int n = ordered().size();
        return Math.max(1, (n + per - 1) / per);
    }

    private int clampPage(int p) {
        return Math.max(0, Math.min(pageCount() - 1, p));
    }

    private void snap() {
        lastTapPkg = null;
        lastTapAt = 0;
        strip.animate().translationY(-page * pager.getHeight()).setDuration(180).start();
        paintDots();
    }

    private void paintDots() {
        for (int i = 0; i < dots.getChildCount(); i++) {
            dots.getChildAt(i).setBackground(Ui.oval(i == page ? MinimSkin.acc() : MinimSkin.tx3(), 0));
        }
    }

    private ArrayList<AppRepo.Entry> ordered() {
        List<AppRepo.Entry> all = repo.apps();
        ArrayList<String> fav = prefs != null ? prefs.getFavApps() : new ArrayList<String>();
        String[] favOrder = !fav.isEmpty() ? fav.toArray(new String[0]) : DEFAULT_FAV;
        ArrayList<AppRepo.Entry> out = new ArrayList<AppRepo.Entry>();
        Set<String> used = new HashSet<String>();
        for (String pkg : favOrder) {
            for (AppRepo.Entry e : all) {
                if (e.pkg.equals(pkg) && used.add(pkg)) out.add(e);
            }
        }
        for (AppRepo.Entry e : all) if (!used.contains(e.pkg)) out.add(e);
        return out;
    }

    /** v1.9.30：应用列表签名，用于 onShown 兜底检查。 */
    private static String appKey(List<AppRepo.Entry> apps) {
        StringBuilder sb = new StringBuilder();
        for (AppRepo.Entry e : apps) sb.append(e.pkg).append('|').append(e.label).append(';');
        return sb.toString();
    }

    private void rebuild() {
        /* v1.9.22：卡片被相邻卡展开“吃掉位置”而不可见时不要空转——
         * pager 宽度为 0，原来的 post 重试会一直排队。等重新显示时
         * onShown() 会再触发一次。 */
        if (!isAttachedToWindow() || getVisibility() != VISIBLE) {
            dirty = true;
            return;
        }
        int w = pager.getWidth(), h = pager.getHeight();
        if (w <= 0 || h <= 0) {
            dirty = true;
            post(new Runnable() {
                public void run() {
                    rebuild();
                }
            });
            return;
        }
        builtW = w;
        builtH = h;
        ArrayList<AppRepo.Entry> apps = ordered();
        builtAppKey = appKey(apps);
        int missingIcons = 0;
        for (int i = 0; i < apps.size(); i++) {
            if (repo.iconOf(apps.get(i)) == null) missingIcons++;
        }
        int per = cols * ROWS;
        int pages = Math.max(1, (apps.size() + per - 1) / per);
        page = clampPage(Math.min(page, pages - 1));

        strip.removeAllViews();
        lastTapPkg = null;
        Context c = getContext();
        int tileW = w / cols;
        int rows = ROWS;
        int rowH = Math.max(64, h / rows);
        for (int p = 0; p < pages; p++) {
            GridLayout grid = new GridLayout(c);
            grid.setColumnCount(cols);
            grid.setRowCount(rows);
            for (int i = p * per; i < Math.min(apps.size(), (p + 1) * per); i++) {
                View tile = tile(c, apps.get(i), tileW);
                GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
                lp.width = tileW;
                lp.height = rowH;
                grid.addView(tile, lp);
            }
            FrameLayout f = Ui.frame(c);
            f.addView(grid, new FrameLayout.LayoutParams(w, h));
            strip.addView(f, new LinearLayout.LayoutParams(w, h));
        }
        FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) strip.getLayoutParams();
        slp.width = w;
        slp.height = h * pages;
        strip.requestLayout();
        strip.setTranslationY(-page * h);

        dots.removeAllViews();
        for (int i = 0; i < pages; i++) {
            View d = new View(c);
            d.setBackground(Ui.oval(i == page ? MinimSkin.acc() : MinimSkin.tx3(), 0));
            dots.addView(d, Ui.lpm(5, 5, 0, 0, 0, i == 0 ? 0 : 6, 0));
        }
        dirty = false;
        /* v1.9.30：图标还没加载完时有限重试，避免通知漏掉后一直显示占位图。 */
        if (missingIcons > 0 && iconRetry < 2) {
            iconRetry++;
            postDelayed(new Runnable() {
                public void run() {
                    if (isAttachedToWindow()) rebuild();
                }
            }, 700);
        } else if (missingIcons == 0) {
            iconRetry = 0;
        }
    }

    private View tile(Context c, final AppRepo.Entry e, int tileW) {
        LinearLayout box = Ui.col(c);
        box.setGravity(Gravity.CENTER);
        box.setPadding(4, 8, 4, 8);
        box.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                /* v2.9.12：双击图标才打开应用；单击无动作（防行车误触）。 */
                long now = SystemClock.uptimeMillis();
                if (e.pkg.equals(lastTapPkg) && now - lastTapAt <= DOUBLE_TAP_MS) {
                    lastTapPkg = null;
                    lastTapAt = 0;
                    if (listener != null) listener.onApp(e);
                } else {
                    lastTapPkg = e.pkg;
                    lastTapAt = now;
                }
            }
        });
        FrameLayout iconWrap = Ui.frame(c);
        // 原型 .apTile .ico 的底就是 var(--topbg)（与顶部卡同一种玻璃底，昼夜各自明显）
        iconWrap.setBackground(Ui.glass(13f, MinimSkin.iconFill(), MinimSkin.panelBrd()));
        Drawable sys = repo.iconOf(e);
        if (sys != null) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(sys);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconWrap.addView(iv, Ui.flGravity(44, 44, Gravity.CENTER));
        } else {
            /* v1.9.30：加载中的占位图用应用名首字，比通用线条图标更容易辨认。 */
            TextView ph = Ui.text(c,
                    e.label != null && e.label.length() > 0 ? e.label.substring(0, 1) : "?",
                    22, MinimSkin.tx2(), true);
            ph.setGravity(Gravity.CENTER);
            iconWrap.addView(ph, Ui.flGravity(44, 44, Gravity.CENTER));
        }
        box.addView(iconWrap, Ui.lp((int) (50 * sc), (int) (50 * sc)));
        TextView t = Ui.text(c, e.label, (int) (11 * sc), MinimSkin.tx2(), false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setMaxWidth(Math.max(40, tileW - 14));
        box.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 6, 0, 0));
        return box;
    }

    /**
     * 翻页容器：**上下滑动**自己吃（v1.9.16），点击留给里面的应用 tile。
     * 横滑不再由这里拦截，交给主页翻页；因此也不会和主页横滑冲突。
     */
    private class PagerFrame extends FrameLayout {
        private float dx0, dy0;

        PagerFrame(Context c) {
            super(c);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dx0 = ev.getX();
                    dy0 = ev.getY();
                    return false;
                case MotionEvent.ACTION_MOVE:
                    float dx = ev.getX() - dx0, dy = ev.getY() - dy0;
                    return Math.abs(dy) > 16 && Math.abs(dy) > Math.abs(dx) * 1.3f;
                default:
                    return false;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int h = getHeight();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dy0 = ev.getY();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = ev.getY() - dy0;
                    float base = -page * h;
                    float lim = (pageCount() - 1) * h + 60;
                    strip.setTranslationY(Math.max(-lim, Math.min(60, base + dy)));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = ev.getY() - dy0;
                    if (Math.abs(dy) > 44) page = clampPage(page + (dy < 0 ? 1 : -1));
                    snap();
                    return true;
                }
                default:
                    return false;
            }
        }
    }
}
