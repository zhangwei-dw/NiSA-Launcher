package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.WallpaperView;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 壁纸库托盘（§5.8，[40,296,1200,424]，贴底、上圆角 40）。
 *
 * <p>数据全部复用既有设施，不另开一套：
 * 列表 = {@code Prefs.getWallpaperList()}，预设 = {@code WallpaperView.DAY_PRESETS /
 * NIGHT_PRESETS} + {@code Prefs.getWallpaperPreset(night)}，写回 = {@code
 * Prefs.setWallpaperPreset / setWallpaperImage / clearWallpaperImage}；导入不在这里做，
 * 直接回调让 Activity 走 {@code WallpaperPage.openPickerForDebug()}（既有选择器）。
 *
 * <p>槽位（昼 / 夜）由右上角分段按钮决定，默认跟随当前主题。缩略图 160×90、圆角 18，
 * 当前项 2px 强调描边 + ✓ 角标。
 */
public class WallpaperSheet extends FrameLayout {

    public interface Listener {
        /** 壁纸变了（Activity 里走 applyWallpaper(true)）。 */
        void onWallpaperChanged();

        void onToast(String msg);

        /** 点「导入」卡（Activity 调 WallpaperPage 的既有选择器）。 */
        void onImport();
    }

    private static final int THUMB_W = 160, THUMB_H = 90, THUMB_R = 18, THUMB_GAP = 12;
    private static final int SHEET_R = 40;

