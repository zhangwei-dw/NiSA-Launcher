package io.github.ybshayu.ns.data;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v2.9.16：USB 播放源的本地专辑封面（读取 U 盘 MP3 等音频文件内嵌的 ID3 APIC 封面）。
 *
 * <p>背景：车机 {@code IUsbMusicManager} 的 {@code syncUsbMusicInfo(..., bitmap)} 回调里
 * 封面 Bitmap 实测恒为 null（见 {@code UsbMusicClient}），系统只推歌名/歌手/专辑/进度；
 * 但网易云/QQ 音乐导到 U 盘的 MP3 通常内嵌了 ID3v2 APIC 封面图。本类按曲名/歌手去
 * 同一套 U 盘目录（复用 {@link LyricRepository#candidateDirs()}）模糊匹配音频文件，再用
 * {@link MediaMetadataRetriever#getEmbeddedPicture()} 取出内嵌图片，找不到时回退同目录
 * {@code <曲名>.jpg / cover.jpg / folder.jpg}。
 *
 * <p>性能约束（车机 384MB、主线程每秒 arbiter 调一次）：
 * <ul>
 *   <li>目录索引只在第一次需要时扫一次（之后仅换歌查内存索引，微秒级）；</li>
 *   <li>封面解码全在单后台线程，主线程 {@link #coverFor} 只查 LRU 缓存，永不读盘；</li>
 *   <li>LRU 上限 8 张、每张缩放到 ~176px 并居中裁成正方形，约 1MB；</li>
 *   <li>同一首歌只解码一次（inflight 去重），换歌/拔盘可 {@link #reset()}。</li>
 * </ul>
 */
public final class UsbCover {

    private UsbCover() {
    }

    private static final Object LOCK = new Object();
    private static final int MIN_SCORE = 60;
    private static final long RESCAN_MS = 8000L;
    private static final long DEAD_RESCAN_MS = 2000L;
    /** 封面边长（设计空间 88px × 屏幕约 1.5 倍，176 足够清晰）。 */
    private static final int SIDE = 176;
    private static final int CACHE_MAX = 8;

    private static final String[] EXTS = {".mp3", ".m4a", ".flac", ".wma", ".ogg", ".aac", ".ape", ".wav"};
    private static final String[] SIBLINGS = {"cover.jpg", "cover.png", "folder.jpg", "folder.png", "album.jpg"};

    private static final class Entry {
        final String stem;
        final File file;

        Entry(String stem, File file) {
            this.stem = stem;
            this.file = file;
        }
    }

    private static Entry[] entries;
    private static File currentDir;
    private static long lastScanAt;
    private static String lastKey = "";
    private static File matchedFile;
    private static long lastCheckAt;

    /** key = 归一化曲名|歌手；主线程只读，后台线程写，用 LOCK 保护。 */
    private static final LinkedHashMap<String, Bitmap> CACHE =
            new LinkedHashMap<String, Bitmap>(CACHE_MAX, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> eldest) {
                    return size() > CACHE_MAX;
                }
            };
    private static final java.util.HashSet<String> inflight = new java.util.HashSet<String>();
    /** 负缓存：确认无封面的曲目在一段时间内不再重复解码（否则每秒 arbiter 都会重试）。 */
    private static final java.util.HashMap<String, Long> noCoverAt =
            new java.util.HashMap<String, Long>();
    private static final long NO_COVER_MS = 60 * 1000L;
    private static final ExecutorService BG = Executors.newSingleThreadExecutor();

    /* v2.9.17：ID3 USLT 内嵌歌词缓存（按音频文件 path + mtime + len）。 */
    private static String usltPath = "";
    private static long usltMtime;
    private static long usltLen = -1;
    private static boolean usltLoaded;
    private static LrcParser.Lyric usltLyric;

    /**
     * v2.9.17：取当前 USB 曲目 MP3 内嵌的 ID3 USLT 歌词（本地 .lrc 缺失时的兜底）。
     * 复用本类已建的音频目录索引，按文件缓存解析结果，稳态零读盘。
     * 返回 null 表示没有内嵌歌词或没匹配到 MP3。
     */
    public static LrcParser.Lyric lyricsFor(String title, String artist) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0) return null;
        File f = resolve(t, artist);
        if (f == null) return null;
        synchronized (LOCK) {
            String path = f.getAbsolutePath();
            long mtime = f.lastModified(), len = f.length();
            if (usltLoaded && path.equals(usltPath)
                    && mtime == usltMtime && len == usltLen) {
                return usltLyric == null || usltLyric.isEmpty() ? null : usltLyric;
            }
            LrcParser.Lyric ly = null;
            byte[] head = readHead(f, 512 * 1024);
            if (head != null && head.length >= 10 && head[0] == 'I'
                    && head[1] == 'D' && head[2] == '3') {
                int tagSize = ((head[6] & 0x7f) << 21) | ((head[7] & 0x7f) << 14)
                        | ((head[8] & 0x7f) << 7) | (head[9] & 0x7f);
                String text = scanId3Uslt(head, Math.min(head.length, 10 + tagSize));
                if (text != null && text.length() > 0) {
                    ly = LrcParser.parseText(text);
                }
            }
            usltPath = path;
            usltMtime = mtime;
            usltLen = len;
            usltLoaded = true;
            usltLyric = ly;
            return ly == null || ly.isEmpty() ? null : ly;
        }
    }

    /** 在 ID3v2 标签里找 USLT 歌词帧，解码成文本；没有返回 null。 */
    static String scanId3Uslt(byte[] head, int end) {
        int from = 10;
        while (from + 10 <= end) {
            int at = indexOf(head, from, end - 4, new byte[]{'U', 'S', 'L', 'T'});
            if (at < 0) break;
            int size = ((head[at + 4] & 0x7f) << 21) | ((head[at + 5] & 0x7f) << 14)
                    | ((head[at + 6] & 0x7f) << 7) | (head[at + 7] & 0x7f);
            int bodyEnd = at + 10 + size;
            if (size > 8 && bodyEnd <= end) {
                String text = parseUsltBody(head, at + 10, bodyEnd);
                if (text != null && text.length() > 0) return text;
            }
            from = at + 4;
        }
        return null;
    }

    /** USLT 帧体：encoding(1) + lang(3) + desc(以 0/0x0000 终止) + lyric text。 */
    private static String parseUsltBody(byte[] b, int start, int end) {
        try {
            int enc = b[start] & 0xff;
            if (enc > 3) return null;
            int wide = (enc == 1 || enc == 2) ? 2 : 1;
            int p = start + 4;   // encoding + 3-byte language
            int descEnd = indexOfZero(b, p, end, wide);
            if (descEnd < 0) return null;
            int textAt = descEnd + wide;
            if (textAt >= end) return null;
            int len = end - textAt;
            byte[] raw = new byte[len];
            System.arraycopy(b, textAt, raw, 0, len);
            if (enc == 0) return new String(raw, "ISO-8859-1");
            if (enc == 2 && !(len >= 2 && (raw[0] & 0xff) == 0xfe && (raw[1] & 0xff) == 0xff)) {
                /* UTF-16BE 无 BOM：补 BOM 交给 LrcParser.decode */
                byte[] withBom = new byte[len + 2];
                withBom[0] = (byte) 0xfe;
                withBom[1] = (byte) 0xff;
                System.arraycopy(raw, 0, withBom, 2, len);
                return LrcParser.decode(withBom);
            }
            /* enc 1/3：文本自带 BOM（UTF-16LE/BE 或 UTF-8）或无 BOM UTF-8，统一交给 decode */
            return LrcParser.decode(raw);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 给当前 USB 曲目返回封面；主线程调用，只查内存缓存。
     * 缓存没有时提交一次后台解码（同 key 去重），返回 null，下一秒刷新自然上屏。
     */
    public static Bitmap coverFor(String title, String artist) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0) return null;
        String a = artist == null ? "" : artist.trim();
        final String key = LrcParser.normalize(t) + "|" + LrcParser.normalize(a);
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            Bitmap b = CACHE.get(key);
            if (b != null) return b;
            Long neg = noCoverAt.get(key);
            if (neg != null && now - neg < NO_COVER_MS) return null;
            if (!inflight.add(key)) return null;
        }
        final String ft = t, fa = a;
        BG.execute(new Runnable() {
            public void run() {
                Bitmap bmp = null;
                try {
                    File f = resolve(ft, fa);
                    if (f != null) bmp = decode(f, ft);
                } catch (Throwable ignored) {
                } finally {
                    synchronized (LOCK) {
                        inflight.remove(key);
                        if (bmp != null) {
                            CACHE.put(key, bmp);
                            noCoverAt.remove(key);
                        } else {
                            noCoverAt.put(key, System.currentTimeMillis());
                        }
                    }
                }
            }
        });
        return null;
    }

    /** USB 断开/换盘：清索引与封面缓存。 */
    public static void reset() {
        synchronized (LOCK) {
            entries = null;
            currentDir = null;
            lastScanAt = 0;
            lastKey = "";
            matchedFile = null;
            lastCheckAt = 0;
            CACHE.clear();
            inflight.clear();
            noCoverAt.clear();
            usltLoaded = false;
            usltLyric = null;
            usltPath = "";
        }
    }

    /** 诊断用：当前曲目匹配到哪个音频文件（没有返回 ""）。 */
    public static String debugPathFor(String title, String artist) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0) return "";
        String a = artist == null ? "" : artist.trim();
        synchronized (LOCK) {
            File f = resolve(t, a);
            return f == null ? "" : f.getAbsolutePath();
        }
    }

    /** 诊断用：当前索引到的目录与音频文件数。 */
    public static String debugSummary() {
        synchronized (LOCK) {
            if (currentDir == null) return "未找到含音频文件的 CloudMusic 目录";
            return currentDir.getAbsolutePath() + "（" + (entries == null ? 0 : entries.length) + " 个音频）";
        }
    }

    /* ---------- 索引与匹配 ---------- */

    private static File resolve(String title, String artist) {
        synchronized (LOCK) {
            long now = System.currentTimeMillis();
            String key = LrcParser.normalize(title) + "|" + LrcParser.normalize(artist);
            boolean keyChanged = !key.equals(lastKey);
            if (keyChanged) {
                lastKey = key;
                lastCheckAt = 0;
                matchedFile = null;
            }
            if (matchedFile != null && !matchedFile.isFile()) {
                matchedFile = null;
                lastCheckAt = 0;
            }
            if (matchedFile == null) {
                maybeBuildIndex(now);
                if (entries != null && entries.length > 0
                        && (keyChanged || now - lastCheckAt >= RESCAN_MS)) {
                    lastCheckAt = now;
                    matchedFile = findBest(title, artist);
                }
            }
            return matchedFile;
        }
    }

    private static void maybeBuildIndex(long now) {
        boolean dead = currentDir == null || !currentDir.isDirectory();
        boolean empty = entries == null || entries.length == 0;
        if (entries == null) {
            buildIndex(now);
        } else if (dead && now - lastScanAt >= DEAD_RESCAN_MS) {
            buildIndex(now);
        } else if (empty && now - lastScanAt >= RESCAN_MS) {
            buildIndex(now);
        }
    }

    private static void buildIndex(long now) {
        lastScanAt = now;
        ArrayList<String> cands = LyricRepository.candidateDirs();
        for (int i = 0; i < cands.size(); i++) {
            File d = new File(cands.get(i));
            if (!d.isDirectory()) continue;
            File[] fs;
            try {
                fs = d.listFiles();
            } catch (Throwable t) {
                continue;
            }
            if (fs == null) continue;
            ArrayList<Entry> list = new ArrayList<Entry>();
            for (int k = 0; k < fs.length; k++) {
                File f = fs[k];
                if (!f.isFile()) continue;
                String nm = f.getName();
                String stem = stemOf(nm);
                if (stem != null) list.add(new Entry(stem, f));
            }
            if (!list.isEmpty()) {
                currentDir = d;
                entries = list.toArray(new Entry[list.size()]);
                return;
            }
        }
        currentDir = null;
        entries = new Entry[0];
    }

    private static String stemOf(String name) {
        String low = name.toLowerCase(Locale.ROOT);
        for (int i = 0; i < EXTS.length; i++) {
            if (low.endsWith(EXTS[i]) && name.length() > EXTS[i].length()) {
                return name.substring(0, name.length() - EXTS[i].length());
            }
        }
        return null;
    }

    private static File findBest(String title, String artist) {
        if (entries == null || entries.length == 0) return null;
        int best = 0;
        File bestFile = null;
        for (int i = 0; i < entries.length; i++) {
            Entry e = entries[i];
            int sc = LrcParser.matchScore(e.stem, title, artist);
            if (sc > best) {
                best = sc;
                bestFile = e.file;
                if (sc == 100) break;
            }
        }
        return best >= MIN_SCORE ? bestFile : null;
    }

    /* ---------- 解码 ---------- */

    private static Bitmap decode(File audio, String title) {
        byte[] raw = embedded(audio);
        if (raw == null || raw.length == 0) raw = siblingCover(audio, title);
        if (raw == null || raw.length == 0) return null;
        return square(raw, SIDE);
    }

    private static byte[] embedded(File audio) {
        MediaMetadataRetriever mmr = null;
        try {
            mmr = new MediaMetadataRetriever();
            mmr.setDataSource(audio.getAbsolutePath());
            byte[] pic = mmr.getEmbeddedPicture();
            if (pic != null && pic.length > 0) return pic;
        } catch (Throwable t) {
            // 落到下面的纯 Java ID3 扫描兜底
        } finally {
            if (mmr != null) {
                try {
                    mmr.release();
                } catch (Throwable ignored) {
                }
            }
        }
        return scanId3Apic(audio);
    }

    /**
     * 纯 Java 扫描 ID3v2 标签里的 APIC 帧（兜底 MediaMetadataRetriever）。
     *
     * <p>为什么需要：部分 MP3 的标签不规范（例如 USLT 歌词帧 size 写小、实际 UTF-16
     * 歌词溢出，导致后续帧边界错位），Android stagefright 的 ID3 解析器按帧长度顺序
     * 遍历会提前中止，取不到后面的 APIC；而 ffmpeg 靠容错扫描能找到。这里在 ID3 标签
     * 范围内直接搜 APIC 帧签名并做严格校验（synchsafe 长度 + image/ mime + 图像魔数），
     * 既能救回这类文件，又不会误匹配歌词/音频里偶然出现的 "APIC" 字节。
     */
    static byte[] scanId3Apic(File audio) {
        byte[] head = readHead(audio, 512 * 1024);
        if (head == null || head.length < 10) return null;
        if (head[0] != 'I' || head[1] != 'D' || head[2] != '3') return null;
        int tagSize = ((head[6] & 0x7f) << 21) | ((head[7] & 0x7f) << 14)
                | ((head[8] & 0x7f) << 7) | (head[9] & 0x7f);
        int end = Math.min(head.length, 10 + tagSize);
        int from = 10;
        while (from + 10 <= end) {
            int at = indexOf(head, from, end - 4, new byte[]{'A', 'P', 'I', 'C'});
            if (at < 0) break;
            int size = ((head[at + 4] & 0x7f) << 21) | ((head[at + 5] & 0x7f) << 14)
                    | ((head[at + 6] & 0x7f) << 7) | (head[at + 7] & 0x7f);
            int bodyEnd = at + 10 + size;
            if (size > 64 && bodyEnd <= end) {
                byte[] img = parseApicBody(head, at + 10, bodyEnd);
                /* 有些文件的 APIC 帧 length 也写小了，JPEG 数据跨过帧边界，
                 * 真正的 EOI(FF D9) 在帧外。缺 EOI 时向后有限延伸补齐，避免解码截断。 */
                if (img != null && img.length > 2 && !isJpegEoi(img)) {
                    int extEnd = Math.min(end, bodyEnd + 256 * 1024);
                    int eoi = lastIndexOf(head, bodyEnd, extEnd - 2, new byte[]{(byte) 0xff, (byte) 0xd9});
                    if (eoi > bodyEnd) {
                        byte[] full = new byte[eoi + 2 - (at + 10)];
                        System.arraycopy(head, at + 10, full, 0, full.length);
                        byte[] extended = parseApicBody(full, 0, full.length);
                        if (extended != null) return extended;
                    }
                }
                if (img != null) return img;
            }
            from = at + 4;
        }
        return null;
    }

    /** 解析 APIC 帧体：encoding(1) + mime(\0) + picType(1) + desc(\0) + image。 */
    private static byte[] parseApicBody(byte[] b, int start, int end) {
        try {
            int enc = b[start] & 0xff;
            if (enc > 3) return null;
            int p = start + 1;
            int mimeEnd = indexOfZero(b, p, end, enc == 1 || enc == 2 ? 2 : 1);
            if (mimeEnd < 0) return null;
            String mime = new String(b, p, mimeEnd - p, "US-ASCII");
            if (!mime.startsWith("image/")) return null;
            int descStart = mimeEnd + (enc == 1 || enc == 2 ? 2 : 1) + 1; // +1 picType
            int descEnd = indexOfZero(b, descStart, end, enc == 1 || enc == 2 ? 2 : 1);
            if (descEnd < 0) return null;
            int imgAt = descEnd + (enc == 1 || enc == 2 ? 2 : 1);
            if (imgAt + 4 > end) return null;
            byte[] img = new byte[end - imgAt];
            System.arraycopy(b, imgAt, img, 0, img.length);
            /* 校验图像魔数：JPEG / PNG */
            boolean jpeg = img.length > 2 && (img[0] & 0xff) == 0xff && (img[1] & 0xff) == 0xd8;
            boolean png = img.length > 4 && (img[0] & 0xff) == 0x89 && img[1] == 'P'
                    && img[2] == 'N' && img[3] == 'G';
            return (jpeg || png) ? img : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isJpegEoi(byte[] img) {
        return img.length >= 2 && (img[img.length - 2] & 0xff) == 0xff
                && (img[img.length - 1] & 0xff) == 0xd9;
    }

    private static int lastIndexOf(byte[] b, int from, int to, byte[] needle) {
        int found = -1;
        outer:
        for (int i = to; i >= from; i--) {
            for (int k = 0; k < needle.length; k++) {
                if (b[i + k] != needle[k]) continue outer;
            }
            found = i;
            break;
        }
        return found;
    }

    private static int indexOf(byte[] b, int from, int to, byte[] needle) {
        outer:
        for (int i = from; i <= to; i++) {
            for (int k = 0; k < needle.length; k++) {
                if (b[i + k] != needle[k]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** 按编码单元宽度找终止符（UTF-16 为 2 字节 \0\0，其它 1 字节 \0）。 */
    private static int indexOfZero(byte[] b, int from, int end, int step) {
        if (step == 1) {
            for (int i = from; i < end; i++) if (b[i] == 0) return i;
        } else {
            for (int i = from; i + 1 < end; i += 2) {
                if (b[i] == 0 && b[i + 1] == 0) return i;
            }
        }
        return -1;
    }

    /** 内嵌封面缺失时，找同目录的封面图。 */
    private static byte[] siblingCover(File audio, String title) {
        File dir = audio.getParentFile();
        if (dir == null || !dir.isDirectory()) return null;
        String stem = stemOf(audio.getName());
        ArrayList<String> names = new ArrayList<String>();
        if (stem != null) {
            names.add(stem + ".jpg");
            names.add(stem + ".png");
            names.add(stem + ".jpeg");
        }
        for (int i = 0; i < SIBLINGS.length; i++) names.add(SIBLINGS[i]);
        for (int i = 0; i < names.size(); i++) {
            File f = new File(dir, names.get(i));
            if (f.isFile() && f.length() > 0 && f.length() < 8 * 1024 * 1024) {
                byte[] b = readHead(f, 8 * 1024 * 1024);
                if (b != null && b.length > 0) return b;
            }
        }
        return null;
    }

    private static byte[] readHead(File f, int max) {
        java.io.InputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bo.size() < max) bo.write(buf, 0, n);
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 先按 inSampleSize 降采样防 OOM，再居中裁成正方形并缩到 SIDE×SIDE。 */
    private static Bitmap square(byte[] raw, int side) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
        int w = o.outWidth, h = o.outHeight;
        if (w <= 0 || h <= 0) return null;
        int min = Math.min(w, h);
        o.inSampleSize = Math.max(1, min / side);
        o.inJustDecodeBounds = false;
        Bitmap src = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
        if (src == null) return null;
        Bitmap cropped = null;
        try {
            int sw = src.getWidth(), sh = src.getHeight();
            int crop = Math.min(sw, sh);
            int x = (sw - crop) / 2, y = (sh - crop) / 2;
            cropped = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cc = new android.graphics.Canvas(cropped);
            android.graphics.Paint p = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
            cc.drawBitmap(src, new android.graphics.Rect(x, y, x + crop, y + crop),
                    new android.graphics.Rect(0, 0, side, side), p);
            /* 圆角（对齐 MinimMusicCard coverBox 的 10px@88px），API 19 上直接画带圆角的位图，
             * 不依赖 View outline clipping（API 21+ 才有）。 */
            Bitmap out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(out);
            android.graphics.Paint rp = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
            rp.setShader(new android.graphics.BitmapShader(cropped,
                    android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
            float r = side * 10f / 88f;
            cv.drawRoundRect(new android.graphics.RectF(0, 0, side, side), r, r, rp);
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            if (cropped != null && !cropped.isRecycled()) cropped.recycle();
            if (src != null && !src.isRecycled()) src.recycle();
        }
    }
}
