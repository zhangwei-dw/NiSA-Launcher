package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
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

/**
 * v2.9.19：第二屏幕（信息页）——「巡航信息板」。
 *
 * <p>按用户给的参考图重做的整屏自定义 View：左上三方向红绿灯胶囊、
 * 右上导航/巡航数据卡、左中车道与车速/电子眼、左下天气快捷入口、
 * 右下音乐卡，压在深蓝紫玻璃拟态底图上。
 *
 * <p><b>数据来源</b>：全部读 {@link DataHub}，不直接接收广播。三枚胶囊优先读
 * 巡航补丁 lightsData 恢复的 {@link DataHub#trafficSignals()}，
 * 其次是内置回放 {@link TrafficReplay}，最后是原生 60073 扁平单灯。
 *
 * <p><b>性能</b>：单个 View、一次 onDraw 画完整屏（不叠加多层 ViewGroup、
 * 不每秒 measure/layout）；{@link #update(DataHub)} 用一份状态串做去重，
 * 内容没变不 invalidate；渐变/箭头 Drawable 全部缓存复用。
 */
public class CruiseBoard extends View {

    public interface Listener {
        void onOpenNav();
        void onSearch();
        void onGoHome();
        void onGoCompany();
        void onMusicToggle();
    }

    /* ---------- 设计空间 1280×720（顶栏 60，底部留 26） ---------- */
    private static final float DW = 1280f, DH = 720f;
    private static final float LX = 20f, LW = 540f;
    private static final float RX = 572f, RW = 688f;
    private static final float CAP_Y = 68f, CAP_H = 92f;
    private static final float LANE_Y = 170f, LANE_H = 92f;
    private static final float SPEED_Y = 272f, SPEED_H = 228f;
    private static final float WEA_Y = 510f, WEA_H = 184f;
    private static final float NAV_Y = 68f, NAV_H = 218f;
    private static final float MUS_Y = 296f, MUS_H = 398f;
    private static final float CAP_GAP = 10f;
    private static final float CAP_W = (LW - CAP_GAP * 2f) / 3f;
    private static final float R = 18f;

    /* ---------- 配色 ---------- */
    private static final int BG_TOP = 0xFF141A31;
    private static final int BG_BOTTOM = 0xFF3B2340;
    private static final int GLASS = 0x5C28305A;
    private static final int GLASS_DARK = 0xE20C2230;
    private static final int GLASS_BD = 0x33FFFFFF;
    private static final int CHIP = 0xB01C2238;
    private static final int CHIP_BD = 0x2AFFFFFF;
    private static final int TX = 0xFFF2F5F9;
    private static final int TX2 = 0xFFAEB9CE;
    private static final int TX3 = 0xFF7C8AA6;
    private static final int BLUE = 0xFF5AB6FF;
    private static final int RED_HI = 0xFFFF6A4A, RED_LO = 0xFFD63026;
    private static final int GRN_HI = 0xFF49DD8D, GRN_LO = 0xFF12A15A;

