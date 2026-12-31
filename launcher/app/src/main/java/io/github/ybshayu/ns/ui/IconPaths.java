package io.github.ybshayu.ns.ui;

/**
 * 图标系统（UI设计规范 §6：24×24 网格线条图标）。
 *
 * 圆与圆角矩形用 {@link #circle}/{@link #rrect} 现场生成 SVG path data，
 * 避免手写圆弧参数出错；PathParser 支持 M/L/H/V/C/A/Z。
 */
public final class IconPaths {

    private IconPaths() {
    }

    public static final float VB = 24f;      // 图标设计网格
    public static final float STROKE = 1.7f; // 默认线宽

    /* ---------- 生成器 ---------- */

    /** 整圆（两段半圆弧）。 */
    public static String circle(float cx, float cy, float r) {
        return "M" + (cx - r) + " " + cy
                + "a" + r + " " + r + " 0 1 0 " + (2 * r) + " 0"
                + "a" + r + " " + r + " 0 1 0 " + (-2 * r) + " 0Z";
    }

    /** 圆角矩形。 */
    public static String rrect(float x, float y, float w, float h, float r) {
        float x1 = x + w, y1 = y + h;
        return "M" + (x + r) + " " + y
                + "h" + (w - 2 * r)
                + "a" + r + " " + r + " 0 0 1 " + r + " " + r
                + "v" + (h - 2 * r)
                + "a" + r + " " + r + " 0 0 1 " + (-r) + " " + r
                + "h" + (-(w - 2 * r))
                + "a" + r + " " + r + " 0 0 1 " + (-r) + " " + (-r)
                + "v" + (-(h - 2 * r))
                + "a" + r + " " + r + " 0 0 1 " + r + " " + (-r) + "Z";
    }

    /* ---------- 规范 §6 的 20 个图标 ---------- */

    public static final String NAV = "M21 3 10.5 13.5M21 3l-6.8 18-3.7-8.3L2.2 8.8Z";
    public static final String NOTE = circle(7.5f, 17.5f, 2.8f) + "M10.3 17.5V6l9-2.5V15" + circle(16.5f, 15f, 2.8f);
    public static final String MIC = "M9 3a3 3 0 0 1 6 0v8a3 3 0 0 1-6 0zM5 11a7 7 0 0 0 14 0M12 18v3";
    public static final String CAR = "M4 16v-3.5L6 7a2 2 0 0 1 1.9-1.4h8.2A2 2 0 0 1 18 7l2 5.5V16M4 12.5h16"
            + circle(8f, 16.5f, 1.8f) + circle(16f, 16.5f, 1.8f) + "M9.8 16.5h4.4";
    public static final String RADIO = circle(12f, 12f, 2f)
            + "M7.5 7.5a6.4 6.4 0 0 0 0 9M16.5 7.5a6.4 6.4 0 0 1 0 9M4.6 4.6a10.5 10.5 0 0 0 0 14.8M19.4 4.6a10.5 10.5 0 0 1 0 14.8";
    public static final String BT = "M7 8l10 8-5 4V4l5 4L7 16";
    public static final String USB = "M12 3v14M12 3L9 6M12 3l3 3" + circle(12f, 19f, 2.2f) + "M7 8l-3 1M17 8l3 1";
    public static final String SHIELD = "M12 3l7 2.8v5.4c0 4.8-3.4 7.9-7 9.3-3.6-1.4-7-4.5-7-9.3V5.8Z"
            + "M9.5 11.5l2 2 3.5-4";
    public static final String TOWER = "M12 13v8M8 21h8M12 13l-4-7M12 13l4-7" + circle(12f, 4f, 1.4f)
            + "M7.5 7.5a6.4 6.4 0 0 0 0 5M16.5 7.5a6.4 6.4 0 0 1 0 5";
    public static final String SUNCLOUD = circle(8f, 8f, 3.4f)
            + "M8 1.5v1.8M1.5 8h1.8M3.6 3.6l1.3 1.3M12.4 3.6l-1.3 1.3"
            + "M8 20a4.5 4.5 0 0 1-.9-8.9 6 6 0 0 1 11.6 1.6A4 4 0 0 1 17.5 20Z";
    public static final String POD = rrect(7f, 2.5f, 10f, 19f, 2.5f) + circle(12f, 15.5f, 2.6f)
            + "M12 13.4v-1M10.5 14.5l-.8-.8M13.5 14.5l.8-.8";
    public static final String SNOW = "M12 2v20M4 6l16 12M20 6L4 18M12 6l-2-2m2 2l2-2M12 18l-2 2m2-2l2 2";
    public static final String GEAR = circle(12f, 12f, 3.2f)
            + "M12 2.8v2.6M12 18.6v2.6M2.8 12h2.6M18.6 12h2.6M5.5 5.5l1.8 1.8M16.7 16.7l1.8 1.8M18.5 5.5l-1.8 1.8M7.3 16.7l-1.8 1.8";
    public static final String PULSE = "M3 12h4l2.5-6 4 12 2.5-6H21";
    public static final String FOLDER = "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z";
    public static final String ROAD = "M7 3L4 21M17 3l3 18M12 4v3M12 11v3M12 18v3";
    public static final String SLIDERS = "M5 4v6M5 14v6M12 4v2M12 10v10M19 4v10M19 18v2"
            + circle(5f, 12f, 2f) + circle(12f, 8f, 2f) + circle(19f, 16f, 2f);
    public static final String HOUSE = "M4.5 11 12 4l7.5 7M6.5 9.8V20h11V9.8";
    public static final String CASE = rrect(4f, 8f, 16f, 11f, 2.5f)
            + "M9 8V6.5A1.5 1.5 0 0 1 10.5 5h3A1.5 1.5 0 0 1 15 6.5V8M4 13h16";
    public static final String SEARCH = circle(11f, 11f, 6.5f) + "M16 16l4.5 4.5";

