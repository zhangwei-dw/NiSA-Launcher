package io.github.ybshayu.ns.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一份已解析的 LRC。实例在后台线程构造，之后只读，可以安全地交给主线程显示。
 */
public final class LyricDocument {

    public static final class Line {
        public final long timeMs;
        public final String text;

        Line(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text == null ? "" : text;
        }
    }

    public final List<Line> lines;
    public final String title;
    public final String artist;
    public final String album;
    public final long lengthMs;
    /**
     * LRC 文件头里的 [offset:xxx]。按 LRC 规范正值表示歌词提前显示
     * （与本地 LrcParser 一致：查找时把播放位置加上它，等效于把歌词时间戳减去它）。
     */
    public final int fileOffsetMs;
    public final String sourcePath;
    public final String encoding;

    LyricDocument(List<Line> lines, String title, String artist, String album,
                  long lengthMs, int fileOffsetMs, String sourcePath, String encoding) {
        List<Line> copy = lines == null ? new ArrayList<Line>() : new ArrayList<Line>(lines);
        this.lines = Collections.unmodifiableList(copy);
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.album = album == null ? "" : album;
        this.lengthMs = lengthMs;
        this.fileOffsetMs = fileOffsetMs;
        this.sourcePath = sourcePath == null ? "" : sourcePath;
        this.encoding = encoding == null ? "" : encoding;
    }

    public boolean hasLines() {
        return !lines.isEmpty();
    }

    public int lineCount() {
        return lines.size();
    }

    public String textAt(int index) {
        if (index < 0 || index >= lines.size()) return "";
        return lines.get(index).text;
    }

    public long timeAt(int index) {
        if (index < 0 || index >= lines.size()) return -1;
        return lines.get(index).timeMs;
    }

    /**
     * 当前播放位置对应的歌词行。
     *
     * @param positionMs 播放器真实位置
     * @param userOffsetMs 用户调整量，正数 = 歌词提前显示
     * @return 最后一条时间 <= 查找位置的行；第一句之前返回 -1
     */
    public int indexAt(long positionMs, int userOffsetMs) {
        if (lines.isEmpty()) return -1;
        long lookup = positionMs + userOffsetMs + fileOffsetMs;
        int low = 0;
        int high = lines.size() - 1;
        int answer = -1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (lines.get(mid).timeMs <= lookup) {
                answer = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return answer;
    }

    public String currentText(long positionMs, int userOffsetMs) {
        return textAt(indexAt(positionMs, userOffsetMs));
    }

    /**
     * 以当前句为中心取前后 radius 行（长度 2*radius+1，下标 radius 为当前句，
     * 越界填空串）。前奏期间把第一句放中间，供极简卡 LyricRollView 做 5 行滚动显示。
     */
    public String[] windowAt(int index, int radius) {
        if (lines.isEmpty() || radius < 0) return null;
        int center = index < 0 ? 0 : index;
        String[] out = new String[radius * 2 + 1];
        for (int i = -radius; i <= radius; i++) {
            int j = center + i;
            out[i + radius] = (j >= 0 && j < lines.size()) ? lines.get(j).text : "";
        }
        return out;
    }
}
