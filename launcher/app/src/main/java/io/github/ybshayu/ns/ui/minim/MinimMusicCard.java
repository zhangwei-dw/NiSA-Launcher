package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.R;
import io.github.ybshayu.ns.binder.SourceClient;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.Vec;

/**
 * 极简模式·音乐卡 —— 结构按原型 v2（.muWrap / .muHead / .muProg / .muTime /
 * .muLrcNow / .muCtl）实现：
 *
 * <pre>
 * 卡面      theme_minim_item_music_bg / _drak
 * 默认封面  theme_minim_item_music_default_music（347×347，白天白 / 夜间深）
 * 控件      theme_minim_item_music_prev / play / pause / next（白天深色 #333 / 夜间白）
 * 布局      内边距 26/18/18/18；封面 88 圆角 + 曲名 19 / 歌手 14 / 音源芯片 10
 *           进度 5px → 时间 10px → 歌词 15px（常驻，蓝牙歌词可到即显示）
 *           控制行贴底：上一曲 44 / 播放 54 / 下一曲 44
 * </pre>
 */
public class MinimMusicCard extends RoundedCard {

    public interface Listener {
        void onToggle();
        void onPrev();
        void onNext();
        /** v2.9.11：点音源芯片切换音源（蓝牙 / USB / FM）。 */
        void onSource(int src);
    }

    private final FrameLayout coverBox;
    /** v2.9.16：默认音符封面位图；有 USB 本地封面时替换，无封面回退到它。 */
    private final Bitmap defaultCover;
    private final ImageView coverImg;
    private Bitmap lastCover;
    private final TextView title;
    private final TextView artist;
    private final LinearLayout srcRow;
    private final TextView[] srcTags = new TextView[3];
    private final View progFill;
    private final TextView cur;
    private final TextView dur;
    /** v2.9.7：5 行滚动歌词（中间当前句高亮）；蓝牙单句/状态文字走单行模式。 */
    private final LyricRollView lyricRoll;
    /** 歌词基准字号；5 行模式按可用高度自动收小，单行模式按宽度收缩。 */
    private static final float LYRIC_PX = 34f;
    private float lyricBase = LYRIC_PX;
    private String lastLyricText;
    /** 当前是否正在显示 5 行窗口（从窗口切回单行时要强制刷新一次文本）。 */
    private boolean showingWindow;
    /* v1.9.29：增量更新缓存。原来每秒重建音源芯片背景、重设进度 LayoutParams、
     * 重设播放图标，是极简页每秒无谓布局的主要来源。 */
    /** v2.8.0：上次高亮过的音源，-2 表示还没初始化过（任何真实值都会触发首次重绘）。 */
    private int lastSrc = -2;
    private boolean lastPlaying;
    private int lastProgW = -1;
    private final ImageView playIco;
    private final FrameLayout prevIco;
    private final FrameLayout nextIco;

    private Listener listener;
    private boolean expanded;
    private float sc = 1f;