    /* ---------- 顶栏 / Dock 补充图标 ---------- */

    public static final String WIFI = "M4.5 11a11 11 0 0 1 15 0M7.5 14.5a6.5 6.5 0 0 1 9 0" + circle(12f, 18f, 1.3f);
    /** 热点（v1.7.7：信息页状态栏三个开关之一）。 */
    public static final String HOTSPOT = circle(12f, 13f, 2.2f)
            + "M6.4 7.4a7.6 7.6 0 0 0 0 11.2M17.6 7.4a7.6 7.6 0 0 1 0 11.2"
            + "M3.4 4.4a11.8 11.8 0 0 0 0 17.2M20.6 4.4a11.8 11.8 0 0 1 0 17.2";
    public static final String VOL = "M4 10v4h3.5L12 18V6l-4.5 4Z" + "M15.5 9.5a4 4 0 0 1 0 5";
    public static final String GRID = rrect(4f, 4f, 7f, 7f, 1.8f) + rrect(13f, 4f, 7f, 7f, 1.8f)
            + rrect(4f, 13f, 7f, 7f, 1.8f) + rrect(13f, 13f, 7f, 7f, 1.8f);
    public static final String PLAY = "M8 5.5v13l11-6.5Z";
    public static final String PAUSE = "M9 5.5v13M15 5.5v13";
    public static final String PREV = "M6 5.5v13M18 5.5v13L9.5 12Z";
    public static final String NEXT = "M18 5.5v13M6 5.5v13l8.5-6.5Z";
    public static final String MOON = "M20 13.2A8 8 0 1 1 10.8 4 6.6 6.6 0 0 0 20 13.2Z";
    public static final String UP = "M12 19V5M5 12l7-7 7 7";
    public static final String IMG = rrect(3f, 5f, 18f, 14f, 2f) + circle(9f, 10f, 1.6f)
            + "M3 17l5-4 4 3 4-4 5 5";
    public static final String PHONE = "M5 4h4l2 5-2.5 1.5a12 12 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2Z";
    /** 关闭（cj 信息条退出按钮用）。 */
    public static final String CLOSE = "M6 6l12 12M18 6L6 18";
    /** 公司楼（极简导航卡快捷行用）。 */
    public static final String OFFICE = rrect(5f, 3.5f, 8f, 17f, 1.5f)
            + "M13 10h6v10.5H13M8 7.5h2M8 11h2M8 14.5h2M15.5 13.5h1M15.5 16.5h1";
    /** 学士帽（v1.1.5：第三个快捷入口「学校」用）。 */
    public static final String SCHOOL = "M2.5 9.5 12 5l9.5 4.5L12 14Z"
            + "M6.5 11.8V16c0 1.6 2.5 2.8 5.5 2.8s5.5-1.2 5.5-2.8v-4.2M21.5 9.5V15";
    /** 导航纸飞机（极简导航卡快捷行用，与其它页导航语义同源）。 */
    public static final String NAVI = "M21 3L3.6 10.3l6.2 2.6L12.4 19Z M9.8 12.9 21 3";

