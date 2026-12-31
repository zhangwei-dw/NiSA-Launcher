package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.LyricDocument;

/**
 * 多行歌词控件：当前行高亮加粗，其余行降低亮度，切到新的一句时自动滚到视口中间。
 *
 * <p>只用一个 TextView + Spannable，避免为每一句歌词创建 View；旧车机上切歌时
 * 的 View 创建/回收成本明显更低。每次只更新当前行变化，不按进度逐帧重排。
 */
public final class LyricScrollView extends FrameLayout {

    private final ScrollView scroll;
    private final TextView text;
    private LyricDocument document;
    private int currentIndex = -1;
    private int currentColor;
    private int normalColor;
    private float textSizePx;
    private String emptyText = "";
    private int[] lineStarts = new int[0];
    private String signature = "";
    private int lastScrolledIndex = Integer.MIN_VALUE;
    private int lastScrolledDoc = 0;
    private boolean pendingScroll;
    private int scrollRetries;

    public LyricScrollView(Context c, int currentColor, int normalColor, float textSizePx) {
        super(c);
        this.currentColor = currentColor;
        this.normalColor = normalColor;
        this.textSizePx = textSizePx;

        scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        text = new TextView(c);
        text.setIncludeFontPadding(false);
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx);
        text.setTextColor(normalColor);
        text.setGravity(Gravity.CENTER_HORIZONTAL);
        text.setLineSpacing(0, 1.12f);
        text.setPadding(0, 0, 0, 0);
        scroll.addView(text, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    /** 当前字号下 TextView 的单行高度（用于让卡片歌词视口恰好容纳整数行）。 */
    public int getLineHeightPx() {
        return text.getLineHeight();
    }

    public void setColors(int currentColor, int normalColor) {
        if (this.currentColor == currentColor && this.normalColor == normalColor) return;
        this.currentColor = currentColor;
        this.normalColor = normalColor;
        rebuild(true);
    }

    public void setTextSize(float px) {
        if (Math.abs(px - textSizePx) < 0.01f) return;
        textSizePx = px;
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx);
        rebuild(false);
    }

    public void setEmptyText(String value) {
        String s = value == null ? "" : value;
        if (s.equals(emptyText)) return;
        emptyText = s;
        rebuild(true);
    }

    /** 整块歌词区域（含内部滚动视图）的统一点击入口。 */
    public void setTapListener(OnClickListener listener) {
        setOnClickListener(listener);
        scroll.setOnClickListener(listener);
        text.setOnClickListener(listener);
    }

    public void setDocument(LyricDocument doc, int index) {
        if (doc == document && index == currentIndex) {
            if (doc == null) rebuild(false);
            return;
        }
        boolean changedDoc = doc != document;
        document = doc;
        currentIndex = doc == null ? -1 : Math.max(-1, Math.min(index, doc.lineCount() - 1));
        rebuild(changedDoc);
    }

    public void setDocument(LyricDocument doc) {
        setDocument(doc, doc == null ? -1 : 0);
    }

    public int getCurrentIndex() {
        return currentIndex;
    }

    public LyricDocument getDocument() {
        return document;
    }

    private void rebuild(boolean resetScroll) {
        String newSignature = System.identityHashCode(document) + "|" + currentIndex + "|"
                + currentColor + "|" + normalColor + "|" + textSizePx + "|" + emptyText;
        if (!resetScroll && newSignature.equals(signature)) return;
        signature = newSignature;

        boolean empty = document == null || !document.hasLines();
        if (empty) {
            lineStarts = new int[0];
            text.setText(emptyText == null ? "" : emptyText);
            text.setTextColor(normalColor);
            text.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) text.getLayoutParams();
            lp.height = LayoutParams.MATCH_PARENT;
            text.setLayoutParams(lp);
            scroll.setFillViewport(true);
            scroll.scrollTo(0, 0);
            lastScrolledIndex = Integer.MIN_VALUE;
            lastScrolledDoc = 0;
            pendingScroll = false;
            return;
        }

        int count = document.lineCount();
        lineStarts = new int[count];
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < count; i++) {
            lineStarts[i] = sb.length();
            String line = document.textAt(i);
            if (line == null) line = "";
            int start = sb.length();
            sb.append(line);
            int end = sb.length();
            boolean active = i == currentIndex;
            if (end > start) {
                sb.setSpan(new ForegroundColorSpan(active ? currentColor : normalColor),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (active) {
                    sb.setSpan(new StyleSpan(Typeface.BOLD), start, end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            if (i < count - 1) sb.append('\n');
        }

        text.setGravity(Gravity.CENTER_HORIZONTAL);
        text.setTextColor(normalColor);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) text.getLayoutParams();
        lp.height = LayoutParams.WRAP_CONTENT;
        text.setLayoutParams(lp);
        scroll.setFillViewport(false);
        text.setText(sb, TextView.BufferType.SPANNABLE);
        if (resetScroll || lastScrolledIndex != currentIndex
                || lastScrolledDoc != System.identityHashCode(document)) {
            pendingScroll = true;
            scrollRetries = 0;
            scroll.scrollTo(0, 0);
            post(new Runnable() {
                public void run() {
                    scrollToCurrent();
                }
            });
        }
    }

    private void scrollToCurrent() {
        if (!pendingScroll || document == null || !document.hasLines()) return;
        Layout layout = text.getLayout();
        if (layout == null || text.getWidth() <= 0 || scroll.getHeight() <= 0) {
            if (isShown() && scrollRetries++ < 25) {
                postDelayed(new Runnable() {
                    public void run() {
                        scrollToCurrent();
                    }
                }, 40);
            } else {
                pendingScroll = false;
                scrollRetries = 0;
            }
            return;
        }
        scrollRetries = 0;
        pendingScroll = false;
        int count = lineStarts.length;
        if (count == 0) return;
        int index = currentIndex;
        if (index < 0 || index >= count) {
            scroll.scrollTo(0, 0);
            lastScrolledIndex = currentIndex;
            lastScrolledDoc = System.identityHashCode(document);
            return;
        }
        int charStart = lineStarts[index];
        int visualLine = layout.getLineForOffset(charStart);
        int top = layout.getLineTop(visualLine);
        int bottom = layout.getLineBottom(visualLine);
        int viewport = scroll.getHeight();
        int target = top - Math.max(0, (viewport - (bottom - top)) / 2);
        int max = Math.max(0, text.getHeight() - viewport);
        if (target < 0) target = 0;
        if (target > max) target = max;
        scroll.scrollTo(0, target);
        lastScrolledIndex = currentIndex;
        lastScrolledDoc = System.identityHashCode(document);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (document != null && document.hasLines() && h != oldh) {
            pendingScroll = true;
            scrollRetries = 0;
            post(new Runnable() {
                public void run() {
                    scrollToCurrent();
                }
            });
        }
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && document != null && document.hasLines()) {
            pendingScroll = true;
            scrollRetries = 0;
            post(new Runnable() {
                public void run() {
                    scrollToCurrent();
                }
            });
        }
    }
}