    /* 缩略图缓存与线程池（静态，和 WallpaperPage 的 THUMB_CACHE 分开，互不影响）。 */
    private static final LruCache<String, Bitmap> THUMBS =
            new LruCache<String, Bitmap>(6 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value == null ? 0 : Math.max(1, value.getByteCount());
                }
            };
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private Listener listener;

    private final LinearLayout presetRow;
    private final LinearLayout mineRow;
    private final TextView title;
    private final TextView presetLabel;
    private final TextView mineLabel;
    private final TextView hint;
    private final FrameLayout segNight, segDay;
    private final TextView segNightText, segDayText;

    private boolean slotNight = true;
    private boolean bound;

    public WallpaperSheet(Context c, Prefs prefs) {
        super(c);
        this.prefs = prefs;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadii(new float[]{SHEET_R, SHEET_R, SHEET_R, SHEET_R, 0f, 0f, 0f, 0f});
        bg.setColor(DashTokens.sheet());
        setBackground(bg);

        /* 顶部拖拽条 */
        View handle = new View(c);
        handle.setBackground(Ui.glass(2f, DashTokens.pg(), 0));
        addView(handle, Ui.flpm(40, 4, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 14, 0, 0));

        title = Ui.text(c, "壁纸", DashTokens.T_CARD_TITLE, DashTokens.tx(), true);
        title.setSingleLine(true);
        addView(title, Ui.flpm(200, 30, Gravity.TOP | Gravity.START, 32, 30, 0, 0));

        /* 昼 / 夜 槽位分段 */
        LinearLayout seg = Ui.row(c);
        seg.setBackground(Ui.glass(16f, DashTokens.tile2(), DashTokens.line2()));
        seg.setPadding(4, 4, 4, 4);
        segNight = segHalf(c, "夜间", new OnClickListener() {
            public void onClick(View v) {
                setSlot(true);
            }
        });
        segDay = segHalf(c, "白天", new OnClickListener() {
            public void onClick(View v) {
                setSlot(false);
            }
        });
        segNightText = (TextView) segNight.getChildAt(0);
        segDayText = (TextView) segDay.getChildAt(0);
        seg.addView(segNight, Ui.lp(84, 30));
        seg.addView(segDay, Ui.lpm(84, 30, 0, 4, 0, 0, 0));
        addView(seg, Ui.flpm(176, 38, Gravity.TOP | Gravity.END, 0, 28, 32, 0));

        presetLabel = Ui.text(c, "预设", DashTokens.T_SUB, DashTokens.tx3(), false);
        presetLabel.setSingleLine(true);
        addView(presetLabel, Ui.flpm(200, 18, Gravity.TOP | Gravity.START, 32, 84, 0, 0));

        presetRow = Ui.row(c);
        addView(presetRow, Ui.flpm(1120, THUMB_H, Gravity.TOP | Gravity.START, 32, 108, 0, 0));

        mineLabel = Ui.text(c, "我的图片", DashTokens.T_SUB, DashTokens.tx3(), false);
        mineLabel.setSingleLine(true);
        addView(mineLabel, Ui.flpm(200, 18, Gravity.TOP | Gravity.START, 32, 220, 0, 0));

        mineRow = Ui.row(c);
        HorizontalScrollView sv = new HorizontalScrollView(c);
        sv.setHorizontalScrollBarEnabled(false);
        sv.addView(mineRow, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT));
        addView(sv, Ui.flpm(1120, THUMB_H, Gravity.TOP | Gravity.START, 32, 244, 0, 0));

        hint = Ui.text(c, "点缩略图即应用 · 下滑收起 · 壁纸页双击可快速换下一张",
                DashTokens.T_MICRO, DashTokens.tx3(), false);
        hint.setSingleLine(true);
        addView(hint, Ui.flpm(900, 18, Gravity.TOP | Gravity.START, 32, 368, 0, 0));

        setSlot(DashTokens.night());
    }

    private FrameLayout segHalf(Context c, String label, OnClickListener click) {
        FrameLayout f = Ui.frame(c);
        TextView t = Ui.text(c, label, 13f, DashTokens.tx2(), true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        f.addView(t, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT, Gravity.CENTER));
        f.setClickable(true);
        f.setOnClickListener(click);
        return f;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setPrefs(Prefs p) {
        prefs = p;
        rebuild();
    }

    public boolean slotNight() {
        return slotNight;
    }

    public void setSlot(boolean night) {
        slotNight = night;
        styleSegment();
        rebuild();
    }

    private void styleSegment() {
        segNight.setBackground(Ui.glass(12f, slotNight ? DashTokens.acc() : 0, 0));
        segDay.setBackground(Ui.glass(12f, slotNight ? 0 : DashTokens.acc(), 0));
        segNightText.setTextColor(slotNight ? 0xFFFFFFFF : DashTokens.tx2());
        segDayText.setTextColor(slotNight ? DashTokens.tx2() : 0xFFFFFFFF);
    }

    /** 重建两行缩略图（托盘打开 / 换图后调用）。 */
    public void rebuild() {
        if (prefs == null) return;
        bound = true;
        buildPresets();
        buildMine();
    }

    private void buildPresets() {
        Context c = getContext();
        presetRow.removeAllViews();
        int[] presets = slotNight ? WallpaperView.NIGHT_PRESETS : WallpaperView.DAY_PRESETS;
        int curPreset = prefs.getWallpaperPreset(slotNight);
        String curImage = prefs.getWallpaperImage(slotNight);
        boolean imageActive = (curImage != null && curImage.length() > 0)
                || prefs.getWallpaperVideo(slotNight).length() > 0;
        for (int i = 0; i < presets.length; i++) {
            final int preset = presets[i];
            boolean selected = !imageActive && curPreset == preset;
            FrameLayout cell = thumbCell(c, selected);
            WallpaperView wv = new WallpaperView(c);
            wv.setPreset(preset);
            cell.addView(wv, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT));
            TextView name = Ui.text(c, WallpaperView.NAMES[preset], 11f, 0xFFFFFFFF, false);
            name.setSingleLine(true);
            /* §10.2-5：三卡（含托盘缩略图）一律不叠投影类效果（本包内相关 API 调用 0 处）。
             * 原来这行给文字加了一层模糊阴影，改成压一层半透明黑胶囊保证可读。 */
            name.setBackground(Ui.glass(8f, 0x99000000, 0));
            name.setPadding(6, 2, 6, 2);
            cell.addView(name, Ui.flpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START, 10, 0, 0, 8));
            addCheck(cell, selected);
            cell.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    prefs.setWallpaperPreset(slotNight, preset);
                    prefs.clearWallpaperImage(slotNight);
                    rebuild();
                    if (listener != null) {
                        listener.onWallpaperChanged();
                        listener.onToast((slotNight ? "夜间" : "昼间") + "壁纸已设为「"
                                + WallpaperView.NAMES[preset] + "」");
                    }
                }
            });
            presetRow.addView(cell, Ui.lpm(THUMB_W, THUMB_H, 0, i == 0 ? 0 : THUMB_GAP, 0, 0, 0));
        }
    }

    private void buildMine() {
        Context c = getContext();
        mineRow.removeAllViews();
        ArrayList<String> list = prefs.getWallpaperList();
        String curImage = prefs.getWallpaperImage(slotNight);
        int added = 0;
        for (int i = 0; i < list.size() && added < 24; i++) {
            final String path = list.get(i);
            if (path == null || path.length() == 0) continue;
            boolean selected = path.equals(curImage);
            FrameLayout cell = thumbCell(c, selected);
            ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cell.addView(iv, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT));
            loadThumb(iv, path);
            addCheck(cell, selected);
            cell.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    prefs.setWallpaperImage(slotNight, path);
                    rebuild();
                    if (listener != null) {
                        listener.onWallpaperChanged();
                        listener.onToast((slotNight ? "夜间" : "昼间") + "壁纸已更换");
                    }
                }
            });
            mineRow.addView(cell, Ui.lpm(THUMB_W, THUMB_H, 0, added == 0 ? 0 : THUMB_GAP, 0, 0, 0));
            added++;
        }
        /* 「导入」卡（永远在最后） */
        FrameLayout imp = thumbCell(c, false);
        IconView plus = new IconView(c, IconPaths.DOWNLOAD, IconPaths.VB, IconPaths.VB,
                IconPaths.STROKE);
        plus.setColor(DashTokens.tx3());
        imp.addView(plus, Ui.flGravity(24, 24, Gravity.CENTER));
        imp.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onImport();
            }
        });
        mineRow.addView(imp, Ui.lpm(THUMB_W, THUMB_H, 0, added == 0 ? 0 : THUMB_GAP, 0, 0, 0));
    }

    private FrameLayout thumbCell(Context c, boolean selected) {
        FrameLayout cell = Ui.frame(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(THUMB_R);
        d.setColor(selected ? 0x00000000 : DashTokens.tile2());
        if (selected) d.setStroke(2, DashTokens.acc());
        else d.setStroke(1, DashTokens.line2());
        cell.setBackground(d);
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setClipChildren(true);
        cell.setClipToPadding(true);
        return cell;
    }

    private void addCheck(FrameLayout cell, boolean selected) {
        if (!selected) return;
        Context c = cell.getContext();
        FrameLayout badge = Ui.frame(c);
        badge.setBackground(Ui.oval(DashTokens.acc(), 0));
        IconView check = new IconView(c, IconPaths.CHECK, IconPaths.VB, IconPaths.VB, 2.4f);
        check.setColor(0xFFFFFFFF);
        badge.addView(check, Ui.flGravity(12, 12, Gravity.CENTER));
        cell.addView(badge, Ui.flpm(20, 20, Gravity.TOP | Gravity.END, 0, 8, 8, 0));
    }

    private void loadThumb(final ImageView iv, final String path) {
        Bitmap cached = THUMBS.get(path);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setTag(path);
        try {
            POOL.execute(new Runnable() {
                public void run() {
                    final Bitmap b = decodeThumb(path);
                    if (b == null) return;
                    THUMBS.put(path, b);
                    main.post(new Runnable() {
                        public void run() {
                            if (path.equals(iv.getTag())) iv.setImageBitmap(b);
                        }
                    });
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 长边按 320px 降采样（160×90 的 2 倍），避免整屏壁纸直读吃内存。 */
    private static Bitmap decodeThumb(String path) {
        try {
            File f = new File(path);
            if (!f.isFile()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int s = 1;
            while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= 320) s *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = s;
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 托盘打开时刷新一次（槽位跟随当前主题）。 */
    public void onOpen(boolean night) {
        if (!bound) rebuild();
        setSlot(night);
    }

    /** 托盘收起时清掉缩略图引用（内存紧张时可再调 trimMemory）。 */
    public static void trimMemory() {
        THUMBS.evictAll();
    }

    @Override
    protected void onDetachedFromWindow() {
        main.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }

    public void applyTheme() {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadii(new float[]{SHEET_R, SHEET_R, SHEET_R, SHEET_R, 0f, 0f, 0f, 0f});
        bg.setColor(DashTokens.sheet());
        setBackground(bg);
        title.setTextColor(DashTokens.tx());
        presetLabel.setTextColor(DashTokens.tx3());
        mineLabel.setTextColor(DashTokens.tx3());
        hint.setTextColor(DashTokens.tx3());
        styleSegment();
        rebuild();
    }
}
