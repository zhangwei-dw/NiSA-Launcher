package io.github.ybshayu.ns;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import io.github.ybshayu.ns.diag.FlightLog;

/**
 * Receives BOOT_COMPLETED and starts the launcher.
 *
 * Since HomeActivity is a HOME launcher (category HOME in intent-filter),
 * the system will automatically start it on boot after the home intent
 * is sent. This receiver is a backup for non-standard boot flows.
 *
 * Also handles ACC state changes for wake-up recording in the future.
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";
    private static final String ACTION_QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON";
    private static final String ACTION_HTC_QUICKBOOT = "com.htc.intent.action.QUICKBOOT_POWERON";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;

        String action = intent.getAction();
        Log.i(TAG, "Received: " + action);
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || ACTION_QUICKBOOT.equals(action) || ACTION_HTC_QUICKBOOT.equals(action);
        if (!boot) return;

        /* 开机抢前台优先级：
         * 1) 最先拉起桌面——车机自带桌面开机优先级更高，先把 NiSA 任务栈拿到前台；
         * 2) 再拉保活前台服务（抬进程 adj，防开机内存紧张期被 LMK 回收）；
         * 3) 日志与默认桌面解析放最后异步写，不占抢前台的黄金时间。
         * 之后 HomeActivity 的开机窗口复位（定时 + 失焦即回抢）会把车机桌面的覆盖顶回来。 */
        try {
            Intent homeIntent = new Intent(context, HomeActivity.class);
            homeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            homeIntent.putExtra("fromBoot", true);
            context.startActivity(homeIntent);
        } catch (Exception e) {
            Log.w(TAG, "Failed to start launcher: " + e.getMessage());
        }
        try {
            context.startService(new Intent(context,
                    io.github.ybshayu.ns.data.KeepAliveService.class));
        } catch (Throwable ignored) {
        }
        /* v2.0.1：上次开着无线 ADB 时开机后台恢复（su 改属性 + 重启 adbd，不能占主线程抢前台时间）。 */
        try {
            io.github.ybshayu.ns.data.WirelessAdb.reapplyOnBoot(context);
        } catch (Throwable ignored) {
        }
        // v3.3.2: in the flight log too - the car has no adb.
        // P1-12：开机广播在主线程，改异步落盘避免主线程同步 I/O。
        try {
            FlightLog fl = FlightLog.get(context);
            fl.log("BOOT", "开机自启 " + action);
            fl.flushAsync();
        } catch (Throwable ignored) {
        }
        /* v2.9.13：记录当前默认桌面解析结果，方便确认系统 HOME 偏好是否保留 */
        try {
            Intent hi = new Intent(Intent.ACTION_MAIN);
            hi.addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = context.getPackageManager()
                    .resolveActivity(hi, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            String cur = ri == null ? "null"
                    : ri.activityInfo.packageName + "/" + ri.activityInfo.name;
            FlightLog fl = FlightLog.get(context);
            fl.log("BOOT", "默认桌面解析=" + cur
                    + "（本应用=" + context.getPackageName() + "）");
            fl.flushAsync();
        } catch (Throwable ignored) {
        }
    }
}
