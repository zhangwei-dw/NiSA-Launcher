package io.github.ybshayu.ns.data;

import android.content.Context;
import android.os.Environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * U 盘 LRC 索引与匹配。所有磁盘 I/O 都应在后台线程调用，主线程只拿最终 Result。
 *
 * <p>匹配优先级：
 * <ol>
 *   <li>用户手动绑定的歌词文件；</li>
 *   <li>文件名（去扩展名）与歌名/歌手匹配；</li>
 *   <li>LRC 内 [ti:]/[ar:]/[al:]/[length:] 元数据匹配。</li>
 * </ol>
 * 没有当前 USB 音频文件路径，所以「同目录同名」通过同名 LRC 的基线匹配覆盖。
 */
public final class LyricRepository {

    public static final class Result {
        public final LyricDocument document;
        public final String path;
        public final boolean manual;
        public final String status;

        Result(LyricDocument document, String path, boolean manual, String status) {
            this.document = document;
            this.path = path == null ? "" : path;
            this.manual = manual;
            this.status = status == null ? "" : status;
        }
    }

    private static final class IndexEntry {
        final File file;
        final String stemNorm;
        final String nameLower;

        IndexEntry(File file) {
            this.file = file;
            this.stemNorm = normalize(stem(file.getName()));
            this.nameLower = file.getName().toLowerCase(Locale.US);
        }
    }

    private static final class CacheEntry {
        final long modified;
        final long length;
        final LyricDocument document;

        CacheEntry(long modified, long length, LyricDocument document) {
            this.modified = modified;
            this.length = length;
            this.document = document;
        }
    }

    private static final int MAX_DEPTH = 5;
    private static final int MAX_VISITED = 12000;
    private static final int MAX_LRC = 1500;
    private static final int MAX_META_READ = 180;
    private static final long INDEX_TTL_MS = 30000L;
    private static final int MATCH_THRESHOLD = 80;