    /* ---------- v2.4.8：顶栏实心图标 ----------
     * 房子/四格/齿轮全部填充，只有相框保持描边（相框内部有山形细节，实心会糊）。
     * 原来的 1.7 线条描边在同样外框尺寸下白色像素少一半，因此量出来一样大、
     * 看着却"小一圈"。
     * 三个 fill 版本只给顶栏用，Dock/出行卡里的「回家」仍用描边版 HOUSE。 */

    /**
     * 实心房子（v2.7.20 重画）。
     *
     * <p>旧路径是：
     * {@code M12 2.2 L21.8 10.8 20.6 12.1 19.4 11.0 19.4 20.8 4.6 20.8 4.6 11.0 3.4 12.1 2.2 10.8Z}
     * —— 屋檐向外斜伸到 2.2 / 21.8、屋顶从 y=2.2 一路占 y=10.8，主体却只有 4.6~19.4 宽，
     * 填出来是"宽三角 + 窄矩形"，在 26px 下就是一个向上的箭头，完全不像房子。
     *
     * <p>新路径换成标准房子轮廓：**屋顶坡度平缓 + 主体占满 + 底部中间留一个门洞开口**。
     * 门洞（x 10~14，y 14~20）是路径本身绕着走出来的缺口，不是靠反向绕序挖空，
     * 所以只依赖 M/L/Z 三个命令，任何解析器都能画对。
     *
     * @see #HOUSE 描边版（Dock 的「回家」按钮仍用它，本改动不影响）
     */
    public static final String HOUSE_FILL =
            "M10 20 L10 14 L14 14 L14 20 L19 20 L19 12 L22 12 L12 3 L2 12 L5 12 L5 20 Z";
    /** 实心四格（4 个圆角方块）。 */
    public static final String GRID_FILL =
            rrect(3.2f, 3.2f, 7.6f, 7.6f, 1.5f)
            + rrect(13.2f, 3.2f, 7.6f, 7.6f, 1.5f)
            + rrect(3.2f, 13.2f, 7.6f, 7.6f, 1.5f)
            + rrect(13.2f, 13.2f, 7.6f, 7.6f, 1.5f);
    /** 实心齿轮（8 个方齿 + 中心孔；孔用反向圆挖空，靠 WINDING 规则）。 */
    public static final String GEAR_FILL =
            "M10.5 2.5L13.5 2.5 14.8 5.3 17.6 4.2 19.8 6.4 18.7 9.2 21.5 10.5"
            + " 21.5 13.5 18.7 14.8 19.8 17.6 17.6 19.8 14.8 18.7 13.5 21.5"
            + " 10.5 21.5 9.2 18.7 6.4 19.8 4.2 17.6 5.3 14.8 2.5 13.5"
            + " 2.5 10.5 5.3 9.2 4.2 6.4 6.4 4.2 9.2 5.3Z"
            + circle(12f, 12f, 3.0f);

    /* ---------- 转向 / 导航语义图标（规范 §8 转向语义） ---------- */

