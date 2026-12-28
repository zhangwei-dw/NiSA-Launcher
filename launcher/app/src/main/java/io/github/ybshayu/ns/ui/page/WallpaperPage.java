package io.github.ybshayu.ns.ui.page;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.WallpaperStore;
import io.github.ybshayu.ns.data.DynamicWallpaperStore;
import io.github.ybshayu.ns.data.WallpaperMedia;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.WallpaperView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 壁纸页（规范 §5/§9）。
 *
 * - 昼夜双槽：预设渐变（昼 3 / 夜 2）+ 用户图片；点=设昼间，长按=设夜间
 * - 每槽独立「恢复默认」按钮
 * - 「我的图片」网格 + 「添加壁纸」打开**内置文件选择器**（逐层浏览，不自动递归扫描）
 * - 缩略图 LRU 缓存 + 双线程解码，U 盘插拔自动清缓存
 * - 冷启动时把还在 U 盘上的旧壁纸路径迁回内部存储
 */
public class WallpaperPage extends Page {

    public interface Listener {
        void onWallpaperChanged();
        void onModeChanged(int mode);
        void toast(String msg);
    }

    /* ---------- 缩略图：全页共用一个缓存与线程池 ---------- */
    /** P2：缩略图缓存按字节限容（原按 24 条计，约 3~6MB 常驻）。 */
    private static final int THUMB_CACHE_BYTES = 3 * 1024 * 1024;
    private static final LruCache<String, Bitmap> THUMB_CACHE =
            new LruCache<String, Bitmap>(THUMB_CACHE_BYTES) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value == null ? 0 : Math.max(1, value.getByteCount());
                }
            };
    private static final ExecutorService THUMB_POOL = Executors.newFixedThreadPool(2);

    /** P0-4/P2：内存紧张时丢弃缩略图缓存（重新进入页面会按需解码）。 */
    public static void trimMemory() {
        THUMB_CACHE.evictAll();
    }

    /* v1.9.24：自动扫描上限与壁纸门槛（横屏、至少 1280×720、≤30MB） */
    private static final int SCAN_MAX_RESULTS = 240;
    private static final int SCAN_MAX_VISITED = 6000;
    private static final int SCAN_MIN_W = 1280, SCAN_MIN_H = 720;
    private static final long SCAN_MAX_BYTES = 30L * 1024 * 1024;

    private final LinearLayout dayThumbs;
    private final LinearLayout nightThumbs;
    private final LinearLayout mineGrid;
    private final LinearLayout dynamicGrid;
    private final ScrollView libraryScroll;
    private final View dynamicPanel;
    private final LinearLayout modeRow;
    private final TextView daySlotName, nightSlotName;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Listener listener;
    private Prefs prefs;

    /* 文件选择器状态 */
    private FrameLayout picker;
    private LinearLayout pickerList;
    private TextView pickerPath;
    private File pickerDir;
    private final List<String> picked = new ArrayList<String>();
    private TextView pickedCount;
    private long lastSlotResetAt;
    private boolean pickerDynamic;
    private boolean importing;

    /* v2.9.14：存储权限。部分 Android 9 车机/隐私策略会把 target<23 的安装时权限也拦掉，
     * 导致 listFiles() 全部返回 null（每个文件夹都「无法读取」/没有权限）。
     * 这里显式检查 + 动态申请 + 页内引导面板兜底。 */
    public static final int REQ_STORAGE = 4101;
    private Runnable permPending;
    private boolean pickerShowsPerm;

    /* v1.9.24：自动扫描（U 盘 + 车机）的取消令牌；切到手动目录时作废旧扫描结果 */
    private volatile int scanToken;

    /** 一张扫描命中的壁纸（缓存分辨率与来源，网格直接用，避免 UI 线程重复解码）。 */
    private static final class ScanItem {
        final File file;
        final int w, h;
        final boolean usb;
        ScanItem(File f, int w, int h, boolean usb) {
            this.file = f; this.w = w; this.h = h; this.usb = usb;
        }
    }

    private BroadcastReceiver mediaWatcher;

    public WallpaperPage(Context c) {
        super(c, "壁纸", "点=设昼间 · 长按=设夜间");

        LinearLayout wrap = Ui.row(c);
        body.addView(wrap, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView sv = new ScrollView(c);
        libraryScroll = sv;
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout slots = Ui.col(c);
        sv.addView(slots, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout imports = Ui.row(c);
        String[] importLabels = {"＋ 添加静态壁纸", "＋ 添加动态壁纸"};
        for (int index = 0; index < importLabels.length; index++) {
            final boolean dynamic = index == 1;
            TextView entry = Ui.text(c, importLabels[index], 15, Palette.TX, true);
            entry.setGravity(Gravity.CENTER);
            entry.setPadding(16, 14, 16, 14);
            entry.setMinHeight(52);
            entry.setBackground(Ui.glass(13f, dynamic ? 0x334DA3FF : 0x1AFFFFFF, dynamic ? Palette.ACC : 0x33FFFFFF));
            entry.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    showPicker(dynamic);
                }
            });
            imports.addView(entry, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, index == 0 ? 0 : 14, 0, 0, 0));
        }
        slots.addView(imports, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 14));

        /* ---- 壁纸模式 ---- */
        FrameLayout mp = panel(c);
        LinearLayout mc = Ui.col(c);
        mp.addView(mc, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        mc.addView(panelTitle(c, "壁纸模式"));
        modeRow = Ui.row(c);
        mc.addView(modeRow, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        slots.addView(mp, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* ---- 昼间槽 ---- */
        FrameLayout dp = panel(c);
        LinearLayout dc = Ui.col(c);
        dp.addView(dc, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LinearLayout dHead = Ui.row(c);
        dHead.setGravity(Gravity.CENTER_VERTICAL);
        dHead.addView(panelTitle(c, "昼间壁纸"));
        dHead.addView(Ui.spacer(c));
        daySlotName = Ui.text(c, "", 11, Palette.TX, false);
        daySlotName.setAlpha(0.5f);
        dHead.addView(daySlotName, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));
        dHead.addView(resetBtn(c, false));
        dc.addView(dHead, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        dayThumbs = Ui.row(c);
        dc.addView(dayThumbs, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        slots.addView(dp, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        /* ---- 夜间槽 ---- */
        FrameLayout np = panel(c);
        LinearLayout nc = Ui.col(c);
        np.addView(nc, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LinearLayout nHead = Ui.row(c);
        nHead.setGravity(Gravity.CENTER_VERTICAL);
        nHead.addView(panelTitle(c, "夜间壁纸"));
        nHead.addView(Ui.spacer(c));
        nightSlotName = Ui.text(c, "", 11, Palette.TX, false);
        nightSlotName.setAlpha(0.5f);
        nHead.addView(nightSlotName, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));
        nHead.addView(resetBtn(c, true));
        nc.addView(nHead, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        nightThumbs = Ui.row(c);
        nc.addView(nightThumbs, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        slots.addView(np, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        /* ---- 我的图片 ---- */
        FrameLayout ip = panel(c);
        LinearLayout ic = Ui.col(c);
        ip.addView(ic, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v2.7.2：「＋ 添加」从面板末尾提到标题行右侧 —— 原来要滚到「我的图片」最底部才看得到。 */
        LinearLayout mineHead = Ui.row(c);
        mineHead.setGravity(Gravity.CENTER_VERTICAL);
        mineHead.addView(panelTitle(c, "静态壁纸"));
        mineHead.addView(Ui.spacer(c));
        TextView add = Ui.text(c, "＋ 添加静态壁纸", 13, Palette.TX, true);
        add.setBackground(Ui.glass(11f, 0x1AFFFFFF, 0x33FFFFFF));
        add.setPadding(15, 8, 15, 8);
        add.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showPicker();
            }
        });
        mineHead.addView(add);
        ic.addView(mineHead, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        mineGrid = Ui.col(c);
        ic.addView(mineGrid, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        TextView hint = Ui.text(c, "点缩略图设为昼间，长按设为夜间，右上角 × 删除。"
                + "导入后存车机内部存储，拔 U 盘不影响。", 11, Palette.TX, false);
        hint.setAlpha(0.45f);
        hint.setLineSpacing(0, 1.5f);
        ic.addView(hint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));
        slots.addView(ip, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        FrameLayout videos = panel(c);
        dynamicPanel = videos;
        LinearLayout videoContent = Ui.col(c);
        videos.addView(videoContent, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LinearLayout videoHead = Ui.row(c);
        videoHead.setGravity(Gravity.CENTER_VERTICAL);
        videoHead.addView(panelTitle(c, "动态壁纸 · 自动循环"));
        videoHead.addView(Ui.spacer(c));
        TextView addVideo = Ui.text(c, "＋ 添加动态壁纸", 13, Palette.TX, true);
        addVideo.setBackground(Ui.glass(11f, 0x334DA3FF, Palette.ACC));
        addVideo.setPadding(15, 10, 15, 10);
        addVideo.setMinHeight(48);
        addVideo.setOnClickListener(new OnClickListener() {
            public void onClick(View view) {
                showPicker(true);
            }
        });
        videoHead.addView(addVideo);
        videoContent.addView(videoHead);
        TextView videoHint = Ui.text(c, "支持 H.264 MP4 和可识别的实况 JPG。横屏、最高 1280×720 / 30 帧、2 分钟、100MB。"
                + "导入后自动去声，点封面设昼间、长按设夜间；回到主页自动循环，离开主页暂停。", 11, Palette.TX, false);
        videoHint.setAlpha(0.7f);
        videoHint.setLineSpacing(0, 1.4f);
        videoContent.addView(videoHint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        dynamicGrid = Ui.col(c);
        videoContent.addView(dynamicGrid, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        slots.addView(videos, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        wrap.addView(sv, Ui.lp(0, LayoutParams.MATCH_PARENT, 1f));

        /* v2.7.2：右侧 280 宽说明列整列删除（用户要求）—— 占着宽度把缩略图挤窄，
         * 三条内容里前两条设置页/壁纸模式区已有对应 UI，第三条是行为说明。 */

        /* U 盘插拔 → 清缩略图缓存并重建 */
        mediaWatcher = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String a = intent.getAction();
                if (a != null && a.endsWith("MEDIA_MOUNTED")) {
                    THUMB_CACHE.evictAll();
                    main.postDelayed(new Runnable() {
                        public void run() {
                            rebuild();
                        }
                    }, 2000);
                }
            }
        };
        IntentFilter mf = new IntentFilter();
        mf.addAction("android.intent.action.MEDIA_MOUNTED");
        mf.addDataScheme("file");
        try {
            c.registerReceiver(mediaWatcher, mf);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        try {
            if (mediaWatcher != null) getContext().unregisterReceiver(mediaWatcher);
        } catch (Throwable ignored) {
        }
        mediaWatcher = null;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** v2.4.5：调试用 —— 直接打开文件选择器（手机上 adb 点击被系统拦，用它截图核对布局）。 */
    public void openPickerForDebug() {
        showPicker();
    }

    /** 离开页面时收起浮层（删除确认 / 文件选择器）。 */
    public void dismissOverlays() {
        dismissDeleteOverlay();
        scanToken++;
        if (picker != null) picker.setVisibility(GONE);
    }

    public void bind(Prefs p) {
        prefs = p;
        rebuild();
        migrateLegacyAsync();   // 冷启动：旧 U 盘路径迁回内部存储（**后台线程**）
    }

    /**
     * 壁纸恢复放后台跑。
     *
     * 恢复要递归扫 U 盘找同名文件（深度 2），放主线程会在车机上卡启动；
     * 因此在 wpExec 线程执行，并且**只有 prefs 真的变了才重载界面**。
     */
    private void migrateLegacyAsync() {
        final Context app = getContext().getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                final boolean changed = migrateLegacy(app);
                if (!changed) return;
                main.post(new Runnable() {
                    public void run() {
                        rebuild();
                        if (listener != null) listener.onWallpaperChanged();
                    }
                });
            }
        }, "wp-rescue").start();
    }

    /* ================= 重建 ================= */

    public void rebuild() {
        if (prefs == null) return;
        Context c = getContext();

        /* 模式 */
        modeRow.removeAllViews();
        int mode = prefs.getWallpaperMode();
        String[] labels = {"自动", "白天", "夜间"};
        for (int i = 0; i < labels.length; i++) {
            final int m = i;
            TextView t = Ui.text(c, labels[i], 14, Palette.TX, mode == i);
            t.setBackground(Ui.glass(13f, mode == i ? 0x3D4DA3FF : Palette.CHIP_BG,
                    mode == i ? Palette.ACC : Palette.CHIP_BD));
            t.setPadding(20, 11, 20, 11);
            t.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    prefs.setWallpaperMode(m);
                    rebuild();
                    if (listener != null) listener.onModeChanged(m);
                }
            });
            modeRow.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    0, i == 0 ? 0 : 10, 0, 0, 0));
        }

        daySlotName.setText(slotLabel(false));
        nightSlotName.setText(slotLabel(true));

        fillPresets(dayThumbs, WallpaperView.DAY_PRESETS, false);
        fillPresets(nightThumbs, WallpaperView.NIGHT_PRESETS, true);
        fillMine();
        fillLibrary(dynamicGrid, prefs.getDynamicWallpaperList(), true);
    }

    /** 槽位当前状态文字。 */
    private String slotLabel(boolean night) {
        String video = prefs.getWallpaperVideo(night);
        if (video.length() > 0) return "动态 · " + DynamicWallpaperStore.label(video);
        String img = prefs.getWallpaperImage(night);
        if (img != null && img.length() > 0) {
            return "静态 · " + new File(img).getName();
        }
        return "预设 · " + WallpaperView.NAMES[prefs.getWallpaperPreset(night)];
    }

    /* ---------- 预设槽 ---------- */

    private void fillPresets(LinearLayout row, int[] presets, final boolean night) {
        Context c = getContext();
        row.removeAllViews();
        final int currentPreset = prefs.getWallpaperPreset(night);
        final String currentImage = prefs.getWallpaperImage(night);
        final boolean imageActive = currentImage != null && currentImage.length() > 0
                || prefs.getWallpaperVideo(night).length() > 0;

        for (int i = 0; i < presets.length; i++) {
            final int preset = presets[i];
            boolean cur = !imageActive && currentPreset == preset;

            FrameLayout box = Ui.frame(c);
            box.setBackground(Ui.glass(14f, 0x33000000, cur ? Palette.ACC : 0x1AFFFFFF));
            WallpaperView wv = new WallpaperView(c);
            wv.setPreset(preset);
            box.addView(wv, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            TextView tag = Ui.text(c, WallpaperView.NAMES[preset], 11, Palette.TX, false);
            tag.setBackground(Ui.glass(7f, 0x8C000000, 0));
            tag.setPadding(10, 3, 10, 3);
            box.addView(tag, Ui.flpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    Gravity.START | Gravity.TOP, 10, 8, 0, 0));
            if (cur) {
                TextView curTag = Ui.text(c, "当前", 11, Palette.TX, true);
                curTag.setBackground(Ui.glass(7f, 0xCC4DA3FF, 0));
                curTag.setPadding(10, 3, 10, 3);
                box.addView(curTag, Ui.flpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                        Gravity.END | Gravity.TOP, 0, 8, 10, 0));
            }
            box.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    prefs.setWallpaperPreset(night, preset);
                    prefs.clearWallpaperImage(night);
                    rebuild();
                    if (listener != null) {
                        listener.onWallpaperChanged();
                        listener.toast((night ? "夜间" : "昼间") + "壁纸已设为「"
                                + WallpaperView.NAMES[preset] + "」");
                    }
                }
            });
            row.addView(box, Ui.lpm(300, 169, 0, i == 0 ? 0 : 18, 0, 0, 0));
        }
    }

    /** 每槽独立的「恢复默认」。 */
    private View resetBtn(Context c, final boolean night) {
        TextView t = Ui.text(c, "恢复默认", 11, Palette.TX, false);
        t.setBackground(Ui.glass(999f, 0xCC3A4450, 0));
        t.setPadding(12, 4, 12, 4);
        t.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastSlotResetAt < 3000) {   // 3 秒防抖
                    if (listener != null) listener.toast("刚操作过，稍等一下");
                    return;
                }
                lastSlotResetAt = now;
                prefs.setWallpaperPreset(night, night ? WallpaperView.NIGHT_DEEP : WallpaperView.DAY_SUNSET);
                prefs.clearWallpaperImage(night);
                rebuild();
                if (listener != null) {
                    listener.onWallpaperChanged();
                    listener.toast((night ? "夜间" : "昼间") + "壁纸已恢复默认");
                }
            }
        });
        return t;
    }

    /* ---------- 我的图片 ---------- */

    private void fillMine() {
        fillLibrary(mineGrid, prefs.getWallpaperList(), false);
    }

    private void fillLibrary(LinearLayout grid, ArrayList<String> list, boolean dynamic) {
        Context c = getContext();
        grid.removeAllViews();

        if (list.isEmpty()) {
            TextView empty = Ui.text(c, dynamic ? "还没有动态壁纸，点「＋ 添加动态壁纸」选择视频或实况照片。"
                    : "还没有静态壁纸，点「＋ 添加静态壁纸」从车机或 U 盘选。",
                    12, Palette.TX, false);
            empty.setAlpha(0.45f);
            empty.setLineSpacing(0, 1.6f);
            grid.addView(empty, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            return;
        }

        final int cols = 4;   // v2.7.2：5→4 列，格子变大、比例接近 16:9
        for (int i = 0; i < list.size(); i += cols) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < cols; j++) {
                int idx = i + j;
                if (idx < list.size()) {
                    row.addView(imageCell(c, list.get(idx), dynamic),
                            Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, j == 0 ? 0 : 10, 0, 0, 0));
                } else {
                    row.addView(Ui.spacer(c), Ui.lpm(0, 1, 1f, j == 0 ? 0 : 10, 0, 0, 0));
                }
            }
            grid.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, i == 0 ? 0 : 10, 0, 0));
        }
    }

    private View imageCell(Context c, final String path, final boolean dynamic) {
        FrameLayout box = Ui.frame(c);
        box.setBackground(Ui.glass(14f, 0x14203040, 0x1AFFFFFF));

        LinearLayout col = Ui.col(c);
        col.setGravity(Gravity.CENTER);
        box.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadThumb(iv, dynamic ? DynamicWallpaperStore.coverPath(path) : path);
        col.addView(iv, Ui.lp(LayoutParams.MATCH_PARENT, 165));

        boolean isDay = path.equals(dynamic ? prefs.getWallpaperVideo(false) : prefs.getWallpaperImage(false));
        boolean isNight = path.equals(dynamic ? prefs.getWallpaperVideo(true) : prefs.getWallpaperImage(true));
        String name = dynamic ? DynamicWallpaperStore.label(path) : new File(path).getName();
        box.setContentDescription((dynamic ? "动态壁纸 " : "静态壁纸 ") + name);
        if (dynamic) {
            TextView type = Ui.text(c, "动态 · 无声循环", 10, Palette.TX, true);
            type.setGravity(Gravity.CENTER);
            type.setPadding(6, 4, 6, 4);
            type.setBackgroundColor(0x663D6AA3);
            col.addView(type, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        TextView n = Ui.text(c, name, 11, Palette.TX, false);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        n.setGravity(Gravity.CENTER);
        n.setAlpha(0.7f);
        col.addView(n, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 4, 6, 4, 4));

        if (isDay || isNight) {
            // 角标做成浮层（左上角），不进列流——否则一设壁纸整行就被撑高，
            // 下面几行跟着跳，删除角标会挪位（2026-10-14 实测踩到过）。
            TextView badge = Ui.text(c, isDay && isNight ? "昼/夜使用中" : (isDay ? "昼间使用中" : "夜间使用中"),
                    10, Palette.TX, true);
            badge.setBackground(Ui.glass(999f, isDay ? 0xCCFF9F43 : 0xCC5B7CFF, 0));
            badge.setPadding(8, 2, 8, 2);
            badge.setGravity(Gravity.CENTER);
            box.addView(badge, Ui.flpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    Gravity.START | Gravity.TOP, 6, 6, 0, 0));
        }

        box.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (dynamic) applyVideo(path, false);
                else applyImage(path, false);
            }
        });
        box.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (dynamic) applyVideo(path, true);
                else applyImage(path, true);
                return true;
            }
        });

        /* 删除角标（v1.6.0，用户要求）：点=设昼间、长按=设夜间，两个手势都被占了，
         * 所以删除做成右上角的小按钮，点了先弹确认，不直接删。 */
        FrameLayout del = Ui.frame(c);
        del.setBackground(Ui.oval(0xB3000000, 0x40FFFFFF));
        del.addView(Ui.icon(c, IconPaths.CROSS, 13, Palette.TX),
                Ui.flGravity(13, 13, Gravity.CENTER));
        del.setContentDescription("删除 " + name);
        del.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                confirmDelete(path, dynamic);
            }
        });
        box.addView(del, Ui.flpm(28, 28, Gravity.END | Gravity.TOP, 0, 6, 6, 0));
        return box;
    }

    /* ---------- 删除壁纸 ---------- */

    private View deleteOverlay;

    /** 删除确认浮层（内嵌 View，不用 PopupWindow / 系统 Dialog——车机 ROM 上会渲染成黑块）。 */
    private void confirmDelete(final String path, final boolean dynamic) {
        dismissDeleteOverlay();
        Context c = getContext();

        final FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0x99000000);
        scrim.setClickable(true);

        LinearLayout panel = Ui.col(c);
        panel.setBackground(Ui.glass(20f, 0xF20D1018, 0x28FFFFFF));
        panel.setPadding(30, 24, 30, 24);
        panel.setGravity(Gravity.CENTER);

        panel.addView(Ui.text(c, dynamic ? "删除这张动态壁纸？" : "删除这张静态壁纸？", 17, Palette.TX, true));

        TextView nm = Ui.text(c, dynamic ? DynamicWallpaperStore.label(path) : new File(path).getName(), 12, Palette.TX, false);
        nm.setAlpha(0.55f);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        nm.setGravity(Gravity.CENTER);
        nm.setMaxWidth(360);
        panel.addView(nm, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 6, 0, 0));

        boolean inUse = path.equals(dynamic ? prefs.getWallpaperVideo(false) : prefs.getWallpaperImage(false))
                || path.equals(dynamic ? prefs.getWallpaperVideo(true) : prefs.getWallpaperImage(true));
        boolean ours = dynamic ? DynamicWallpaperStore.isManaged(c, path) : WallpaperStore.isManaged(c, path);
        String note = inUse
                ? "正在用作昼间/夜间壁纸，删除后该槽位恢复预设。"
                : (ours ? "文件会从车机存储里删掉。" : "只从列表里移除，U 盘上的原文件不动。");
        TextView hint = Ui.text(c, note, 11, Palette.TX, false);
        hint.setAlpha(0.5f);
        hint.setGravity(Gravity.CENTER);
        hint.setLineSpacing(0, 1.5f);
        panel.addView(hint, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 12, 0, 0));

        LinearLayout btns = Ui.row(c);
        btns.setGravity(Gravity.CENTER);
        btns.addView(confirmBtn(c, "取消", 0xE53A4450, 0xFFFFFFFF, new OnClickListener() {
            public void onClick(View v) {
                dismissDeleteOverlay();
            }
        }), Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 12, 0));
        btns.addView(confirmBtn(c, "删除", 0xE5B3261E, 0xFFFFFFFF, new OnClickListener() {
            public void onClick(View v) {
                dismissDeleteOverlay();
                deleteImage(path, dynamic);
            }
        }), Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));
        panel.addView(btns);

        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissDeleteOverlay();
            }
        });
        scrim.addView(panel, Ui.flGravity(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        deleteOverlay = scrim;
    }

    private static LinearLayout confirmBtn(Context c, String label, int fill, int fg,
                                           OnClickListener l) {
        LinearLayout btn = Ui.row(c);
        btn.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(20f);
        bg.setColor(fill);
        bg.setStroke(2, 0x33FFFFFF);
        btn.setBackground(bg);
        btn.setPadding(26, 12, 26, 12);
        btn.addView(Ui.text(c, label, 16, fg, true));
        btn.setOnClickListener(l);
        return btn;
    }

    private void dismissDeleteOverlay() {
        if (deleteOverlay == null) return;
        ViewGroup p = (ViewGroup) deleteOverlay.getParent();
        if (p != null) p.removeView(deleteOverlay);
        deleteOverlay = null;
    }

    /** 真删：列表 + 昼夜槽 + 缩略图缓存 + 文件（只删托管目录里的）。 */
    private void deleteImage(String path, boolean dynamic) {
        if (prefs == null) return;

        ArrayList<String> list = dynamic ? prefs.getDynamicWallpaperList() : prefs.getWallpaperList();
        boolean removed = list.remove(path);
        if (removed) {
            if (dynamic) prefs.setDynamicWallpaperList(list);
            else prefs.setWallpaperList(list);
        }

        boolean slotCleared = false;
        if (path.equals(dynamic ? prefs.getWallpaperVideo(false) : prefs.getWallpaperImage(false))) {
            prefs.clearWallpaperImage(false);
            slotCleared = true;
        }
        if (path.equals(dynamic ? prefs.getWallpaperVideo(true) : prefs.getWallpaperImage(true))) {
            prefs.clearWallpaperImage(true);
            slotCleared = true;
        }

        THUMB_CACHE.remove(path);
        boolean fileGone = dynamic ? DynamicWallpaperStore.delete(getContext(), path) : WallpaperStore.delete(getContext(), path);
        rebuild();

        if (listener != null) {
            if (slotCleared) listener.onWallpaperChanged();   // 槽位空了，壁纸要重刷
            if (fileGone) {
                listener.toast("已删除" + (slotCleared ? "，该槽位已恢复预设" : ""));
            } else {
                listener.toast("已从列表移除（原文件不在车机存储里）");
            }
        }
    }

    private void applyImage(String path, boolean night) {
        String local = toLocal(path);
        if (local == null) {
            if (listener != null) listener.toast("设置失败：图片无法读取");
            return;
        }
        prefs.setWallpaperImage(night, local);
        rebuild();
        if (listener != null) {
            listener.onWallpaperChanged();
            listener.toast((night ? "夜间" : "昼间") + "壁纸已设置");
        }
    }

    private void applyVideo(String path, boolean night) {
        if (!DynamicWallpaperStore.isManaged(getContext(), path) || !new File(path).isFile()) {
            if (listener != null) listener.toast("视频文件无法读取，请重新添加动态壁纸");
            return;
        }
        prefs.setWallpaperVideo(night, path);
        rebuild();
        if (listener != null) {
            listener.onWallpaperChanged();
            listener.toast((night ? "夜间" : "昼间") + "动态壁纸已设置，回到主页自动循环");
        }
    }

    /* ================= 缩略图 ================= */

    private void loadThumb(final ImageView iv, final String path) {
        final String key = path == null ? "" : path;
        iv.setTag(key);
        Bitmap cached = THUMB_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
            return;
        }
        THUMB_POOL.execute(new Runnable() {
            public void run() {
                final Bitmap b = decode(path, 200);
                if (b == null) return;
                THUMB_CACHE.put(key, b);
                main.post(new Runnable() {
                    public void run() {
                        /* P1-B8：快速滑动/切页后 ImageView 可能已被复用或脱离窗口，
                         * 只有 tag 仍匹配当前项时才回填，避免错图与无谓 invalidate。 */
                        if (!key.equals(iv.getTag())) return;
                        if (iv.getWindowToken() == null) return;   // 已脱离窗口（API 16 兼容）
                        iv.setImageBitmap(b);
                    }
                });
            }
        });
    }

    /** 按目标宽度算 inSampleSize（比固定倍数省内存）。 */
    static Bitmap decode(String path, int maxW) {
        if (path == null || path.length() == 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0) return null;
            int s = 1;
            while (o.outWidth / (s * 2) >= maxW) s *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = s;
            return BitmapFactory.decodeFile(path, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 拷进应用私有目录；已在本地或失败返回相应结果。 */
    private String toLocal(String src) {
        if (src == null || src.length() == 0) return null;
        if (WallpaperStore.isManaged(getContext(), src)) return src;
        return WallpaperStore.importImage(getContext(), src, "pick");
    }

    /* ================= 旧路径迁移 ================= */

    /** @return true 表示有路径被迁回（需要重载界面）。跑在后台线程。 */
    private boolean migrateLegacy(Context ctx) {
        try {
            ArrayList<String> list = prefs.getWallpaperList();
            boolean changed = false;
            for (int i = 0; i < list.size(); i++) {
                String p = list.get(i);
                if (WallpaperStore.isManaged(ctx, p)) continue;
                if (!WallpaperStore.isRemovable(p)) continue;
                String np = WallpaperStore.rescue(ctx, p);
                if (np != null && !np.equals(p)) {
                    list.set(i, np);
                    changed = true;
                }
            }
            if (changed) prefs.setWallpaperList(list);

            String day = prefs.getWallpaperImage(false);
            String night = prefs.getWallpaperImage(true);
            boolean slotChanged = false;
            if (day != null && day.length() > 0 && !WallpaperStore.isManaged(ctx, day)
                    && WallpaperStore.isRemovable(day)) {
                String np = WallpaperStore.rescue(ctx, day);
                if (np != null) {
                    prefs.setWallpaperImage(false, np);
                    slotChanged = true;
                }
            }
            if (night != null && night.length() > 0 && !WallpaperStore.isManaged(ctx, night)
                    && WallpaperStore.isRemovable(night)) {
                String np = WallpaperStore.rescue(ctx, night);
                if (np != null) {
                    prefs.setWallpaperImage(true, np);
                    slotChanged = true;
                }
            }
            return changed || slotChanged;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /* ================= 文件选择器（逐层浏览，不自动递归扫描） ================= */

    /* ---------- v2.9.14：存储权限 ---------- */

    private boolean hasStoragePerm() {
        try {
            if (Build.VERSION.SDK_INT < 23) return true;
            /* 编译期 bootclasspath 是 API 19，checkSelfPermission 是 API 23 方法 → 反射调用 */
            Object r = getContext().getClass()
                    .getMethod("checkSelfPermission", String.class)
                    .invoke(getContext(), Manifest.permission.READ_EXTERNAL_STORAGE);
            return r instanceof Integer
                    && ((Integer) r).intValue() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 调 Activity.requestPermissions（API 23+，同样反射避开 API 19 编译期限制）。 */
    private boolean requestStoragePermission(Activity act) {
        if (act == null) return false;
        try {
            java.lang.reflect.Method m = Activity.class.getMethod("requestPermissions",
                    String[].class, int.class);
            m.invoke(act, new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private Activity activity() {
        Context c = getContext();
        while (c instanceof android.content.ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    /** 读外部存储的动作（打开选择器/扫描/浏览目录）先过这里；授权成功后自动继续执行 then。 */
    private void ensureStorage(Runnable then) {
        if (hasStoragePerm()) {
            pickerShowsPerm = false;
            if (then != null) then.run();
            return;
        }
        permPending = then;
        if (requestStoragePermission(activity())) return;
        showPermPanel();
    }

    /** HomeActivity 转发系统授权结果。 */
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_STORAGE) return;
        boolean ok = hasStoragePerm()
                || (grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED);
        if (ok) {
            pickerShowsPerm = false;
            Runnable r = permPending;
            permPending = null;
            if (r != null) r.run(); else retryPickerAfterPerm();
        } else {
            showPermPanel();
        }
    }

    /** HomeActivity.onResume 调：从系统设置授权后返回，自动继续刚才的选择器。 */
    public void onHostResume() {
        if (pickerShowsPerm && picker != null && picker.getVisibility() == VISIBLE
                && hasStoragePerm()) {
            pickerShowsPerm = false;
            permPending = null;
            retryPickerAfterPerm();
        }
    }

    private void retryPickerAfterPerm() {
        if (picker == null || picker.getVisibility() != VISIBLE) return;
        picked.clear();
        if (pickedCount != null) pickedCount.setText("已选 0 张");
        if (pickerDir != null) openDir(pickerDir); else startAutoScan();
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getContext().getPackageName(), null));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Throwable t) {
            if (listener != null) listener.toast("请在系统设置 → 应用 → NiSA桌面 中开启存储权限");
        }
    }

    /** 选择器内的权限引导面板（不依赖系统对话框，车机上更稳）。 */
    private void showPermPanel() {
        if (picker == null) return;
        pickerShowsPerm = true;
        if (pickerPath != null) pickerPath.setText("需要「存储」权限");
        if (pickerList == null) return;
        pickerList.removeAllViews();
        Context c = getContext();
        TextView msg = Ui.text(c,
                "读取相册、下载、车机存储和 U 盘的壁纸，需要允许 NiSA 桌面访问「存储 / 照片和媒体」。\n"
                        + "点下面按钮授权；若系统不再弹窗，请到应用详情里手动开启后返回本页。",
                14, Palette.TX, false);
        msg.setAlpha(0.8f);
        msg.setLineSpacing(0, 1.5f);
        pickerList.addView(msg, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 16, 12, 12));

        TextView grant = Ui.text(c, "授予存储权限", 15, Palette.TX, true);
        grant.setGravity(Gravity.CENTER);
        grant.setPadding(22, 13, 22, 13);
        grant.setBackground(Ui.glass(13f, 0x3D4DA3FF, Palette.ACC));
        grant.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (!requestStoragePermission(activity())) {
                    openAppSettings();
                }
            }
        });
        pickerList.addView(grant, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 10, 10, 5));

        TextView settings = Ui.text(c, "去系统设置授权", 14, Palette.TX, false);
        settings.setGravity(Gravity.CENTER);
        settings.setPadding(22, 12, 22, 12);
        settings.setBackground(Ui.glass(12f, 0x14FFFFFF, 0x33FFFFFF));
        settings.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                openAppSettings();
            }
        });
        pickerList.addView(settings, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 6, 10, 5));

        TextView recheck = Ui.text(c, "已授权，重新扫描", 14, Palette.ACC, true);
        recheck.setGravity(Gravity.CENTER);
        recheck.setPadding(22, 12, 22, 12);
        recheck.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (!hasStoragePerm()) {
                    if (listener != null) listener.toast("尚未获得存储权限，请点上方按钮授权");
                    return;
                }
                pickerShowsPerm = false;
                pickerDir = null;
                startAutoScan();
            }
        });
        pickerList.addView(recheck, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 6, 10, 5));
    }

    private void showPicker() {
        showPicker(false);
    }

    private void showPicker(boolean dynamic) {
        if (importing) {
            if (listener != null) listener.toast("正在导入，请稍等");
            return;
        }
        Context c = getContext();
        if (picker != null) {
            scanToken++;
            removeView(picker);
        }
        pickerDynamic = dynamic;
        picked.clear();
        picker = Ui.frame(c);
        picker.setBackgroundColor(0xF2080B12);
        // 底部多留出常驻 Dock 的高度，否则"加入壁纸列表"按钮会被 Dock 压住
        // v2.4.4：顶部原来只留 28，而顶栏常驻高 60 → "返回上级 / 路径"那行被顶栏压住。
        // 现在顶部留 60 + 20，和二级页正文对齐。
        picker.setPadding(28, 80, 28, 28 + DOCK_SPACE);

        LinearLayout col = Ui.col(c);
        picker.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* 头部：返回上级 / 路径 / 关闭 */
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView up = Ui.text(c, "返回上级", 14, Palette.TX, false);
        up.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        up.setPadding(14, 8, 14, 8);
        up.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                File parent = pickerDir == null ? null : pickerDir.getParentFile();
                if (parent != null && parent.canRead()) openDir(parent);
            }
        });
        head.addView(up);

        pickerPath = Ui.text(c, "", 15, Palette.TX, true);
        pickerPath.setSingleLine(true);
        pickerPath.setEllipsize(android.text.TextUtils.TruncateAt.START);
        head.addView(pickerPath, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 16, 0, 0, 0));

        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(14, 8, 14, 8);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                scanToken++;
                picker.setVisibility(GONE);
            }
        });
        head.addView(close);
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 快捷目录 */
        LinearLayout quick = Ui.row(c);
        /* v1.9.24：默认入口——自动扫描 U 盘和车机上的合格壁纸 */
        TextView scan = Ui.text(c, "自动扫描 U 盘/车机", 12, Palette.TX, true);
        scan.setBackground(Ui.glass(999f, 0x334DA3FF, Palette.ACC));
        scan.setPadding(14, 7, 14, 7);
        scan.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                startAutoScan();
            }
        });
        quick.addView(scan, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));
        String[][] shortcuts = {
                {"相册", "/sdcard/Pictures"},
                {"相机", "/sdcard/DCIM"},
                {"下载", "/sdcard/Download"},
                {"存储根目录", "/sdcard"},
                {"U 盘", udiskRoot()},
        };
        for (String[] s : shortcuts) {
            if (s[1] == null || !new File(s[1]).isDirectory()) continue;
            final String dir = s[1];
            TextView t = Ui.text(c, s[0], 12, Palette.TX, false);
            t.setBackground(Ui.glass(999f, 0x14FFFFFF, 0x1AFFFFFF));
            t.setPadding(14, 7, 14, 7);
            t.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    openDir(new File(dir));
                }
            });
            quick.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));
        }
        col.addView(quick, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 12, 0, 0));
        TextView typeHint = Ui.text(c, dynamic
                ? "添加动态壁纸：H.264 MP4 / 实况 JPG · 导入后无声循环 · 不支持的素材会说明原因"
                : "添加静态壁纸：图片只作为静态背景显示", 12, Palette.TX, true);
        col.addView(typeHint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        /* 文件列表 */
        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        pickerList = Ui.col(c);
        /* v2.7.2（P1-10）：底部留白，否则最后一排缩略图被底部操作条压住。 */
        pickerList.setPadding(0, 0, 0, 26);
        sv.addView(pickerList, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 0, 0, 0));

        /* 底部：计数 + 导入 */
        LinearLayout foot = Ui.row(c);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        pickedCount = Ui.text(c, "已选 0 张", 14, Palette.TX, true);
        foot.addView(pickedCount, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView confirm = Ui.text(c, dynamic ? "加入动态壁纸" : "加入静态壁纸", 15, Palette.TX, true);
        confirm.setBackground(Ui.glass(13f, 0x3D4DA3FF, Palette.ACC));
        confirm.setPadding(24, 11, 24, 11);
        confirm.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                confirmPick();
            }
        });
        foot.addView(confirm);
        col.addView(foot, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 12, 0, 0));

        addView(picker, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        File start = new File("/sdcard/Pictures");
        if (!start.isDirectory()) start = new File("/sdcard");
        /* v1.9.24：打开选择器先自动扫描，图片直接铺出来；仍可用上面的目录手动浏览 */
        pickerShowsPerm = false;
        /* v2.9.14：没有存储权限先走授权（系统弹窗 + 页内引导），授权成功后自动开始扫描。 */
        if (hasStoragePerm()) {
            startAutoScan();
        } else {
            pickerDir = null;
            showPermPanel();
            ensureStorage(null);
        }
    }

    /** U 盘根目录（动态发现 /storage/<卷>、/mnt/media_rw/<卷> 等，兼容本机 E483-FD5A 这类卷名）。 */
    static String udiskRoot() {
        String[] cands = {"/storage/udisk", "/mnt/usb", "/storage/usb0",
                "/mnt/usb_storage", "/storage/usbhost", "/mnt/usbhost"};
        for (String p : cands) {
            if (new File(p).isDirectory()) return p;
        }
        /* 枚举 /storage 下除 emulated/self 之外的卷（U 盘通常是 /storage/E483-FD5A） */
        try {
            File st = new File("/storage");
            File[] fs = st.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (!f.isDirectory()) continue;
                    String n = f.getName();
                    if ("emulated".equals(n) || "self".equals(n) || "sdcard0".equals(n)) continue;
                    return f.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {
        }
        /* /mnt/media_rw/<卷> */
        try {
            File mr = new File("/mnt/media_rw");
            File[] fs = mr.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (f.isDirectory()) return f.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void openDir(final File dir) {
        if (dir == null || !dir.isDirectory()) return;
        /* v2.9.14：任何目录浏览前先确认存储权限；没有就申请，授权后自动回到这个目录。 */
        if (!hasStoragePerm()) {
            ensureStorage(new Runnable() {
                public void run() {
                    openDir(dir);
                }
            });
            return;
        }
        pickerShowsPerm = false;
        scanToken++;   // 切到手动目录：作废还在跑的扫描结果
        pickerDir = dir;
        pickerPath.setText(dir.getAbsolutePath());
        pickerList.removeAllViews();
        Context c = getContext();

        File[] fs = dir.listFiles();
        if (fs == null) {
            pickerList.addView(Ui.text(c, "无法读取该目录（存储权限不足或目录不可访问）",
                            13, Palette.TX, false),
                    Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 20, 0, 0));
            TextView fix = Ui.text(c, "检查存储权限", 14, Palette.ACC, true);
            fix.setPadding(4, 14, 4, 8);
            fix.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    showPermPanel();
                    ensureStorage(new Runnable() {
                        public void run() {
                            openDir(dir);
                        }
                    });
                }
            });
            pickerList.addView(fix, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, 20, 0, 0));
            return;
        }

        List<File> dirs = new ArrayList<File>();
        List<File> imgs = new ArrayList<File>();
        int shown = 0;
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                dirs.add(f);
            } else if (pickerDynamic ? isDynamicCandidate(n) : isImage(n)) {
                if (shown < 300) {   // 单目录最多列 300 张
                    imgs.add(f);
                    shown++;
                }
            }
        }
        Comparator<File> byName = new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        };
        Collections.sort(dirs, byName);
        Collections.sort(imgs, byName);

        if (dirs.isEmpty() && imgs.isEmpty()) {
            pickerList.addView(Ui.text(c, pickerDynamic ? "此目录没有 MP4 或 JPG，可用「返回上级」换目录"
                    : "此目录没有图片，可用「返回上级」换目录",
                    13, Palette.TX, false),
                    Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 20, 0, 0));
            return;
        }

        for (final File d : dirs) {
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x14FFFFFF));
            row.setPadding(16, 12, 16, 12);
            row.addView(Ui.icon(c, IconPaths.FOLDER, 18, Palette.TX), Ui.lpm(18, 18, 0, 0, 0, 10, 0));
            row.addView(Ui.text(c, d.getName(), 14, Palette.TX, false));
            row.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    openDir(d);
                }
            });
            pickerList.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 0, 6, 0));
        }
        for (final File f : imgs) {
            pickerList.addView(imgRow(c, f), Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 0, 6, 0));
        }
    }

    private View imgRow(Context c, final File f) {
        final String path = f.getAbsolutePath();
        final LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(12, 8, 12, 8);
        row.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x14FFFFFF));

        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0x22000000);
        if (!pickerDynamic || isImage(f.getName())) loadThumb(iv, path);
        row.addView(iv, Ui.lp(96, 54));

        TextView name = Ui.text(c, f.getName(), 13, Palette.TX, false);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        row.addView(name, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 14, 0, 0, 0));

        final TextView mark = Ui.text(c, "点选", 13, Palette.TX, false);
        mark.setAlpha(0.6f);
        row.addView(mark);

        row.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (picked.contains(path)) {
                    picked.remove(path);
                    row.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x14FFFFFF));
                    mark.setText("点选");
                    mark.setAlpha(0.6f);
                } else {
                    picked.add(path);
                    row.setBackground(Ui.glass(12f, 0x552E6BF0, Palette.ACC));
                    mark.setText("已选");
                    mark.setAlpha(1f);
                }
                pickedCount.setText("已选 " + picked.size() + " 张");
            }
        });
        return row;
    }

    private void confirmPick() {
        if (importing) return;
        if (picked.isEmpty()) {
            if (listener != null) listener.toast("还没选图片");
            return;
        }
        final Context app = getContext().getApplicationContext();
        final List<String> batch = new ArrayList<String>(picked);
        final boolean dynamic = pickerDynamic;
        importing = true;
        picked.clear();
        pickedCount.setText("已选 0 张");
        if (listener != null) listener.toast("正在导入 " + batch.size() + " 张…");

        new Thread(new Runnable() {
            public void run() {
                final ArrayList<String> imported = new ArrayList<String>();
                final ArrayList<String> errors = new ArrayList<String>();
                int failed = 0;
                for (String src : batch) {
                    String local = null;
                    try {
                        local = dynamic ? DynamicWallpaperStore.importVideo(app, src)
                                : WallpaperStore.isManaged(app, src) ? src : WallpaperStore.importImage(app, src, "pick");
                    } catch (Exception error) {
                        errors.add(new File(src).getName() + "：" + (error instanceof java.io.IOException
                                ? error.getMessage() : "视频无法读取，请先转为 H.264 MP4"));
                    }
                    if (local == null) {
                        failed++;
                        continue;
                    }
                    if (!imported.contains(local)) imported.add(local);
                }
                final int fFailed = failed;
                main.post(new Runnable() {
                    public void run() {
                        importing = false;
                        ArrayList<String> list = dynamic ? prefs.getDynamicWallpaperList() : prefs.getWallpaperList();
                        int fAdded = 0;
                        for (String path : imported) {
                            if (!list.contains(path)) {
                                list.add(path);
                                fAdded++;
                            }
                        }
                        if (dynamic) prefs.setDynamicWallpaperList(list);
                        else prefs.setWallpaperList(list);
                        if (picker != null) picker.setVisibility(GONE);
                        scanToken++;
                        rebuild();
                        if (dynamic && !imported.isEmpty()) {
                            libraryScroll.post(new Runnable() {
                                public void run() {
                                    libraryScroll.smoothScrollTo(0, dynamicPanel.getTop());
                                }
                            });
                        }
                        if (listener == null) return;
                        if (!errors.isEmpty()) {
                            showImportErrors(fAdded, errors);
                            return;
                        }
                        if (fAdded > 0 && fFailed > 0) {
                            listener.toast("已导入 " + fAdded + " 张，" + fFailed + " 张失败");
                        } else if (fAdded > 0) {
                            listener.toast("已导入 " + fAdded + " 张（存车机，拔 U 盘不影响）");
                        } else if (fFailed > 0) {
                            listener.toast("导入失败：" + fFailed + " 张无法写入车机存储");
                        } else {
                            listener.toast("这些图片已在列表中");
                        }
                    }
                });
            }
        }, "wp-import").start();
    }

    /* ==================== v1.9.24 自动扫描 U 盘 / 车机 ==================== */

    /** 打开选择器时默认执行：后台扫描，找到的合格壁纸直接铺成网格。 */
    private void startAutoScan() {
        if (!hasStoragePerm()) {
            showPermPanel();
            ensureStorage(null);
            return;
        }
        final int token = ++scanToken;
        final boolean dynamic = pickerDynamic;
        pickerDir = null;
        if (pickerPath != null) pickerPath.setText("自动扫描：U 盘 + 车机");
        if (pickerList == null) return;
        pickerList.removeAllViews();
        Context c = getContext();
        TextView loading = Ui.text(c, "正在扫描 U 盘和车机上的壁纸…", 13, Palette.TX, false);
        loading.setAlpha(0.7f);
        pickerList.addView(loading, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 18, 0, 0));

        new Thread(new Runnable() {
            public void run() {
                final List<ScanItem> found = scanWallpapers(dynamic, token);
                main.post(new Runnable() {
                    public void run() {
                        if (token != scanToken || picker == null) return;
                        showScanResults(found);
                    }
                });
            }
        }, "wp-scan").start();
    }

    private void showScanResults(List<ScanItem> found) {
        if (pickerList == null) return;
        pickerList.removeAllViews();
        Context c = getContext();
        if (found.isEmpty()) {
            pickerPath.setText(pickerDynamic ? "动态素材：未找到可读取的视频或实况照片"
                    : "自动扫描：没有找到符合要求的图片");
            TextView t = Ui.text(c,
                    (pickerDynamic ? "没有找到 MP4 或可识别的实况 JPG。\n可点上面的目录手动浏览；GIF、WebP 等请先转为 H.264 MP4。\n"
                    : "没有找到符合要求的图片。\n要求：横屏、分辨率 ≥ 1280×720；支持 jpg / png / bmp / webp。\n")
                            + "也可以点上面的「相册 / 下载 / U 盘」手动浏览。",
                    13, Palette.TX, false);
            t.setAlpha(0.7f);
            t.setLineSpacing(0, 1.6f);
            pickerList.addView(t, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 18, 0, 0));
            return;
        }
        pickerPath.setText((pickerDynamic ? "动态素材：" : "静态图片：") + found.size() + " 张 · 点选后加入");

        int perRow = 4;
        for (int i = 0; i < found.size(); i += perRow) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < perRow; j++) {
                int k = i + j;
                if (k < found.size()) {
                    row.addView(scanCell(c, found.get(k)),
                            Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, j == 0 ? 0 : 10, 0, 0, 10));
                } else {
                    row.addView(Ui.spacer(c),
                            Ui.lpm(0, 1, 1f, j == 0 ? 0 : 10, 0, 0, 10));
                }
            }
            pickerList.addView(row, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
    }

    /** 扫描结果的一格：缩略图 + 文件名 + 分辨率/来源，点一下选中。 */
    private View scanCell(Context c, final ScanItem item) {
        final String path = item.file.getAbsolutePath();
        final LinearLayout cell = Ui.col(c);
        cell.setPadding(8, 8, 8, 8);

        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0x22000000);
        if (!pickerDynamic || isImage(item.file.getName())) loadThumb(iv, path);
        cell.addView(iv, Ui.lp(LayoutParams.MATCH_PARENT, 150));

        TextView name = Ui.text(c, item.file.getName(), 11, Palette.TX, false);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        cell.addView(name, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 6, 0, 0));

        final TextView meta = Ui.text(c, "", 9, Palette.TX, false);
        cell.addView(meta);

        final boolean[] sel = {picked.contains(path)};
        final Runnable paint = new Runnable() {
            public void run() {
                cell.setBackground(Ui.glass(14f,
                        sel[0] ? 0x552E6BF0 : 0x0FFFFFFF,
                        sel[0] ? Palette.ACC : 0x14FFFFFF));
                meta.setText(sel[0]
                        ? "已选 · " + (pickerDynamic ? "动态素材" : item.w + "×" + item.h)
                        : (pickerDynamic ? "动态素材" : item.w + "×" + item.h) + " · " + (item.usb ? "U 盘" : "车机"));
                meta.setAlpha(sel[0] ? 1f : 0.55f);
            }
        };
        paint.run();

        cell.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (picked.contains(path)) picked.remove(path);
                else picked.add(path);
                sel[0] = picked.contains(path);
                paint.run();
                if (pickedCount != null) pickedCount.setText("已选 " + picked.size() + " 张");
            }
        });
        return cell;
    }

    /** 扫描 U 盘 + 车机常见目录，返回符合壁纸要求的图片（去重、限量）。 */
    private List<ScanItem> scanWallpapers(boolean dynamic, int token) {
        LinkedHashMap<String, ScanItem> out = new LinkedHashMap<String, ScanItem>();
        Set<String> seen = new HashSet<String>();
        String usb = udiskRoot();

        ArrayList<String> roots = new ArrayList<String>();
        ArrayList<Integer> depths = new ArrayList<Integer>();
        if (usb != null) {
            roots.add(usb);
            depths.add(4);
        }
        String[] carDirs = {"/sdcard/Pictures", "/sdcard/DCIM", "/sdcard/Download",
                "/sdcard/Images", "/sdcard/壁纸", "/sdcard/wallpaper"};
        for (String p : carDirs) {
            if (new File(p).isDirectory() && !roots.contains(p)) {
                roots.add(p);
                depths.add(4);
            }
        }
        if (new File("/sdcard").isDirectory() && !roots.contains("/sdcard")) {
            roots.add("/sdcard");
            depths.add(2);   // 根目录只浅扫两层，避免把整个存储翻一遍
        }

        int visited = 0;
        for (int i = 0; i < roots.size() && out.size() < SCAN_MAX_RESULTS; i++) {
            if (token != scanToken) break;
            visited = walk(new File(roots.get(i)), 0, depths.get(i), out, seen, usb, visited, dynamic, token);
            if (visited >= SCAN_MAX_VISITED) break;
        }
        return new ArrayList<ScanItem>(out.values());
    }

    private int walk(File dir, int depth, int maxDepth,
                     LinkedHashMap<String, ScanItem> out, Set<String> seen,
                     String usb, int visitedCount, boolean dynamic, int token) {
        if (dir == null || !dir.isDirectory() || depth > maxDepth
                || visitedCount >= SCAN_MAX_VISITED || out.size() >= SCAN_MAX_RESULTS) {
            return visitedCount;
        }
        File[] fs;
        try {
            fs = dir.listFiles();
        } catch (Throwable t) {
            return visitedCount;
        }
        if (fs == null) return visitedCount;

        for (File f : fs) {
            if (token != scanToken || visitedCount >= SCAN_MAX_VISITED || out.size() >= SCAN_MAX_RESULTS) break;
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (n.equalsIgnoreCase("Android") || n.equalsIgnoreCase("LOST.DIR")
                        || n.equalsIgnoreCase("System Volume Information")
                        || n.equalsIgnoreCase("nisalog")) {
                    continue;
                }
                visitedCount = walk(f, depth + 1, maxDepth, out, seen, usb, visitedCount, dynamic, token);
                continue;
            }
            visitedCount++;
            if (dynamic ? !isDynamicCandidate(n) : !isImage(n)) continue;

            String path;
            try {
                path = f.getCanonicalPath();
            } catch (Throwable t) {
                path = f.getAbsolutePath();
            }
            if (!seen.add(path)) continue;
            if (WallpaperStore.isManaged(getContext(), path)) continue;
            long len = f.length();
            if (len <= 0 || len > (dynamic ? WallpaperMedia.MAX_BYTES : SCAN_MAX_BYTES)) continue;
            if (dynamic) {
                try {
                    WallpaperMedia.sourceRange(f);
                    out.put(path, new ScanItem(f, 0, 0, usb != null && path.startsWith(usb)));
                } catch (Exception ignored) {
                }
                continue;
            }

            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try {
                BitmapFactory.decodeFile(path, o);
            } catch (Throwable t) {
                continue;
            }
            int w = o.outWidth, h = o.outHeight;
            if (w < SCAN_MIN_W || h < SCAN_MIN_H || w < h) continue;
            boolean isUsb = usb != null && path.startsWith(usb);
            out.put(path, new ScanItem(f, w, h, isUsb));
        }
        return visitedCount;
    }

    private static boolean isImage(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".bmp") || n.endsWith(".webp");
    }

    private static boolean isDynamicCandidate(String name) {
        String lower = name.toLowerCase(java.util.Locale.US);
        return lower.endsWith(".mp4") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
    }

    private void showImportErrors(int added, List<String> errors) {
        dismissDeleteOverlay();
        final FrameLayout overlay = Ui.frame(getContext());
        overlay.setBackgroundColor(0xCC080B12);
        overlay.setClickable(true);
        LinearLayout content = Ui.col(getContext());
        content.setBackground(Ui.glass(18, 0xFF17202D, 0x33FFFFFF));
        content.setPadding(24, 24, 24, 24);
        content.addView(Ui.text(getContext(), "已导入 " + added + " 张，以下素材未加入", 16, Palette.TX, true));
        ScrollView scroll = new ScrollView(getContext());
        StringBuilder details = new StringBuilder();
        for (String error : errors) details.append(error).append("\n\n");
        TextView text = Ui.text(getContext(), details.toString(), 13, Palette.TX, false);
        text.setLineSpacing(0, 1.4f);
        scroll.addView(text);
        content.addView(scroll, Ui.lpm(LayoutParams.MATCH_PARENT, 230, 0, 0, 16, 0, 16));
        content.addView(confirmBtn(getContext(), "知道了", 0xFF315C8F, 0xFFFFFFFF, new OnClickListener() {
            public void onClick(View view) {
                dismissDeleteOverlay();
            }
        }));
        overlay.addView(content, Ui.flGravity(700, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        addView(overlay, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        deleteOverlay = overlay;
    }
}
