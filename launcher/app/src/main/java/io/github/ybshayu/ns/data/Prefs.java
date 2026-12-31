package io.github.ybshayu.ns.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 桌面持久化。所有"用户改过的东西"都落在这里：
 * 壁纸昼夜槽与模式、场景助手开关、方控映射、用户配色、常用应用。
 */
public final class Prefs {

    private static final String FILE = "nisa_prefs";

    private static final String K_WP_PRESET_DAY = "wpPresetDay";
    private static final String K_WP_PRESET_NIGHT = "wpPresetNight";
    private static final String K_WP_DAY = "wallpaperDay";
    private static final String K_WP_NIGHT = "wallpaperNight";
    private static final String K_WP_MODE = "wallpaperMode";   // 0 auto 1 day 2 night
    private static final String K_WP_LIST = "wallpaperList";


    private static final String K_SCENES = "scenes";
    private static final String K_NAV_MODE = "navWallpaperMode";
    private static final String K_NAVI_VOICE_VOLUME = "naviVoiceVolume";

    /** 高德控制目标包（X 结束导航 / 回家 / 公司 / 压后台）。默认官方车机版。 */
    private static final String K_AMAP_PKG = "amapControlPkg";
    public static final String AMAP_PKG_OFFICIAL = "com.autonavi.amapauto";

    /** 无线 ADB（TCP 5555）开关：开启后开机由 BootReceiver 自动恢复。 */
    private static final String K_ADB_WIFI = "adbWifi";

    public static final int WP_AUTO = 0;
    public static final int WP_DAY = 1;
    public static final int WP_NIGHT = 2;

    private final SharedPreferences sp;
    private final Context app;
    private static volatile String sBundledLocalKey;

    public Prefs(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        app = c.getApplicationContext();
    }

    /* ---------- 高德控制目标包（v-custom） ---------- */

    /** 返回当前选定的高德包名；空串视为官方包。 */
    public String getAmapPkg() {
        String p = sp.getString(K_AMAP_PKG, AMAP_PKG_OFFICIAL);
        return (p == null || p.length() == 0) ? AMAP_PKG_OFFICIAL : p;
    }

    public void setAmapPkg(String pkg) {
        sp.edit().putString(K_AMAP_PKG, pkg == null ? AMAP_PKG_OFFICIAL : pkg).apply();
    }

    /* ---------- 无线 ADB（v2.0.1） ---------- */

    /** 用户上次是否开启了无线 ADB；默认关。开启后开机由 BootReceiver 自动恢复。 */
    public boolean getAdbWifi() {
        return sp.getBoolean(K_ADB_WIFI, false);
    }

    public void setAdbWifi(boolean on) {
        sp.edit().putBoolean(K_ADB_WIFI, on).apply();
    }

    /* ---------- 壁纸 ---------- */

    /** 昼/夜槽选中的渐变预设（WallpaperView 的常量）。 */
    public int getWallpaperPreset(boolean night) {
        return sp.getInt(night ? K_WP_PRESET_NIGHT : K_WP_PRESET_DAY,
                night ? io.github.ybshayu.ns.ui.WallpaperView.NIGHT_DEEP
                        : io.github.ybshayu.ns.ui.WallpaperView.DAY_SUNSET);
    }

    public void setWallpaperPreset(boolean night, int preset) {
        sp.edit().putInt(night ? K_WP_PRESET_NIGHT : K_WP_PRESET_DAY, preset).apply();
    }

    /** 用户导入的图片路径；空 = 用预设渐变。 */
    public String getWallpaperImage(boolean night) {
        return sp.getString(night ? K_WP_NIGHT : K_WP_DAY, "");
    }

    public void setWallpaperImage(boolean night, String path) {
        sp.edit().putString(night ? K_WP_NIGHT : K_WP_DAY, path == null ? "" : path)
                .remove(night ? "wallpaperVideoNight" : "wallpaperVideoDay").apply();
    }

    public String getWallpaperVideo(boolean night) {
        return sp.getString(night ? "wallpaperVideoNight" : "wallpaperVideoDay", "");
    }

