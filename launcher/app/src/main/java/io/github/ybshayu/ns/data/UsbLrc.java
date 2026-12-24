package io.github.ybshayu.ns.data;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;

/**
 * v2.9.6：USB 播放源的本地歌词（读取 U 盘 CloudMusic 目录下的 .lrc）。
 *
 * <p>背景：USB 音乐由车机 IUsbMusicManager 推「曲名 / 歌手 / 真实进度」，本身不带歌词；
 * 而网易云等导出到 U 盘的歌曲旁边常带同名 .lrc（例如 {@code 孤独患者 - 陈奕迅.lrc}）。
 * 本类按曲名/歌手去目录里模糊匹配 LRC（{@link LrcParser#matchScore}），再按真实进度
 * {@code realPosMs} 算出当前句，写回 {@code DataHub.usbSlot.lyricLine}，极简音乐卡 / Dock
 * 现有的歌词行就能直接显示。
 *
 * <p>性能约束（车机 384MB、主线程每秒 arbiter 调一次）：
 * <ul>
 *   <li>目录只在第一次需要时扫描一次（之后仅换歌查内存索引，微秒级）；</li>
 *   <li>LRC 解析结果按「路径 + mtime + 大小」缓存，换歌才读盘一次；</li>
 *   <li>纯 Java 无 Android 依赖（用 File/System 实现），可在宿主机上针对真实 U 盘目录单测。</li>
 * </ul>
 *
 * <p>路径发现：优先 {@code /sdcard/CloudMusic}、{@code /storage/emulated/0/CloudMusic}，
 * 再枚举 /storage 与 /mnt 下的各级卷目录（media_rw / usbhost / udisk 等），
 * 以及 {@code SECONDARY_STORAGE} 环境变量和 {@code /proc/mounts} 里的 vfat/exfat/ntfs/fuse 挂载点，
 * 找到第一个确实含 .lrc 的 CloudMusic 目录。调试/单测可用系统属性 {@code -Dusb.lrc.dir=...} 指定。
 */
public final class UsbLrc {

    private UsbLrc() {
    }

    private static final Object LOCK = new Object();
    /** 匹配阈值：低于此分不认（见 LrcParser.matchScore 注释）。 */
    private static final int MIN_SCORE = 60;
    /** 没找到目录/没匹配到时的重扫间隔（USB 可能比桌面晚挂载/晚插）。 */
    private static final long RESCAN_MS = 8000L;
    /** 目录失效（U 盘拔了/换了）时的快速重扫间隔。 */
    private static final long DEAD_RESCAN_MS = 2000L;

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

    private static String loadedPath = "";
    private static long loadedMtime;
    private static long loadedLen = -1;
    private static LrcParser.Lyric loadedLyric;

    /**
     * 给当前 USB 曲目与播放进度，返回应显示的歌词行；没有同名 LRC / 还没到第一句返回 ""。
     * 由 DataHub.arbitrate() 在主线程每秒调用（内部有匹配缓存，稳态只做一次二分查找）。
     */
    public static String lineFor(String title, String artist, long positionMs) {
        synchronized (LOCK) {
            LrcParser.Lyric ly = resolveLocked(title, artist);
            return ly == null ? "" : ly.lineAt(positionMs < 0 ? 0L : positionMs);
        }
    }

    /**
     * v2.9.7：返回以当前句为中心的 5 行窗口（下标 {@link #WINDOW_CENTER}=2 是当前句，
     * 前后超出范围填空串）；没有匹配 LRC 返回 null。供极简音乐卡 5 行滚动歌词用。
     */
    public static final int WINDOW_CENTER = 2;

    public static String[] windowFor(String title, String artist, long positionMs) {
        synchronized (LOCK) {
            LrcParser.Lyric ly = resolveLocked(title, artist);
            if (ly == null || ly.isEmpty()) return null;
            return ly.windowAt(positionMs < 0 ? 0L : positionMs, WINDOW_CENTER);
        }
    }