    public MinimMusicCard(Context c) {
        super(c);
        setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                io.github.ybshayu.ns.ui.minim.MinimSkin.night()
                        ? new int[]{0xFF202A38, 0xFF263140}
                        : new int[]{0xFFFFFFFF, 0xFFFBFAFA}));
        MinimSkin.tintCardBg(this);   // v2.8.2 昼间雾灰

        LinearLayout col = Ui.col(c);
        col.setPadding(18, 26, 18, 18);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* ---- 头行：封面(88) + 文字列 ---- */
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);

        coverBox = Ui.frame(c);
        coverImg = new ImageView(c);
        /* 封面占位: 矢量音符(与其它页同源 IconPaths), 底色用皮肤面板色。
         * v2.9.16：USB 播放时换成从 U 盘 MP3 内嵌 ID3 封面提取的真实专辑图。 */
        defaultCover = Vec.minim(io.github.ybshayu.ns.ui.IconPaths.NOTE,
                88, 0xFF8FA6C9, 0xFF5A7896);
        coverImg.setImageBitmap(defaultCover);
        coverImg.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        coverBox.setBackground(Ui.glass(10f, MinimSkin.panelFill(), MinimSkin.panelBrd()));
        coverBox.addView(coverImg, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        head.addView(coverBox, Ui.lp(88, 88));

        LinearLayout texts = Ui.col(c);
        title = Ui.text(c, "未在播放", 19, MinimSkin.tx(), true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(title);
        artist = Ui.text(c, "—", 14, MinimSkin.tx2(), false);
        artist.setSingleLine(true);
        artist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(artist, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        srcRow = Ui.row(c);
        /* v2.5.2 曾只留「蓝牙音乐」，因为当时车机侧只有蓝牙有数据源。
         * v2.8.0 起 USB 和收音机都接了真实数据，三个芯片恢复，当前音源高亮。
         * v2.9.11：三个芯片不再只是显示——点按切换音源（走 ISource.mainAudioChanged），
         * 芯片加高/加宽到 36px 高、左右 16px 内边距，车机上更好点。 */
        String[] tagNames = {"蓝牙", "USB", "FM"};
        final int[] tagSrc = {SourceClient.SRC_BT_MUSIC, SourceClient.SRC_USB_MUSIC,
                SourceClient.SRC_RADIO};
        for (int i = 0; i < tagNames.length; i++) {
            final int src = tagSrc[i];
            TextView t = Ui.text(c, tagNames[i], 13, MinimSkin.tx3(), false);
            t.setGravity(Gravity.CENTER);
            t.setBackground(Ui.glass(10f, MinimSkin.chipFill(false), MinimSkin.chipBrd(false)));
            t.setPadding(16, 7, 16, 7);
            t.setMinWidth(58);
            t.setMinHeight(36);
            t.setClickable(true);
            t.setFocusable(true);
            t.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (listener != null) listener.onSource(src);
                }
            });
            srcTags[i] = t;
            srcRow.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    0, i == 0 ? 0 : 8, 0, 0, 0));
        }
        texts.addView(srcRow, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));
        head.addView(texts, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 12, 0, 0, 0));
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* ---- 进度 + 时间 ---- */
        FrameLayout prog = Ui.frame(c);
        prog.setBackground(Ui.glass(3f, MinimSkin.chipFill(false), 0));
        progFill = new View(c);
        progFill.setBackground(Ui.glass(3f, MinimSkin.acc(), 0));
        prog.addView(progFill, Ui.flpm(0, 5, Gravity.LEFT, 0, 0, 0, 0));
        col.addView(prog, Ui.lpm(LayoutParams.MATCH_PARENT, 5, 0, 0, 14, 0, 4));

        LinearLayout time = Ui.row(c);
        time.addView(cur = Ui.text(c, "0:00", 10, MinimSkin.tx3(), false));
        time.addView(Ui.spacer(c));
        time.addView(dur = Ui.text(c, "0:00", 10, MinimSkin.tx3(), false));
        col.addView(time, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* ---- 歌词（v2.9.7：USB 本地 LRC 显示 5 行滚动，中间当前句高亮；其余走单行） ---- */
        lyricRoll = new LyricRollView(c);
        lyricRoll.setBaseSize(lyricBase);
        col.addView(lyricRoll, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 12, 0, 8));

        /* ---- 控制行（贴底） ---- */
        LinearLayout ctl = Ui.row(c);
        ctl.setGravity(Gravity.CENTER);
        prevIco = ctlBtn(c, io.github.ybshayu.ns.ui.IconPaths.PREV, 0);
        ctl.addView(prevIco, Ui.lp(44, 44));
        FrameLayout play = Ui.frame(c);
        playIco = new ImageView(c);
        playIco.setImageBitmap(Vec.minim(io.github.ybshayu.ns.ui.IconPaths.PLAY,
                26, 0xFF323232, 0xFFFFFFFF));
        playIco.setScaleType(ImageView.ScaleType.FIT_CENTER);
        play.addView(playIco, Ui.flGravity(26, 26, Gravity.CENTER));
        play.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onToggle();
            }
        });
        ctl.addView(play, Ui.lpm(54, 54, 0, 18, 0, 18, 0));
        nextIco = ctlBtn(c, io.github.ybshayu.ns.ui.IconPaths.NEXT, 1);
        ctl.addView(nextIco, Ui.lp(44, 44));
        col.addView(ctl, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 4));
    }

    /** 圆底按钮 + 内置图标。 */
    private FrameLayout ctlBtn(Context c, String path, final int which) {
        FrameLayout b = Ui.frame(c);
        b.setBackground(Ui.oval(MinimSkin.chipFill(false), MinimSkin.chipBrd(false)));
        ImageView ico = new ImageView(c);
        ico.setImageBitmap(Vec.minim(path, 22, 0xFF323232, 0xFFFFFFFF));
        ico.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.addView(ico, Ui.flGravity(22, 22, Gravity.CENTER));
        b.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener == null) return;
                if (which == 0) listener.onPrev();
                else listener.onNext();
            }
        });
        return b;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setExpanded(boolean exp) {
        if (expanded == exp) return;
        expanded = exp;
        sc = exp ? 1.22f : 1f;
        coverBox.setLayoutParams(Ui.lp((int) (88 * sc), (int) (88 * sc)));
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 19 * sc);
        artist.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 14 * sc);
        lyricBase = LYRIC_PX * sc;
        lyricRoll.setBaseSize(lyricBase);
        requestLayout();
    }

    /** 每秒由 HomeScreen.updateMusic 驱动。 */
    public void update(DataHub hub) {
        DataHub.Music m = hub.now;
        int src = hub.currentSource();
        boolean bt = hub.isBtMusicConnected();
        boolean live = m.hasData() || (src == 4 && bt);

        /* 音源芯片：当前音源高亮。只在音源变化时重设背景（v1.9.29 的增量更新原则）。 */
        if (src != lastSrc) {
            lastSrc = src;
            for (int i = 0; i < srcTags.length; i++) {
                if (srcTags[i] == null) continue;
                boolean on = (i == 0 && src == 4) || (i == 1 && src == 2) || (i == 2 && src == 1);
                srcTags[i].setTextColor(on ? MinimSkin.acc() : MinimSkin.tx3());
                srcTags[i].setBackground(Ui.glass(10f, on ? MinimSkin.accBg() : MinimSkin.chipFill(false),
                        on ? MinimSkin.acc() : MinimSkin.chipBrd(false)));
            }
        }

        /* 封面（v2.9.16）：USB 槽有本地封面就显示，否则回退默认音符。
         * 只在 Bitmap 引用变化时 setImageBitmap，每秒刷新不重复解码/重绘。 */
        Bitmap wantCover = (src == 2 && m.cover != null) ? m.cover : defaultCover;
        if (wantCover != lastCover) {
            lastCover = wantCover;
            coverImg.setScaleType(wantCover == defaultCover
                    ? ImageView.ScaleType.CENTER_INSIDE : ImageView.ScaleType.FIT_XY);
            coverImg.setImageBitmap(wantCover);
        }

        if (m.hasData()) {
            Ui.setText(title, m.title);
            StringBuilder ab = new StringBuilder();
            if (m.artist != null && m.artist.length() > 0) ab.append(m.artist);
            if (m.album != null && m.album.length() > 0) {
                if (ab.length() > 0) ab.append(" · ");
                ab.append(m.album);
            }
            Ui.setText(artist, ab.length() > 0 ? ab.toString() : "未知歌手");
        } else if (src == 4 && bt) {
            Ui.setText(title, "蓝牙已连接");
            Ui.setText(artist, "等待曲目信息…");
        } else {
            Ui.setText(title, "未在播放");
            Ui.setText(artist, src == 1 ? "收音机" : src == 2 ? "USB 音乐" : "手机连接蓝牙后可控制播放");
        }

        int durS = (int) (m.durationMs / 1000L);
        int posS = m.progressSec();
        Ui.setText(cur, fmt(posS));
        Ui.setText(dur, fmt(durS));
        int w = getWidth() - 36;
        if (w > 0) {
            int pw = durS > 0 ? (int) (w * Math.min(1f, posS / (float) durS)) : 0;
            if (pw != lastProgW) {
                lastProgW = pw;
                android.view.ViewGroup.LayoutParams lp = progFill.getLayoutParams();
                lp.width = Math.max(0, pw);
                progFill.setLayoutParams(lp);
            }
        }

        /* 歌词：
         *  v2.9.7：USB 本地 LRC 有 5 行窗口（lyricWindow）→ 5 行滚动、中间当前句高亮；
         *  蓝牙单句歌词 / 状态文字 → 单行模式（是真实歌词就高亮，否则次要色显示状态）。
         *  只在内容变化时更新视图，每秒刷新不重复测量。 */
        String ly = m.lyricLine == null ? "" : m.lyricLine;
        String[] win = live ? m.lyricWindow : null;
        if (win != null && win.length == LyricRollView.N) {
            showingWindow = true;
            lastLyricText = null;
            lyricRoll.setWindow(win);
        } else {
            showingWindow = false;
            String ltxt;
            if (!live) ltxt = src == 1 ? "收音机 · 未在播放"
                    : src == 2 ? "USB · 未在播放" : "蓝牙音乐 · 未连接";
            else if (ly.length() > 0) ltxt = m.playing ? ly : "已暂停 · " + ly;
            else ltxt = m.playing ? "正在播放" : "已暂停";
            boolean litLyric = live && ly.length() > 0;
            if (!ltxt.equals(lastLyricText)) {
                lastLyricText = ltxt;
                lyricRoll.setMessage(ltxt, litLyric);
            }
        }

        if (m.playing != lastPlaying) {
            lastPlaying = m.playing;
            playIco.setImageBitmap(Vec.minim(
                    m.playing ? io.github.ybshayu.ns.ui.IconPaths.PAUSE
                              : io.github.ybshayu.ns.ui.IconPaths.PLAY,
                    26, 0xFF323232, 0xFFFFFFFF));
        }
    }

    private static String fmt(int s) {
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }
}
