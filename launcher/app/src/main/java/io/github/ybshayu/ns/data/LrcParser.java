package io.github.ybshayu.ns.data;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v2.9.6：本地 LRC 歌词解析 + 与 USB 曲目信息的模糊匹配（纯 Java，无 Android 依赖，便于单测）。
 *
 * <p>支持：
 * <ul>
 *   <li>编码：UTF-8（含 BOM）/ UTF-16 LE·BE（BOM）/ GB18030（GBK 超集）自动识别；</li>
 *   <li>标签：一行多个时间戳 [mm:ss.xx][mm:ss.xxx][mm:ss]、[offset:±ms]（正值提前）、
 *       [ti:][ar:][al:][by:] 等元数据行自动忽略；</li>
 *   <li>匹配：网易云导出 U 盘常见命名「歌名 - 歌手.lrc」「歌手 - 歌名.lrc」「歌名.lrc」，
 *       按标题/歌手/去括号版本/子串逐级打分（{@link #matchScore}）。</li>
 * </ul>
 */
public final class LrcParser {

    private LrcParser() {
    }

    /** 解析结果：按时间升序的 (时间戳 ms, 歌词行)。 */
    public static final class Lyric {
        public final long[] times;
        public final String[] lines;

        Lyric(long[] times, String[] lines) {
            this.times = times;
            this.lines = lines;
        }

        public boolean isEmpty() {
            return times == null || times.length == 0;
        }

        public int size() {
            return times == null ? 0 : times.length;
        }

        /** 当前播放位置对应的行号；还没到第一句返回 -1。 */
        public int indexAt(long positionMs) {
            if (times == null || times.length == 0) return -1;
            int lo = 0, hi = times.length - 1, idx = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (times[mid] <= positionMs) {
                    idx = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return idx;
        }

        /** 给播放位置（毫秒），返回当前应显示的那一句；还没到第一句返回 ""。 */
        public String lineAt(long positionMs) {
            int idx = indexAt(positionMs);
            return idx < 0 ? "" : lines[idx];
        }

        /**
         * v2.9.7：以当前句为中心取前后 radius 行（返回长度 2*radius+1 的数组，
         * 下标 radius 是当前句；超出范围的位置填空串）。还没到第一句时把第 1 句放中间
         * （前奏期间先高亮第一句，避免中间空着）。
         */
        public String[] windowAt(long positionMs, int radius) {
            if (times == null || times.length == 0 || radius < 0) return null;
            int idx = indexAt(positionMs);
            if (idx < 0) idx = 0;
            String[] out = new String[radius * 2 + 1];
            for (int i = -radius; i <= radius; i++) {
                int j = idx + i;
                out[i + radius] = (j >= 0 && j < lines.length) ? lines[j] : "";
            }
            return out;
        }
    }

    private static final Pattern TS_TAG = Pattern.compile("^(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?$");
    private static final Pattern OFFSET_TAG = Pattern.compile(
            "\\[\\s*offset\\s*:\\s*([+-]?\\d+)\\s*\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRACKETS = Pattern.compile(
            "\\([^)]*\\)|（[^）]*）|\\[[^\\]]*\\]|【[^】]*】|\\{[^}]*\\}");

    private static final Lyric EMPTY = new Lyric(new long[0], new String[0]);

    /* ---------- 解码 ---------- */

    public static String decode(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        if (raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB
                && (raw[2] & 0xFF) == 0xBF) {
            return new String(raw, 3, raw.length - 3, Charset.forName("UTF-8"));
        }
        if (raw.length >= 2) {
            int b0 = raw[0] & 0xFF, b1 = raw[1] & 0xFF;
            if (b0 == 0xFF && b1 == 0xFE) {
                return new String(raw, 2, raw.length - 2, Charset.forName("UTF-16LE"));
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return new String(raw, 2, raw.length - 2, Charset.forName("UTF-16BE"));
            }
        }
        String s = strictDecode(raw, "UTF-8");
        if (s != null) return s;
        s = strictDecode(raw, "GB18030");
        if (s != null) return s;
        return new String(raw, Charset.forName("UTF-8"));
    }

    private static String strictDecode(byte[] raw, String cs) {
        try {
            CharsetDecoder dec = Charset.forName(cs).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(raw)).toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------- 解析 ---------- */

    public static Lyric parse(byte[] raw) {
        return parseText(decode(raw));
    }

    public static Lyric parseText(String text) {
        if (text == null || text.length() == 0) return EMPTY;
        long offset = 0L;
        Matcher om = OFFSET_TAG.matcher(text.length() > 4096 ? text.substring(0, 4096) : text);
        if (om.find()) {
            try {
                offset = Long.parseLong(om.group(1));
            } catch (Throwable ignored) {
            }
        }
        ArrayList<Long> ts = new ArrayList<Long>();
        ArrayList<String> ls = new ArrayList<String>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            int nl = text.indexOf('\n', i);
            if (nl < 0) nl = n;
            int end = nl;
            if (end > i && text.charAt(end - 1) == '\r') end--;
            parseLine(text, i, end, offset, ts, ls);
            i = nl + 1;
        }
        int m = ts.size();
        if (m == 0) return EMPTY;

        /* 按时间插入排序（歌词一般几十~几百句，一次/首歌足够）；同步去重 (time,line)。 */
        long[] ta = new long[m];
        String[] la = new String[m];
        int cnt = 0;
        for (int k = 0; k < m; k++) {
            long t = ts.get(k).longValue();
            String s = ls.get(k);
            int j = cnt - 1;
            while (j >= 0 && (ta[j] > t || (ta[j] == t && la[j].equals(s)))) j--;
            if (j < cnt - 1 && ta[j + 1] == t && la[j + 1].equals(s)) continue;   // 完全重复
            int pos = j + 1;
            for (int q = cnt; q > pos; q--) {
                ta[q] = ta[q - 1];
                la[q] = la[q - 1];
            }
            ta[pos] = t;
            la[pos] = s;
            cnt++;
        }
        if (cnt < m) {
            long[] t2 = new long[cnt];
            String[] l2 = new String[cnt];
            System.arraycopy(ta, 0, t2, 0, cnt);
            System.arraycopy(la, 0, l2, 0, cnt);
            ta = t2;
            la = l2;
        }
        return new Lyric(ta, la);
    }

    /**
     * v2.9.17：过滤"带时间戳但其实是制作信息"的行。
     * 部分 MP3 的 USLT 内嵌歌词把 作词/作曲/OP/SP/版权声明 也写成 [mm:ss.xx]，
     * 前奏期间会占满 5 行窗口，这里按明确前缀过滤，避免误伤正常歌词。
     */
    private static boolean isMetaLine(String line) {
        if (line.contains("未经版权许可") || line.contains("不得翻唱")
                || line.contains("版权所有") || line.contains("未经许可")) return true;
        String[] prefixes = {"作词", "作曲", "编曲", "混音", "制作人", "策划", "策划推广",
                "OP", "SP", "出品", "监制", "录音", "母带", "和声", "吉他", " bass", "贝斯",
                "鼓", "词", "曲", "Lyrics", "Composer", "Producer", "Arranger"};
        for (int i = 0; i < prefixes.length; i++) {
            String p = prefixes[i];
            if (line.length() > p.length() && line.regionMatches(true, 0, p, 0, p.length())) {
                char next = line.charAt(p.length());
                if (next == ':' || next == '：') return true;
            }
        }
        return false;
    }

    private static void parseLine(String text, int from, int to, long offset,
                                  ArrayList<Long> ts, ArrayList<String> ls) {
        int i = from;
        while (i < to && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        if (i >= to || text.charAt(i) != '[') return;
        ArrayList<Long> stamps = null;
        int cursor = i;
        while (cursor < to && text.charAt(cursor) == '[') {
            int close = text.indexOf(']', cursor);
            if (close < 0 || close >= to) break;
            String tag = text.substring(cursor + 1, close).trim();
            Matcher tm = TS_TAG.matcher(tag);
            if (!tm.matches()) break;   // [ar:...] / [ti:...] / 其它非时间标签 → 结束
            long ms;
            try {
                long mm = Long.parseLong(tm.group(1));
                long ss = Long.parseLong(tm.group(2));
                String frac = tm.group(3);
                long f = 0;
                if (frac != null) {
                    long v = Long.parseLong(frac);
                    if (frac.length() == 1) f = v * 100;
                    else if (frac.length() == 2) f = v * 10;
                    else f = v;
                }
                ms = mm * 60000L + ss * 1000L + f;
            } catch (Throwable t) {
                break;
            }
            if (stamps == null) stamps = new ArrayList<Long>(2);
            stamps.add(Long.valueOf(ms));
            cursor = close + 1;
        }
        if (stamps == null) return;
        String line = text.substring(cursor, to).trim();
        if (line.length() == 0 || isMetaLine(line)) return;
        for (int k = 0; k < stamps.size(); k++) {
            long t = stamps.get(k).longValue() - offset;   // LRC 规范：正 offset 让歌词提前
            if (t < 0) t = 0;
            ts.add(Long.valueOf(t));
            ls.add(line);
        }
    }

    /* ---------- 曲名/文件名匹配 ---------- */

    /** 归一化：小写、全角转半角、压缩空白、括号前空格清理。 */
    public static String normalize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        String src = s.toLowerCase(Locale.ROOT).trim();
        boolean lastSpace = false;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == 0x3000 || c == ' ' || c == '\t' || c == 0xA0) {
                if (!lastSpace && sb.length() > 0) sb.append(' ');
                lastSpace = true;
                continue;
            }
            lastSpace = false;
            if (c == '（') c = '(';
            else if (c == '）') c = ')';
            else if (c == '【') c = '[';
            else if (c == '】') c = ']';
            else if (c == '，') c = ',';
            else if (c == '：') c = ':';
            else if (c == '！') c = '!';
            else if (c == '？') c = '?';
            else if (c == '－' || c == '—' || c == '–' || c == '_') c = '-';
            sb.append(c);
        }
        String r = sb.toString().trim();
        // "《》" 等在匹配时保留；去掉 "-" 两侧多余空白，统一成 " - "
        r = r.replaceAll("\\s*-\\s*", " - ");
        return r;
    }

    /** 去掉括号内容：「明天,你好(电视剧《…》插曲)」→「明天,你好」。 */
    public static String stripBracket(String norm) {
        if (norm == null) return "";
        String r = BRACKETS.matcher(norm).replaceAll(" ");
        r = r.replaceAll("\\s+", " ").trim();
        return r;
    }

    private static String[] splitParts(String norm) {
        if (norm == null || norm.length() == 0) return new String[0];
        String[] raw = norm.split(" - ");
        ArrayList<String> out = new ArrayList<String>(raw.length);
        for (String p : raw) {
            String q = p.trim();
            if (q.length() > 0) out.add(q);
        }
        return out.toArray(new String[out.size()]);
    }

    /**
     * 给 LRC 文件名（去扩展名）和当前曲目信息打分。阈值：&gt;=60 认为是同一首。
     * 100 文件名==曲名；95 「曲名 - 歌手」/「歌手 - 曲名」；90 分段里曲名+歌手都对上；
     * 64 分段里只有曲名对上；80 去掉括号后对上且歌手一致；61 去括号对上（歌手未知）；
     * 58 去括号对上但歌手不一致（不采信，避免把 Live 版配给录音室版）。
     */
    public static int matchScore(String stem, String title, String artist) {
        if (stem == null || title == null) return 0;
        String s = normalize(stem);
        String t = normalize(title);
        String a = normalize(artist);
        if (s.length() == 0 || t.length() == 0) return 0;
        if (s.equals(t)) return 100;
        String[] sp = splitParts(s);
        String[] tp = splitParts(t);

        if (a.length() > 0) {
            if (s.equals(t + " - " + a) || s.equals(a + " - " + t)) return 95;
        } else if (tp.length == 2 && sp.length == 2) {
            // 曲名本身带「A - B」，文件名是「B - A」或同两段
            if ((tp[0].equals(sp[0]) && tp[1].equals(sp[1]))
                    || (tp[0].equals(sp[1]) && tp[1].equals(sp[0]))) return 90;
        }

        boolean titleInPart = false, artistInPart = false;
        for (int i = 0; i < sp.length; i++) {
            if (sp[i].equals(t)) titleInPart = true;
            if (a.length() > 0 && sp[i].equals(a)) artistInPart = true;
        }
        if (titleInPart) {
            if (a.length() == 0) return 86;
            if (artistInPart) return 90;
            return 64;
        }

        String tb = stripBracket(t);
        if (tb.length() >= 2) {
            for (int i = 0; i < sp.length; i++) {
                String pb = stripBracket(sp[i]);
                if (pb.length() > 0 && pb.equals(tb)) {
                    if (a.length() == 0) return 61;
                    return artistInPart ? 80 : 58;
                }
            }
            if (tb.length() >= 3 && s.contains(tb) && artistInPart) return 70;
        }
        if (artistInPart && tb.length() >= 2) return 60;
        return 0;
    }
}
