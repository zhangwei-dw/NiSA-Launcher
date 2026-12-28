package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.TrafficSignal;
import io.github.ybshayu.ns.preview.TrafficReplay;
import io.github.ybshayu.ns.ui.IconAssets;
import io.github.ybshayu.ns.ui.Tokens;

/**
 * 信息页（第二屏）——「巡航信息板」，Phase 1/2 重构版。
 *
 * <p>「左驾驶 / 右座舱」单一信息源：任一驾驶数据只出现一次，消除旧版
 * 4 chips + laneRow + camTip 与左栏的车速/限速/电子眼/车道/红灯重复。
 * <ul>
 *   <li>左栏驾驶安全区（Tier A 恒暗）：① 主导航指令 ② 三方向灯胶囊
 *       ③ 车道条 ④ 车速·限速·电子眼；
 *   <li>右栏座舱服务区：⑤ 天气+快捷入口 ⑥ 音乐卡。
 * </ul>
 *
 * <p>配色全部走 {@link Tokens}（昼夜 + 10 槽用户自定义），替换旧版硬编码
 * 紫蓝渐变与 #5AB6FF。斜体仅车速与倒计时；描边仅 1 / 1.5px；卡片无外投影。
 *
 * <p><b>数据来源</b>：全部读 {@link DataHub}，不直接接收广播。三枚胶囊优先读
 * 巡航补丁 lightsData 恢复的 {@link DataHub#trafficSignals()}，其次是内置回放
 * {@link TrafficReplay}，最后是原生 60073 扁平单灯（中间槽「当前信号」，不拼造三方向）。
 *
 * <p><b>性能</b>：单个 View、一次 onDraw 画完整屏；{@link #update(DataHub)} 用状态串
 * 去重，内容没变不 invalidate；渐变/箭头 Drawable 缓存复用。
 */
public class CruiseBoard extends View {

    public interface Listener {
        void onOpenNav();
        void onSearch();
        void onGoHome();
        void onGoCompany();
        void onMusicToggle();
    }

    /* ---------- 设计空间 1280×720（8px 栅格；顶栏 60，底部 24） ---------- */
    private static final float DW = 1280f, DH = 720f;
    private static final float LX = 24f, LW = 660f;
    private static final float RX = 700f, RW = 556f;
    private static final float GAP = 16f;

    /* 左栏驾驶安全区 ①~④ */
    private static final float NAV_Y = 76f, NAV_H = 192f;
    private static final float CAP_Y = 284f, CAP_H = 88f;
    private static final float LANE_Y = 388f, LANE_H = 96f;
    private static final float SPEED_Y = 500f, SPEED_H = 196f;
    /* 右栏座舱服务区 ⑤⑥ */
    private static final float WEA_Y = 76f, WEA_H = 196f;
    private static final float MUS_Y = 288f, MUS_H = 408f;

    private static final float CAP_GAP = 12f;
    private static final float CAP_W = (LW - CAP_GAP * 2f) / 3f;
    private static final float R = Tokens.R_CARD;      // 22
    private static final float R_SUB = Tokens.R_SUB;   // 18

