package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.Paint;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.binder.RadioClient;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * v2.3.0：卡片主页的音乐卡（替换原导航卡的位置）。
 *
 * <p>版式按用户 2026-11-07 拍板的 v4 预览实现：
 * <ul>
 *   <li><b>不要封面</b> —— 省下的宽度全给文字和歌词</li>
 *   <li>歌名 + 歌手同一行，音源标签靠右（窄档隐藏标签）</li>
 *   <li>进度条 + 时间</li>
 *   <li><b>歌词独占中段</b>（{@code weight=1}），字号自适应：从上限往下试，
 *       直到整行放得下 —— <b>永不截断、不加省略号</b></li>
 *   <li><b>三个控制键等分整行</b>（各占 1/3，各自居中），贴卡片底部</li>
 * </ul>
 *
 * <p>宽度动画沿用原导航卡那套：播放中 1.85、无播放 0.85（见 {@code HomeScreen}）。
 * 同一实例会在这两档之间切换，所以尺寸变化统一走 {@link #setCompact(boolean)}。
 */
public class MusicCard extends LinearLayout {

    public interface Listener {
        void onMusicPrev();

        void onMusicToggle();

        void onMusicNext();

        void onToggleLyrics();
    }

    /** 歌词字号上下限（设计单位 px）：宽档 / 窄档。 */
    private static final float LYRIC_HI_WIDE = 42f, LYRIC_LO_WIDE = 16f;
    private static final float LYRIC_HI_COMPACT = 30f, LYRIC_LO_COMPACT = 12f;

    /* v2.3.6：控制键使用「竖条 + 实心三角」。原来的 IconPaths.PREV/NEXT 里
     * 那条竖线是**开放路径**，fill 模式下画不出来（只有三角可见），所以这里定义
     * 闭合矩形的竖条。 */
    private static final String I_PREV = "M4.5 5h2.6v14H4.5Z M19.5 5L9.2 12 19.5 19Z";
    private static final String I_PLAY = "M7 4.5L20 12 7 19.5Z";
    private static final String I_PAUSE = "M8 5h3v14H8Z M13.5 5h3v14h-3Z";
    private static final String I_NEXT = "M16.9 5h2.6v14h-2.6Z M4.5 5L14.8 12 4.5 19Z";

    private final TextView title, artist;
    private final LinearLayout keys;
    private final TextView timeLabel;
    private final FrameLayout lyricBox;
    private final TextView lyric;
    /**
     * v2.8.0：USB / FM 的中部主视觉（大号时间 / 大号频率）+ 下方小字。
     * 蓝牙时整个 midCol 一直是 GONE、lyric 一直是 VISIBLE，
     * 所以蓝牙的显示路径和改动前完全一致。
     */
    private final LinearLayout midCol;
    private final TextView bigText, subText;
    private final FrameLayout[] keyBox = new FrameLayout[3];
    private final IconView playIcon;

    private Listener listener;
    private boolean compact;
    private boolean playing;
    /** 当前歌词位显示的是占位提示（未在播放）而不是真歌词 —— 此时不做字号自适应。 */
    private boolean placeholder;
    /** 当前 USB 曲目是否有可展开的多行歌词。 */
    private boolean lyricsAvailable;
    /** 多行歌词已展开时，音乐栏改为显示已播放时间与总时长。 */
    private boolean lyricsExpanded;

    public MusicCard(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackground(Ui.cardTagged(this));
        setPadding(14, 14, 22, 14);

        /* ---- 第一行：歌名 · 歌手（**居中**，v2.3.6 用户要求）+ 右上角时间 ---- */
        FrameLayout head = Ui.frame(c);
        LinearLayout mid = Ui.row(c);
        mid.setGravity(Gravity.CENTER);
        title = Ui.text(c, "未连接", 21, Palette.TX, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(title, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 0));

        artist = Ui.text(c, "", 13, Palette.TX, false);
        artist.setAlpha(0.7f);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(artist, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 10, 0, 0, 0));
        head.addView(mid, Ui.flGravity(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        /* 时间叠在右上角（不占中央宽度，歌名/歌手才真正居中）。 */
        timeLabel = Ui.text(c, "", 11, Palette.TX, false);
        timeLabel.setAlpha(0.45f);
        timeLabel.setSingleLine(true);
        head.addView(timeLabel, Ui.flGravity(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL));

        /* v2.3.6：音源标签（蓝牙/本地/在线）去掉 —— 车机上只有一个音源，
         * 留着反而把居中的歌名挤歪。 */
        addView(head, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 0));

        /* v2.3.5：进度条整块去掉（用户要求）。时间在标题行右侧仍可看，
         * 省下的高度全部给歌词。 */

        /* ---- 第二行：歌词（独占剩余高度，水平+垂直居中，字号自适应）---- */
        lyricBox = Ui.frame(c);
        lyric = Ui.text(c, "", 24, Palette.TX, true);
        lyric.setSingleLine(true);
        lyric.setEllipsize(null);
        lyric.setGravity(Gravity.CENTER);
        lyric.setTypeface(lyric.getTypeface(), android.graphics.Typeface.BOLD);
        lyricBox.addView(lyric, Ui.flGravity(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        lyricBox.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null && lyricsAvailable) listener.onToggleLyrics();
            }
        });

        /* v2.8.0：非蓝牙音源的中部主视觉。默认 GONE，只有 USB / FM 时显示。 */
        midCol = Ui.col(c);
        midCol.setGravity(Gravity.CENTER);
        bigText = Ui.text(c, "", 34, Palette.TX, true);
        bigText.setSingleLine(true);
        bigText.setGravity(Gravity.CENTER);
        midCol.addView(bigText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 0, 0, 0));
        subText = Ui.text(c, "", 14, Palette.TX, false);
        subText.setAlpha(0.55f);
        subText.setSingleLine(true);
        subText.setGravity(Gravity.CENTER);
        midCol.addView(subText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 3, 0, 0));
        midCol.setVisibility(GONE);
        lyricBox.addView(midCol, Ui.flGravity(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        addView(lyricBox, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 4, 0, 0));
        lyricBox.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (r - l != or - ol) fitLyric();
            }
        });

        /* ---- 第四行：三个控制键等分整行 ---- */
        keys = Ui.row(c);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        keyBox[0] = key(c, I_PREV, false, new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onMusicPrev();
            }
        });
        keyBox[1] = key(c, I_PLAY, true, new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onMusicToggle();
            }
        });
        keyBox[2] = key(c, I_NEXT, false, new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onMusicNext();
            }
        });
        for (int i = 0; i < 3; i++) {
            keys.addView(keyBox[i], Ui.lpm(0, LayoutParams.MATCH_PARENT, 1f, 0, 0, 0, 0));
        }
        addView(keys, Ui.lpm(LayoutParams.MATCH_PARENT, 56, 0, 0, 0, 0, 0));

        playIcon = (IconView) keyBox[1].getChildAt(0);
        setCompact(false);
    }

    /** 一个键：整块可点，图标居中（三块 weight=1 自动等分整行）。 */
    private FrameLayout key(Context c, String path, boolean play, OnClickListener l) {
        FrameLayout box = Ui.frame(c);
        /* IconView 按 viewBox(24) 缩放，三角/竖条在 24 空间里只占 11~13，
         * 所以传 50/56 才以视觉 24~28 呈现（传 26 会小一圈）。 */
        IconView iv = Ui.iconFill(c, path, play ? 56 : 50, Palette.TX);
        box.addView(iv, Ui.flGravity(play ? 56 : 50, play ? 56 : 50, Gravity.CENTER));
        box.setOnClickListener(l);
        box.setClickable(true);
        return box;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setLyricsExpanded(boolean expanded) {
        lyricsExpanded = expanded;
    }

    /**
     * 宽档 / 窄档切换。宽度动画由 HomeScreen 触发，这里只负责把字号和键径换档，
     * 布局顺序与控件位置<b>完全不变</b>（避免切档时东西乱跳）。
     */
    public void setCompact(boolean on) {
        compact = on;
        int padH = on ? 18 : 22;
        setPadding(on ? 13 : 14, on ? 13 : 14, padH, on ? 13 : 14);
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, on ? 17 : 21);
        artist.setTextSize(TypedValue.COMPLEX_UNIT_PX, on ? 12 : 13);
        /* 音源标签的显隐交给 update()（要看有没有音乐），这里不碰。 */
        keys.getLayoutParams().height = on ? 46 : 56;
        keys.requestLayout();
        int small = on ? 44 : 50, big = on ? 48 : 56;
        for (int i = 0; i < 3; i++) {
            IconView iv = (IconView) keyBox[i].getChildAt(0);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) iv.getLayoutParams();
            int s = i == 1 ? big : small;
            lp.width = s;
            lp.height = s;
            iv.setLayoutParams(lp);
        }
        if (placeholder) alignPlaceholder(true);   // 窄档换边距
        fitLyric();
    }

    /**
     * 每秒由 HomeActivity.refresh 驱动（与 Dock 同源）。
     * v2.3.0：Dock 在卡片主页已隐藏，音乐信息只在这里显示。
     */
    public void update(DataHub hub) {
        DataHub.Music m = hub.now;
        if (m == null) return;
        /* v2.8.0：RADIO(1) / USB_MUSIC(2) 走新布局；其余（蓝牙）走原来的方法，一字未改。 */
        if (m.source == 1 || m.source == 2) {
            updateNonBt(m);
            return;
        }
        updateBt(m);
    }

    /** 蓝牙：原有逻辑原样保留。 */
    private void updateBt(DataHub.Music m) {
        lyricsAvailable = false;
        lyricBox.setClickable(false);
        if (midCol.getVisibility() != GONE) midCol.setVisibility(GONE);
        if (lyric.getVisibility() != VISIBLE) lyric.setVisibility(VISIBLE);
        boolean has = m.hasData();

        if (!has) {
            if (!"未连接".equals(title.getText().toString())) {
                title.setText("未连接");
                title.setAlpha(0.5f);
            }
            artist.setText("");
            showPlaceholder("未在播放");
            if (timeLabel.getText().length() > 0) timeLabel.setText("");
            setPlaying(false);
            setDimKeys(true);
            return;
        }

        setDimKeys(false);
        alignPlaceholder(false);     // 有歌了，歌词回垂直居中
        title.setAlpha(1f);
        String t = m.title == null ? "" : m.title;
        String a = m.artist == null ? "" : m.artist;
        if (!t.equals(title.getText().toString())) title.setText(t);
        if (!a.equals(artist.getText().toString())) artist.setText(a);

        String lyr = m.lyricLine == null ? "" : m.lyricLine;
        setLyric(lyr.length() > 0 ? lyr : t);

        setPlaying(m.playing);
        int totalSec = (int) (m.durationMs / 1000);
        int nowSec = m.progressSec();
        String tl = fmt(nowSec) + " / " + fmt(totalSec);
        if (!tl.equals(timeLabel.getText().toString())) timeLabel.setText(tl);
    }

    /**
     * v2.8.0：USB / FM。中部换成「大号主视觉 + 小字副标」，标题行沿用同一套位置。
     *
     * <p>USB：大号已播时间 + "/ 总时长"。右上角时间留空（中部已有，重复没意义）。
     * <p>FM：大号频率 + 立体声（没有就不显示副标）。这车不推 RDS 台名，所以不设计台名字段。
     */
    private void updateNonBt(DataHub.Music m) {
        boolean isRadio = m.source == 1;
        boolean has = isRadio ? m.freq > 0 : m.hasData();
        boolean showLyrics = !isRadio && has && m.lyricDoc != null && m.lyricDoc.hasLines();
        lyricsAvailable = showLyrics;
        lyricBox.setClickable(showLyrics);
        boolean showLyricLine = showLyrics && !lyricsExpanded;

        if (showLyricLine) {
            if (lyric.getVisibility() != VISIBLE) lyric.setVisibility(VISIBLE);
            if (midCol.getVisibility() != GONE) midCol.setVisibility(GONE);
            alignPlaceholder(false);
        } else {
            if (lyric.getVisibility() != GONE) lyric.setVisibility(GONE);
            if (midCol.getVisibility() != VISIBLE) midCol.setVisibility(VISIBLE);
        }

        if (!has) {
            if (!"未连接".equals(title.getText().toString())) {
                title.setText("未连接");
                title.setAlpha(0.5f);
            }
            artist.setText("");
            bigText.setText("");
            subText.setText("未在播放");
            subText.setVisibility(VISIBLE);
            if (timeLabel.getText().length() > 0) timeLabel.setText("");
            setPlaying(false);
            setDimKeys(true);
            return;
        }

        setDimKeys(false);
        title.setAlpha(1f);

        if (isRadio) {
            String t = "收音机";
            if (!t.equals(title.getText().toString())) title.setText(t);
            String a = RadioClient.bandName(m.band);
            if (!a.equals(artist.getText().toString())) artist.setText(a);

            bigText.setText(DataHub.freqText(m.band, m.freq));
            String sub = m.stereo ? "立体声" : "";
            if (!sub.equals(subText.getText().toString())) subText.setText(sub);
            subText.setVisibility(sub.length() > 0 ? VISIBLE : GONE);
            if (timeLabel.getText().length() > 0) timeLabel.setText("");
        } else {
            String t = m.title == null ? "" : m.title;
            if (!t.equals(title.getText().toString())) title.setText(t);
            String a = m.artist == null ? "" : m.artist;
            if (!a.equals(artist.getText().toString())) artist.setText(a);

            if (showLyricLine) {
                int idx = m.lyricIndex;
                if (idx < 0) {
                    idx = m.lyricDoc.indexAt(m.realPosMs >= 0 ? m.realPosMs : 0,
                            m.lyricOffsetMs);
                }
                String current = idx >= 0 ? m.lyricDoc.textAt(idx) : "";
                setLyric(current.length() > 0 ? current : t);
                String tl = fmt(m.progressSec()) + " / " + fmt((int) (m.durationMs / 1000));
                if (!tl.equals(timeLabel.getText().toString())) timeLabel.setText(tl);
            } else {
                bigText.setText(fmt(m.progressSec()));
                subText.setText("/ " + fmt((int) (m.durationMs / 1000)));
                subText.setVisibility(VISIBLE);
                if (timeLabel.getText().length() > 0) timeLabel.setText("");
            }
        }
        setPlaying(m.playing);
    }

    private void setPlaying(boolean p) {
        if (p == playing) return;
        playing = p;
        playIcon.setPath(p ? I_PAUSE : I_PLAY, 24f, 24f, 0f);
        playIcon.setFillMode(true);
        playIcon.setColor(Palette.TX);
    }

    /** 无音乐时三键压到 28% 透明度，但尺寸/位置不变（切歌不跳）。 */
    private void setDimKeys(boolean dim) {
        float alpha = dim ? 0.28f : 1f;
        for (int i = 0; i < 3; i++) keyBox[i].setAlpha(alpha);
    }

    private void setLyric(String s) {
        if (s == null) s = "";
        placeholder = false;
        if (s.equals(lyric.getText().toString()) && lyric.getTextSize() > 0) {
            fitLyric();
            return;
        }
        lyric.setText(s);
        fitLyric();
    }

    /** 占位提示（未在播放）：固定字号，避免 4 个字被自适应放大到 40+ 号。 */
    private void showPlaceholder(String s) {
        placeholder = true;
        if (!s.equals(lyric.getText().toString())) lyric.setText(s);
        lyric.setTextSize(TypedValue.COMPLEX_UNIT_PX, compact ? 20 : 26);
        alignPlaceholder(true);
    }

    /**
     * v2.7.13（P1-9 最终做法）：无音乐时占位文字**贴着标题下方**，不要垂直居中。
     *
     * <p>试过在中段放大音符图标填白，实测 26% 透明度的双音符在窄档上看着像两个字母「dd」，
     * 比留白更糟，所以撤掉。改成：有歌词时居中（正常状态），没音乐时顶部对齐（贴住标题），
     * 空白留在文字与控制键之间 —— 那是有意的"空"，不会读成排版坏了。
     */
    private void alignPlaceholder(boolean on) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) lyric.getLayoutParams();
        if (lp == null) return;
        lp.gravity = on ? (Gravity.TOP | Gravity.CENTER_HORIZONTAL) : Gravity.CENTER;
        lp.topMargin = on ? (compact ? 8 : 12) : 0;
        lyric.setLayoutParams(lp);
    }

    /**
     * 歌词字号自适应：从上限往下以 0.5px 递减，直到整行放得下。
     * <b>用户要求"不同歌词长度都要能完全显示 + 字体尽量大"</b>，所以宁可缩小也不截断。
     */
    private void fitLyric() {
        final int avail = lyricBox.getWidth();
        if (avail <= 0) {
            lyricBox.post(new Runnable() {
                public void run() {
                    fitLyric();
                }
            });
            return;
        }
        if (placeholder) {
            lyric.setTextSize(TypedValue.COMPLEX_UNIT_PX, compact ? 20 : 26);
            return;
        }
        String s = lyric.getText().toString();
        if (s.length() == 0) return;
        float hi = compact ? LYRIC_HI_COMPACT : LYRIC_HI_WIDE;
        float lo = compact ? LYRIC_LO_COMPACT : LYRIC_LO_WIDE;
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(lyric.getTypeface());
        float size = hi;
        while (size > lo) {
            p.setTextSize(size);
            if (p.measureText(s) <= avail) break;
            size -= 0.5f;
        }
        lyric.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
    }

    private static String fmt(int sec) {
        if (sec <= 0) return "--:--";
        return String.format(java.util.Locale.US, "%02d:%02d", sec / 60, sec % 60);
    }
}
