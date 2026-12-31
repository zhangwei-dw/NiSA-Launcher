package io.github.ybshayu.ns.data;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.util.Log;
import android.util.LruCache;

import io.github.ybshayu.ns.R;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;

/**
 * 极简页 / 驾驶舱车模图片仓库（v2.0.0：昼 / 夜双槽 + 纯黑底去背）。
 *
 * <p>四件事：
 * <ol>
 *   <li><b>自定义图导入</b>：从 U 盘 / 车机存储 / SAF 临时文件读入，统一落到应用内部目录
 *       {@code filesDir/car_model/}。2.0.0 起分两个槽位：{@code car_day.png} /
 *       {@code car_night.png}（路径同时记在 {@link Prefs#getCarCustomDay()} /
 *       {@link Prefs#getCarCustomNight()}，空串 = 该槽未上传）。长边超过
 *       {@link #MAX_DIM} 时先降采样再落盘，避免大图解码吃内存。</li>
 *   <li><b>纯黑底去背</b>：导入时可选（默认开，{@link Prefs#getCarKeying()}）执行一次
 *       {@link #keyOutBlack}：亮度阈值 → 3×3 膨胀 → 四边泛洪 → 3×3 腐蚀 → 0.6px 高斯羽化。
 *       只吃"与画面边界连通的黑色"，车内暗部（车窗 / 轮胎 / 底盘）保持不透明。
 *       判定不是黑底图时（不透明覆盖率 &lt; 5%）自动回退原图，绝不产出空白车模。</li>
 *   <li><b>解码缓存</b>：解码后的 Bitmap 和 alpha 包围盒放进 {@link LruCache}（12MB），
 *       键带资源 id（内置图）或 代数 + 路径 + 修改时间 + 文件大小（自定义图）。</li>
 *   <li><b>选图规则</b>（§9.2）：{@code CAR_CUSTOM} 先取对应槽位，该槽没有就回退内置；
 *       只传了一档时另一档用内置；{@code CAR_WHITE} / {@code CAR_NIGHT} / {@code CAR_AUTO}
 *       沿用旧语义（旧存档里的 1 / 2 仍按"强制该档"生效）。</li>
 * </ol>
 *
 * <p>兼容：v1.x 的单槽文件 {@code car_model/custom.<ext>} 不再写入，但两个槽都没有自定义图时
 * 仍会读它，老用户上传过的图不会丢；{@link #hasCustom(Context)}、{@link #loadCustom(Context)}、
 * {@link #importImage(Context, String)} 三个旧签名保留（内部委托新逻辑）。
 */
public final class CarModelStore {

    private static final String TAG = "CarModel";
    private static final String DIR_NAME = "car_model";
    private static final int BUF = 32768;
    /** 自定义车模导入后的最长边上限（px）。 */
    public static final int MAX_DIM = 1024;
    /** 源文件大小上限，超过直接拒绝（防止误选视频/超大文件）。 */
    private static final long MAX_SRC_BYTES = 20L * 1024 * 1024;

    /** 昼 / 夜槽位文件名（固定名，方便"恢复默认"直接删）。 */
    private static final String DAY_NAME = "car_day.png";
    private static final String NIGHT_NAME = "car_night.png";
    /** 旧版单槽文件名前缀（只读，不再写）。 */
    private static final String LEGACY_PREFIX = "custom.";

    /** 解码结果 + 实车像素包围盒（空 Rect = 全透明/整图兜底）。 */
    public static final class Loaded {
        public final Bitmap bitmap;
        public final Rect bbox;

        Loaded(Bitmap bitmap, Rect bbox) {
            this.bitmap = bitmap;
            this.bbox = bbox;
        }
    }

    /**
     * 导入结果（给设置页做精确 toast 用，比只返回 File 多两个状态位）。
     * <ul>
     *   <li>{@code file}：落盘后的文件；失败为 null。</li>
     *   <li>{@code keyingApplied}：本次确实做了去背。</li>
     *   <li>{@code keyingFallback}：请求了去背但判定不是黑底图，已按原样保存。</li>
     * </ul>
     */
    public static final class ImportResult {
        public final File file;
        public final boolean keyingApplied;
        public final boolean keyingFallback;