    public static final String M_TURN_L = "M17 20v-7a5 5 0 0 0-5-5H6M10 4L6 8l4 4";
    public static final String M_TURN_R = "M7 20v-7a5 5 0 0 1 5-5h6M14 4l4 4-4 4";
    public static final String M_AHEAD_L = "M18 20L8 5M13 5H8v5";
    public static final String M_AHEAD_R = "M6 20l10-15M11 5h5v5";
    public static final String M_UTURN = "M8 20v-4a5 5 0 0 1 10 0v2M14 14l4 4 4-4";
    /** v2.1.0：13 服务区/停车，画一个 P。 */
    public static final String M_PARK = "M8 20V5h5a4 4 0 0 1 0 8H8";
    public static final String M_ROUND = circle(12f, 13f, 6f) + "M12 21v-2M12 4.5L9 8M12 4.5l3 3.5";
    public static final String M_FLAG = "M6 3v18M6 4h11l-2.5 3.5L17 11H6";
    /** 终点旗（驾驶舱 2.0 壁纸导入卡 / 终点提示用，与 M_FLAG 区分：旗面更深的下垂）。 */
    public static final String FLAG2 = "M6 21V4.4M6 5h11l-2 3.6 2 3.6H6";
    /** 下载 / 导入（驾驶舱 2.0 壁纸「我的图片」导入卡用）。 */
    public static final String DOWNLOAD = "M12 3.6v10.8M7.6 10.6 12 15l4.4-4.4M4.6 19.4h14.8";
    public static final String M_TOLL = rrect(3.5f, 9f, 5f, 8f, 1f) + "M8.5 10.5H21M21 10.5V7";
    public static final String M_TUNNEL = "M4 20v-5a8 8 0 0 1 16 0v5M4 20h16";
    public static final String M_STRAIGHT = UP;
    /** v2.1.0：20 沿当前道路（虚线直行）。 */
    public static final String M_DASH_STRAIGHT =
            "M7 11L12 6l5 5M12 21V19M12 17V15M12 13V11M12 9V6";
    public static final String M_MERGE = "M12 20V9M12 9L8.5 5.5M12 9l3.5-3.5M6 20h12";

    /* ---------- 其余小图标 ---------- */

    public static final String CHEVRON = "M9 5l7 7-7 7";
    public static final String CROSS = "M6 6l12 12M18 6L6 18";
    public static final String PLUS = "M12 5v14M5 12h14";
    /** 垃圾桶（卸载用）。 */
    public static final String TRASH = "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v6M14 11v6";
    /** v1.1.7：禁用（禁止圆圈）/ 启用（圆圈对勾）。 */
    public static final String DISABLE = circle(12f, 12f, 8.8f) + "M5.8 5.8l12.4 12.4";
    public static final String ENABLE = circle(12f, 12f, 8.8f) + "M7.8 12.4l2.8 2.8 5.8-6.2";
    /** 图钉（固定到 Dock）。 */
    public static final String PIN = "M9 3h6l-1 6 3 3v2H7v-2l3-3-1-6ZM12 14v7";
    public static final String CHECK = "M4.5 12.5l5 5 10-11";
    public static final String CAMERA = circle(12f, 12f, 8.5f) + "M12 3.5v2M12 18.5v2M3.5 12h2M18.5 12h2";
    public static final String SUN = circle(12f, 12f, 4.6f)
            + "M12 1.6v2.4M12 20v2.4M1.6 12H4M20 12h2.4M4.6 4.6l1.7 1.7M17.7 17.7l1.7 1.7M19.4 4.6l-1.7 1.7M6.3 17.7l-1.7 1.7";
    public static final String SPEED = circle(12f, 12f, 9f) + "M8 12h8";

    /* ---------- 天气图标（高德 weather_code 用） ---------- */

    /** 阴 / 多云（一朵云）。 */
    public static final String W_CLOUD = "M6.5 19a4 4 0 0 1-.6-7.95 5.5 5.5 0 0 1 10.6 1.1A3.5 3.5 0 0 1 16 19Z";
    /** 雨（云 + 斜雨点）。 */
    public static final String W_RAIN = "M6.5 15.5a3.6 3.6 0 0 1-.5-7.2 5.2 5.2 0 0 1 10 .95A3.2 3.2 0 0 1 15.6 15.5Z"
            + "M8 18l-1 3M12 18l-1 3M16 18l-1 3";
    /** 雪（云 + 雪花点）。 */
    public static final String W_SNOW = "M6.5 15.5a3.6 3.6 0 0 1-.5-7.2 5.2 5.2 0 0 1 10 .95A3.2 3.2 0 0 1 15.6 15.5Z"
            + "M8.5 19v2M7.5 20h2M12.5 19v2M11.5 20h2M16.5 19v2M15.5 20h2";
    /** 雾 / 霾（云 + 横线）。 */
    public static final String W_FOG = "M6.5 13.5a3.6 3.6 0 0 1-.5-7.2 5.2 5.2 0 0 1 10 .95A3.2 3.2 0 0 1 15.6 13.5Z"
            + "M5 17h14M7.5 20.5h9";

