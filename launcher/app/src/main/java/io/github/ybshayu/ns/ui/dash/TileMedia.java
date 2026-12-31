package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.binder.SourceClient;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 媒体卡（§5.4，[840,76,416,240]）。
 *
 * <p>卡内坐标（相对卡片左上角，设计 px）：封面 [19,19,56,56]、标题 [85,19,312,24]、
 * 歌手 [85,45,312,18]、信源芯片组 [109,76]、歌词 [19,112,378,29]、进度 [19,150,378,17]、
 * 控制条 [19,180,378,50]。
 *
 * <p><b>信源芯片不做本地乐观高亮</b>（§9.3）：点下去只发
 * {@code DataHub.selectSource(target, "mediaCard")}，高亮一律等下一帧读
 * {@code currentSource()} 决定。这样连点 5 次不会出现「点了 USB 高亮 USB、0.3 秒后又跳回
 * 蓝牙」的闪回。
 */
public class TileMedia extends FrameLayout {

    public interface Listener {
        void onPrev();

        void onPlayPause();

        void onNext();

        /** @param src {@link SourceClient#SRC_BT_MUSIC} / {@code SRC_USB_MUSIC} / {@code SRC_RADIO}。 */
        void onSource(int src);
    }

    private static final int[] CHIP_SRC = {SourceClient.SRC_BT_MUSIC, SourceClient.SRC_USB_MUSIC,
            SourceClient.SRC_RADIO};
    private static final String[] CHIP_NAME = {"蓝牙", "USB", "FM"};

    private final FrameLayout coverBox;
    private final ImageView coverImg;
    private final IconView coverNote;
    private final TextView title;
    private final TextView artist;
    private final TextView[] chips = new TextView[3];
    private final TextView lyric;
    private final View progTrack;
    private final View progFill;
    private final TextView timeCur;
    private final TextView timeDur;
    private final LinearLayout timeRow;
    private final IconView prevIcon;
    private final IconView playIcon;
    private final IconView nextIcon;
    private final View ctlRow;

    private Listener listener;

    private int lastSrc = -2;
    private boolean lastPlaying;
    private boolean lastHasData = true;
    private int lastProgW = -1;
    private Bitmap lastCover;