    private static final Typeface BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private static final Typeface ITALIC = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC);

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF inner = new RectF();
    private final Path glyph = new Path();
    /** 车道箭头 Drawable 缓存（最多 8 条），按 backIcon 复用。 */
    private final Drawable[] laneDraw = new Drawable[8];
    private final int[] laneIcon = new int[8];
    private int heroIcon = -100;
    private Drawable heroDraw;

    private Listener listener;
    private boolean navInfoEnabled = true;
    private LinearGradient backdrop;
    private int backdropW = -1, backdropH = -1, backdropNight = -1;

    /* P1-10：每帧分配缓存。原 drawCapsules 每帧 new LinearGradient ×3（带 x 坐标无法跨位置
     * 复用），drawPrimaryNavCard / drawLanes 每帧 setColorFilter(color) 新建 ColorFilter。 */
    private final int[] capHi = new int[4];
    private final int[] capLo = new int[4];
    private final LinearGradient[] capGrad = new LinearGradient[4];
    private int capNext;
    private final int[] tintColors = new int[4];
    private final PorterDuffColorFilter[] tintFilters = new PorterDuffColorFilter[4];
    private int tintNext;
    private final Paint.FontMetrics fmBuf = new Paint.FontMetrics();

    /** 垂直渐变与 x 无关，按 (hi,lo) 缓存即可跨三枚胶囊复用。 */
    private LinearGradient capsuleGradient(int hi, int lo) {
        for (int i = 0; i < capGrad.length; i++) {
            if (capGrad[i] != null && capHi[i] == hi && capLo[i] == lo) return capGrad[i];
        }
        LinearGradient g = new LinearGradient(0, CAP_Y, 0, CAP_Y + CAP_H, hi, lo,
                Shader.TileMode.CLAMP);
        int slot = capNext++ & 3;
        capHi[slot] = hi;
        capLo[slot] = lo;
        capGrad[slot] = g;
        return g;
    }

    private PorterDuffColorFilter tintOf(int color) {
        for (int i = 0; i < tintFilters.length; i++) {
            if (tintFilters[i] != null && tintColors[i] == color) return tintFilters[i];
        }
        PorterDuffColorFilter f = new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN);
        int slot = tintNext++ & 3;
        tintColors[slot] = color;
        tintFilters[slot] = f;
        return f;
    }

    /* ---------- 由 update() 灌入的显示快照 ---------- */
    private TrafficSignal[] sigs = TrafficSignal.EMPTY;
    private DataHub.Lane[] lanes = new DataHub.Lane[0];
    private int navDir = TrafficSignal.UNKNOWN;
    private int hero = -1;
    private int speed = -1, limit = -1, junctionDis = -1;
    private int routeRemainDis = -1, routeRemainTime = -1;
    private int cameraDist = -1, cameraType = -1;
    private String road = "", navState = "", laneAdvice = "";
    private String weaTemp = "", weaText = "", weaSub = "", weaCity = "";
    private String mTitle = "", mArtist = "", mLyric = "", mPos = "", mDur = "";
    private float mProgress;
    private Bitmap mCover;
    private boolean mPlaying;
    private String lastState = null;

    public CruiseBoard(Context c) {
        super(c);
        setClickable(true);
        setContentDescription("巡航信息板");
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 设置页「信息页显示驾驶信息」开关。关掉时只留天气/音乐两块。 */
    public void setNavInfoEnabled(boolean on) {
        if (navInfoEnabled == on) return;
        navInfoEnabled = on;
        invalidate();
    }

    /**
     * 由 NavPanels.updateNav() 每秒调用。全部字段先就地取材，再用一份状态串去重：
     * 只有真正变化才 invalidate，避免 1 秒 tick 无谓重绘整屏。
     */
    public void update(DataHub hub) {
        if (hub == null) return;
        TrafficSignal[] replay = TrafficReplay.signalSnapshot(hub);
        TrafficSignal[] pack = replay != null ? replay : hub.trafficSignals();
        if (pack.length == 0 && hub.tlVisible()) {
            synchronized (hub.tl) {
                pack = new TrafficSignal[]{new TrafficSignal(TrafficSignal.UNKNOWN,
                        hub.tl.status, hub.tl.leftNow())};
            }
        }
        DataHub.Guide g = hub.guide;
        int icon = g.newIcon >= 0 ? g.newIcon : g.icon;
        int dir = hub.navigating() ? TrafficSignal.navigationDirection(icon)
                : TrafficSignal.UNKNOWN;

        DataHub.Music m = hub.now != null ? hub.now : hub.music;
        DataHub.Weather w = hub.weather;

        StringBuilder sb = new StringBuilder(256);
        for (TrafficSignal s : pack) {
            sb.append(s.direction).append(':').append(s.status).append(':').append(s.seconds).append('|');
        }
        int spd = hub.car.speed > 0 ? hub.car.speed : g.curSpeed;
        int lim = g.limitedSpeed > 0 ? g.limitedSpeed
                : g.cameraSpeed > 0 ? g.cameraSpeed : -1;
        int jd = g.segRemainDis > 0 ? g.segRemainDis : -1;
        int rd = -1;
        for (TrafficSignal s : pack) {
            if (s.status == 1 && s.seconds > 0) { rd = s.seconds; break; }
        }
        String roadName = firstNonEmpty(g.cruiseRoad, g.curRoad, g.nextRoad, "开启巡航");
        String state = (hub.navigating() ? "导航中" : hub.cruising() ? "巡航中" : "就绪")
                + " · " + (spd > 0 ? spd : 0) + " km/h";
        String advice = "";
        DataHub.Lane[] ls = hub.laneVisible() ? hub.lanes : new DataHub.Lane[0];
        if (ls == null) ls = new DataHub.Lane[0];
        StringBuilder chosen = new StringBuilder();
        for (int i = 0; i < ls.length; i++) {
            if (ls[i] != null && ls[i].advised) {
                if (chosen.length() > 0) chosen.append('、');
                chosen.append(i + 1);
            }
        }
        if (chosen.length() > 0) advice = "请走第 " + chosen + " 车道";
        sb.append(dir).append('|').append(icon).append('|').append(spd).append('|').append(lim)
                .append('|').append(jd).append('|').append(g.routeRemainDis)
                .append('|').append(g.routeRemainTime).append('|').append(rd).append('|')
                .append(g.cameraDist).append('|').append(g.cameraType).append('|')
                .append(roadName).append('|').append(state).append('|').append(advice).append('|');
        for (int i = 0; i < ls.length && i < 8; i++) {
            DataHub.Lane l = ls[i];
            sb.append(l == null ? -1 : l.backIcon).append(l != null && l.advised ? 'a' : 'n');
        }
        sb.append('|');
        boolean wOk = w != null && w.usable();
        if (wOk) {
            sb.append(w.code).append('|').append(w.temp).append('|').append(w.text).append('|')
                    .append(w.tempMin).append('|').append(w.tempMax).append('|')
                    .append(w.windDir).append('|').append(w.windPower).append('|')
                    .append(w.reportTime).append('|');
        } else sb.append("noweather|");
        int pos = m != null ? m.progressSec() : 0;
        long dur = m != null ? m.durationMs / 1000L : 0L;
        sb.append(m == null ? "" : m.title).append('|')
                .append(m == null ? "" : m.artist).append('|')
                .append(m == null ? "" : m.album).append('|')
                .append(m == null ? "" : m.lyricLine).append('|')
                .append(pos).append('|').append(dur).append('|')
                .append(m == null ? 0 : System.identityHashCode(m.cover)).append('|')
                .append(m != null && m.playing).append('|').append(navInfoEnabled)
                .append('|').append(Tokens.night() ? 1 : 0);

        String stateStr = sb.toString();
        if (stateStr.equals(lastState)) return;
        lastState = stateStr;

        sigs = pack;
        lanes = ls;
        navDir = dir;
        hero = icon;
        speed = spd;
        limit = lim;
        junctionDis = jd;
        routeRemainDis = g.routeRemainDis;
        routeRemainTime = g.routeRemainTime;
        cameraDist = g.cameraDist;
        cameraType = g.cameraType;
        road = roadName;
        navState = state;
        laneAdvice = advice;
        if (wOk) {
            weaTemp = w.temp + "°";
            weaText = w.text == null ? "" : w.text;
            weaCity = w.city == null ? "" : w.city;
            StringBuilder sub2 = new StringBuilder();
            if (w.tempMin != Integer.MIN_VALUE && w.tempMax != Integer.MIN_VALUE) {
                sub2.append(w.tempMin).append("°–").append(w.tempMax).append("°");
            }
            if (w.windDir != null && w.windDir.length() > 0) {
                if (sub2.length() > 0) sub2.append(" · ");
                sub2.append(w.windDir);
                if (!w.windDir.endsWith("风")) sub2.append("风");
            }
            if (w.windPower != null && w.windPower.length() > 0) {
                if (sub2.length() > 0) sub2.append(' ');
                sub2.append(w.windPower).append("级");
            }
            if (w.reportTime != null && w.reportTime.length() > 0) {
                if (sub2.length() > 0) sub2.append(" · ");
                sub2.append(shortTime(w.reportTime)).append(" 更新");
            }
            weaSub = sub2.toString();
        } else {
            weaTemp = "--°";
            weaText = "天气获取中";
            weaCity = "";
            weaSub = "";
        }
        mTitle = m == null ? "" : nz(m.title);
        String artist = m == null ? "" : nz(m.artist);
        String album = m == null ? "" : nz(m.album);
        mArtist = artist.length() > 0 && album.length() > 0 ? artist + " · " + album : artist;
        mLyric = m == null ? "" : nz(m.lyricLine);
        mPos = fmtClock(pos);
        mDur = fmtClock((int) dur);
        mProgress = dur > 0 ? Math.max(0f, Math.min(1f, pos / (float) dur)) : 0f;
        mCover = m == null ? null : m.cover;
        mPlaying = m != null && m.playing;
        invalidate();
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && v.length() > 0) return v;
        return "";
    }

    private static String shortTime(String t) {
        int i = t.lastIndexOf(' ');
        String tail = i >= 0 ? t.substring(i + 1) : t;
        return tail.length() > 5 ? tail.substring(0, 5) : tail;
    }

    private static String fmtClock(int sec) {
        if (sec < 0) sec = 0;
        return String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
    }

    private static String fmtDis(int m) {
        if (m <= 0) return "—";
        return m >= 1000 ? String.format(Locale.US, "%.1fkm", m / 1000.0) : m + "m";
    }

    private static String fmtKm(int m) {
        if (m <= 0) return "—";
        return String.format(Locale.US, "%.1f", m / 1000.0);
    }

    /* ==================================================================== 绘制 */

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        canvas.save();
        float sx = w / DW, sy = h / DH;
        canvas.scale(sx, sy);
        drawBackdrop(canvas);
        /* 设置页关掉「信息页显示驾驶信息」时只留天气/音乐两块。 */
        if (navInfoEnabled) {
            drawPrimaryNavCard(canvas);
            drawCapsules(canvas);
            drawLanePanel(canvas);
            drawSpeedPanel(canvas);
        } else {
            /* 开关关闭后驾驶区不跳转，留一块安静的座舱扩展背景，避免音乐卡悬空。 */
        }
        drawWeatherCard(canvas);
        drawMusicCard(canvas);
        canvas.restore();
    }

    private void drawBackdrop(Canvas c) {
        boolean n = Tokens.night();
        if (backdrop == null || backdropW != getWidth() || backdropH != getHeight()
                || backdropNight != (n ? 1 : 0)) {
            backdropW = getWidth();
            backdropH = getHeight();
            backdropNight = n ? 1 : 0;
            backdrop = new LinearGradient(0, 0, DW * 0.35f, DH,
                    Tokens.bgTop(), Tokens.bgBottom(), Shader.TileMode.CLAMP);
        }
        p.setStyle(Paint.Style.FILL);
        p.setShader(backdrop);
        box.set(0, 0, DW, DH);
        c.drawRect(box, p);
        p.setShader(null);
        /* 远山剪影：只在玻璃卡下面透出来，两笔多边形，零额外位图。 */
        p.setColor(Tokens.silhouette1());
        glyph.reset();
        glyph.moveTo(0, 470); glyph.lineTo(160, 330); glyph.lineTo(300, 430);
        glyph.lineTo(470, 300); glyph.lineTo(680, 470); glyph.lineTo(680, DH);
        glyph.lineTo(0, DH); glyph.close();
        c.drawPath(glyph, p);
        p.setColor(Tokens.silhouette2());
        glyph.reset();
        glyph.moveTo(760, 560); glyph.lineTo(980, 400); glyph.lineTo(1180, 530);
        glyph.lineTo(DW, 450); glyph.lineTo(DW, DH); glyph.lineTo(760, DH);
        glyph.close();
        c.drawPath(glyph, p);
    }

    /** ① 主导航指令卡：96 转向箭头 + 40 距离 + 24 路名 + 18 剩余/ETA。 */
    private void drawPrimaryNavCard(Canvas c) {
        glass(c, LX, NAV_Y, LW, NAV_H, Tokens.surfaceGlass(), R);
        float size = 96f;
        if (hero != heroIcon) {
            heroIcon = hero;
            int res = IconAssets.hero(hero);
            heroDraw = res == 0 ? null : getResources().getDrawable(res).mutate();
        }
        Drawable d = heroDraw;
        if (d != null) {
            d.setColorFilter(tintOf(Tokens.tx()));
            d.setBounds((int) (LX + 20f), (int) (NAV_Y + 48f),
                    (int) (LX + 20f + size), (int) (NAV_Y + 48f + size));
            d.draw(c);
        } else {
            drawArrow(c, navDir == TrafficSignal.UNKNOWN ? TrafficSignal.STRAIGHT : navDir,
                    LX + 20f + size / 2f, NAV_Y + 48f + size / 2f, 72f, Tokens.tx());
        }
        String dist = junctionDis > 0 ? junctionDis + " 米后" : "导航就绪";
        drawText(c, dist, LX + 140f, NAV_Y + 46f, Tokens.T_NAV,
                junctionDis > 0 && junctionDis < 200 ? Tokens.accText() : Tokens.tx(),
                BOLD, Paint.Align.LEFT, LW - 160f);
        drawText(c, road, LX + 140f, NAV_Y + 102f, Tokens.T_HEAD, Tokens.tx(),
                BOLD, Paint.Align.LEFT, LW - 160f);
        String eta = "";
        if (routeRemainDis > 0) {
            eta = "剩余 " + fmtKm(routeRemainDis) + " 公里";
            if (routeRemainTime > 0) {
                eta += " · 预计 " + Math.max(1, Math.round(routeRemainTime / 60f)) + " 分钟";
            }
        } else {
            eta = navState;
        }
        drawText(c, eta, LX + 140f, NAV_Y + 152f, Tokens.T_LABEL, Tokens.tx2(),
                null, Paint.Align.LEFT, LW - 160f);
    }

    /** ② 三方向灯胶囊：3 等分 gap12、全圆、56 数字 + 14 标签 + 20 箭头。 */
    private void drawCapsules(Canvas c) {
        int[] directions = {TrafficSignal.LEFT, TrafficSignal.STRAIGHT, TrafficSignal.RIGHT};
        String[] labels = {"左转", "直行", "右转"};
        for (int i = 0; i < 3; i++) {
            float x = LX + i * (CAP_W + CAP_GAP);
            TrafficSignal s = findSignal(directions[i]);
            /* 非补丁高德只给单组 trafficLightStatus（direction=UNKNOWN）：
             * 落在中间槽显示「当前信号」，左右槽保持灰底占位，不拼造三方向。 */
            boolean unknownOnly = false;
            if (s == null && i == 1) {
                s = findUnknownSignal();
                unknownOnly = s != null;
            }
            boolean active = s != null;
            int hi = active ? (s.status == 1 ? Tokens.lampRedHi() : Tokens.lampGrnHi())
                    : Tokens.lampDimHi();
            int lo = active ? (s.status == 1 ? Tokens.lampRedLo() : Tokens.lampGrnLo())
                    : Tokens.lampDimLo();
            box.set(x, CAP_Y, x + CAP_W, CAP_Y + CAP_H);
            p.setStyle(Paint.Style.FILL);
            p.setShader(capsuleGradient(hi, lo));
            c.drawRoundRect(box, CAP_H / 2f, CAP_H / 2f, p);
            p.setShader(null);
            boolean emphasized = active && navDir != TrafficSignal.UNKNOWN
                    && s.emphasized(navDir);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(emphasized ? 1.5f : 1f);
            p.setColor(emphasized ? Tokens.NAV_ACC : Tokens.stroke());
            c.drawRoundRect(box, CAP_H / 2f, CAP_H / 2f, p);
            p.setStyle(Paint.Style.FILL);

            String num = active && s.seconds > 0 ? String.valueOf(s.seconds) : "—";
            drawText(c, num, x + 18f, CAP_Y + CAP_H * 0.46f, Tokens.T_HERO, 0xFFFFFFFF,
                    ITALIC, Paint.Align.LEFT, CAP_W * 0.52f);
            if (active) {
                drawText(c, unknownOnly ? "当前信号" : labels[i],
                        x + CAP_W * 0.56f, CAP_Y + CAP_H * 0.68f,
                        Tokens.T_CAPTION, 0xE6FFFFFF, BOLD, Paint.Align.LEFT, CAP_W * 0.36f);
                if (!unknownOnly) {
                    drawArrow(c, directions[i], x + CAP_W * 0.79f, CAP_Y + 24f, 20f,
                            emphasized ? 0xFFFFFFFF : 0xCCFFFFFF);
                }
            } else {
                drawText(c, "—", x + CAP_W * 0.78f, CAP_Y + CAP_H * 0.5f,
                        Tokens.T_HEAD, 0x66C9D3E4, null, Paint.Align.CENTER, 40f);
            }
        }
    }

    private TrafficSignal findSignal(int direction) {
        for (TrafficSignal s : sigs) if (s != null && s.direction == direction) return s;
        return null;
    }

    private TrafficSignal findUnknownSignal() {
        for (TrafficSignal s : sigs) {
            if (s != null && s.direction == TrafficSignal.UNKNOWN) return s;
        }
        return null;
    }

    /** ③ 车道条：8 格内箭头 + 底部推荐车道提示。 */
    private void drawLanePanel(Canvas c) {
        glass(c, LX, LANE_Y, LW, LANE_H, Tokens.surfaceGlass(), R_SUB);
        int n = Math.min(lanes.length, 8);
        if (n == 0) {
            drawText(c, "车道信息 · 等待巡航数据", LX + LW / 2f,
                    LANE_Y + LANE_H * 0.42f, Tokens.T_BODY, Tokens.tx3(),
                    BOLD, Paint.Align.CENTER, LW - 40f);
            return;
        }
        float cell = Math.min(72f, (LW - 32f) / n);
        float size = Math.min(56f, cell * 0.82f);
        float left = LX + (LW - cell * n) / 2f;
        int normal = Tokens.laneColor();
        int adv = Tokens.laneAdvColor();
        for (int i = 0; i < n; i++) {
            DataHub.Lane l = lanes[i];
            int id = l == null ? -1 : l.backIcon;
            if (id != laneIcon[i]) {
                laneIcon[i] = id;
                int res = IconAssets.lane(id);
                laneDraw[i] = res == 0 ? null : getResources().getDrawable(res).mutate();
            }
            Drawable d = laneDraw[i];
            float cx = left + cell * (i + 0.5f);
            boolean advised = l != null && l.advised;
            int tint = advised ? adv : normal;
            if (d != null) {
                d.setColorFilter(tintOf(tint));
                d.setBounds((int) (cx - size / 2f), (int) (LANE_Y + 4f),
                        (int) (cx + size / 2f), (int) (LANE_Y + 4f + size));
                d.draw(c);
            } else {
                /* 未知编号短横线占位，绝不回落成直行。 */
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3f);
                p.setColor(Tokens.tx3());
                c.drawLine(cx - 10f, LANE_Y + 32f, cx + 10f, LANE_Y + 32f, p);
                p.setStyle(Paint.Style.FILL);
            }
            if (advised) {
                box.set(cx - size * 0.34f, LANE_Y + LANE_H - 10f,
                        cx + size * 0.34f, LANE_Y + LANE_H - 7f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Tokens.NAV_ACC);
                c.drawRoundRect(box, 2f, 2f, p);
            }
        }
        if (laneAdvice.length() > 0) {
            drawText(c, laneAdvice, LX + LW / 2f, LANE_Y + LANE_H - 12f,
                    Tokens.T_BODY, Tokens.accText(), BOLD, Paint.Align.CENTER, LW - 40f);
        }
    }

    /** ④ 车速·限速·电子眼：96 车速 + 右上 64 限速圆标（唯一限速）+ 底部 44 红条。 */
    private void drawSpeedPanel(Canvas c) {
        glass(c, LX, SPEED_Y, LW, SPEED_H, Tokens.surfaceGlassLight(), R);
        c.save();
        c.clipRect(LX, SPEED_Y, LX + LW, SPEED_Y + SPEED_H);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Tokens.night() ? 0x282A3254 : 0x1A223340);
        glyph.reset();
        glyph.moveTo(LX, SPEED_Y + SPEED_H);
        glyph.lineTo(LX + 150f, SPEED_Y + 96f);
        glyph.lineTo(LX + 320f, SPEED_Y + SPEED_H);
        glyph.close();
        c.drawPath(glyph, p);
        glyph.reset();
        glyph.moveTo(LX + 260f, SPEED_Y + SPEED_H);
        glyph.lineTo(LX + 420f, SPEED_Y + 110f);
        glyph.lineTo(LX + LW, SPEED_Y + SPEED_H);
        glyph.close();
        c.drawPath(glyph, p);
        c.restore();

        boolean overspeed = limit > 0 && speed > limit;
        String spd = speed > 0 ? String.valueOf(speed) : "0";
        drawText(c, spd, LX + 20f, SPEED_Y + 84f, Tokens.T_DISPLAY,
                overspeed ? Tokens.red() : Tokens.accText(), ITALIC,
                Paint.Align.LEFT, 230f);
        drawText(c, "km/h", LX + 250f, SPEED_Y + 104f, Tokens.T_BODY, Tokens.tx2(),
                BOLD, Paint.Align.LEFT, 110f);
        if (overspeed) {
            box.set(LX + 20f, SPEED_Y + 12f, LX + 210f, SPEED_Y + 44f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Tokens.night() ? 0xFFC62828 : 0xFFB71C1C);
            c.drawRoundRect(box, Tokens.R_TAG, Tokens.R_TAG, p);
            drawText(c, "超速 +" + (speed - limit) + " km/h", box.centerX(),
                    box.centerY(), Tokens.T_BODY, 0xFFFFFFFF, BOLD,
                    Paint.Align.CENTER, box.width() - 16f);
        }

        /* 限速圆标：全屏唯一限速来源 */
        float cx = LX + LW - 56f, cy = SPEED_Y + 56f, rr = 32f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF7F9FC);
        c.drawCircle(cx, cy, rr, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(7f);
        p.setColor(0xFFE5362B);
        c.drawCircle(cx, cy, rr - 3.5f, p);
        p.setStyle(Paint.Style.FILL);
        drawText(c, limit > 0 ? String.valueOf(limit) : "—", cx, cy, 34f,
                0xFF1A1F2B, BOLD, Paint.Align.CENTER, 48f);

        /* 电子眼红条：含 ▲ + 文字 + 距离，条内不写限速 */
        float by = SPEED_Y + SPEED_H - 60f;
        box.set(LX + 16f, by, LX + LW - 16f, by + 44f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Tokens.night() ? 0xFFD63026 : 0xFFC62828);
        c.drawRoundRect(box, Tokens.R_CHIP, Tokens.R_CHIP, p);
        String eyeKind = cameraType == 1015 ? "前方测速"
                : cameraType == 1017 ? "前方监控" : "电子眼";
        String dist = cameraDist > 0 ? fmtDis(cameraDist) : "—";
        drawText(c, "▲  " + eyeKind, LX + 32f, by + 22f, Tokens.T_BODY,
                0xFFFFFFFF, BOLD, Paint.Align.LEFT, 280f);
        inner.set(LX + LW - 132f, by + 6f, LX + LW - 28f, by + 38f);
        p.setColor(0x4DFFFFFF);
        c.drawRoundRect(inner, Tokens.R_TAG, Tokens.R_TAG, p);
        drawText(c, dist, inner.centerX(), inner.centerY(),
                cameraDist > 0 && cameraDist < 100 ? Tokens.T_BODY : Tokens.T_CAPTION,
                0xFFFFFFFF, BOLD, Paint.Align.CENTER, inner.width() - 8f);
    }

    /** ⑤ 右栏天气 + 搜索/回家/公司三个快捷按钮。 */
    private void drawWeatherCard(Canvas c) {
        glass(c, RX, WEA_Y, RW, WEA_H, Tokens.surfaceGlass(), R);
        if (weaText.contains("晴")) drawSun(c, RX + 46f, WEA_Y + 46f, 0.85f);
        else drawCloud(c, RX + 46f, WEA_Y + 52f, 0.85f);
        drawText(c, weaTemp, RX + 92f, WEA_Y + 52f, Tokens.T_HERO, Tokens.tx(),
                BOLD, Paint.Align.LEFT, 150f);
        drawText(c, weaText, RX + 232f, WEA_Y + 62f, Tokens.T_HEAD, Tokens.tx(),
                BOLD, Paint.Align.LEFT, 160f);
        drawText(c, weaSub, RX + 20f, WEA_Y + 100f, Tokens.T_CAPTION, Tokens.tx3(),
                null, Paint.Align.LEFT, RW - 40f);
        float gap = 12f;
        float bw = (RW - 40f - gap * 2f) / 3f;
        String[] labels = {"搜索", "回家", "公司"};
        for (int i = 0; i < 3; i++) {
            float x = RX + 20f + i * (bw + gap);
            box.set(x, WEA_Y + WEA_H - 16f - 44f, x + bw, WEA_Y + WEA_H - 16f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Tokens.chipBg());
            c.drawRoundRect(box, Tokens.R_CHIP, Tokens.R_CHIP, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            p.setColor(Tokens.chipBd());
            c.drawRoundRect(box, Tokens.R_CHIP, Tokens.R_CHIP, p);
            p.setStyle(Paint.Style.FILL);
            drawText(c, labels[i], box.centerX(), box.centerY(), Tokens.T_BODY,
                    Tokens.tx2(), BOLD, Paint.Align.CENTER, bw - 12f);
        }
    }

    /** ⑥ 音乐卡（封面 / 歌名 / 歌手专辑 / 歌词 / 进度）。空态不硬编码假歌词。 */
    private void drawMusicCard(Canvas c) {
        glass(c, RX, MUS_Y, RW, MUS_H, Tokens.surfaceGlass(), R);
        float coverX = RX + 20f, coverY = MUS_Y + 20f;
        float coverW = 220f, coverH = 220f;
        box.set(coverX, coverY, coverX + coverW, coverY + coverH);
        p.setStyle(Paint.Style.FILL);
        if (mCover != null && !mCover.isRecycled()) {
            c.drawBitmap(mCover, null, box, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            p.setColor(Tokens.stroke());
            c.drawRoundRect(box, Tokens.R_SUB, Tokens.R_SUB, p);
            p.setStyle(Paint.Style.FILL);
        } else {
            p.setColor(0xFF123442);
            c.drawRoundRect(box, Tokens.R_SUB, Tokens.R_SUB, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(0x1A7FD8EE);
            for (int i = 1; i <= 7; i++) {
                c.drawCircle(box.centerX(), box.centerY(), i * 15f, p);
            }
            p.setStyle(Paint.Style.FILL);
            drawNote(c, box.centerX(), box.centerY() + 6f, 1.7f, Tokens.lyric());
        }

        float tx = RX + 260f;
        float tw = RW - 280f;
        if (mTitle.length() > 0) {
            drawText(c, mPlaying ? "▶ 播放中" : "⏸ 已暂停", RX + RW - 20f, MUS_Y + 42f,
                    Tokens.T_LABEL, mPlaying ? Tokens.accText() : Tokens.tx3(),
                    BOLD, Paint.Align.RIGHT, 120f);
        }
        drawText(c, mTitle.length() > 0 ? mTitle : "未在播放", tx, MUS_Y + 66f,
                Tokens.T_TITLE, Tokens.tx(), BOLD, Paint.Align.LEFT, tw);
        drawText(c, mArtist.length() > 0 ? mArtist : "—", tx, MUS_Y + 112f,
                Tokens.T_LABEL, Tokens.tx2(), null, Paint.Align.LEFT, tw);
        drawText(c, mLyric.length() > 0 ? mLyric : "暂无歌词",
                RX + 20f, MUS_Y + 268f, Tokens.T_HEAD, Tokens.lyric(),
                BOLD, Paint.Align.LEFT, RW - 40f);

        float barY = MUS_Y + 332f;
        box.set(RX + 20f, barY, RX + RW - 20f, barY + 5f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Tokens.strokeStrong());
        c.drawRoundRect(box, 3f, 3f, p);
        if (mProgress > 0f) {
            inner.set(box.left, box.top, box.left + box.width() * mProgress, box.bottom);
            p.setColor(Tokens.acc());
            c.drawRoundRect(inner, 3f, 3f, p);
        }
        drawText(c, mPos, RX + 20f, barY + 28f, Tokens.T_CAPTION, Tokens.tx2(),
                null, Paint.Align.LEFT, 90f);
        drawText(c, mDur, RX + RW - 20f, barY + 28f, Tokens.T_CAPTION, Tokens.tx2(),
                null, Paint.Align.RIGHT, 90f);
        drawText(c, weaCity.length() > 0 ? weaCity : "NiSA · 巡航信息板",
                RX + 20f, MUS_Y + MUS_H - 26f, Tokens.T_CAPTION, Tokens.tx3(),
                null, Paint.Align.LEFT, RW - 40f);
    }

    /* ==================================================================== 基础绘制件 */

    private void glass(Canvas c, float x, float y, float w, float h, int fill, float radius) {
        box.set(x, y, x + w, y + h);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawRoundRect(box, radius, radius, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f);
        p.setColor(Tokens.stroke());
        c.drawRoundRect(box, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
        /* 顶部 1px 高光 */
        inner.set(x + radius * 0.5f, y + 1f, x + w - radius * 0.5f, y + 2f);
        p.setColor(Tokens.sheen());
        c.drawRect(inner, p);
    }

    /** 文本按垂直中心绘制，超宽缩字号但不小于 18px（驾驶区最小 20 的兜底），再超宽截断省略。 */
    private void drawText(Canvas c, String s, float cx, float cy, float size,
                          int color, Typeface face, Paint.Align align, float maxWidth) {
        if (s == null || s.length() == 0 || maxWidth <= 0) return;
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setTypeface(face);
        p.setTextSize(size);
        float measured = p.measureText(s);
        if (measured > maxWidth) {
            float minSize = Math.min(size, Tokens.T_LABEL);
            float fit = Math.max(minSize, size * maxWidth / measured);
            p.setTextSize(fit);
            if (p.measureText(s) > maxWidth) {
                /* P1-10：用二分查找替代逐字符 while + substring 的 O(n²) 截断。 */
                int lo = 1, hi = s.length();
                while (lo < hi) {
                    int mid = (lo + hi + 1) >>> 1;
                    if (p.measureText(s.substring(0, mid) + "…") <= maxWidth) lo = mid;
                    else hi = mid - 1;
                }
                s = s.substring(0, lo) + "…";
            }
        }
        p.setColor(color);
        p.setTextAlign(align);
        p.getFontMetrics(fmBuf);
        c.drawText(s, cx, cy - (fmBuf.ascent + fmBuf.descent) * 0.5f, p);
    }

    private void drawArrow(Canvas c, int direction, float cx, float cy, float size, int color) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        glyph.reset();
        if (direction == TrafficSignal.STRAIGHT) {
            glyph.moveTo(cx, cy + size * 0.5f);
            glyph.lineTo(cx, cy - size * 0.5f);
            glyph.moveTo(cx - size * 0.32f, cy - size * 0.18f);
            glyph.lineTo(cx, cy - size * 0.5f);
            glyph.lineTo(cx + size * 0.32f, cy - size * 0.18f);
        } else if (direction == TrafficSignal.LEFT) {
            glyph.moveTo(cx + size * 0.5f, cy + size * 0.38f);
            glyph.lineTo(cx + size * 0.5f, cy - size * 0.1f);
            glyph.quadTo(cx + size * 0.5f, cy - size * 0.5f, cx + size * 0.06f, cy - size * 0.5f);
            glyph.lineTo(cx - size * 0.5f, cy - size * 0.5f);
            glyph.moveTo(cx - size * 0.22f, cy - size * 0.82f);
            glyph.lineTo(cx - size * 0.5f, cy - size * 0.5f);
            glyph.lineTo(cx - size * 0.22f, cy - size * 0.18f);
        } else {
            glyph.moveTo(cx - size * 0.5f, cy + size * 0.38f);
            glyph.lineTo(cx - size * 0.5f, cy - size * 0.1f);
            glyph.quadTo(cx - size * 0.5f, cy - size * 0.5f, cx - size * 0.06f, cy - size * 0.5f);
            glyph.lineTo(cx + size * 0.5f, cy - size * 0.5f);
            glyph.moveTo(cx + size * 0.22f, cy - size * 0.82f);
            glyph.lineTo(cx + size * 0.5f, cy - size * 0.5f);
            glyph.lineTo(cx + size * 0.22f, cy - size * 0.18f);
        }
        c.drawPath(glyph, p);
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawCloud(Canvas c, float cx, float cy, float scale) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3.2f * scale);
        p.setColor(Tokens.tx());
        glyph.reset();
        glyph.addCircle(cx - 12f * scale, cy + 4f * scale, 11f * scale, Path.Direction.CW);
        glyph.addCircle(cx + 2f * scale, cy - 5f * scale, 15f * scale, Path.Direction.CW);
        glyph.addCircle(cx + 18f * scale, cy + 5f * scale, 10f * scale, Path.Direction.CW);
        c.drawPath(glyph, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF2A2947);
        box.set(cx - 22f * scale, cy + 5f * scale, cx + 27f * scale, cy + 18f * scale);
        c.drawRect(box, p);
        p.setStyle(Paint.Style.STROKE);
        c.drawLine(box.left, box.bottom, box.right, box.bottom, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawSun(Canvas c, float cx, float cy, float scale) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFB13D);
        c.drawCircle(cx, cy, 13f * scale, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f * scale);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4.0;
            float x1 = cx + (float) Math.cos(a) * 20f * scale;
            float y1 = cy + (float) Math.sin(a) * 20f * scale;
            float x2 = cx + (float) Math.cos(a) * 27f * scale;
            float y2 = cy + (float) Math.sin(a) * 27f * scale;
            c.drawLine(x1, y1, x2, y2, p);
        }
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawNote(Canvas c, float cx, float cy, float scale, int color) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawCircle(cx - 16f * scale, cy + 24f * scale, 11f * scale, p);
        box.set(cx - 6f * scale, cy - 40f * scale, cx + 2f * scale, cy + 26f * scale);
        c.drawRect(box, p);
        glyph.reset();
        glyph.moveTo(cx - 5f * scale, cy - 40f * scale);
        glyph.lineTo(cx + 24f * scale, cy - 50f * scale);
        glyph.lineTo(cx + 24f * scale, cy - 34f * scale);
        glyph.lineTo(cx - 5f * scale, cy - 24f * scale);
        glyph.close();
        c.drawPath(glyph, p);
    }

    /* ==================================================================== 点击热区 */

    private static final float WEA_GAP = 12f;
    private static final float WEA_BTN_W = (RW - 40f - WEA_GAP * 2f) / 3f;
    private static final float WEA_BTN_Y0 = WEA_Y + WEA_H - 16f - 44f;
    private static final float WEA_BTN_Y1 = WEA_Y + WEA_H - 16f;

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() != MotionEvent.ACTION_UP || listener == null) {
            return super.onTouchEvent(ev);
        }
        float x = ev.getX() * DW / getWidth();
        float y = ev.getY() * DH / getHeight();
        performClick();
        /* ⑤ 三 chip 热区：不含 gap 死区，防误触邻键 */
        if (y >= WEA_BTN_Y0 && y <= WEA_BTN_Y1
                && x >= RX + 20f && x <= RX + RW - 20f) {
            int i = (int) ((x - (RX + 20f)) / (WEA_BTN_W + WEA_GAP));
            if (i == 0) listener.onSearch();
            else if (i == 1) listener.onGoHome();
            else if (i == 2) listener.onGoCompany();
            return true;
        }
        /* ① 主导航指令卡：点击开高德；②③④ 驾驶数据不可误触 */
        if (x >= LX && x <= LX + LW && y >= NAV_Y && y <= NAV_Y + NAV_H && navInfoEnabled) {
            listener.onOpenNav();
            return true;
        }
        /* ⑥ 音乐卡：整卡只做 play/pause */
        if (x >= RX && x <= RX + RW && y >= MUS_Y && y <= MUS_Y + MUS_H) {
            listener.onMusicToggle();
            return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
