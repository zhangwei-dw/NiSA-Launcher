package io.github.ybshayu.ns.recv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;

import io.github.ybshayu.ns.data.DataHub;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * AUTONAVI_STANDARD_BROADCAST_SEND dispatcher.
 *
 * Verified against the 0910 real-car log:
 *   60073  traffic light  {dir, greenLightLastSecond, redLightCountDownSeconds,
 *                          trafficLightStatus, waitRound}
 *   10001  nav guide      {CUR_ROAD_NAME, CUR_SPEED, ICON, NEW_ICON,
 *                          NEXT_ROAD_NAME, NEXT_SEG_REMAIN_DIS/TIME,
 *                          ROUTE_REMAIN_DIS/TIME, LIMITED_SPEED, CAMERA_*}
 *   13012  lane guidance  {EXTRA_DRIVE_WAY = {"drive_way_info":[
 *                          {drive_way_number, trafficLaneType,
 *                           trafficLaneAdvised, ...]}}
 *
 * P0-3（性能）：三参构造函数启用后台解析线程——onReceive 在主线程仅触发
 * Bundle 的惰性解包，JSON / extras / 日志格式化全部在 "nisa-nav-rx" 后台线程完成，
 * 再把不可变快照 post 回主线程写入 DataHub（状态仍只在主线程变更，零可见性风险）。
 * 单参构造函数保持旧同步语义，供 tools/amap_acceptance 验收工具使用。
 */
public class ANaviReceiver extends BroadcastReceiver {

    public static final String ACTION = "AUTONAVI_STANDARD_BROADCAST_SEND";

    private static final int KEY_TRAFFIC_LIGHT = 60073;
    private static final int KEY_GUIDE = 10001;
    private static final int KEY_LANE = 13012;
    // v3.3.3: TMC segment (traffic on the route ahead) - arrives 25~60 times a
    // minute while navigating and was previously dropped entirely
    private static final int KEY_TMC = 13011;
    // v2.6.0 (verified in the 0910/0911 real-car probe logs):
    // 60021 cruise road name {curRoadName} - pushed while cruising only
    // 10019 EXTRA_STATE: 8/9 guide, 10/12 simulation, 13/14 TTS, 40 alive.
    private static final int KEY_CRUISE_ROAD = 60021;
    private static final int KEY_AMAP_STATE = 10019;
    private static final int KEY_VEHICLE_REQUEST = 10016;
    private static final int KEY_DAY_NIGHT_REQUEST = 60020;

    private final DataHub hub;
    /** P0-3：解析线程；为 null 时走同步路径（验收工具/单测沿用旧语义）。 */
    private final Handler rx;
    private final Handler main;

    public ANaviReceiver(DataHub hub) {
        this(hub, null, null);
    }

    public ANaviReceiver(DataHub hub, Handler rxHandler, Handler mainHandler) {
        this.hub = hub;
        this.rx = rxHandler;
        this.main = mainHandler;
    }

    private static String dumpExtras(Intent it) {
        return dumpExtras(it, 80);
    }

    private static String dumpExtras(Intent it, int cap) {
        try {
            android.os.Bundle b = it.getExtras();
            if (b == null) return "null";
            StringBuilder sb = new StringBuilder();
            for (String k : b.keySet()) {
                if (sb.length() > 0) sb.append(' ');
                String s = String.valueOf(b.get(k));
                if (s.length() > cap) s = s.substring(0, cap) + "..";
                sb.append(k).append('=').append(s);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "dump:" + t;
        }
    }

    @Override
    public void onReceive(final Context context, final Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        if (rx == null) {
            process(intent, true);
            return;
        }
        /* 主线程只触发跨进程 Bundle 的一次性惰性解包，解析/JSON 全部去后台线程。 */
        try {
            intent.getExtras();
        } catch (Throwable ignored) {
        }
        if (!rx.post(new Runnable() {
            public void run() {
                process(intent, false);
            }
        })) {
            process(intent, true);   // 线程已退出（停止中）：退回同步，不丢帧
        }
    }

    /** P0-3：状态更新统一回主线程（同步路径直接执行，保持旧语义）。 */
    private void apply(boolean sync, Runnable r) {
        if (sync || main == null) r.run();
        else main.post(r);
    }

    private Runnable withFrameStart(final int keyType, final Runnable body) {
        return new Runnable() {
            public void run() {
                hub.onAmapFrameReceived(keyType == KEY_DAY_NIGHT_REQUEST);
                body.run();
            }
        };
    }

    private void process(Intent intent, boolean sync) {
        int keyType = intExtra(intent, "KEY_TYPE", -1);
        if (keyType <= 0) return;
        hub.countKeyType(keyType);
        String testSession = textExtra(intent, "NISA_TEST_SESSION");
        if (testSession != null) hub.logPublic("TEST", "回放测试=" + testSession + " KEY_TYPE=" + keyType);
        if (keyType == KEY_VEHICLE_REQUEST) {
            // 只有明确的类型 0 查询大灯。类型 1 询问的是另一项车辆状态。
            final double type = doubleExtra(intent, "EXTRA_TYPE", -1);
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                    hub.logPublic("DN", "车辆状态查询 10016 EXTRA_TYPE=" + type);
                    if (type == 0) hub.onAmapHeadlightRequest();
                }
            }));
        } else if (keyType == KEY_TRAFFIC_LIGHT) {
            final boolean logOn = hub.loggingEnabled();
            final String raw = logOn ? dumpExtras(intent, 4096) : null;
            /* P0-3：lightsData 只解析一次（原 updatePatchedTrafficLight + notePatchedFrame 各解析一遍）。 */
            final DataHub.PatchedFrame pf = DataHub.parsePatchedFrame(intent);
            final boolean patched = pf.patched;
            final int stdStatus = intExtra(intent, "trafficLightStatus", Integer.MIN_VALUE);
            final int redLeft = intExtra(intent, "redLightCountDownSeconds", 0);
            final int greenLast = intExtra(intent, "greenLightLastSecond", 0);
            final int dir = intExtra(intent, "dir", 0);
            final int waitRound = intExtra(intent, "waitRound", 0);
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                    if (logOn) hub.logPublic("TL", "原始 " + raw);
                    /* v3.10.0：补丁帧的 CameraLightInfo 语义（0=红、1/2=绿，dir=1/2/3）
                     * 和原厂导航帧（1=红、4=绿）不同，必须先分流。 */
                    if (patched) {
                        hub.applyPatchedTrafficLight(pf);
                    } else {
                        // v3.3.3: tolerant extras. getIntExtra returned the default
                        // (-1 = "no light") whenever the value arrived as a string.
                        if (stdStatus == Integer.MIN_VALUE) {
                            hub.logPublic("TL", "标准单灯缺少有效状态");
                            return;
                        }
                        hub.updateTrafficLight(stdStatus, redLeft, greenLast, dir, waitRound);
                    }
                    hub.notePatchedFrame(pf);
                }
            }));
        } else if (keyType == KEY_GUIDE) {
            // v3.3.3: this Amap build delivers the usable distance in SEG_REMAIN_DIS.
            int seg = intExtra(intent, "NEXT_SEG_REMAIN_DIS", -1);
            int segAlt = intExtra(intent, "SEG_REMAIN_DIS", -1);
            if (seg <= 0 && segAlt > 0) seg = segAlt;
            /* v1.9.11：个别高德版本用 65/66 表示左前/右前 */
            int icon = intExtra(intent, "ICON", -1);
            int newIcon = intExtra(intent, "NEW_ICON", -1);
            if (icon == 65) icon = 4; else if (icon == 66) icon = 5;
            if (newIcon == 65) newIcon = 4; else if (newIcon == 66) newIcon = 5;
            /* v1.9.11：CAMERA_SPEED < 20 视为无效，别拿 0/1 当限速显示 */
            int camSpeed = intExtra(intent, "CAMERA_SPEED", -1);
            if (camSpeed < 20) camSpeed = -1;
            final double carLat = doubleExtra(intent, "CAR_LATITUDE", Double.NaN);
            final double carLon = doubleExtra(intent, "CAR_LONGITUDE", Double.NaN);
            final String curRoad = textExtra(intent, "CUR_ROAD_NAME");
            final String nextRoad = textExtra(intent, "NEXT_ROAD_NAME");
            final String nextNextRoad = textExtra(intent, "NEXT_NEXT_ROAD_NAME");
            final int fIcon = icon;
            final int fNewIcon = newIcon;
            final int fNextNextTurn = intExtra(intent, "NEXT_NEXT_TURN_ICON", -1);
            final int fSeg = seg;
            final int fNextSegTime = intExtra(intent, "NEXT_SEG_REMAIN_TIME", -1);
            final int fRouteRemainDis = intExtra(intent, "ROUTE_REMAIN_DIS", -1);
            final int fRouteRemainTime = intExtra(intent, "ROUTE_REMAIN_TIME", -1);
            final int fLimitedSpeed = intExtra(intent, "LIMITED_SPEED", 0);
            final int fCamDist = intExtra(intent, "CAMERA_DIST", -1);
            final int fCamType = intExtra(intent, "CAMERA_TYPE", -1);
            final int fCamSpeed = camSpeed;
            final int fCurSpeed = intExtra(intent, "CUR_SPEED", -1);
            final int fCarDir = intExtra(intent, "CAR_DIRECTION", -1);
            final int fRouteAllDis = intExtra(intent, "ROUTE_ALL_DIS", -1);
            final int fRouteAllTime = intExtra(intent, "ROUTE_ALL_TIME", -1);
            final int fRoundabout = intExtra(intent, "ROUNG_ABOUT_NUM", 0);
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                    if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
                        hub.updateCarPosition(carLat, carLon);
                    }
                    hub.updateGuide(curRoad, nextRoad, nextNextRoad, fIcon, fNewIcon,
                            fNextNextTurn, fSeg, fNextSegTime, fRouteRemainDis,
                            fRouteRemainTime, fLimitedSpeed, fCamDist, fCamType,
                            fCamSpeed, fCurSpeed, fCarDir, fRouteAllDis,
                            fRouteAllTime, fRoundabout);
                }
            }));
        } else if (keyType == KEY_LANE) {
            final String laneJson = textExtra(intent, "EXTRA_DRIVE_WAY");
            final boolean logOn = hub.loggingEnabled();
            final String laneLog = logOn
                    ? (laneJson == null ? "null"
                    : laneJson.length() > 8192 ? laneJson.substring(0, 8192)
                    + " [截断，原始字符数=" + laneJson.length() + "]" : laneJson)
                    : null;
            final LaneParse lp = parseLanesJson(laneJson);
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                    if (logOn) hub.logPublic("LANE", "原始 " + laneLog);
                    if (lp.error != null) {
                        hub.noteLaneFrame("解析失败", 0);
                        hub.logPublic("LANE", "解析失败 " + lp.error);
                        android.util.Log.w("ANavi", "lane parse: " + lp.error);
                        return;
                    }
                    hub.noteLaneFrame(lp.outcome, lp.count);
                    if (lp.lanes != null) hub.updateLanes(lp.lanes);
                }
            }));
        } else if (keyType == KEY_TMC) {
            final String tmcJson = textExtra(intent, "EXTRA_TMC_SEGMENT");
            final String rawLog = (!tmcRawLogged && tmcJson != null && tmcJson.length() > 0)
                    ? "原始 " + (tmcJson.length() > 400 ? tmcJson.substring(0, 400) + "…" : tmcJson)
                    : null;
            if (!tmcRawLogged && tmcJson != null && tmcJson.length() > 0) tmcRawLogged = true;
            final TmcParse tp = parseTmcJson(tmcJson);
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                    if (rawLog != null) hub.logPublic("TMC", rawLog);
                    if (tp != null) {
                        hub.updateTmc(tp.enabled, tp.finish, tp.residual, tp.total, tp.segs);
                    }
                }
            }));
        } else if (keyType == KEY_CRUISE_ROAD) {
            final String road = textExtra(intent, "curRoadName");
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                    hub.updateCruiseRoad(road);
                }
            }));
        } else if (keyType == KEY_AMAP_STATE) {
            final int state = intExtra(intent, "EXTRA_STATE", -1);
            final boolean settingReply = intent.hasExtra("EXTRA_SETTING_RESULT_BACKGROUND_DOG");
            final String dump = (state == 201 || settingReply) ? dumpExtras(intent) : null;
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                    if (state == 201 || settingReply) {
                        hub.logPublic("AMAP_SETTING", "高德播报开关回复 " + dump);
                    } else if (state >= 0) {
                        hub.updateAmapState(state);
                    }
                }
            }));
        } else {
            apply(sync, withFrameStart(keyType, new Runnable() {
                public void run() {
                }
            }));
        }
    }

    // ---------------------------------------------------------------- extras

    private static Object extra(Intent intent, String key) {
        try {
            android.os.Bundle extras = intent.getExtras();
            return extras == null ? null : extras.get(key);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static String textExtra(Intent intent, String key) {
        Object value = extra(intent, key);
        return value instanceof String ? (String) value : null;
    }

    public static int intExtra(Intent intent, String key, int fallback) {
        double number = doubleExtra(intent, key, Double.NaN);
        return number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE ? (int) number : fallback;
    }

    private static double doubleExtra(Intent intent, String key, double fallback) {
        Object value = extra(intent, key);
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (!(value instanceof String)) return fallback;
        try {
            return Double.parseDouble(((String) value).trim());
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    // ---------------------------------------------------------------- 解析（后台线程执行，纯计算）

    private boolean tmcRawLogged;

    /** 13012 车道 JSON 的解析结果（不可变快照，post 回主线程消费）。 */
    private static final class LaneParse {
        String outcome;
        int count;
        DataHub.Lane[] lanes;
        String error;
    }

    private static final class TmcParse {
        boolean enabled;
        int finish, residual, total;
        DataHub.TmcSeg[] segs;
    }

    private static int optInt(JSONObject o, int def, String... keys) {
        for (String k : keys) {
            Object v = o.opt(k);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try {
                    return (int) Float.parseFloat(((String) v).trim());
                } catch (Throwable ignored) {
                }
            }
        }
        return def;
    }

    private static boolean optBool(JSONObject o, boolean def, String... keys) {
        for (String k : keys) {
            Object v = o.opt(k);
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof String) return Boolean.parseBoolean(((String) v).trim());
        }
        return def;
    }

    /**
     * v3.3.3: 13011 EXTRA_TMC_SEGMENT - per-segment traffic on the route ahead.
     * 解析失败返回 null（原实现只打 warning、不更新状态）。
     */
    private static TmcParse parseTmcJson(String json) {
        if (json == null || json.length() == 0) return null;
        try {
            JSONObject root = new JSONObject(json);
            TmcParse r = new TmcParse();
            r.enabled = optBool(root, true,
                    "tmc_segment_enabled", "tmcSegmentEnabled");
            r.finish = optInt(root, -1, "finish_distance", "finishDistance");
            r.residual = optInt(root, -1, "residual_distance", "residualDistance");
            r.total = optInt(root, -1, "total_distance", "totalDistance");
            DataHub.TmcSeg[] segs = new DataHub.TmcSeg[0];
            if (r.enabled) {
                JSONArray arr = root.optJSONArray("tmc_info");
                if (arr == null) arr = root.optJSONArray("tmcInfo");
                if (arr != null) {
                    segs = new DataHub.TmcSeg[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        DataHub.TmcSeg s = new DataHub.TmcSeg();
                        if (o != null) {
                            s.distance = optInt(o, 0, "tmc_segment_distance",
                                    "tmcSegmentDistance");
                            s.percent = optInt(o, 0, "tmc_segment_percent",
                                    "tmcSegmentPercent");
                            s.status = optInt(o, 0, "tmc_status", "tmcStatus",
                                    "tmc_segment_status");
                            s.number = optInt(o, 0, "tmc_segment_number",
                                    "tmcSegmentNumber");
                        }
                        segs[i] = s;
                    }
                }
            }
            r.segs = segs;
            return r;
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "tmc parse: " + t);
            return null;
        }
    }

    private static LaneParse parseLanesJson(String json) {
        LaneParse r = new LaneParse();
        if (json == null) {
            r.outcome = "缺少数据";
            return r;
        }
        try {
            JSONObject root = new JSONObject(json);
            // DataHub debounces short gaps and expires the bar if disabled persists.
            if (!root.optBoolean("drive_way_enabled", true)) {
                r.outcome = "未启用";
                return r;
            }
            JSONArray arr = root.getJSONArray("drive_way_info");
            DataHub.Lane[] lanes = new DataHub.Lane[arr.length()];
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                DataHub.Lane l = new DataHub.Lane();
                l.number = o.optInt("drive_way_number", i);
                l.type = o.optInt("trafficLaneType", -1);
                // v2.4.0: the real per-lane turn icon
                String back = o.optString("drive_way_lane_Back_icon", "-1");
                try {
                    l.backIcon = Integer.parseInt(back.trim());
                } catch (NumberFormatException e) {
                    l.backIcon = -1;
                }
                l.advised = o.optBoolean("trafficLaneAdvised", false);
                l.updatedMs = android.os.SystemClock.elapsedRealtime();
                lanes[i] = l;
            }
            // v2.6.0 (DUOGU parity): render in road order, not payload order
            java.util.Arrays.sort(lanes, new java.util.Comparator<DataHub.Lane>() {
                public int compare(DataHub.Lane a, DataHub.Lane b) {
                    return a.number - b.number;
                }
            });
            r.outcome = lanes.length == 0 ? "清除" : "有效";
            r.count = lanes.length;
            r.lanes = lanes;
        } catch (Throwable t) {
            r.error = String.valueOf(t);
        }
        return r;
    }
}