    /** 解析当前曲目对应的 LRC（带匹配/解析缓存）。调用方需持有 LOCK。 */
    private static LrcParser.Lyric resolveLocked(String title, String artist) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0) return null;
        String a = artist == null ? "" : artist.trim();
        long now = System.currentTimeMillis();
        String key = LrcParser.normalize(t) + "|" + LrcParser.normalize(a);
        boolean keyChanged = !key.equals(lastKey);
        if (keyChanged) {
            lastKey = key;
            lastCheckAt = 0;
            /* v2.9.7 修复：换歌时必须清掉上一首的匹配结果，否则新歌会一直沿用旧 lrc。 */
            matchedFile = null;
        }
        if (matchedFile != null && !matchedFile.isFile()) {
            matchedFile = null;
            lastCheckAt = 0;
            clearLoaded();
        }
        if (matchedFile == null) {
            maybeBuildIndex(now);
            if (entries != null && entries.length > 0
                    && (keyChanged || now - lastCheckAt >= RESCAN_MS)) {
                lastCheckAt = now;
                matchedFile = findBest(t, a);
            }
        }
        if (matchedFile == null) {
            /* v2.9.17：没有同名 .lrc 时，兜底读匹配 MP3 内嵌的 ID3 USLT 歌词
             * （例如网易云/QQ 音乐导出的 MP3 常把 LRC 直接写进标签）。
             * 复用 UsbCover 的音频索引与文件缓存，稳态零读盘。 */
            LrcParser.Lyric embedded = UsbCover.lyricsFor(t, a);
            return (embedded == null || embedded.isEmpty()) ? null : embedded;
        }
        LrcParser.Lyric ly = load(matchedFile);
        return (ly == null || ly.isEmpty()) ? null : ly;
    }

    /** USB 断开/换盘：丢掉匹配与索引（下次播放重新扫描）。 */
    public static void reset() {
        synchronized (LOCK) {
            entries = null;
            currentDir = null;
            lastScanAt = 0;
            lastKey = "";
            matchedFile = null;
            lastCheckAt = 0;
            clearLoaded();
        }
    }

    /** 诊断/单测用：当前曲目会匹配到哪个 lrc 文件（没有返回 ""）。 */
    public static String debugPathFor(String title, String artist) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0) return "";
        String a = artist == null ? "" : artist.trim();
        synchronized (LOCK) {
            long now = System.currentTimeMillis();
            maybeBuildIndex(now);
            if (entries == null) return "";
            File f = findBest(t, a);
            return f == null ? "" : f.getAbsolutePath();
        }
    }

    /** 诊断/单测用：当前索引到的目录与 lrc 数量。 */
    public static String debugSummary() {
        synchronized (LOCK) {
            if (currentDir == null) {
                return "未找到含 .lrc 的 CloudMusic 目录";
            }
            return currentDir.getAbsolutePath() + "（" + (entries == null ? 0 : entries.length) + " 个 lrc）";
        }
    }

    /* ---------- 索引 ---------- */

    private static void clearLoaded() {
        loadedPath = "";
        loadedMtime = 0;
        loadedLen = -1;
        loadedLyric = null;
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
        ArrayList<String> cands = candidateDirs();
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
                if (nm.length() > 4 && nm.toLowerCase(Locale.ROOT).endsWith(".lrc")) {
                    list.add(new Entry(nm.substring(0, nm.length() - 4), f));
                }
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

    private static LrcParser.Lyric load(File f) {
        String path = f.getAbsolutePath();
        long mtime = f.lastModified();
        long len = f.length();
        if (loadedLyric != null && path.equals(loadedPath)
                && mtime == loadedMtime && len == loadedLen) {
            return loadedLyric;
        }
        if (len <= 0 || len > 2 * 1024 * 1024) {
            clearLoaded();
            return null;
        }
        byte[] raw = readAll(f, (int) len);
        if (raw == null) {
            clearLoaded();
            return null;
        }
        LrcParser.Lyric ly = LrcParser.parse(raw);
        loadedPath = path;
        loadedMtime = mtime;
        loadedLen = len;
        loadedLyric = ly;
        return ly;
    }

    private static byte[] readAll(File f, int hint) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(1024, hint));
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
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

    /* ---------- 目录发现（只跑一次，结果缓存） ---------- */

    private static final String SUB = "CloudMusic";

    /** v2.9.16：U 盘目录发现给 {@link UsbCover} 复用（同一套卷探测，避免重复扫盘）。 */
    static ArrayList<String> candidateDirs() {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        String prop = System.getProperty("usb.lrc.dir");
        if (prop != null && prop.trim().length() > 0) {
            add(out, prop.trim());
        }
        /* 1) 内置存储（有些人把歌拷到车机本地） */
        add(out, "/sdcard/" + SUB);
        add(out, "/storage/emulated/0/" + SUB);
        add(out, "/storage/self/primary/" + SUB);
        /* 2) SECONDARY_STORAGE 环境变量（部分 ROM 指向 U 盘） */
        String sec = System.getenv("SECONDARY_STORAGE");
        if (sec != null && sec.length() > 0) {
            String[] parts = sec.split(File.pathSeparator);
            for (int i = 0; i < parts.length; i++) {
                if (parts[i] != null && parts[i].trim().length() > 0) {
                    add(out, parts[i].trim() + "/" + SUB);
                }
            }
        }
        /* 3) /storage 与 /mnt 及其两级子目录（media_rw / usbhost / udisk 等） */
        scanRoot(out, new File("/storage"), 1, 0);
        scanRoot(out, new File("/mnt"), 2, 0);
        /* 4) 常见厂商固定路径 */
        String[] fixed = {"/mnt/extsd", "/mnt/usb", "/mnt/udisk", "/mnt/usbhost",
                "/mnt/usb_storage", "/udisk", "/usb", "/usbdisk", "/extsd"};
        for (int i = 0; i < fixed.length; i++) add(out, fixed[i] + "/" + SUB);
        /* 5) /proc/mounts 里的外置存储（vfat / exfat / ntfs / fuse / sdcardfs） */
        addMounts(out);
        return new ArrayList<String>(out);
    }

    private static void add(LinkedHashSet<String> out, String path) {
        if (path == null) return;
        String p = path.trim();
        if (p.length() == 0) return;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (p.length() > 1) out.add(p);
    }

    private static boolean skipDirName(String name) {
        return "emulated".equals(name) || "self".equals(name) || "obb".equals(name)
                || "asec".equals(name) || "secure".equals(name) || "runtime".equals(name)
                || "shell".equals(name);
    }

    /** 枚举 root 下最多 depth 层目录，把每层目录下的 CloudMusic 作为候选；限制数量防卡。 */
    private static void scanRoot(LinkedHashSet<String> out, File root, int depth, int budget) {
        if (depth <= 0 || root == null) return;
        File[] fs;
        try {
            fs = root.listFiles();
        } catch (Throwable t) {
            return;
        }
        if (fs == null) return;
        int count = 0;
        for (int i = 0; i < fs.length && count < 24; i++) {
            File d = fs[i];
            if (d == null || !d.isDirectory()) continue;
            String nm = d.getName();
            if (skipDirName(nm)) continue;
            count++;
            add(out, d.getAbsolutePath() + "/" + SUB);
            File[] sub = null;
            if (depth > 1) {
                try {
                    sub = d.listFiles();
                } catch (Throwable ignored) {
                }
            }
            if (sub != null) {
                int sc = 0;
                for (int k = 0; k < sub.length && sc < 12; k++) {
                    File g = sub[k];
                    if (g == null || !g.isDirectory()) continue;
                    String gn = g.getName();
                    if (skipDirName(gn)) continue;
                    sc++;
                    add(out, g.getAbsolutePath() + "/" + SUB);
                }
            }
        }
    }

    private static void addMounts(LinkedHashSet<String> out) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/mounts"));
            String line;
            int n = 0;
            while ((line = br.readLine()) != null && n++ < 300) {
                String[] p = line.split("\\s+");
                if (p.length < 3) continue;
                String mp = p[1];
                String type = p[2].toLowerCase(Locale.ROOT);
                boolean ext = type.equals("vfat") || type.equals("exfat") || type.equals("ntfs")
                        || type.equals("ntfs3") || type.equals("fuseblk") || type.equals("fuse")
                        || type.equals("sdcardfs") || type.equals("texfat") || type.equals("tntfs")
                        || type.equals("msdos") || type.equals("exfatfs");
                if (!ext) continue;
                if (mp.startsWith("/storage/emulated") || mp.equals("/") || mp.startsWith("/data")
                        || mp.startsWith("/system") || mp.startsWith("/cache") || mp.startsWith("/vendor")) {
                    continue;
                }
                add(out, mp + "/" + SUB);
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