    public void setWallpaperVideo(boolean night, String path) {
        sp.edit().putString(night ? "wallpaperVideoNight" : "wallpaperVideoDay", path == null ? "" : path)
                .remove(night ? K_WP_NIGHT : K_WP_DAY).apply();
    }

    public java.util.ArrayList<String> getDynamicWallpaperList() {
        return readPkgList("dynamicWallpaperList");
    }

    public void setDynamicWallpaperList(java.util.ArrayList<String> list) {
        writePkgList("dynamicWallpaperList", list);
    }

    public void clearWallpaperImage(boolean night) {
        setWallpaperImage(night, "");
    }

    /** 0 自动 / 1 白天 / 2 夜间（规范 §5 三路）。 */
    public int getWallpaperMode() {
        return sp.getInt(K_WP_MODE, WP_AUTO);
    }

    public void setWallpaperMode(int mode) {
        sp.edit().putInt(K_WP_MODE, mode).apply();
    }

    public java.util.ArrayList<String> getWallpaperList() {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(sp.getString(K_WP_LIST, "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i));
        } catch (Throwable ignored) {
        }
        return out;
    }

    public void setWallpaperList(java.util.ArrayList<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        sp.edit().putString(K_WP_LIST, arr.toString()).apply();
    }

    /* v2.5.7：方控映射（getKeyMaps / setKeyMaps / clampAction）随方控一起删除。
     * 旧 sp 里的 keymaps 键不再读取，留着也无害（不占运行时内存）。 */

    /* ---------- 场景助手 ---------- */

    /**
     * 每行独立开关，默认：上车欢迎/夜间模式/蓝牙提示/超速提醒 开，
     * 下班回家/停车暂停 关。
     *
     * <p>v2.1.0：下班回家默认关闭。实车反馈（2026-10-20）开机后高德被自动拉起，
     * 用户必须按 Home 才回到桌面；这个场景原来默认开着并在工作日 17:00–20:00
     * 的 ACC ON 直接 {@code openAmap()}。现在改成默认关，并且动作只提示、不自动开高德。
     */
    public boolean getScenario(int idx) {
        /* 老用户迁移：v2.1.0 之前安装过的，把“下班回家”强制关一次，之后用户可自行再开。 */
        if (idx == 1 && !sp.getBoolean("scnGoHomeOff", false)) {
            sp.edit().putBoolean("scnGoHomeOff", true)
                    .putBoolean(K_SCENES + 1, false).apply();
        }
        return sp.getBoolean(K_SCENES + idx, DEFAULT_SCENES[idx]);
    }

    public void setScenario(int idx, boolean on) {
        sp.edit().putBoolean(K_SCENES + idx, on).apply();
    }

    private static final boolean[] DEFAULT_SCENES = {true, false, true, false, true, true};

    /* ---------- 常用应用 ---------- */

    private static final String K_FAV = "favApps";

    /** 用户固定的常用应用包名，按固定顺序。 */
    public java.util.ArrayList<String> getFavApps() {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(sp.getString(K_FAV, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i);
                if (p != null && p.length() > 0) out.add(p);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public void setFavApps(java.util.ArrayList<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        sp.edit().putString(K_FAV, arr.toString()).apply();
    }

    /** 切换常用状态；返回 true 表示切换后处于"已固定"。 */
    public boolean toggleFav(String pkg) {
        java.util.ArrayList<String> list = getFavApps();
        boolean added;
        if (list.contains(pkg)) {
            list.remove(pkg);
            added = false;
        } else {
            list.add(pkg);
            added = true;
        }
        setFavApps(list);
        return added;
    }

    public boolean isFav(String pkg) {
        return getFavApps().contains(pkg);
    }

    /* ---------- 应用排序 / 隐藏（P3-16） ---------- */

    private static final String K_APP_ORDER = "appOrder";
    private static final String K_APP_HIDDEN = "appHidden";

    /**
     * 用户排好的应用顺序（包名，按显示先后）。
     *
     * <p>空列表 = 没动过，界面按原有规则显示（规范 §12 顺序 + 名称）。
     * 不在列表里的应用（新装的）一律排在**最后**，所以排序不会让任何应用消失。
     */
    public java.util.ArrayList<String> getAppOrder() {
        return readPkgList(K_APP_ORDER);
    }

    public void setAppOrder(java.util.ArrayList<String> list) {
        writePkgList(K_APP_ORDER, list);
    }

    /** 被用户隐藏的应用包名。应用页不显示，但仍在「已隐藏」里可恢复。 */
    public java.util.ArrayList<String> getHiddenApps() {
        return readPkgList(K_APP_HIDDEN);
    }

    public void setHiddenApps(java.util.ArrayList<String> list) {
        writePkgList(K_APP_HIDDEN, list);
    }

    /** 这两个列表都用 JSONArray 存，和 favApps 一致（API 19 没有有序 Set）。 */
    private java.util.ArrayList<String> readPkgList(String key) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(sp.getString(key, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i);
                if (p != null && p.length() > 0) out.add(p);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private void writePkgList(String key, java.util.ArrayList<String> list) {
        JSONArray arr = new JSONArray();
        if (list != null) for (String s : list) arr.put(s);
        sp.edit().putString(key, arr.toString()).apply();
    }

    /* ---------- 用户自定义颜色（10 个槽位，0 = 默认） ---------- */
    private static final String K_USER_COLOR = "userColors";

    public int[] getUserColors() {
        int[] out = new int[10];
        try {
            JSONArray arr = new JSONArray(sp.getString(K_USER_COLOR, "[]"));
            for (int i = 0; i < out.length && i < arr.length(); i++) {
                out[i] = arr.optInt(i, 0);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public void setUserColors(int[] colors) {
        JSONArray arr = new JSONArray();
        for (int c : colors) arr.put(c);
        sp.edit().putString(K_USER_COLOR, arr.toString()).apply();
    }

    /* ---------- 导航壁纸模式（导航时压暗壁纸） ---------- */

    public boolean getNavDim() {
        return sp.getBoolean(K_NAV_MODE, false);
    }

    public void setNavDim(boolean on) {
        sp.edit().putBoolean(K_NAV_MODE, on).apply();
    }

    public boolean getNaviVoiceVolumeFollow() {
        return sp.getBoolean(K_NAVI_VOICE_VOLUME, true);
    }

    public void setNaviVoiceVolumeFollow(boolean on) {
        sp.edit().putBoolean(K_NAVI_VOICE_VOLUME, on).apply();
    }

    /* ---------- 导航/巡航信息显示开关（v2.4.4，两个主页分别控制） ---------- */

    private static final String K_NAVINFO_CARDS = "navInfoCards";
    private static final String K_NAVINFO_INFO = "navInfoInfo";

    /** @param page 0 = 卡片主页，1 = 信息页 */
    public boolean getNavInfoOn(int page) {
        return sp.getBoolean(page == 1 ? K_NAVINFO_INFO : K_NAVINFO_CARDS, true);
    }

    public void setNavInfoOn(int page, boolean on) {
        sp.edit().putBoolean(page == 1 ? K_NAVINFO_INFO : K_NAVINFO_CARDS, on).apply();
    }

    /* ---------- 主页双页布局（v1.7.0：卡片式 / 信息页） ---------- */

    private static final String K_HOME_PAGE = "homePage";
    /** 2.0.0 一次性迁移标记：置位后不再改写 homePage（开发文档 §3.5）。 */
    private static final String K_HOME_PAGE_MIGRATED = "homePageMigrated";

    /** 主页档位上限（2.0.0 驾驶舱重设计新增第 4 套：3 = 驾驶舱 2.0 主页）。 */
    private static final int HOME_PAGE_MAX = 3;
    /** 默认档位：驾驶舱 2.0 主页。 */
    private static final int HOME_PAGE_DEFAULT = 3;

    /**
     * 0 = 卡片式，1 = 信息页，2 = 极简模式（v1.9.0），3 = 驾驶舱 2.0（2.0.0 默认）。
     *
     * <p><b>2.0.0 一次性迁移（§3.5）</b>：升级后首次读取时，不管旧存档里是 0 / 1 / 2 还是没存过，
     * 一律改写为 3 并置 {@code homePageMigrated}，让老用户自动落到新桌面（旧默认 2 极简页不再默认停留）。
     * 迁移只做一次：置位之后 {@link #setHomePage(int)} 写入的值（例如回滚到 2）原样保留、不再被覆盖。
     *
     * <p>读到脏值（&lt;0 或 &gt;3）按默认处理，避免被写坏的存档把主页索引顶出界。
     */
    public int getHomePage() {
        if (!sp.getBoolean(K_HOME_PAGE_MIGRATED, false)) {
            /* 首次读取（含全新安装）：统一落到驾驶舱 2.0，并记下"已迁移"。 */
            sp.edit().putInt(K_HOME_PAGE, HOME_PAGE_DEFAULT)
                    .putBoolean(K_HOME_PAGE_MIGRATED, true).apply();
            return HOME_PAGE_DEFAULT;
        }
        int v = sp.getInt(K_HOME_PAGE, HOME_PAGE_DEFAULT);
        if (v < 0 || v > HOME_PAGE_MAX) return HOME_PAGE_DEFAULT;
        return v;
    }

    /**
     * 越界值夹到 0..3（不再像旧版那样把越界一律归零，避免误写把用户踢回卡片式）。
     * 同时置位迁移标记：用户/代码主动写过的页码视为"已迁移"，之后重读不会被迁移覆盖。
     */
    public void setHomePage(int index) {
        if (index < 0) index = 0;
        if (index > HOME_PAGE_MAX) index = HOME_PAGE_MAX;
        sp.edit().putInt(K_HOME_PAGE, index)
                .putBoolean(K_HOME_PAGE_MIGRATED, true).apply();
    }

    /* ---------- USB 本地歌词（按歌曲 key 记忆，上游 v1.0.7 融合） ---------- */

    private static final String K_USB_LYRIC_MANUAL = "usbLyricManual.";
    private static final String K_USB_LYRIC_OFFSET = "usbLyricOffset.";

    public String getUsbLyricManual(String key) {
        if (key == null || key.length() == 0) return "";
        return sp.getString(K_USB_LYRIC_MANUAL + key, "");
    }

    public void setUsbLyricManual(String key, String path) {
        if (key == null || key.length() == 0) return;
        if (path == null || path.length() == 0) {
            sp.edit().remove(K_USB_LYRIC_MANUAL + key).apply();
        } else {
            sp.edit().putString(K_USB_LYRIC_MANUAL + key, path).apply();
        }
    }

    public void clearUsbLyricManual(String key) {
        setUsbLyricManual(key, "");
    }

    /** 正数 = 歌词提前显示；范围 ±10 秒，避免误触后整首错位。 */
    public int getUsbLyricOffset(String key) {
        if (key == null || key.length() == 0) return 0;
        int value = sp.getInt(K_USB_LYRIC_OFFSET + key, 0);
        if (value < -10000) return -10000;
        if (value > 10000) return 10000;
        return value;
    }

    public void setUsbLyricOffset(String key, int offsetMs) {
        if (key == null || key.length() == 0) return;
        int value = Math.max(-10000, Math.min(10000, offsetMs));
        if (value == 0) {
            sp.edit().remove(K_USB_LYRIC_OFFSET + key).apply();
        } else {
            sp.edit().putInt(K_USB_LYRIC_OFFSET + key, value).apply();
        }
    }

    /* ---------- 极简模式三卡（v1.9.0） ---------- */

    private static final String K_MINIM_SLOTS = "minimSlots";
    private static final String K_MINIM_EXPAND = "minimExpand";

    /** 三槽卡型，逗号分隔（0导航 1音乐 2天气应用）。空 = 用默认。 */
    public String getMinimSlots() {
        return sp.getString(K_MINIM_SLOTS, "");
    }

    public void setMinimSlots(String s) {
        sp.edit().putString(K_MINIM_SLOTS, s == null ? "" : s).apply();
    }

    /** 展开槽：-1 全收起，0..2 对应槽位。 */
    public int getMinimExpand() {
        return sp.getInt(K_MINIM_EXPAND, -1);
    }

    public void setMinimExpand(int idx) {
        sp.edit().putInt(K_MINIM_EXPAND, idx).apply();
    }

    /* ---------- 快捷面板（卡片主页两侧上滑弹出的 2×2 四应用，与常用应用独立保存） ---------- */

    private static final String K_QUICK_APPS = "quickApps";

    /** 快捷面板的四个应用包名，固定 4 格顺序；空串 = 该格未设置。 */
    public java.util.ArrayList<String> getQuickApps() {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(sp.getString(K_QUICK_APPS, "[]"));
            for (int i = 0; i < arr.length() && out.size() < 4; i++) {
                String p = arr.optString(i);
                out.add(p == null ? "" : p);
            }
        } catch (Throwable ignored) {
        }
        while (out.size() < 4) out.add("");
        return out;
    }

    public void setQuickApps(java.util.ArrayList<String> list) {
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (int i = 0; i < list.size() && i < 4; i++) {
                String s = list.get(i);
                arr.put(s == null ? "" : s);
            }
        }
        sp.edit().putString(K_QUICK_APPS, arr.toString()).apply();
    }

    /* ---------- 锁定当前主页 ---------- */

    private static final String K_HOME_LOCK = "homeLock";

    /** 开启后左右滑动不再切换主页（设置里的主页入口仍可主动换）。 */
    public boolean getHomeLock() {
        return sp.getBoolean(K_HOME_LOCK, false);
    }

    public void setHomeLock(boolean on) {
        sp.edit().putBoolean(K_HOME_LOCK, on).apply();
    }

    /* ---------- v2.9.9：极简页毛玻璃效果开关 ---------- */

    private static final String K_MINIM_GLASS = "minimGlass";

    /** 极简页三张卡是否使用毛玻璃卡面（默认开，关闭则恢复纯色渐变卡面）。 */
    public boolean getMinimGlass() {
        return sp.getBoolean(K_MINIM_GLASS, true);
    }

    public void setMinimGlass(boolean on) {
        sp.edit().putBoolean(K_MINIM_GLASS, on).apply();
    }

    /* ---------- v1.1.1：极简页车辆模型 ---------- */
    private static final String K_CAR_MODEL = "carModel";

    /** 0 = 随昼夜（昼白 / 夜亮灯），1 = 固定白色，2 = 固定夜间亮灯，3 = 自定义（存储导入）。 */
    public static final int CAR_AUTO = 0;
    public static final int CAR_WHITE = 1;
    public static final int CAR_NIGHT = 2;
    public static final int CAR_CUSTOM = 3;

    public int getCarModel() {
        int m = sp.getInt(K_CAR_MODEL, CAR_AUTO);
        return (m < CAR_AUTO || m > CAR_CUSTOM) ? CAR_AUTO : m;
    }

    public void setCarModel(int model) {
        sp.edit().putInt(K_CAR_MODEL, model).apply();
    }

    /* ---------- 2.0.0 驾驶舱：车模昼 / 夜双槽 + 纯黑底自动去背 ---------- */

    /** 白天车模文件绝对路径（空 = 未上传，回退内置白车）。 */
    private static final String K_CAR_CUSTOM_DAY = "carCustomDay";
    /** 夜间车模文件绝对路径（空 = 未上传，回退内置夜车）。 */
    private static final String K_CAR_CUSTOM_NIGHT = "carCustomNight";
    /** 纯黑底自动去背开关（默认开）。 */
    private static final String K_CAR_KEYING = "carKeying";

    public String getCarCustomDay() {
        return sp.getString(K_CAR_CUSTOM_DAY, "");
    }

    public void setCarCustomDay(String path) {
        sp.edit().putString(K_CAR_CUSTOM_DAY, path == null ? "" : path).apply();
    }

    public String getCarCustomNight() {
        return sp.getString(K_CAR_CUSTOM_NIGHT, "");
    }

    public void setCarCustomNight(String path) {
        sp.edit().putString(K_CAR_CUSTOM_NIGHT, path == null ? "" : path).apply();
    }

    /** 按槽位读写，避免调用方自己写三目运算。 */
    public String getCarCustom(boolean night) {
        return night ? getCarCustomNight() : getCarCustomDay();
    }

    public void setCarCustom(boolean night, String path) {
        if (night) setCarCustomNight(path);
        else setCarCustomDay(path);
    }

    /** 导入自定义车模时是否先做纯黑底去背（默认开；关闭则原样保存）。 */
    public boolean getCarKeying() {
        return sp.getBoolean(K_CAR_KEYING, true);
    }

    public void setCarKeying(boolean on) {
        sp.edit().putBoolean(K_CAR_KEYING, on).apply();
    }

    /* ---------- v1.1.5：第三个导航快捷入口（自定义地址 / 学校） ---------- */
    private static final String K_CUSTOM_ADDR_NAME = "customAddrName";
    private static final String K_CUSTOM_ADDR_TEXT = "customAddrText";
    private static final String K_CUSTOM_ADDR_LAT = "customAddrLat";
    private static final String K_CUSTOM_ADDR_LON = "customAddrLon";
    private static final String K_AMAP_WEB_KEY = "amapWebKey";
    private static final String K_CUSTOM_ADDR_CITY = "customAddrCity";
    private static final String K_TIPS_REPLAY_MODE = "tipsReplayMode";

    /** 第三个快捷按钮的显示名，默认「学校」。 */
    public String getCustomAddrName() {
        String s = sp.getString(K_CUSTOM_ADDR_NAME, "");
        return (s == null || s.trim().length() == 0) ? "学校" : s.trim();
    }

    public void setCustomAddrName(String name) {
        sp.edit().putString(K_CUSTOM_ADDR_NAME, name == null ? "" : name.trim()).apply();
    }

    /** 地址文字（地理编码的输入，也作为 10007 的 EXTRA_DNAME 兜底）。 */
    public String getCustomAddrText() {
        return sp.getString(K_CUSTOM_ADDR_TEXT, "");
    }

    public void setCustomAddrText(String text) {
        sp.edit().putString(K_CUSTOM_ADDR_TEXT, text == null ? "" : text.trim()).apply();
    }

    public double getCustomAddrLat() {
        return getDouble(K_CUSTOM_ADDR_LAT);
    }

    public double getCustomAddrLon() {
        return getDouble(K_CUSTOM_ADDR_LON);
    }

    public void setCustomAddrGeo(double lat, double lon) {
        sp.edit().putLong(K_CUSTOM_ADDR_LAT, Double.doubleToRawLongBits(lat))
                .putLong(K_CUSTOM_ADDR_LON, Double.doubleToRawLongBits(lon)).apply();
    }

    /** 坐标按 double 位存成 long，避免 float 只有 6~7 位有效数字把 114.06 存成 114.059998。 */
    private double getDouble(String key) {
        Object v = sp.getAll().get(key);
        if (v instanceof Long) return Double.longBitsToDouble((Long) v);
        if (v instanceof Float) return (Float) v;   // 兼容 v1.1.5 早期 float 存档
        return 0;
    }

    /** 是否有可用坐标（中国境内经纬度范围粗校验，0 视为未设置）。 */
    public boolean hasCustomAddrGeo() {
        double lat = getCustomAddrLat();
        double lon = getCustomAddrLon();
        return lat > 3.0 && lat < 54.0 && lon > 72.0 && lon < 136.0;
    }

    /** 高德 Web 服务 Key（地理编码用，仅保存地址时联网）。 */
    /**
     * 高德 Web 服务 Key：优先用用户在设置里保存的值；未保存时读本地打包注入的
     * assets/local_amap_key.txt（由 local.properties 生成，不入库，源码不含明文 Key）。
     */
    public String getAmapWebKey() {
        String k = sp.getString(K_AMAP_WEB_KEY, "");
        return (k != null && k.trim().length() > 0) ? k.trim() : getLocalBundledKey();
    }

    public String getLocalBundledKey() {
        String cached = sBundledLocalKey;
        if (cached != null) return cached;
        String val = "";
        try {
            java.io.InputStream in = app.getAssets().open("local_amap_key.txt");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = in.read(buf)) > 0 && bos.size() < 256) bos.write(buf, 0, n);
            try { in.close(); } catch (Throwable ignored) {}
            val = bos.toString("UTF-8").trim();
        } catch (Throwable ignored) {
            val = "";
        }
        sBundledLocalKey = val;
        return val;
    }

    public void setAmapWebKey(String key) {
        sp.edit().putString(K_AMAP_WEB_KEY, key == null ? "" : key.trim()).apply();
    }

    /** 输入提示搜索城市（默认深圳，可留空搜全国）。 */
    public String getCustomAddrCity() {
        String c = sp.getString(K_CUSTOM_ADDR_CITY, "深圳");
        return c == null ? "" : c.trim();
    }

    public void setCustomAddrCity(String city) {
        sp.edit().putString(K_CUSTOM_ADDR_CITY, city == null ? "" : city.trim()).apply();
    }

    /** 常用地址离线重放模式：true 时只读内置/本机缓存的 inputtips 结果，不联网。 */
    public boolean getTipsReplayMode() {
        return sp.getBoolean(K_TIPS_REPLAY_MODE, false);
    }

    public void setTipsReplayMode(boolean on) {
        sp.edit().putBoolean(K_TIPS_REPLAY_MODE, on).apply();
    }

    /* ---------- 天气（高德官网接口，见 WeatherProvider） ---------- */
    private static final String K_WEA_MANUAL_ADCODE = "weaManualAdcode";
    private static final String K_WEA_MANUAL_NAME = "weaManualName";
    private static final String K_WEA_ADCODE = "weaAdcode";
    private static final String K_WEA_MANUAL_CACHE = "weaManualCache";
    private static final String K_WEA_CACHE = "weaCache";

    /** 用户手动指定的城市（0 = 自动定位）。 */
    public int getWeatherManualAdcode() {
        return sp.getInt(K_WEA_MANUAL_ADCODE, 0);
    }

    public String getWeatherManualName() {
        return sp.getString(K_WEA_MANUAL_NAME, "");
    }

    public void setWeatherManual(int adcode, String name) {
        sp.edit().putInt(K_WEA_MANUAL_ADCODE, adcode)
                .putString(K_WEA_MANUAL_NAME, name == null ? "" : name).apply();
    }

    /** 旧版手动与自动共用一个快照。只在迁移时读取旧行政区码。 */
    int legacyWeatherAdcode() {
        return sp.getInt(K_WEA_ADCODE, 0);
    }

    String getWeatherCache(boolean manual) {
        if (manual && sp.contains(K_WEA_MANUAL_CACHE)) {
            return sp.getString(K_WEA_MANUAL_CACHE, "");
        }
        return sp.getString(K_WEA_CACHE, "");
    }

    void setWeatherCache(boolean manual, String json) {
        sp.edit().putString(manual ? K_WEA_MANUAL_CACHE : K_WEA_CACHE, json).apply();
    }

    /* ---------- v2.9.15：上一次真实定位（高德/GPS/网络，非 IP），跨重启兜底 ---------- */
    private static final String K_WEA_LAST_FIX = "weaLastFix";

    public String getWeatherLastFix() {
        return sp.getString(K_WEA_LAST_FIX, "");
    }

    public void setWeatherLastFix(String s) {
        sp.edit().putString(K_WEA_LAST_FIX, s == null ? "" : s).apply();
    }

    /* ---------- v2.9.18：USB 随机播放偏好（重插 U 盘后自动恢复） ---------- */
    private static final String K_USB_SHUFFLE = "usbShuffle";

    public boolean getUsbShuffle() {
        return sp.getBoolean(K_USB_SHUFFLE, false);
    }

    public void setUsbShuffle(boolean on) {
        sp.edit().putBoolean(K_USB_SHUFFLE, on).apply();
    }
}