        ImportResult(File file, boolean keyingApplied, boolean keyingFallback) {
            this.file = file;
            this.keyingApplied = keyingApplied;
            this.keyingFallback = keyingFallback;
        }
    }

    /** P2：车模解码缓存按字节限容（原按 6 条计，1024 级位图每张可达 4MB）。 */
    private static final int CACHE_BYTES = 12 * 1024 * 1024;
    private static final LruCache<String, Loaded> CACHE = new LruCache<String, Loaded>(CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Loaded value) {
            return value == null || value.bitmap == null ? 0
                    : Math.max(1, value.bitmap.getByteCount());
        }
    };

    /**
     * 缓存代数：每次 {@link #invalidateCustom()} 自增。
     *
     * <p>缓存键里已经有 path + mtime + length，但 API 19 的 {@code File.lastModified()}
     * 只有秒级精度，同一秒内"同尺寸覆盖"会算出同一个键而命中旧图；加一代数把这种可能堵死。
     */
    private static volatile int sGen = 0;

    private CarModelStore() {
    }

    /* ==================== 文件位置 ==================== */

    public static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), DIR_NAME);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** 旧版单槽自定义车模文件（{@code custom.<ext>}）；没有返回 null。只读兼容，不再写。 */
    public static File customFile(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null) return null;
        for (File f : fs) {
            if (f.isFile() && f.length() > 0 && f.getName().startsWith(LEGACY_PREFIX)) return f;
        }
        return null;
    }

    /** 槽位固定文件名（不管文件是否真的存在）。 */
    public static File slotFile(Context c, boolean night) {
        return new File(dir(c), night ? NIGHT_NAME : DAY_NAME);
    }

    /** 任一槽或旧单槽文件存在（旧签名，保留）。 */
    public static boolean hasCustom(Context c) {
        return hasCustom(c, false) || hasCustom(c, true);
    }

    /** 该槽位是否已有可用自定义图（含旧单槽文件兜底）。 */
    public static boolean hasCustom(Context c, boolean night) {
        return resolveSlotFile(c, night) != null;
    }

    /* ==================== 选图与缓存 ==================== */

    public static int resFor(int model, boolean night) {
        if (model == Prefs.CAR_WHITE) return R.drawable.mm_car_suv;
        if (model == Prefs.CAR_NIGHT) return R.drawable.mm_car_suv_drak;
        return night ? R.drawable.mm_car_suv_drak : R.drawable.mm_car_suv;
    }

    /**
     * 取当前该用的车模（§9.2）：{@code CAR_CUSTOM} 先取对应槽位，该槽没有就回退随昼夜；
     * 其余档位走内置资源。命中缓存时不读盘、不重新扫描包围盒。
     */
    public static Loaded load(Context c, boolean night) {
        Context app = c.getApplicationContext();
        int model = new Prefs(app).getCarModel();
        if (model == Prefs.CAR_CUSTOM) {
            Loaded custom = loadSlot(app, night);
            if (custom != null) return custom;
            /* 该槽没有自定义（或只传了另一档）→ 回退内置，CAR_AUTO 语义。 */
            model = Prefs.CAR_AUTO;
        }
        return loadRes(app, resFor(model, night));
    }

    /** 内置图（带缓存）。 */
    public static Loaded loadRes(Context c, int resId) {
        String key = "res#" + resId;
        Loaded hit = CACHE.get(key);
        if (hit != null) return hit;
        Bitmap b = null;
        try {
            b = BitmapFactory.decodeResource(c.getApplicationContext().getResources(), resId);
        } catch (Throwable t) {
            Log.w(TAG, "decodeResource failed " + resId, t);
        }
        Loaded l = wrap(b);
        if (b != null) CACHE.put(key, l);
        return l;
    }

    /** 指定槽位的自定义图（带缓存）；该槽没有 / 解码失败返回 null。 */
    public static Loaded loadSlot(Context c, boolean night) {
        File f = resolveSlotFile(c, night);
        return f == null ? null : decodeCached(f);
    }

    /**
     * 旧签名：取"那张自定义图"。
     *
     * <p>2.0.0 起有两个槽位，旧调用方（设置页自定义预览）按 昼槽 → 夜槽 → 旧单槽 的顺序取第一张，
     * 保证只传了夜间图的用户也能在旧入口看到预览。
     */
    public static Loaded loadCustom(Context c) {
        File f = ownSlotFile(c, false);
        if (f == null) f = ownSlotFile(c, true);
        if (f == null) f = legacyFile(c);
        return f == null ? null : decodeCached(f);
    }

    /**
     * 解析某槽位实际该用的文件：
     * <ol>
     *   <li>Prefs 里该槽位记的路径（存在且可读）</li>
     *   <li>槽位固定文件 {@code car_day.png} / {@code car_night.png}（旧 importImage 调用方不写 Prefs 键，靠这层兜住）</li>
     *   <li>两个槽都没有自定义图时，退回 v1.x 的旧单槽文件 {@code custom.*}</li>
     * </ol>
     * 返回 null 表示该槽位没有自定义图（调用方回退内置）。
     */
    private static File resolveSlotFile(Context c, boolean night) {
        File own = ownSlotFile(c, night);
        if (own != null) return own;
        /* 只传了一档：另一档回退内置，不去借另一槽的图（避免夜间显示白天车模）。 */
        if (ownSlotFile(c, !night) != null) return null;
        return legacyFile(c);
    }

    /** 只看本槽：Prefs 路径 → 槽位固定文件。 */
    private static File ownSlotFile(Context c, boolean night) {
        String path = new Prefs(c.getApplicationContext()).getCarCustom(night);
        File f = usable(path);
        if (f != null) return f;
        return usable(slotFile(c, night).getAbsolutePath());
    }

    /** v1.x 单槽文件。 */
    private static File legacyFile(Context c) {
        File f = customFile(c);
        return (f != null && f.canRead()) ? f : null;
    }

    private static File usable(String path) {
        if (path == null || path.length() == 0) return null;
        File f = new File(path);
        return (f.isFile() && f.length() > 0 && f.canRead()) ? f : null;
    }

    private static Loaded decodeCached(File f) {
        String key = fileKey(f);
        Loaded hit = CACHE.get(key);
        if (hit != null) return hit;
        Bitmap b = null;
        try {
            b = BitmapFactory.decodeFile(f.getAbsolutePath());
        } catch (Throwable t) {
            Log.w(TAG, "decodeFile failed " + f, t);
        }
        if (b == null) return null;
        Loaded l = wrap(b);
        CACHE.put(key, l);
        return l;
    }

    /** 缓存键：代数 + 路径 + 修改时间 + 大小（换图后必然不同，旧值不会被命中）。 */
    private static String fileKey(File f) {
        return "file#" + sGen + "#" + f.getAbsolutePath() + "#" + f.lastModified() + "#" + f.length();
    }

    private static Loaded wrap(Bitmap b) {
        Rect box = new Rect();
        if (b != null) computeBbox(b, box);
        return new Loaded(b, box);
    }

    /** 扫描 alpha>8 的像素包围盒；内置图 262×420 只扫一次，之后随缓存复用。 */
    private static void computeBbox(Bitmap b, Rect out) {
        int w = b.getWidth(), h = b.getHeight();
        if (w <= 0 || h <= 0) return;
        int[] px = new int[w * h];
        try {
            b.getPixels(px, 0, w, 0, 0, w, h);
        } catch (Throwable t) {
            return;
        }
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) > 8) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX >= minX && maxY >= minY) out.set(minX, minY, maxX + 1, maxY + 1);
    }

    /**
     * 清掉所有自定义图缓存项（重新导入 / 恢复默认后调用），内置图缓存保留。
     *
     * <p>两个槽位 + 旧单槽文件的缓存键都是 {@code file#} 开头，一次全清；
     * 同时推进缓存代数，避免"同秒同尺寸覆盖"算出的键撞上旧值。
     */
    public static void invalidateCustom() {
        sGen++;
        Map<String, Loaded> snap = CACHE.snapshot();
        for (String k : snap.keySet()) {
            if (k.startsWith("file#")) CACHE.remove(k);
        }
    }

    /* ==================== 导入 ==================== */

    /** 旧签名：导入为白天槽位并去背（等价 {@code importImage(c, src, false, true)}）。 */
    public static File importImage(Context c, String src) {
        return importImage(c, src, false, true);
    }

    /**
     * 把外部图片导入为自定义车模（指定槽位），返回落盘后的文件；失败返回 null。
     *
     * @param night  true 写 {@code car_night.png}，false 写 {@code car_day.png}
     * @param keying 是否先做纯黑底去背（{@link Prefs#getCarKeying()}）
     */
    public static File importImage(Context c, String src, boolean night, boolean keying) {
        return importImageEx(c, src, night, keying).file;
    }

    /**
     * 同 {@link #importImage(Context, String, boolean, boolean)}，额外回传去背状态，
     * 供设置页区分「已去背」/「未识别到黑底，已按原样保存」两种 toast。
     *
     * <p>可能做磁盘 IO / 图片解码，调用方应放在后台线程。
     */
    public static ImportResult importImageEx(Context c, String src, boolean night, boolean keying) {
        ImportResult fail = new ImportResult(null, false, false);
        if (src == null || src.length() == 0) return fail;
        File in = new File(src);
        if (!in.isFile() || in.length() <= 0 || in.length() > MAX_SRC_BYTES) {
            Log.w(TAG, "importImage: bad source " + src);
            return fail;
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try {
            BitmapFactory.decodeFile(src, bounds);
        } catch (Throwable t) {
            return fail;
        }
        int w = bounds.outWidth, h = bounds.outHeight;
        if (w <= 0 || h <= 0) {
            Log.w(TAG, "importImage: not an image " + src);
            return fail;
        }

        Context app = c.getApplicationContext();
        File d = dir(app);
        if (!d.isDirectory() && !d.mkdirs()) return fail;

        File tmp = new File(d, "import_" + System.currentTimeMillis() + ".tmp");
        Bitmap b = null;
        try {
            b = decodeScaled(src, w, h);
            if (b == null) return fail;

            boolean keyed = false, fallback = false;
            if (keying) {
                int bw = b.getWidth(), bh = b.getHeight();
                int[] px = new int[bw * bh];
                try {
                    b.getPixels(px, 0, bw, 0, 0, bw, bh);
                } catch (Throwable t) {
                    Log.w(TAG, "getPixels failed", t);
                    px = null;
                }
                if (px != null) {
                    int[] out = keyOutBlack(px, bw, bh);
                    if (out == null) {
                        /* 不是黑底图（去完几乎全透明）→ 原样保存，绝不产出空白车模。 */
                        fallback = true;
                    } else {
                        Bitmap nb = null;
                        try {
                            nb = Bitmap.createBitmap(out, bw, bh, Bitmap.Config.ARGB_8888);
                        } catch (Throwable t) {
                            Log.w(TAG, "createBitmap failed", t);
                        }
                        if (nb != null) {
                            b.recycle();
                            b = nb;
                            keyed = true;
                        } else {
                            fallback = true;
                        }
                    }
                } else {
                    fallback = true;
                }
            }

            OutputStream os = new FileOutputStream(tmp);
            boolean compressed;
            try {
                compressed = b.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.flush();
            } finally {
                os.close();
            }
            b.recycle();
            b = null;
            if (!compressed || !tmp.isFile() || tmp.length() == 0) {
                tmp.delete();
                return fail;
            }

            /* 只覆盖本槽位文件，另一槽位不动；旧单槽文件（custom.*）不删，
             * 留给"两个槽都没图"的场景兜底。 */
            File dst = new File(d, night ? NIGHT_NAME : DAY_NAME);
            if (dst.exists() && !dst.delete()) {
                Log.w(TAG, "importImage: cannot replace " + dst);
            }
            if (!tmp.renameTo(dst)) {
                copy(tmp, dst);
                tmp.delete();
                if (!dst.isFile() || dst.length() == 0) return fail;
            }
            cleanupTmp(d);
            invalidateCustom();
            /* 同步槽位键：调用方（设置页）通常也会写一次同样的值，这里写是为了保证
             * "Prefs 路径 → 槽位文件" 两级解析永远指向刚导入的图，不会被旧路径遮住。 */
            new Prefs(app).setCarCustom(night, dst.getAbsolutePath());
            /* 预热解码缓存：调用方在后台线程时把首次读盘+解码+包围盒扫描一并做掉，
             * 主页切车模时直接命中内存，不再读盘。 */
            loadSlot(app, night);
            return new ImportResult(dst, keyed, fallback);
        } catch (Throwable t) {
            Log.w(TAG, "importImage failed", t);
            tmp.delete();
            return fail;
        } finally {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    /**
     * 恢复某槽位为内置图：删槽位文件 + 清 Prefs 键 + 清缓存。
     *
     * <p>旧单槽文件（v1.x 的 {@code custom.<ext>}）只在"两个槽都没有自定义图"时被读出来当车模，
     * 所以清空本槽后如果两槽皆空，它立刻会顶上来 —— 用户看到的就是"恢复默认没反应"。
     * 既然用户明确要求恢复默认，这里把它一并删掉。
     *
     * @return true 表示确实清掉了东西
     */
    public static boolean clearSlot(Context c, boolean night) {
        Context app = c.getApplicationContext();
        boolean removed = false;
        Prefs p = new Prefs(app);
        if (p.getCarCustom(night).length() > 0) {
            p.setCarCustom(night, "");
            removed = true;
        }
        File f = slotFile(app, night);
        if (f.isFile() && f.delete()) removed = true;
        if (ownSlotFile(app, false) == null && ownSlotFile(app, true) == null) {
            File legacy = customFile(app);
            if (legacy != null && legacy.delete()) removed = true;
        }
        if (removed) invalidateCustom();
        return removed;
    }

    /** 解码 + 按 {@link #MAX_DIM} 降采样，返回 ARGB_8888 位图。 */
    private static Bitmap decodeScaled(String src, int w, int h) {
        int max = Math.max(w, h);
        int s = 1;
        while (max / (s * 2) >= MAX_DIM) s *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = s;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        o.inDither = false;
        Bitmap b = null;
        try {
            b = BitmapFactory.decodeFile(src, o);
        } catch (Throwable t) {
            Log.w(TAG, "decodeFile failed " + src, t);
        }
        if (b == null) return null;
        int bw = b.getWidth(), bh = b.getHeight();
        if (bw <= 0 || bh <= 0) {
            b.recycle();
            return null;
        }
        if (Math.max(bw, bh) > MAX_DIM) {
            float k = (float) MAX_DIM / Math.max(bw, bh);
            int nw = Math.max(1, Math.round(bw * k));
            int nh = Math.max(1, Math.round(bh * k));
            Bitmap sc = null;
            try {
                sc = Bitmap.createScaledBitmap(b, nw, nh, true);
            } catch (Throwable t) {
                Log.w(TAG, "createScaledBitmap failed", t);
            }
            if (sc != null && sc != b) {
                b.recycle();
                b = sc;
            }
        }
        return b;
    }

    /** 清掉上次中断留下的临时文件（不动槽位文件与旧单槽文件）。 */
    private static void cleanupTmp(File d) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isFile() && f.getName().startsWith("import_") && f.getName().endsWith(".tmp")) {
                f.delete();
            }
        }
    }

    private static void copy(File in, File out) throws Exception {
        InputStream is = new FileInputStream(in);
        try {
            OutputStream os = new FileOutputStream(out);
            try {
                byte[] buf = new byte[BUF];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            } finally {
                os.close();
            }
        } finally {
            is.close();
        }
    }

    /* ==================== 纯黑底去背（§9.1） ==================== */

    /** 前景亮度阈值：纯黑底 JPEG 噪声在 0~6，14 留足余量。 */
    private static final int KEY_LUM_T = 14;
    /** 去背后不透明像素占比下限：低于此值判定"不是黑底图"，回退原图。 */
    private static final float KEY_MIN_COVERAGE = 0.05f;
    /** 羽化 sigma（设计稿 0.6px 高斯）。 */
    private static final float KEY_FEATHER_SIGMA = 0.6f;
    /** 高斯核半径（sigma=0.6 时 radius=2 已足够，权重 0.0039 可忽略）。 */
    private static final int KEY_FEATHER_RAD = 2;

    /**
     * 纯黑底去背：输入 ARGB 整图，输出去背后的 ARGB 整图（不改入参）。
     *
     * <p>步骤（1:1 对应开发文档 §9.1）：
     * <ol>
     *   <li>{@code lum = max(R,G,B)}，{@code fg = lum >= 14}（已透明的像素直接算背景）</li>
     *   <li>{@code fg} 做 3×3 膨胀 → {@code fgD}（封住暗色细缝，泛洪不会从侧窗漏进去）</li>
     *   <li>从四条边出发，对 {@code !fgD} 做 4 邻域泛洪 → {@code bg}</li>
     *   <li>{@code alpha = bg ? 0 : 255}</li>
     *   <li>alpha 3×3 腐蚀（收边 1px，去黑边）→ 0.6px 高斯羽化</li>
     *   <li>合成 RGBA：不透明区保持原 RGB，全透明区写 0</li>
     * </ol>
     *
     * <p><b>为什么必须从边界泛洪而不是全局阈值抠</b>：夜间那张图的侧窗、轮胎、底盘也是暗的，
     * 全局阈值会把车窗抠穿。泛洪只吃掉与画面边界连通的黑色区域。
     *
     * <p><b>返回 null = 判定不是黑底图</b>（去完不透明覆盖率 &lt; 5%），调用方应原样保存原图。
     *
     * <p>本方法是纯像素算法（不碰 Android API），可直接单测：
     * {@code CarModelStore.keyOutBlack(px, w, h)}。
     *
     * @param argb 长度至少 {@code w*h}，元素为非预乘 ARGB_8888 颜色
     */
    public static int[] keyOutBlack(int[] argb, int w, int h) {
        if (argb == null || w <= 0 || h <= 0) return null;
        int n = w * h;
        if (argb.length < n) return null;

        byte[] fgD = dilateFg(argb, w, h, n);
        byte[] bg = floodBorder(fgD, w, h, n);

        byte[] a = new byte[n];
        int opaque = 0;
        for (int i = 0; i < n; i++) {
            /* 原本就透明的像素（PNG 二次导入）保持透明，不被"救"成不透明。 */
            if (bg[i] == 0 && (argb[i] >>> 24) > 8) {
                a[i] = (byte) 255;
                opaque++;
            }
        }
        if (opaque == 0 || opaque < (int) (n * KEY_MIN_COVERAGE)) return null;

        byte[] er = erode3x3(a, w, h, n);
        byte[] bl = gaussBlur(er, w, h, n);

        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int al = bl[i] & 0xFF;
            out[i] = al == 0 ? 0 : ((al << 24) | (argb[i] & 0x00FFFFFF));
        }
        return out;
    }

    /** 步骤 1~2：亮度阈值取前景，再做 3×3 膨胀。 */
    private static byte[] dilateFg(int[] argb, int w, int h, int n) {
        byte[] fg = new byte[n];
        for (int i = 0; i < n; i++) {
            int p = argb[i];
            if ((p >>> 24) <= 8) continue;
            int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            int lum = r > g ? (r > b ? r : b) : (g > b ? g : b);
            if (lum >= KEY_LUM_T) fg[i] = 1;
        }
        byte[] fgD = new byte[n];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int up = y > 0 ? row - w : row;
            int dn = y < h - 1 ? row + w : row;
            for (int x = 0; x < w; x++) {
                if (fg[row + x] == 0) continue;
                int x0 = x > 0 ? x - 1 : 0;
                int x1 = x < w - 1 ? x + 1 : w - 1;
                for (int xx = x0; xx <= x1; xx++) {
                    fgD[up + xx] = 1;
                    fgD[row + xx] = 1;
                    fgD[dn + xx] = 1;
                }
            }
        }
        return fgD;
    }

    /** 步骤 3~4：四边入队，对 {@code !fgD} 做 4 邻域泛洪（int[] 当队列，不产生对象）。 */
    private static byte[] floodBorder(byte[] fgD, int w, int h, int n) {
        byte[] bg = new byte[n];
        int[] q = new int[n];
        int head = 0, tail = 0;
        for (int x = 0; x < w; x++) {
            int t = x, b = (h - 1) * w + x;
            if (fgD[t] == 0 && bg[t] == 0) { bg[t] = 1; q[tail++] = t; }
            if (fgD[b] == 0 && bg[b] == 0) { bg[b] = 1; q[tail++] = b; }
        }
        for (int y = 0; y < h; y++) {
            int l = y * w, r = l + w - 1;
            if (fgD[l] == 0 && bg[l] == 0) { bg[l] = 1; q[tail++] = l; }
            if (fgD[r] == 0 && bg[r] == 0) { bg[r] = 1; q[tail++] = r; }
        }
        while (head < tail) {
            int i = q[head++];
            int y = i / w;
            int x = i - y * w;
            if (x > 0) tail = push(fgD, bg, q, tail, i - 1);
            if (x < w - 1) tail = push(fgD, bg, q, tail, i + 1);
            if (y > 0) tail = push(fgD, bg, q, tail, i - w);
            if (y < h - 1) tail = push(fgD, bg, q, tail, i + w);
        }
        return bg;
    }

    /** 入队一个背景像素；每个像素最多入队一次，队列容量 w*h 一定够。 */
    private static int push(byte[] fgD, byte[] bg, int[] q, int tail, int idx) {
        if (fgD[idx] == 0 && bg[idx] == 0) {
            bg[idx] = 1;
            q[tail++] = idx;
        }
        return tail;
    }

    /** 步骤 6a：alpha 3×3 腐蚀（边界按复制处理，避免把贴边车顶削掉）。 */
    private static byte[] erode3x3(byte[] a, int w, int h, int n) {
        byte[] out = new byte[n];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int up = y > 0 ? row - w : row;
            int dn = y < h - 1 ? row + w : row;
            for (int x = 0; x < w; x++) {
                int xl = x > 0 ? x - 1 : x;
                int xr = x < w - 1 ? x + 1 : x;
                int m = a[row + x] & 0xFF;
                int v;
                v = a[up + xl] & 0xFF; if (v < m) m = v;
                v = a[up + x] & 0xFF; if (v < m) m = v;
                v = a[up + xr] & 0xFF; if (v < m) m = v;
                v = a[row + xl] & 0xFF; if (v < m) m = v;
                v = a[row + xr] & 0xFF; if (v < m) m = v;
                v = a[dn + xl] & 0xFF; if (v < m) m = v;
                v = a[dn + x] & 0xFF; if (v < m) m = v;
                v = a[dn + xr] & 0xFF; if (v < m) m = v;
                out[row + x] = (byte) m;
            }
        }
        return out;
    }

    /** 步骤 6b：可分离高斯羽化（sigma 0.6，radius 2）。 */
    private static byte[] gaussBlur(byte[] src, int w, int h, int n) {
        final int rad = KEY_FEATHER_RAD;
        final int taps = rad * 2 + 1;
        float[] k = new float[taps];
        double twoSigma2 = 2.0 * KEY_FEATHER_SIGMA * KEY_FEATHER_SIGMA;
        float sum = 0f;
        for (int i = -rad; i <= rad; i++) {
            float v = (float) Math.exp(-(i * i) / twoSigma2);
            k[i + rad] = v;
            sum += v;
        }
        for (int i = 0; i < taps; i++) k[i] /= sum;

        byte[] tmp = new byte[n];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                float acc = 0f;
                for (int i = -rad; i <= rad; i++) {
                    int xx = x + i;
                    if (xx < 0) xx = 0; else if (xx >= w) xx = w - 1;
                    acc += k[i + rad] * (src[row + xx] & 0xFF);
                }
                tmp[row + x] = (byte) clamp255(Math.round(acc));
            }
        }
        byte[] out = new byte[n];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float acc = 0f;
                for (int i = -rad; i <= rad; i++) {
                    int yy = y + i;
                    if (yy < 0) yy = 0; else if (yy >= h) yy = h - 1;
                    acc += k[i + rad] * (tmp[yy * w + x] & 0xFF);
                }
                out[y * w + x] = (byte) clamp255(Math.round(acc));
            }
        }
        return out;
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