    /**
     * 高德天气编码 → 图标（编码表来自高德开放平台天气文档）。
     * 00 晴 / 01 多云 / 02 阴 / 03-12·19·21-25 雨 / 13-17·26-28 雪 /
     * 18·53 雾霾 / 20·29-31 沙尘。
     */
    public static String weather(int code) {
        switch (code) {
            case 0:
                return SUN;
            case 1:
                return SUNCLOUD;
            case 2:
                return W_CLOUD;
            case 3: case 4: case 5: case 6: case 7: case 8:
            case 9: case 10: case 11: case 12: case 19:
            case 21: case 22: case 23: case 24: case 25:
                return W_RAIN;
            case 13: case 14: case 15: case 16: case 17:
            case 26: case 27: case 28:
                return W_SNOW;
            case 18: case 53:
                return W_FOG;
            case 20: case 29: case 30: case 31:
                return W_FOG;
            default:
                return W_CLOUD;
        }
    }

    /**
     * 转向语义码 → 图标 path。
     *
     * <p>2 左转 / 3 右转 / 4 左前方 / 5 右前方 / 9 直行 / 10 途经点 /
     * 11·12·17·18·21–28 环岛 / 13 服务区·停车 / 14 收费站 / 15 终点 /
     * 16 隧道 / 19 反向掉头 / 20 沿当前道路（虚线直行）。
     *
     * <p><b>8 按本车实车结论当直行</b>（2026-10-16 日志 280 帧连续出现在直行路段）。
     * 21–28 卡片页用通用环岛图标 + 文字区分左右/直行/掉头；
     * 三套主页的转向箭头统一使用 hud_sou1..28 位图。
     */
    public static String turn(int icon) {
        switch (icon) {
            case 2:
                return M_TURN_L;
            case 3:
                return M_TURN_R;
            case 4:
                return M_AHEAD_L;
            case 5:
                return M_AHEAD_R;
            case 8:
                /* v3.6.2：8 = 掉头（撤回 v1.9.15 的「8=直行」误判）。
                 * 证据见 IconAssets.hero 的同名注释：ICON=8 的 29 个"距动作<=60m"
                 * 帧里有 20 次随后 40 秒内车头翻转 >140°，比例 69%，
                 * 而 ICON=2/3 只有 3~5%。9 保留直行。 */
                return M_UTURN;
            case 9:
                return M_STRAIGHT;
            case 10:
                return PIN;                 // 途经点
            case 11:
            case 12:
            case 17:
            case 18:
            case 21:
            case 22:
            case 23:
            case 24:
            case 25:
            case 26:
            case 27:
            case 28:
                return M_ROUND;             // 环岛 / 环岛出口
            case 13:
                return M_PARK;              // 服务区/停车
            case 14:
                return M_TOLL;
            case 15:
                return M_FLAG;
            case 16:
                return M_TUNNEL;
            case 19:
                return M_UTURN;             // 反向掉头
            case 20:
                return M_DASH_STRAIGHT;     // 沿当前道路（虚线直行）
            default:
                return M_STRAIGHT;
        }
    }

    /** 转向语义码 → 中文动作（规范 §8；v2.1.0 补齐 10/13/19/20/21–28）。 */
    /** 环岛出口文案：ICON 11/12/17/18 且出口号 1~10 时给「第N出口」，否则空串。 */
    public static String roundaboutText(int icon, int num) {
        if (num < 1 || num > 10) return "";
        if (icon != 11 && icon != 12 && icon != 17 && icon != 18) return "";
        return "第" + num + "出口";
    }

    public static String turnText(int icon) {
        switch (icon) {
            case 2:
                return "左转";
            case 3:
                return "右转";
            case 4:
                return "左前方";
            case 5:
                return "右前方";
            case 8:
                /* v3.6.2：8 = 掉头（见上） */
                return "掉头";
            case 9:
                return "直行";
            case 10:
                return "途经点";
            case 11:
            case 12:
            case 17:
            case 18:
                return "环岛";
            case 13:
                return "服务区";
            case 14:
                return "收费站";
            case 15:
                return "到达终点";
            case 16:
                return "进入隧道";
            case 19:
                return "反向掉头";
            case 20:
                return "沿当前道路";
            case 21:
            case 25:
                return "环岛左出";
            case 22:
            case 26:
                return "环岛右出";
            case 23:
            case 27:
                return "环岛直行";
            case 24:
            case 28:
                return "环岛掉头";
            default:
                return "直行";
        }
    }
}