    private final Context context;
    private final Prefs prefs;
    private final ArrayList<IndexEntry> index = new ArrayList<IndexEntry>();
    private final LinkedHashMap<String, CacheEntry> cache =
            new LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > 12;
                }
            };
    private long indexBuiltAt;

    public LyricRepository(Context context, Prefs prefs) {
        this.context = context.getApplicationContext();
        this.prefs = prefs;
    }

    public static String trackKey(String title, String artist, String album) {
        String raw = normalize(title) + "|" + normalize(artist) + "|" + normalize(album);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(raw.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    public synchronized Result load(String trackKey, String title, String artist,
                                    String album, long durationMs) {
        String manualPath = prefs.getUsbLyricManual(trackKey);
        if (manualPath.length() > 0) {
            File manual = new File(manualPath);
            LyricDocument doc = parseCached(manual);
            if (doc != null) {
                return new Result(doc, manual.getAbsolutePath(), true, "手动歌词");
            }
        }

        String titleNorm = normalize(title);
        String artistNorm = normalize(artist);
        String albumNorm = normalize(album);
        if (titleNorm.length() == 0) {
            return new Result(null, "", false, "没有可匹配的歌名");
        }

        ensureIndex();
        if (index.isEmpty()) {
            return new Result(null, "", false, "U 盘中没有找到 .lrc 文件");
        }

        ArrayList<IndexEntry> filenameCandidates = new ArrayList<IndexEntry>();
        for (IndexEntry entry : index) {
            int score = filenameScore(entry, titleNorm, artistNorm);
            if (score >= 60) filenameCandidates.add(entry);
        }

        IndexEntry best = null;
        LyricDocument bestDoc = null;
        int bestScore = -1;
        Set<String> parsed = new HashSet<String>();

        if (!filenameCandidates.isEmpty()) {
            Collections.sort(filenameCandidates, new Comparator<IndexEntry>() {
                public int compare(IndexEntry a, IndexEntry b) {
                    return a.nameLower.compareTo(b.nameLower);
                }
            });
            for (IndexEntry entry : filenameCandidates) {
                parsed.add(entry.file.getAbsolutePath());
                LyricDocument doc = parseCached(entry.file);
                if (doc == null) continue;
                int score = filenameScore(entry, titleNorm, artistNorm)
                        + metadataScore(doc, titleNorm, artistNorm, albumNorm, durationMs);
                if (score > bestScore) {
                    bestScore = score;
                    best = entry;
                    bestDoc = doc;
                }
            }
        }

        // 文件名不匹配时再读 LRC 头；很多 U 盘用 01.lrc / 02.lrc 命名。
        if (bestScore < MATCH_THRESHOLD) {
            int read = 0;
            for (IndexEntry entry : index) {
                if (parsed.contains(entry.file.getAbsolutePath())) continue;
                if (read++ >= MAX_META_READ) break;
                LyricDocument doc = parseCached(entry.file);
                if (doc == null) continue;
                int score = filenameScore(entry, titleNorm, artistNorm)
                        + metadataScore(doc, titleNorm, artistNorm, albumNorm, durationMs);
                if (score > bestScore) {
                    bestScore = score;
                    best = entry;
                    bestDoc = doc;
                }
            }
        }

        if (bestDoc != null && bestScore >= MATCH_THRESHOLD) {
            return new Result(bestDoc, best.file.getAbsolutePath(), false, "自动匹配");
        }

        // 本地特有兜底：无同名 .lrc 时读匹配 MP3 内嵌的 ID3 USLT 歌词。
        LrcParser.Lyric embedded = UsbCover.lyricsFor(title, artist);
        if (embedded != null && !embedded.isEmpty()) {
            String mp3 = UsbCover.debugPathFor(title, artist);
            LyricDocument doc = LyricParser.fromEmbedded(embedded, mp3);
            if (doc != null) {
                return new Result(doc, mp3, false, "MP3 内嵌 USLT");
            }
        }
        return new Result(null, "", false,
                manualPath.length() > 0 ? "手动歌词不可用，未自动匹配" : "未找到匹配歌词");
    }

    /** 供手动选择浮层使用：返回当前可见的 .lrc 路径（按文件名排序）。 */
    public synchronized ArrayList<String> listLyrics() {
        return listLyrics("", "");
    }

    /**
     * 手动选择列表：与当前歌名/歌手相近的 .lrc 排在最前面，其余按文件名排序。
     * 这样即使 U 盘里有几百个歌词文件，当前歌曲的候选也一眼就能看到。
     */
    public synchronized ArrayList<String> listLyrics(String title, String artist) {
        ensureIndex();
        final String titleNorm = normalize(title);
        final String artistNorm = normalize(artist);
        ArrayList<String> out = new ArrayList<String>();
        ArrayList<IndexEntry> sorted = new ArrayList<IndexEntry>(index);
        Collections.sort(sorted, new Comparator<IndexEntry>() {
            public int compare(IndexEntry a, IndexEntry b) {
                int scoreA = filenameScore(a, titleNorm, artistNorm);
                int scoreB = filenameScore(b, titleNorm, artistNorm);
                if (scoreA != scoreB) return scoreB - scoreA;
                return a.nameLower.compareTo(b.nameLower);
            }
        });
        for (IndexEntry entry : sorted) {
            if (out.size() >= 240) break;
            out.add(entry.file.getAbsolutePath());
        }
        return out;
    }

    public synchronized void invalidateIndex() {
        index.clear();
        indexBuiltAt = 0;
        cache.clear();
    }

    private void ensureIndex() {
        long now = System.currentTimeMillis();
        if (!index.isEmpty() && now - indexBuiltAt < INDEX_TTL_MS) return;
        index.clear();
        Set<String> seenDirs = new HashSet<String>();
        Set<String> seenFiles = new HashSet<String>();
        int[] visited = {0};
        ArrayList<File> roots = scanRoots();
        for (File root : roots) {
            if (visited[0] >= MAX_VISITED || index.size() >= MAX_LRC) break;
            walk(root, 0, seenDirs, seenFiles, visited);
        }
        indexBuiltAt = now;
    }

    private ArrayList<File> scanRoots() {
        ArrayList<File> roots = new ArrayList<File>();
        addRoot(roots, Environment.getExternalStorageDirectory());
        try {
            addRoot(roots, context.getExternalFilesDir(null));
        } catch (Throwable ignored) {
        }
        String[] known = {"/storage/udisk", "/storage/usbdisk", "/storage/usb_disk",
                "/storage/usb0", "/storage/usbhost", "/mnt/usb", "/mnt/usbdisk",
                "/mnt/udisk", "/mnt/usb_storage", "/mnt/media_rw",
                "/storage/sdcard1", "/mnt/extsd", "/mnt/external_sd", "/mnt/sdcard1"};
        for (String path : known) addRoot(roots, new File(path));

        String[] parents = {"/storage", "/mnt"};
        for (String parent : parents) {
            File dir = new File(parent);
            File[] children = dir.listFiles();
            if (children == null) continue;
            for (File child : children) {
                if (!child.isDirectory()) continue;
                String name = child.getName().toLowerCase(Locale.US);
                if (name.contains("emulated") || name.equals("self")
                        || name.equals("asec") || name.equals("obb")
                        || name.equals("shell") || name.equals("runtime")
                        || name.equals("sdcard") || name.equals("sdcard0")) {
                    continue;
                }
                addRoot(roots, child);
            }
        }
        /* 本地特有目录发现：/proc/mounts 外置卷 + SECONDARY_STORAGE + 厂商路径，
         * 覆盖车机上非常规挂载点的 CloudMusic 目录。 */
        ArrayList<String> localDirs = candidateDirs();
        for (int i = 0; i < localDirs.size(); i++) {
            String p = localDirs.get(i);
            if (p.length() > 0 && p.charAt(0) == '/') addRoot(roots, new File(p));
        }
        return roots;
    }

    /* ---------- 本地 U 盘目录发现（从 UsbLrc 迁入，供 UsbCover 复用） ---------- */

    private static final String SUB = "CloudMusic";

    static ArrayList<String> candidateDirs() {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        String prop = System.getProperty("usb.lrc.dir");
        if (prop != null && prop.trim().length() > 0) add(out, prop.trim());
        add(out, "/sdcard/" + SUB);
        add(out, "/storage/emulated/0/" + SUB);
        add(out, "/storage/self/primary/" + SUB);
        String sec = System.getenv("SECONDARY_STORAGE");
        if (sec != null && sec.length() > 0) {
            String[] parts = sec.split(File.pathSeparator);
            for (int i = 0; i < parts.length; i++) {
                if (parts[i] != null && parts[i].trim().length() > 0) {
                    add(out, parts[i].trim() + "/" + SUB);
                }
            }
        }
        scanRoot(out, new File("/storage"), 1, 0);
        scanRoot(out, new File("/mnt"), 2, 0);
        String[] fixed = {"/mnt/extsd", "/mnt/usb", "/mnt/udisk", "/mnt/usbhost",
                "/mnt/usb_storage", "/udisk", "/usb", "/usbdisk", "/extsd"};
        for (int i = 0; i < fixed.length; i++) add(out, fixed[i] + "/" + SUB);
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
            if (skipDirName(d.getName())) continue;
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
                    if (g == null || !g.isDirectory() || skipDirName(g.getName())) continue;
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

    private static void addRoot(ArrayList<File> roots, File dir) {
        if (dir == null || !dir.isDirectory()) return;
        String path;
        try {
            path = dir.getCanonicalPath();
        } catch (Throwable ignored) {
            path = dir.getAbsolutePath();
        }
        for (File existing : roots) {
            String ep;
            try {
                ep = existing.getCanonicalPath();
            } catch (Throwable ignored) {
                ep = existing.getAbsolutePath();
            }
            if (ep.equals(path)) return;
        }
        roots.add(dir);
    }

    private void walk(File dir, int depth, Set<String> seenDirs, Set<String> seenFiles,
                      int[] visited) {
        if (dir == null || !dir.isDirectory() || depth > MAX_DEPTH
                || visited[0] >= MAX_VISITED || index.size() >= MAX_LRC) return;
        String dirPath;
        try {
            dirPath = dir.getCanonicalPath();
        } catch (Throwable ignored) {
            dirPath = dir.getAbsolutePath();
        }
        if (!seenDirs.add(dirPath)) return;
        visited[0]++;

        File[] children;
        try {
            children = dir.listFiles();
        } catch (Throwable ignored) {
            return;
        }
        if (children == null) return;
        for (File child : children) {
            if (visited[0] >= MAX_VISITED || index.size() >= MAX_LRC) break;
            String name = child.getName();
            if (name.length() == 0 || name.charAt(0) == '.') continue;
            if (child.isDirectory()) {
                String lower = name.toLowerCase(Locale.US);
                if ("android".equals(lower) || "lost.dir".equals(lower)
                        || "system volume information".equals(lower)
                        || "nisalog".equals(lower) || "dcim".equals(lower)
                        || "pictures".equals(lower) || "thumbnails".equals(lower)) {
                    continue;
                }
                walk(child, depth + 1, seenDirs, seenFiles, visited);
            } else if (child.isFile() && name.toLowerCase(Locale.US).endsWith(".lrc")) {
                visited[0]++;
                if (child.length() <= 0 || child.length() > 1024 * 1024) continue;
                String path;
                try {
                    path = child.getCanonicalPath();
                } catch (Throwable ignored) {
                    path = child.getAbsolutePath();
                }
                if (!seenFiles.add(path)) continue;
                index.add(new IndexEntry(child));
            }
        }
    }

    private LyricDocument parseCached(File file) {
        if (file == null || !file.isFile()) return null;
        String path = file.getAbsolutePath();
        long modified = file.lastModified();
        long length = file.length();
        CacheEntry cached = cache.get(path);
        if (cached != null && cached.modified == modified && cached.length == length) {
            return cached.document;
        }
        LyricDocument doc = LyricParser.parseFile(file);
        cache.put(path, new CacheEntry(modified, length, doc));
        return doc;
    }

    private static int filenameScore(IndexEntry entry, String titleNorm, String artistNorm) {
        if (entry.stemNorm.length() == 0 || titleNorm.length() == 0) return 0;
        int score = 0;
        if (entry.stemNorm.equals(titleNorm)) {
            score += 100;
        } else if (entry.stemNorm.contains(titleNorm)) {
            score += 78;
        } else if (titleNorm.contains(entry.stemNorm) && entry.stemNorm.length() >= 3) {
            score += 58;
        }
        if (score > 0 && artistNorm.length() > 0 && entry.stemNorm.contains(artistNorm)) {
            score += 16;
        }
        return score;
    }

    private static int metadataScore(LyricDocument doc, String titleNorm, String artistNorm,
                                     String albumNorm, long durationMs) {
        if (doc == null) return 0;
        int score = 0;
        String t = normalize(doc.title);
        String a = normalize(doc.artist);
        String al = normalize(doc.album);
        if (t.length() > 0 && titleNorm.length() > 0) {
            if (t.equals(titleNorm)) score += 125;
            else if (t.contains(titleNorm) || titleNorm.contains(t)) score += 82;
        }
        if (a.length() > 0 && artistNorm.length() > 0) {
            if (a.equals(artistNorm)) score += 32;
            else if (a.contains(artistNorm) || artistNorm.contains(a)) score += 14;
        }
        if (al.length() > 0 && albumNorm.length() > 0) {
            if (al.equals(albumNorm)) score += 10;
        }
        if (doc.lengthMs > 0 && durationMs > 0) {
            long delta = Math.abs(doc.lengthMs - durationMs);
            if (delta <= 2000) score += 24;
            else if (delta <= 5000) score += 10;
            else if (delta > 30000) score -= 20;
        }
        return score;
    }

    static String normalize(String value) {
        if (value == null) return "";
        String s;
        try {
            s = Normalizer.normalize(value, Normalizer.Form.NFKC);
        } catch (Throwable ignored) {
            s = value;
        }
        s = s.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) out.append(c);
        }
        return out.toString();
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
