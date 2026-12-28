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
import java.util.Locale;
import java.util.Map;

/**
 * 极简页车模图片仓库（v1.1.2）。
 *
 * <p>三件事：
 * <ol>
 *   <li><b>自定义图导入</b>：从 U 盘 / 车机存储读入，统一复制到应用内部目录
 *       {@code filesDir/car_model/custom.<ext>}（拔 U 盘不失效）。原图长边超过
 *       {@link #MAX_DIM} 时在导入阶段降采样并重新编码为 PNG，避免大图解码吃内存；
 *       长边不超限则按原字节直接拷贝，不二次有损压缩。</li>
 *   <li><b>解码缓存</b>：解码后的 Bitmap 和 alpha 包围盒放进 {@link LruCache}，
 *       键带资源 id（内置图）或 路径+修改时间+文件大小（自定义图）。极简页昼夜
 *       重建、设置页反复打开都直接命中内存缓存，不再重复读盘/解码。</li>
 *   <li><b>选图规则</b>：随昼夜（昼白 / 夜亮灯）/ 白色 / 夜间亮灯 / 自定义；
 *       自定义文件丢失时自动回退到随昼夜，不崩不白屏。</li>
 * </ol>
 */
public final class CarModelStore {

    private static final String TAG = "CarModel";
    private static final String DIR_NAME = "car_model";
    private static final int BUF = 32768;
    /** 自定义车模导入后的最长边上限（px）。 */
    public static final int MAX_DIM = 1024;
    /** 源文件大小上限，超过直接拒绝（防止误选视频/超大文件）。 */
    private static final long MAX_SRC_BYTES = 20L * 1024 * 1024;

    /** 解码结果 + 实车像素包围盒（空 Rect = 全透明/整图兜底）。 */
    public static final class Loaded {
        public final Bitmap bitmap;
        public final Rect bbox;

        Loaded(Bitmap bitmap, Rect bbox) {
            this.bitmap = bitmap;
            this.bbox = bbox;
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

    private CarModelStore() {
    }

    /* ==================== 文件位置 ==================== */

    public static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), DIR_NAME);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** 当前自定义车模文件；没导入过返回 null。 */
    public static File customFile(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null) return null;
        for (File f : fs) {
            if (f.isFile() && f.length() > 0 && f.getName().startsWith("custom.")) return f;
        }
        return null;
    }

    public static boolean hasCustom(Context c) {
        return customFile(c) != null;
    }

    /* ==================== 选图与缓存 ==================== */

    public static int resFor(int model, boolean night) {
        if (model == Prefs.CAR_WHITE) return R.drawable.mm_car_suv;
        if (model == Prefs.CAR_NIGHT) return R.drawable.mm_car_suv_drak;
        return night ? R.drawable.mm_car_suv_drak : R.drawable.mm_car_suv;
    }

    /**
     * 极简页用车模：按 Prefs 当前档位取图；自定义缺失自动回退随昼夜。
     * 命中缓存时不读盘、不重新扫描包围盒。
     */
    public static Loaded load(Context c, boolean night) {
        int model = new Prefs(c.getApplicationContext()).getCarModel();
        if (model == Prefs.CAR_CUSTOM) {
            Loaded custom = loadCustom(c);
            if (custom != null) return custom;
            model = Prefs.CAR_AUTO;
        }
        return loadRes(c, resFor(model, night));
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

    /** 自定义图（带缓存）；文件不存在/解码失败返回 null。 */
    public static Loaded loadCustom(Context c) {
        File f = customFile(c);
        if (f == null) return null;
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

    private static String fileKey(File f) {
        return "file#" + f.getAbsolutePath() + "#" + f.lastModified() + "#" + f.length();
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

    /** 清掉自定义图的缓存项（重新导入后调用），内置图缓存保留。 */
    public static void invalidateCustom() {
        Map<String, Loaded> snap = CACHE.snapshot();
        for (String k : snap.keySet()) {
            if (k.startsWith("file#")) CACHE.remove(k);
        }
    }

    /* ==================== 导入 ==================== */

    /**
     * 把外部图片导入为自定义车模，返回落盘后的本地文件；失败返回 null。
     * 可能做磁盘 IO / 图片解码，调用方应放在后台线程。
     */
    public static File importImage(Context c, String src) {
        if (src == null || src.length() == 0) return null;
        File in = new File(src);
        if (!in.isFile() || in.length() <= 0 || in.length() > MAX_SRC_BYTES) {
            Log.w(TAG, "importImage: bad source " + src);
            return null;
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try {
            BitmapFactory.decodeFile(src, bounds);
        } catch (Throwable t) {
            return null;
        }
        int w = bounds.outWidth, h = bounds.outHeight;
        if (w <= 0 || h <= 0) {
            Log.w(TAG, "importImage: not an image " + src);
            return null;
        }

        File d = dir(c);
        if (!d.isDirectory() && !d.mkdirs()) return null;

        File tmp = new File(d, "import_" + System.currentTimeMillis() + ".tmp");
        boolean scaled = false;
        try {
            if (Math.max(w, h) <= MAX_DIM) {
                /* 尺寸合规：原字节直拷，不重新压缩（PNG 透明通道/画质原样保留）。 */
                copy(in, tmp);
            } else {
                /* 长边超限：导入阶段降采样到 MAX_DIM 内并转 PNG 落盘，之后每次加载都轻。 */
                int s = 1;
                while (Math.max(w, h) / (s * 2) >= MAX_DIM) s *= 2;
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = s;
                Bitmap b = BitmapFactory.decodeFile(src, o);
                if (b == null) return null;
                float k = (float) MAX_DIM / Math.max(b.getWidth(), b.getHeight());
                int nw = Math.max(1, Math.round(b.getWidth() * k));
                int nh = Math.max(1, Math.round(b.getHeight() * k));
                Bitmap outBmp = Bitmap.createScaledBitmap(b, nw, nh, true);
                if (outBmp != b) b.recycle();
                OutputStream os = new FileOutputStream(tmp);
                try {
                    outBmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                } finally {
                    os.close();
                }
                outBmp.recycle();
                scaled = true;
            }
            if (!tmp.isFile() || tmp.length() == 0) {
                tmp.delete();
                return null;
            }

            /* 只保留一张自定义车模：清掉旧文件与残留临时文件，再落成正式名。 */
            File[] old = d.listFiles();
            if (old != null) {
                for (File f : old) {
                    if (!f.equals(tmp)) f.delete();
                }
            }
            File dst = new File(d, "custom." + (scaled ? "png" : extOf(src)));
            if (!tmp.renameTo(dst)) {
                copy(tmp, dst);
                tmp.delete();
                if (!dst.isFile() || dst.length() == 0) return null;
            }
            invalidateCustom();
            /* 预热解码缓存：调用方在后台线程时把首次读盘+解码+包围盒扫描也一并做掉，
             * 主页切车模时直接命中内存，不再读盘。 */
            loadCustom(c);
            return dst;
        } catch (Throwable t) {
            Log.w(TAG, "importImage failed", t);
            tmp.delete();
            return null;
        }
    }

    private static String extOf(String path) {
        int dot = path.lastIndexOf('.');
        if (dot >= 0 && dot < path.length() - 1) {
            String e = path.substring(dot + 1).toLowerCase(Locale.US);
            if (e.length() <= 5) {
                boolean ok = true;
                for (int i = 0; i < e.length(); i++) {
                    char ch = e.charAt(i);
                    if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9'))) {
                        ok = false;
                        break;
                    }
                }
                if (ok) return e;
            }
        }
        return "img";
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
}
