package io.github.ybshayu.ns.data;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 轻量 LRC 解析器：不依赖第三方库，兼容 UTF-8 / UTF-16 BOM / GBK(GB18030)，
 * 支持一行多个时间标签、[offset:]、[length:]、空行和同时间戳翻译行。
 */
public final class LyricParser {

    private static final int MAX_BYTES = 512 * 1024;

    private LyricParser() {
    }

    public static LyricDocument parseFile(File file) {
        if (file == null || !file.isFile() || file.length() <= 0) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                int keep = Math.min(n, MAX_BYTES - total);
                if (keep > 0) out.write(buf, 0, keep);
                total += keep;
                if (total >= MAX_BYTES) break;
            }
            return parse(out.toByteArray(), file.getAbsolutePath());
        } catch (Throwable ignored) {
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

    public static LyricDocument parse(byte[] data, String sourcePath) {
        if (data == null || data.length == 0) return null;
        Decoded decoded = decode(data);
        if (decoded == null || decoded.text == null) return null;
        String text = decoded.text;
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') text = text.substring(1);
        text = text.replace("\r\n", "\n").replace('\r', '\n');

        String title = "";
        String artist = "";
        String album = "";
        long lengthMs = 0;
        int offsetMs = 0;
        Map<Long, StringBuilder> timed = new TreeMap<Long, StringBuilder>();

        String[] rows = text.split("\n", -1);
        for (String row : rows) {
            String s = row == null ? "" : row.trim();
            if (s.length() == 0) continue;

            int pos = 0;
            List<Long> times = new ArrayList<Long>();
            boolean hasTag = false;
            while (pos < s.length() && s.charAt(pos) == '[') {
                int close = s.indexOf(']', pos + 1);
                if (close < 0) break;
                String tag = s.substring(pos + 1, close).trim();
                if (tag.length() == 0) break;
                hasTag = true;
                String key = metadataKey(tag);
                if (key != null) {
                    String value = tag.substring(tag.indexOf(':') + 1).trim();
                    if ("ti".equals(key)) title = value;
                    else if ("ar".equals(key)) artist = value;
                    else if ("al".equals(key)) album = value;
                    else if ("offset".equals(key)) offsetMs = parseInt(value, offsetMs);
                    else if ("length".equals(key)) lengthMs = parseLength(value);
                    pos = close + 1;
                    continue;
                }
                long t = parseTimeTag(tag);
                if (t < 0) break;
                times.add(Long.valueOf(t));
                pos = close + 1;
            }
            if (!hasTag || times.isEmpty()) continue;
            String body = s.substring(Math.min(pos, s.length())).trim();
            if (body.length() == 0 || isMetaLine(body)) continue;
            for (Long time : times) {
                StringBuilder sb = timed.get(time);
                if (sb == null) {
                    timed.put(time, new StringBuilder(body));
                } else if (!containsExactLine(sb, body)) {
                    // 同一时间戳常见于「原文 + 翻译」两行，合成一个显示行。
                    sb.append('\n').append(body);
                }
            }
        }

        if (timed.isEmpty()) return null;
        List<LyricDocument.Line> lines = new ArrayList<LyricDocument.Line>(timed.size());
        for (Map.Entry<Long, StringBuilder> e : timed.entrySet()) {
            lines.add(new LyricDocument.Line(e.getKey().longValue(), e.getValue().toString()));
        }
        return new LyricDocument(lines, title, artist, album, lengthMs, offsetMs,
                sourcePath, decoded.encoding);
    }

    /**
     * 过滤带时间戳但其实是制作信息/版权声明的行（本地 v2.9.17 能力融合）。
     * 部分 MP3 的 USLT 内嵌歌词把「作词/作曲/OP/SP/版权声明」也写成 [mm:ss.xx]，
     * 前奏期间会占满多行窗口，这里按明确前缀过滤，避免误伤正常歌词。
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

    /** 从 MP3 ID3 USLT 内嵌歌词（本地 LrcParser.Lyric）转成统一 LyricDocument。 */
    public static LyricDocument fromEmbedded(LrcParser.Lyric src, String sourcePath) {
        if (src == null || src.isEmpty()) return null;
        List<LyricDocument.Line> lines = new ArrayList<LyricDocument.Line>(src.size());
        for (int i = 0; i < src.size(); i++) {
            lines.add(new LyricDocument.Line(src.times[i], src.lines[i]));
        }
        // 内嵌歌词已在 LrcParser 里应用过 [offset:]，这里 fileOffsetMs 传 0 避免二次偏移。
        return new LyricDocument(lines, "", "", "", 0, 0, sourcePath, "ID3-USLT");
    }

    private static boolean containsExactLine(StringBuilder sb, String line) {
        int start = 0;
        int len = sb.length();
        while (start <= len) {
            int end = sb.indexOf("\n", start);
            if (end < 0) end = len;
            if (end - start == line.length()) {
                boolean same = true;
                for (int i = 0; i < line.length(); i++) {
                    if (sb.charAt(start + i) != line.charAt(i)) {
                        same = false;
                        break;
                    }
                }
                if (same) return true;
            }
            if (end == len) break;
            start = end + 1;
        }
        return false;
    }

    private static String metadataKey(String tag) {
        int colon = tag.indexOf(':');
        if (colon <= 0) return null;
        String key = tag.substring(0, colon).trim().toLowerCase(java.util.Locale.US);
        if ("ti".equals(key) || "ar".equals(key) || "al".equals(key)
                || "offset".equals(key) || "length".equals(key)) {
            return key;
        }
        return null;
    }

    private static int parseInt(String value, int def) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static long parseLength(String value) {
        String s = value == null ? "" : value.trim();
        if (s.indexOf(':') >= 0) {
            long t = parseTimeTag(s);
            if (t >= 0) return t;
        }
        try {
            long n = Long.parseLong(s);
            return n < 10000 ? n * 1000L : n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 解析 [mm:ss.xx] / [mm:ss.xxx] / [mm:ss:xx] / [hh:mm:ss.xx]。
     * 返回毫秒；格式不合法返回 -1。
     */
    static long parseTimeTag(String tag) {
        if (tag == null) return -1;
        String s = tag.trim().replace(',', '.');
        if (s.length() == 0) return -1;
        String[] parts = s.split(":");
        if (parts.length < 2 || parts.length > 3) return -1;
        try {
            long first = Long.parseLong(parts[0].trim());
            long hours = 0;
            long minutes;
            long seconds;
            String fraction = "";
            if (parts.length == 3) {
                long second = Long.parseLong(parts[1].trim());
                String third = parts[2].trim();
                int dot = third.indexOf('.');
                if (dot >= 0) {
                    // hh:mm:ss.xxx
                    hours = first;
                    minutes = second;
                    seconds = Long.parseLong(third.substring(0, dot).trim());
                    fraction = third.substring(dot + 1);
                } else if (third.length() >= 3) {
                    // hh:mm:ss
                    hours = first;
                    minutes = second;
                    seconds = Long.parseLong(third);
                } else {
                    // 少见的 mm:ss:xx（xx 为百分秒）
                    minutes = first;
                    seconds = second;
                    fraction = third;
                }
            } else {
                minutes = first;
                String secondPart = parts[1].trim();
                int dot = secondPart.indexOf('.');
                if (dot >= 0) {
                    seconds = Long.parseLong(secondPart.substring(0, dot).trim());
                    fraction = secondPart.substring(dot + 1).trim();
                } else {
                    seconds = Long.parseLong(secondPart);
                }
            }
            if (first < 0 || seconds < 0 || seconds >= 60 || minutes >= 1000) {
                return -1;
            }
            long ms = 0;
            if (fraction.length() > 0) {
                if (fraction.length() > 3) fraction = fraction.substring(0, 3);
                while (fraction.length() < 3) fraction += "0";
                ms = Long.parseLong(fraction);
            }
            return ((hours * 60L + minutes) * 60L + seconds) * 1000L + ms;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static final class Decoded {
        final String text;
        final String encoding;

        Decoded(String text, String encoding) {
            this.text = text;
            this.encoding = encoding;
        }
    }

    private static Decoded decode(byte[] data) {
        try {
            if (data.length >= 2) {
                int b0 = data[0] & 0xFF, b1 = data[1] & 0xFF;
                if (b0 == 0xFF && b1 == 0xFE) {
                    return new Decoded(new String(data, 2, data.length - 2, "UTF-16LE"), "UTF-16LE");
                }
                if (b0 == 0xFE && b1 == 0xFF) {
                    return new Decoded(new String(data, 2, data.length - 2, "UTF-16BE"), "UTF-16BE");
                }
            }
            if (data.length >= 3
                    && (data[0] & 0xFF) == 0xEF
                    && (data[1] & 0xFF) == 0xBB
                    && (data[2] & 0xFF) == 0xBF) {
                return new Decoded(new String(data, 3, data.length - 3, "UTF-8"), "UTF-8");
            }
            String utf8 = decodeStrict(data, "UTF-8");
            if (utf8 != null) return new Decoded(utf8, "UTF-8");
            String gb = decodeStrict(data, "GB18030");
            if (gb != null) return new Decoded(gb, "GB18030");
            return new Decoded(new String(data, "GB18030"), "GB18030");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String decodeStrict(byte[] data, String charsetName) {
        try {
            Charset cs = Charset.forName(charsetName);
            CharsetDecoder decoder = cs.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException e) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