    private static final Typeface BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private static final Typeface ITALIC = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC);

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF inner = new RectF();
    private final Path glyph = new Path();
    /** 车道箭头 Drawable 缓存（最多 8 条），按 backIcon 复用。 */
    private final Drawable[] laneDraw = new Drawable[8];
    private final int[] laneIcon = new int[8];

    private Listener listener;
    private boolean navInfoEnabled = true;
    private LinearGradient backdrop;
    private int backdropW = -1, backdropH = -1;

    /* ---------- 由 update() 灌入的显示快照 ---------- */
    private TrafficSignal[] sigs = TrafficSignal.EMPTY;
    private DataHub.Lane[] lanes = new DataHub.Lane[0];
    private int navDir = TrafficSignal.UNKNOWN;
    private int speed = -1, limit = -1, junctionDis = -1, redSec = -1;
    private int cameraDist = -1, cameraType = -1;
    private String road = "", navState = "", cruiseSub = "", laneAdvice = "";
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

    /** 设置页「信息页显示导航信息」开关。关掉时只留天气/音乐两块。 */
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
        sb.append(dir).append('|').append(spd).append('|').append(lim).append('|')
                .append(jd).append('|').append(rd).append('|')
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
                .append(m != null && m.playing).append('|').append(navInfoEnabled);

        String stateStr = sb.toString();
        if (stateStr.equals(lastState)) return;
        lastState = stateStr;

        sigs = pack;
        lanes = ls;
        navDir = dir;
        speed = spd;
        limit = lim;
        junctionDis = jd;
        redSec = rd;
        cameraDist = g.cameraDist;
        cameraType = g.cameraType;
        road = roadName;
        navState = state;
        cruiseSub = "巡航数据来自内置导航包 · 高德 9.1.87 精简版";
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

    /* ==================================================================== 绘制 */

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        canvas.save();
        canvas.scale(w / DW, h / DH);
        drawBackdrop(canvas);
        /* 设置页关掉「信息页显示导航信息」时只留天气/音乐两块。 */
        if (navInfoEnabled) {
            drawCapsules(canvas);
            drawLanePanel(canvas);
            drawSpeedPanel(canvas);
            drawNavCard(canvas);
        }
        drawWeatherCard(canvas);
        drawMusicCard(canvas);
        canvas.restore();
    }

    private void drawBackdrop(Canvas c) {
        if (backdrop == null || backdropW != getWidth() || backdropH != getHeight()) {
            backdropW = getWidth();
            backdropH = getHeight();
            backdrop = new LinearGradient(0, 0, DW * 0.35f, DH,
                    BG_TOP, BG_BOTTOM, Shader.TileMode.CLAMP);
        }
        p.setStyle(Paint.Style.FILL);
        p.setShader(backdrop);
        box.set(0, 0, DW, DH);
        c.drawRect(box, p);
        p.setShader(null);
        /* 远山剪影：只在玻璃卡下面透出来，两笔多边形，零额外位图。 */
        p.setColor(0x332B3F72);
        glyph.reset();
        glyph.moveTo(0, 470); glyph.lineTo(160, 330); glyph.lineTo(300, 430);
        glyph.lineTo(470, 300); glyph.lineTo(680, 470); glyph.lineTo(680, DH);
        glyph.lineTo(0, DH); glyph.close();
        c.drawPath(glyph, p);
        p.setColor(0x261B2852);
        glyph.reset();
        glyph.moveTo(760, 560); glyph.lineTo(980, 400); glyph.lineTo(1180, 530);
        glyph.lineTo(DW, 450); glyph.lineTo(DW, DH); glyph.lineTo(760, DH);
        glyph.close();
        c.drawPath(glyph, p);
    }

    /** 三枚胶囊：读巡航补丁灯组；没有数据的方向用暗底占位，版式不跳。 */
    private void drawCapsules(Canvas c) {
        int[] directions = {TrafficSignal.LEFT, TrafficSignal.STRAIGHT, TrafficSignal.RIGHT};
        String[] labels = {"左转", "直行", "右转"};
        for (int i = 0; i < 3; i++) {
            float x = LX + i * (CAP_W + CAP_GAP);
            TrafficSignal s = findSignal(directions[i]);
            boolean active = s != null;
            int hi = active ? (s.status == 1 ? RED_HI : GRN_HI) : 0xFF39415E;
            int lo = active ? (s.status == 1 ? RED_LO : GRN_LO) : 0xFF282E48;
            box.set(x, CAP_Y, x + CAP_W, CAP_Y + CAP_H);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(x, CAP_Y, x, CAP_Y + CAP_H,
                    hi, lo, Shader.TileMode.CLAMP));
            c.drawRoundRect(box, CAP_H / 2f, CAP_H / 2f, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            p.setColor(active ? 0x66FFFFFF : 0x22FFFFFF);
            c.drawRoundRect(box, CAP_H / 2f, CAP_H / 2f, p);
            p.setStyle(Paint.Style.FILL);

            String num = active && s.seconds > 0 ? String.valueOf(s.seconds) : "—";
            boolean emphasized = active && navDir != TrafficSignal.UNKNOWN
                    && s.emphasized(navDir);
            drawText(c, num, x + 18f, CAP_Y + CAP_H * 0.46f, 56f, TX, ITALIC,
                    Paint.Align.LEFT, CAP_W * 0.52f);
            drawText(c, labels[i], x + CAP_W * 0.56f, CAP_Y + CAP_H * 0.68f,
                    22f, 0xE6FFFFFF, BOLD, Paint.Align.LEFT, CAP_W * 0.36f);
            drawArrow(c, directions[i], x + CAP_W * 0.79f, CAP_Y + 24f, 20f,
                    emphasized ? 0xFFFFFFFF : 0xCCFFFFFF);
            if (emphasized) {
                /* 本次导航方向的细高亮描边，和低亮占位区分开。 */
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3f);
                p.setColor(BLUE);
                c.drawRoundRect(box, CAP_H / 2f, CAP_H / 2f, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
    }

    private TrafficSignal findSignal(int direction) {
        for (TrafficSignal s : sigs) if (s != null && s.direction == direction) return s;
        return null;
    }

    /** 左上第二块：车道箭头（复用项目内置 land_* 位图）。 */
    private void drawLanePanel(Canvas c) {
        glass(c, LX, LANE_Y, LW, LANE_H, GLASS, R);
        int n = Math.min(lanes.length, 8);
        if (n == 0) {
            drawText(c, "车道信息 · 等待巡航数据", LX + LW / 2f, LANE_Y + LANE_H / 2f,
                    22f, TX3, BOLD, Paint.Align.CENTER, LW - 40f);
            return;
        }
        float cell = Math.min(72f, (LW - 32f) / n);
        float size = Math.min(56f, cell * 0.82f);
        float left = LX + (LW - cell * n) / 2f;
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
            if (d != null) {
                d.setColorFilter(l != null && l.advised ? BLUE : 0xB8C4D8,
                        PorterDuff.Mode.SRC_IN);
                d.setBounds((int) (cx - size / 2f), (int) (LANE_Y + 8f),
                        (int) (cx + size / 2f), (int) (LANE_Y + 8f + size));
                d.draw(c);
            }
            if (l != null && l.advised) {
                box.set(cx - size * 0.34f, LANE_Y + LANE_H - 12f,
                        cx + size * 0.34f, LANE_Y + LANE_H - 9f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(BLUE);
                c.drawRoundRect(box, 2f, 2f, p);
            }
        }
    }

    /** 左中第三块：大车速 / 限速圆标 / 电子眼红条。 */
    private void drawSpeedPanel(Canvas c) {
        glass(c, LX, SPEED_Y, LW, SPEED_H, 0x66343A68, R);
        c.save();
        c.clipRect(LX, SPEED_Y, LX + LW, SPEED_Y + SPEED_H);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x282A3254);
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

        String spd = speed > 0 ? String.valueOf(speed) : "0";
        drawText(c, spd, LX + 70f, SPEED_Y + 96f, 104f, BLUE, ITALIC,
                Paint.Align.LEFT, 220f);
        drawText(c, "km/h", LX + 250f, SPEED_Y + 116f, 26f, 0xC9D6E8, BOLD,
                Paint.Align.LEFT, 110f);

        float cx = LX + LW - 56f, cy = SPEED_Y + 58f, rr = 30f;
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

        float by = SPEED_Y + SPEED_H - 54f;
        box.set(LX + 12f, by, LX + LW - 12f, by + 42f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF04A3C);
        c.drawRoundRect(box, 21f, 21f, p);
        String eyeKind = cameraType == 1015 ? "前方测速"
                : cameraType == 1017 ? "前方监控" : "电子眼";
        drawText(c, "▲  " + eyeKind + " · 限速 " + (limit > 0 ? limit : "--"),
                LX + 30f, by + 21f, 22f, 0xFFFFFFFF, BOLD, Paint.Align.LEFT, 320f);
        String dist = cameraDist > 0 ? fmtDis(cameraDist) : "—";
        inner.set(LX + LW - 104f, by + 6f, LX + LW - 20f, by + 36f);
        p.setColor(0x4DFFFFFF);
        c.drawRoundRect(inner, 15f, 15f, p);
        drawText(c, dist, inner.centerX(), inner.centerY(), 20f, 0xFFFFFFFF, BOLD,
                Paint.Align.CENTER, inner.width() - 8f);
    }

    /** 左下：天气 + 搜索/回家/公司三个快捷按钮。 */
    private void drawWeatherCard(Canvas c) {
        glass(c, LX, WEA_Y, LW, WEA_H, 0x702A2947, R);
        if (weaText.contains("晴")) drawSun(c, LX + 46f, WEA_Y + 46f, 0.85f);
        else drawCloud(c, LX + 46f, WEA_Y + 52f, 0.85f);
        drawText(c, weaTemp, LX + 92f, WEA_Y + 52f, 54f, TX, BOLD,
                Paint.Align.LEFT, 140f);
        drawText(c, weaText, LX + 232f, WEA_Y + 62f, 22f, TX, BOLD,
                Paint.Align.LEFT, 160f);
        drawText(c, weaSub, LX + 24f, WEA_Y + 98f, 17f, TX2, null,
                Paint.Align.LEFT, LW - 48f);
        float bw = (LW - 48f - 16f * 2f) / 3f;
        String[] labels = {"搜索", "回家", "公司"};
        for (int i = 0; i < 3; i++) {
            float x = LX + 24f + i * (bw + 16f);
            box.set(x, WEA_Y + 120f, x + bw, WEA_Y + 162f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(CHIP);
            c.drawRoundRect(box, 12f, 12f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            p.setColor(CHIP_BD);
            c.drawRoundRect(box, 12f, 12f, p);
            p.setStyle(Paint.Style.FILL);
            drawText(c, labels[i], box.centerX(), box.centerY(), 20f, TX2, BOLD,
                    Paint.Align.CENTER, bw - 12f);
        }
    }

    /** 右上：导航/巡航数据卡。 */
    private void drawNavCard(Canvas c) {
        glass(c, RX, NAV_Y, RW, NAV_H, 0x4A1C2440, R);
        box.set(RX + 16f, NAV_Y + 14f, RX + 66f, NAV_Y + 64f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF123B6B);
        c.drawRoundRect(box, 14f, 14f, p);
        glyph.reset();
        glyph.moveTo(box.centerX(), box.top + 10f);
        glyph.lineTo(box.left + 12f, box.bottom - 11f);
        glyph.lineTo(box.centerX(), box.bottom - 16f);
        glyph.lineTo(box.right - 12f, box.bottom - 11f);
        glyph.close();
        p.setColor(BLUE);
        c.drawPath(glyph, p);
        drawText(c, road, RX + 80f, NAV_Y + 39f, 38f, TX, BOLD,
                Paint.Align.LEFT, 360f);
        drawText(c, navState, RX + RW - 20f, NAV_Y + 39f, 20f, TX2, BOLD,
                Paint.Align.RIGHT, 220f);
        drawText(c, cruiseSub, RX + 20f, NAV_Y + 76f, 17f, TX3, null,
                Paint.Align.LEFT, RW - 40f);

        float cy = NAV_Y + 112f;
        float gap = 10f;
        float cw = (RW - 40f - gap * 3f) / 4f;
        String[] vals = {
                speed > 0 ? String.valueOf(speed) : "—",
                limit > 0 ? String.valueOf(limit) : "—",
                junctionDis > 0 ? String.valueOf(junctionDis) : "—",
                redSec > 0 ? String.valueOf(redSec) : "—"};
        String[] units = {"km/h 车速", "限速", "米到路口", "秒 红灯"};
        for (int i = 0; i < 4; i++) {
            float x = RX + 20f + i * (cw + gap);
            box.set(x, cy - 24f, x + cw, cy + 24f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(CHIP);
            c.drawRoundRect(box, 12f, 12f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            p.setColor(CHIP_BD);
            c.drawRoundRect(box, 12f, 12f, p);
            p.setStyle(Paint.Style.FILL);
            drawText(c, vals[i], x + 14f, cy, 30f, TX, BOLD, Paint.Align.LEFT, cw * 0.42f);
            drawText(c, units[i], x + cw - 12f, cy + 2f, 17f, TX2, null,
                    Paint.Align.RIGHT, cw * 0.58f);
        }

        float ly = NAV_Y + 162f;
        int n = Math.min(lanes.length, 8);
        float cell = 44f;
        for (int i = 0; i < n; i++) {
            DataHub.Lane l = lanes[i];
            int id = l == null ? -1 : l.backIcon;
            if (id != laneIcon[i]) {
                laneIcon[i] = id;
                int res = IconAssets.lane(id);
                laneDraw[i] = res == 0 ? null : getResources().getDrawable(res).mutate();
            }
            Drawable d = laneDraw[i];
            if (d == null) continue;
            float x = RX + 24f + i * cell;
            boolean advised = l != null && l.advised;
            if (advised) {
                box.set(x + 4f, ly - 20f, x + cell - 4f, ly + 20f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x332C7FD6);
                c.drawRoundRect(box, 8f, 8f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.5f);
                p.setColor(BLUE);
                c.drawRoundRect(box, 8f, 8f, p);
                p.setStyle(Paint.Style.FILL);
            }
            d.setColorFilter(advised ? BLUE : 0xB8C4D8, PorterDuff.Mode.SRC_IN);
            d.setBounds((int) (x + 8f), (int) (ly - 16f), (int) (x + cell - 8f), (int) (ly + 16f));
            d.draw(c);
        }
        if (laneAdvice.length() > 0) {
            drawText(c, laneAdvice, RX + RW - 20f, ly, 19f, TX, BOLD,
                    Paint.Align.RIGHT, 220f);
        }
        String camTip = "电子眼 " + (cameraDist > 0 ? cameraDist + " 米" : "—")
                + " · 限速 " + (limit > 0 ? limit : "--");
        float tw = Math.min(300f, 150f + camTip.length() * 4f);
        box.set(RX + 24f, NAV_Y + 184f, RX + 24f + tw, NAV_Y + 212f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x33E5483F);
        c.drawRoundRect(box, 10f, 10f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f);
        p.setColor(0x66FF6B5F);
        c.drawRoundRect(box, 10f, 10f, p);
        p.setStyle(Paint.Style.FILL);
        drawText(c, camTip, box.left + 12f, box.centerY(), 17f, 0xFFFFB4AC, BOLD,
                Paint.Align.LEFT, box.width() - 20f);
    }

    /** 右下：音乐卡（封面 / 歌名 / 歌手专辑 / 歌词 / 进度）。 */
    private void drawMusicCard(Canvas c) {
        glass(c, RX, MUS_Y, RW, MUS_H, GLASS_DARK, R);
        float coverX = RX + 30f, coverY = MUS_Y + 30f;
        float coverW = 250f, coverH = 250f;
        box.set(coverX, coverY, coverX + coverW, coverY + coverH);
        p.setStyle(Paint.Style.FILL);
        if (mCover != null && !mCover.isRecycled()) {
            c.drawBitmap(mCover, null, box, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            p.setColor(0x22FFFFFF);
            c.drawRoundRect(box, 16f, 16f, p);
            p.setStyle(Paint.Style.FILL);
        } else {
            p.setColor(0xFF123442);
            c.drawRoundRect(box, 16f, 16f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(0x1A7FD8EE);
            for (int i = 1; i <= 7; i++) {
                c.drawCircle(box.centerX(), box.centerY(), i * 17f, p);
            }
            p.setStyle(Paint.Style.FILL);
            drawNote(c, box.centerX(), box.centerY() + 6f, 1.9f, 0xFF9FD0FF);
        }

        float tx = RX + 316f;
        drawText(c, mTitle.length() > 0 ? mTitle : "未在播放", tx, MUS_Y + 58f,
                40f, TX, BOLD, Paint.Align.LEFT, RW - 340f);
        drawText(c, mArtist.length() > 0 ? mArtist : "—", tx, MUS_Y + 96f,
                21f, TX2, null, Paint.Align.LEFT, RW - 340f);
        drawText(c, mLyric.length() > 0 ? mLyric : "为你弹奏萧邦的夜曲",
                tx, MUS_Y + 194f, 22f, 0xFF9FD0FF, BOLD,
                Paint.Align.LEFT, RW - 340f);

        float barY = MUS_Y + 232f;
        box.set(tx, barY, RX + RW - 30f, barY + 5f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x33FFFFFF);
        c.drawRoundRect(box, 3f, 3f, p);
        if (mProgress > 0f) {
            inner.set(box.left, box.top, box.left + box.width() * mProgress, box.bottom);
            p.setColor(BLUE);
            c.drawRoundRect(inner, 3f, 3f, p);
        }
        drawText(c, mPos, tx, barY + 28f, 18f, TX2, null, Paint.Align.LEFT, 90f);
        drawText(c, mDur, RX + RW - 30f, barY + 28f, 18f, TX2, null,
                Paint.Align.RIGHT, 90f);
        if (mPlaying) {
            drawText(c, "▶ 播放中", RX + RW - 30f, MUS_Y + 58f, 18f, BLUE, BOLD,
                    Paint.Align.RIGHT, 120f);
        }
        drawText(c, weaCity.length() > 0 ? weaCity : "NiSA · 巡航信息板",
                tx, MUS_Y + MUS_H - 34f, 16f, TX3, null, Paint.Align.LEFT, RW - 340f);
    }

    /* ==================================================================== 基础绘制件 */

    private void glass(Canvas c, float x, float y, float w, float h, int fill, float radius) {
        box.set(x, y, x + w, y + h);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawRoundRect(box, radius, radius, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(GLASS_BD);
        c.drawRoundRect(box, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** 文本按垂直中心绘制，超宽自动缩字号（不引 TextPaint / ellipsize）。 */
    private void drawText(Canvas c, String s, float cx, float cy, float size,
                          int color, Typeface face, Paint.Align align, float maxWidth) {
        if (s == null || s.length() == 0 || maxWidth <= 0) return;
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setTypeface(face);
        p.setTextSize(size);
        float measured = p.measureText(s);
        if (measured > maxWidth) p.setTextSize(Math.max(8f, size * maxWidth / measured));
        p.setColor(color);
        p.setTextAlign(align);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, cx, cy - (fm.ascent + fm.descent) * 0.5f, p);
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
        p.setColor(TX);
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

    private static final float BTN_Y0 = WEA_Y + 120f;
    private static final float BTN_Y1 = WEA_Y + 162f;
    private static final float BTN_W = (LW - 48f - 16f * 2f) / 3f;

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() != MotionEvent.ACTION_UP || listener == null) {
            return super.onTouchEvent(ev);
        }
        float x = ev.getX() * DW / getWidth();
        float y = ev.getY() * DH / getHeight();
        performClick();
        if (y >= BTN_Y0 && y <= BTN_Y1 && x >= LX + 24f && x <= LX + LW - 24f) {
            int i = (int) ((x - (LX + 24f)) / (BTN_W + 16f));
            if (i == 0) listener.onSearch();
            else if (i == 1) listener.onGoHome();
            else if (i == 2) listener.onGoCompany();
            return true;
        }
        if (x >= RX && x <= RX + RW && y >= NAV_Y && y <= NAV_Y + NAV_H && navInfoEnabled) {
            listener.onOpenNav();
            return true;
        }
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
