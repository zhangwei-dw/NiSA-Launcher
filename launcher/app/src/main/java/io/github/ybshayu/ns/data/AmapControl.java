package io.github.ybshayu.ns.data;

import android.content.Context;
import android.content.Intent;

/**
 * 高德车机版控制指令（标准广播协议）。
 *
 * <p><b>退出导航 = KEY_TYPE 10010</b>。兼容调用使用以下广播参数：
 * <ul>
 *   <li>广播目标是 {@code com.autonavi.amapauto.adapter.internal.AmapAutoBroadcastReceiver}，
 *       action {@code AUTONAVI_STANDARD_BROADCAST_RECV}，额外字段 {@code KEY_TYPE}，
 *       flags = 32（FLAG_INCLUDE_STOPPED_PACKAGES）。</li>
 *   <li>KEY_TYPE 10010 在目标版本上用于停止当前引导并退出导航。</li>
 * </ul>
 *
 * <p>只发广播，不 force-stop 高德：后者会把整个应用杀掉，用户下次打开要重新冷启动，
 * 而且会丢失"最近目的地"等界面状态；KEY_TYPE 10010 可保留这些界面状态。
 */
public final class AmapControl {

    /** 默认高德车机版包名（官方）；实际目标包在设置里可改，见 Prefs.amapControlPkg。 */
    public static final String PKG = Prefs.AMAP_PKG_OFFICIAL;
    /** 接收器类名在所有 amapauto 衍生包里一致，只有 applicationId 不同。 */
    private static final String RECEIVER =
            "com.autonavi.amapauto.adapter.internal.AmapAutoBroadcastReceiver";
    private static final String ACTION_RECV = "AUTONAVI_STANDARD_BROADCAST_RECV";

    private AmapControl() {
    }

    /** 让高德结束当前导航（对应极简导航卡的 X）。 */
    public static void exitNavigation(Context c) {
        send(c, 10010, null, null, null);
    }

    /**
     * 回家 / 去公司：发起导航。
     *
     * <p>已适配的广播序列：
     * <pre>
     *   10045 EXTRA_TYPE=1(家)/2(公司)   → 取高德保存的地址（GetHomeOrCopInfoAction）
     *   10040 DEST=0(家)/1(公司), IS_START_NAVI=0 → HomeOrCompanyNaviAction 发起导航
     * </pre>
     * 10040 的 DEST 与 10045 的 EXTRA_TYPE 是两套编号，别混。
     *
     * <p><b>v2.1.3：去掉 10031（GoBackground）。</b>用户要求“点回家/公司就拉起
     * 高德车机版并在里面开始回家/公司导航”，人要留在高德里看导航，不再退回桌面。
     * 拉起高德由 HomeActivity 先 openApp、再延迟发本指令（高德的协议接收器是
     * 运行时动态注册的，冷启动头一秒广播会丢，先拉起再发最稳）。
     */
    public static void startHomeNavigation(Context c) {
        send(c, 10045, "EXTRA_TYPE", 1, null);
        send(c, 10040, "DEST", 0, "IS_START_NAVI");
    }

    public static void startCompanyNavigation(Context c) {
        send(c, 10045, "EXTRA_TYPE", 2, null);
        send(c, 10040, "DEST", 1, "IS_START_NAVI");
    }

    /**
     * v1.1.5：第三个快捷入口（自定义地址 / 学校）直接发起导航。
     *
     * <p>协议 KEY_TYPE 10007（标准广播协议：设置终点并开始导航）。字段含义已在高德
     * 9.1.87 APK 的协议表里核对：
     * <ul>
     *   <li>{@code EXTRA_DLAT} / {@code EXTRA_DLON}：终点经纬度，double（GCJ-02，与高德一致）</li>
     *   <li>{@code EXTRA_DNAME}：终点名称（显示在高德目的地栏）</li>
     *   <li>{@code EXTRA_DEV}：偏转标志，0 = 不偏转（坐标已是高德系）</li>
     *   <li>{@code EXTRA_M}：路线策略，-1 = 使用高德当前设置</li>
     * </ul>
     * 起点不传（EXTRA_SLAT/SLON 缺省 0），高德按当前车位规划。
     */
    public static void startCustomNavigation(Context c, String name, double lat, double lon) {
        if (c == null) return;
        Intent i = request(c, 10007).setClassName(targetPkg(c), RECEIVER);
        i.putExtra("EXTRA_DLAT", lat);
        i.putExtra("EXTRA_DLON", lon);
        i.putExtra("EXTRA_DNAME", name == null ? "" : name);
        i.putExtra("EXTRA_DEV", 0);
        i.putExtra("EXTRA_M", -1);
        try {
            c.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.9.30：单独把高德压回后台。
     *
     * <p>10040 会启动高德的导航 Activity；实车验证时立即发的 10031 往往在 Activity
     * 真正起来之前就被处理了，所以用户会看到“切到高德停一下再回来”。在 10040 之后
     * 再补发一次/两次延迟的 10031，可以把它压回后台。只影响前后台，不停止导航。
     */
    public static void goBackground(Context c) {
        send(c, 10031, null, null, null);
    }

    /** 高德 9.1 的昼夜和车辆状态接收器可动态注册，按包名投递。 */
    static Intent request(int key) {
        return request(null, key);
    }

    /** 同上，按当前设置的高德控制包（兼容共存包）投递。 */
    static Intent request(Context c, int key) {
        return new Intent(ACTION_RECV).setPackage(targetPkg(c))
                .putExtra("KEY_TYPE", key).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
    }

    /**
     * @param key      KEY_TYPE
     * @param intKey   可选的 int extra 名（如 EXTRA_TYPE / DEST）
     * @param intValue 该 extra 的值
     * @param flagKey  可选再带一个 0 值 int extra（IS_START_NAVI 固定 0）
     */
    /** 当前控制目标包：读设置，未设置回退官方包。 */
    public static String targetPkg(Context c) {
        return c == null ? PKG : new Prefs(c).getAmapPkg();
    }

    private static void send(Context c, int key, String intKey, Integer intValue, String flagKey) {
        if (c == null) return;
        Intent i = request(c, key).setClassName(targetPkg(c), RECEIVER);
        if (intKey != null && intValue != null) i.putExtra(intKey, intValue.intValue());
        if (flagKey != null) i.putExtra(flagKey, 0);
        try {
            c.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