    public TileMedia(Context c) {
        super(c);
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        setClickable(false);

        /* ---- 封面 56×56 ---- */
        coverBox = Ui.frame(c);
        coverBox.setBackground(Ui.glass(14f, DashTokens.tile2(), DashTokens.line2()));
        coverNote = new IconView(c, IconPaths.NOTE, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        coverNote.setColor(DashTokens.tx3());
        coverBox.addView(coverNote, Ui.flGravity(26, 26, Gravity.CENTER));
        coverImg = new ImageView(c);
        coverImg.setVisibility(GONE);
        coverBox.addView(coverImg, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        addView(coverBox, Ui.flpm(56, 56, Gravity.TOP | Gravity.START, 19, 19, 0, 0));

        /* ---- 标题 / 歌手 ---- */
        title = Ui.text(c, "未在播放", 17f, DashTokens.tx(), true);
        title.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(title, Ui.flpm(312, 24, Gravity.TOP | Gravity.START, 85, 20, 0, 0));

        artist = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx3(), false);
        artist.setSingleLine(true);
        artist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(artist, Ui.flpm(312, 18, Gravity.TOP | Gravity.START, 85, 45, 0, 0));

        /* ---- 三信源芯片 ---- */
        LinearLayout chipRow = Ui.row(c);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < 3; i++) {
            final int src = CHIP_SRC[i];
            TextView t = Ui.text(c, CHIP_NAME[i], 12f, DashTokens.tx3(), false);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setIncludeFontPadding(false);
            t.setBackground(DashTokens.chipBg(false));
            t.setPadding(10, 0, 10, 0);
            t.setClickable(true);
            t.setFocusable(true);
            t.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (listener != null) listener.onSource(src);
                }
            });
            chips[i] = t;
            chipRow.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, 24, 0, i == 0 ? 0 : 6, 0, 0, 0));
        }
        addView(chipRow, Ui.flpm(220, 24, Gravity.TOP | Gravity.START, 109, 74, 0, 0));

        /* ---- 歌词 ---- */
        lyric = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx3(), false);
        lyric.setSingleLine(true);
        lyric.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(lyric, Ui.flpm(378, 20, Gravity.TOP | Gravity.START, 19, 112, 0, 0));

        /* ---- 进度 ---- */
        progTrack = new View(c);
        progTrack.setBackground(Ui.glass(2f, DashTokens.tile2(), 0));
        addView(progTrack, Ui.flpm(378, 4, Gravity.TOP | Gravity.START, 19, 148, 0, 0));
        progFill = new View(c);
        progFill.setBackground(Ui.glass(2f, DashTokens.acc(), 0));
        addView(progFill, Ui.flpm(0, 4, Gravity.TOP | Gravity.START, 19, 148, 0, 0));

        timeRow = Ui.row(c);
        timeCur = Ui.text(c, "0:00", DashTokens.T_MICRO, DashTokens.tx3(), false);
        timeCur.setSingleLine(true);
        timeRow.addView(timeCur);
        timeRow.addView(Ui.spacer(c));
        timeDur = Ui.text(c, "0:00", DashTokens.T_MICRO, DashTokens.tx3(), false);
        timeDur.setSingleLine(true);
        timeRow.addView(timeDur);
        addView(timeRow, Ui.flpm(378, 14, Gravity.TOP | Gravity.START, 19, 157, 0, 0));

        /* ---- 控制条 ---- */
        LinearLayout ctl = Ui.row(c);
        ctl.setGravity(Gravity.CENTER);
        ctlRow = ctl;
        prevIcon = new IconView(c, IconPaths.PREV, IconPaths.VB, IconPaths.VB, IconPaths.STROKE * 1.2f);
        prevIcon.setColor(DashTokens.tx());
        FrameLayout prev = Ui.frame(c);
        prev.setBackground(Ui.oval(DashTokens.tile2(), DashTokens.line2()));
        prev.addView(prevIcon, Ui.flGravity(20, 20, Gravity.CENTER));
        prev.setClickable(true);
        prev.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onPrev();
            }
        });
        ctl.addView(prev, Ui.lp(44, 44));

        FrameLayout play = Ui.frame(c);
        play.setBackground(Ui.oval(DashTokens.acc(), 0));
        playIcon = new IconView(c, IconPaths.PLAY, IconPaths.VB, IconPaths.VB, 2.2f);
        playIcon.setFillMode(true);
        playIcon.setColor(0xFFFFFFFF);
        play.addView(playIcon, Ui.flGravity(22, 22, Gravity.CENTER));
        play.setClickable(true);
        play.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onPlayPause();
            }
        });
        ctl.addView(play, Ui.lpm(48, 48, 0, 18, 0, 18, 0));

        nextIcon = new IconView(c, IconPaths.NEXT, IconPaths.VB, IconPaths.VB, IconPaths.STROKE * 1.2f);
        nextIcon.setColor(DashTokens.tx());
        FrameLayout next = Ui.frame(c);
        next.setBackground(Ui.oval(DashTokens.tile2(), DashTokens.line2()));
        next.addView(nextIcon, Ui.flGravity(20, 20, Gravity.CENTER));
        next.setClickable(true);
        next.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onNext();
            }
        });
        ctl.addView(next, Ui.lp(44, 44));
        addView(ctl, Ui.flpm(378, 50, Gravity.TOP | Gravity.START, 19, 180, 0, 0));

        applyTheme();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 数据刷新（MusicListener / 1s 节拍驱动）：只改文本、进度与可见性。 */
    public void refresh(DataHub hub) {
        DataHub.Music m = hub.now;
        int src = hub.currentSource();
        boolean hasData = m != null && m.hasData();

        /* ---- 信源高亮：只认回读出来的 currentSource() ---- */
        if (src != lastSrc) {
            lastSrc = src;
            for (int i = 0; i < 3; i++) {
                boolean on = src == CHIP_SRC[i];
                chips[i].setBackground(DashTokens.chipBg(on));
                chips[i].setTextColor(on ? DashTokens.acc2() : DashTokens.tx3());
            }
        }

        /* ---- 封面 ---- */
        Bitmap cover = (src == SourceClient.SRC_USB_MUSIC && m != null) ? m.cover : null;
        if (cover != null && cover.isRecycled()) cover = null;
        if (cover != lastCover) {
            lastCover = cover;
            if (cover == null) {
                coverImg.setVisibility(GONE);
                coverNote.setVisibility(VISIBLE);
            } else {
                coverImg.setScaleType(ImageView.ScaleType.FIT_XY);
                coverImg.setImageBitmap(cover);
                coverImg.setVisibility(VISIBLE);
                coverNote.setVisibility(GONE);
            }
        }

        /* ---- 标题 / 歌手 ---- */
        if (hasData) {
            String t = m.title == null ? "" : m.title;
            if (src == SourceClient.SRC_RADIO) {
                String f = DataHub.freqText(m.band, m.freq);
                if (f.length() > 0) t = f + (t.length() > 0 ? " · " + t : "");
            }
            Ui.setText(title, t.length() > 0 ? t : "未在播放");
            StringBuilder ab = new StringBuilder();
            if (m.artist != null && m.artist.length() > 0) ab.append(m.artist);
            if (m.album != null && m.album.length() > 0) {
                if (ab.length() > 0) ab.append(" · ");
                ab.append(m.album);
            }
            Ui.setText(artist, ab.length() > 0 ? ab.toString() : "未知歌手");
        } else {
            Ui.setText(title, "未在播放");
            Ui.setText(artist, src == SourceClient.SRC_RADIO ? "收音机"
                    : src == SourceClient.SRC_USB_MUSIC ? "USB 音乐" : "蓝牙音乐");
        }

        /* ---- 歌词 ---- */
        String ly = "";
        if (hasData) {
            String[] win = m.lyricWindow;
            if (win != null && win.length > 2 && win[2] != null && win[2].length() > 0) {
                ly = win[2];
            } else if (m.lyricLine != null) {
                ly = m.lyricLine;
            }
        }
        Ui.setText(lyric, ly);
        lyric.setVisibility(ly.length() == 0 ? GONE : VISIBLE);

        /* ---- 进度 ---- */
        boolean showProg = m != null && m.durationMs > 0;
        progTrack.setVisibility(showProg ? VISIBLE : GONE);
        progFill.setVisibility(showProg ? VISIBLE : GONE);
        if (showProg) {
            int durS = (int) (m.durationMs / 1000L);
            int posS = m.progressSec();
            Ui.setText(timeCur, fmt(posS));
            Ui.setText(timeDur, fmt(durS));
            int w = progTrack.getWidth();
            if (w > 0) {
                int pw = (int) (w * Math.min(1f, durS > 0 ? posS / (float) durS : 0f));
                if (pw != lastProgW) {
                    lastProgW = pw;
                    android.view.ViewGroup.LayoutParams lp = progFill.getLayoutParams();
                    lp.width = Math.max(0, pw);
                    progFill.setLayoutParams(lp);
                }
            }
        } else {
            timeRow.setVisibility(m != null && hasData ? VISIBLE : GONE);
            Ui.setText(timeCur, "");
            Ui.setText(timeDur, "");
        }

        /* ---- 播放态图标 ---- */
        boolean playing = m != null && m.playing;
        if (playing != lastPlaying || !lastHasData) {
            lastPlaying = playing;
            lastHasData = true;
            playIcon.setFillMode(!playing);
            playIcon.setPath(playing ? IconPaths.PAUSE : IconPaths.PLAY,
                    IconPaths.VB, IconPaths.VB, playing ? 2.6f : 0f);
        }
    }

    private static String fmt(int s) {
        if (s < 0) s = 0;
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        coverBox.setBackground(Ui.glass(14f, DashTokens.tile2(), DashTokens.line2()));
        coverNote.setColor(DashTokens.tx3());
        title.setTextColor(DashTokens.tx());
        artist.setTextColor(DashTokens.tx3());
        lyric.setTextColor(DashTokens.tx3());
        timeCur.setTextColor(DashTokens.tx3());
        timeDur.setTextColor(DashTokens.tx3());
        prevIcon.setColor(DashTokens.tx());
        nextIcon.setColor(DashTokens.tx());
        lastSrc = -2;
        lastProgW = -1;
    }
}
