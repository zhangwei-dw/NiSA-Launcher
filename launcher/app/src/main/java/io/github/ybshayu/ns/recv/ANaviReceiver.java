package io.github.ybshayu.ns.recv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.TrafficSignal;

import java.util.ArrayList;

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
 *                           trafficLaneAdvised, ...}]}}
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
    // 10019 Amap state machine {EXTRA_STATE} - 40 = cruising, 15 = navigating
    private static final int KEY_CRUISE_ROAD = 60021;
    private static final int KEY_AMAP_STATE = 10019;

    private final DataHub hub;

    // v3.5.4: raw-frame sampling. The parsed fields are only as good as the
    // guessed field names - the 60073 "dir" semantics are STILL unproven and
    // the 13012 disabled-frame shape is unknown, so both payloads land in the
    // log (throttled) for debugging.
    private long lastTlRawAt, lastLaneRawAt;
    /** v2.9.19：巡航补丁灯组清空日志节流（5 秒），避免过路口时刷屏。 */
    private long lastPackLogAt;

    public ANaviReceiver(DataHub hub) {
        this.hub = hub;
    }

    private static String dumpExtras(Intent it) {
        try {
            android.os.Bundle b = it.getExtras();
            if (b == null) return "null";
            StringBuilder sb = new StringBuilder();
            for (String k : b.keySet()) {
                if (sb.length() > 0) sb.append(' ');
                String s = String.valueOf(b.get(k));
                if (s.length() > 80) s = s.substring(0, 80) + "..";
                sb.append(k).append('=').append(s);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "dump:" + t;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        int keyType = intent.getIntExtra("KEY_TYPE", -1);
        hub.countKeyType(keyType);   // 60s histogram in FlightLog
        if (keyType == KEY_TRAFFIC_LIGHT) {
            // v3.5.4: raw 60073 sample (max once per 5 s - the frame itself
            // arrives at most ~13/min) for the dir-semantics evidence drive
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastTlRawAt > 5000) {
                lastTlRawAt = now;
                hub.logPublic("TL", "原始 " + dumpExtras(intent));
            }
            /* v2.9.19：巡航补丁多方向灯组。
             * 「已导入巡航补丁」的高德在 60073 里额外带 lightsData(JSON) /
             * lightsCount，空灯组时带 clearLights / EXTRA_CLEAR_LIGHTS；
             * 分支语义与 v1.0.4 逐条比对后原样恢复（见 cameraStatus / parseLights）。
             * 非补丁包（lightsCount 缺失 = -1）继续走原来的扁平单灯链路，行为不变。 */
            TrafficSignal[] pack = parseLights(intent.getStringExtra("lightsData"));
            boolean clear = intent.getBooleanExtra("clearLights", false)
                    || intent.getBooleanExtra("EXTRA_CLEAR_LIGHTS", false);
            int count = intExtra(intent, "lightsCount", -1);
            if (!clear && (count != 0 || pack.length > 0)) {
                if (pack.length > 0) {
                    hub.updateTrafficLights(pack, intExtra(intent, "waitRound", 0));
                } else {
                    /* v3.3.3 tolerant extras；补丁包的扁平 status 也是相机编码。 */
                    int status = intExtra(intent, "trafficLightStatus", -1);
                    if (count >= 0) status = cameraStatus(status);
                    hub.updateTrafficLight(status,
                            intExtra(intent, "redLightCountDownSeconds", 0),
                            intExtra(intent, "greenLightLastSecond", 0),
                            intExtra(intent, "dir", 0),
                            intExtra(intent, "waitRound", 0));
                }
            } else {
                if (now - lastPackLogAt > 5000L) {
                    lastPackLogAt = now;
                    hub.logPublic("TL", "巡航补丁：清空灯组");
                }
                hub.updateTrafficLights(TrafficSignal.EMPTY, 0);
            }
        } else if (keyType == KEY_GUIDE) {
            // v3.3.3: this Amap build delivers the usable distance in
            // SEG_REMAIN_DIS - NEXT_SEG_REMAIN_DIS stays 0 for the whole first
            // leg, which is why the banner read "前方 0m"; SEG_REMAIN_DIS
            // carries the usable distance in that case.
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
            /* v1.9.30：高德 10001 自带车辆经纬度（CAR_LATITUDE/CAR_LONGITUDE），
             * 天气跟随城市优先用它；实车是否带值由下一次日志确认。 */
            double carLat = doubleExtra(intent, "CAR_LATITUDE", Double.NaN);
            double carLon = doubleExtra(intent, "CAR_LONGITUDE", Double.NaN);
            if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
                hub.updateCarPosition(carLat, carLon);
            }
            hub.updateGuide(
                    intent.getStringExtra("CUR_ROAD_NAME"),
                    intent.getStringExtra("NEXT_ROAD_NAME"),
                    intent.getStringExtra("NEXT_NEXT_ROAD_NAME"),
                    icon,
                    newIcon,
                    intExtra(intent, "NEXT_NEXT_TURN_ICON", -1),
                    seg,
                    intExtra(intent, "NEXT_SEG_REMAIN_TIME", -1),
                    intExtra(intent, "ROUTE_REMAIN_DIS", -1),
                    intExtra(intent, "ROUTE_REMAIN_TIME", -1),
                    intExtra(intent, "LIMITED_SPEED", 0),
                    intExtra(intent, "CAMERA_DIST", -1),
                    intExtra(intent, "CAMERA_TYPE", -1),
                    camSpeed,
                    intExtra(intent, "CUR_SPEED", -1),
                    intExtra(intent, "CAR_DIRECTION", -1),
                    intExtra(intent, "ROUTE_ALL_DIS", -1),
                    intExtra(intent, "ROUTE_ALL_TIME", -1),
                    intExtra(intent, "ROUNG_ABOUT_NUM", 0));
        } else if (keyType == KEY_LANE) {
            // v3.5.4: raw 13012 sample (max once per 10 s) - shows what the
            // disabled/invalid frames really look like
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastLaneRawAt > 10000) {
                lastLaneRawAt = now;
                String laneJson = intent.getStringExtra("EXTRA_DRIVE_WAY");
                hub.logPublic("LANE", "原始 " + (laneJson == null ? "null"
                        : laneJson.length() > 400 ? laneJson.substring(0, 400) + ".."
                        : laneJson));
            }
            parseLanes(intent.getStringExtra("EXTRA_DRIVE_WAY"));
        } else if (keyType == KEY_TMC) {
            parseTmc(intent.getStringExtra("EXTRA_TMC_SEGMENT"));
        } else if (keyType == KEY_CRUISE_ROAD) {
            hub.updateCruiseRoad(intent.getStringExtra("curRoadName"));
        } else if (keyType == KEY_AMAP_STATE) {
            hub.updateAmapState(intExtra(intent, "EXTRA_STATE", -1));
        }
    }

    // ---------------------------------------------------------------- extras

    /** v3.3.3: extras arrive as int, string or float depending on the build. */
    private static int intExtra(Intent it, String key, int def) {
        try {
            return it.getIntExtra(key, def);
        } catch (Throwable t) {
            return numExtra(it, key, def);
        }
    }

    private static int numExtra(Intent it, String key, int def) {
        try {
            String s = it.getStringExtra(key);
            if (s != null) return (int) Float.parseFloat(s.trim());
        } catch (Throwable ignored) {
        }
        return def;
    }

    /** v1.9.30: double extras (CAR_LATITUDE/CAR_LONGITUDE) - string/double/float/int tolerant. */
    private static double doubleExtra(Intent it, String key, double def) {
        /* 先试字符串：getDoubleExtra 遇到字符串 extra 会直接返回默认值而不抛异常，
         * 如果放在前面，字符串分支就永远走不到。 */
        try {
            String s = it.getStringExtra(key);
            if (s != null) return Double.parseDouble(s.trim());
        } catch (Throwable ignored) {
        }
        try {
            return it.getDoubleExtra(key, def);
        } catch (Throwable ignored) {
        }
        try {
            return it.getFloatExtra(key, (float) def);
        } catch (Throwable ignored) {
        }
        try {
            return it.getIntExtra(key, (int) def);
        } catch (Throwable ignored) {
        }
        return def;
    }

    // ------------------------------------------------- v2.9.19 巡航补丁灯组

    /**
     * 巡航补丁的相机灯态编码 → 桌面统一灯态（1 红 / 4 绿）。
     * 0=红，1/2=绿，其余原样透传（例如 -1 无效、原生 4 绿）。
     * 与 v1.0.4 反编译结果逐分支一致。
     */
    private static int cameraStatus(int status) {
        if (status == 0) return 1;
        if (status == 1 || status == 2) return 4;
        return status;
    }

    /**
     * lightsData JSON：[{"status":0,"countdown":17,"dir":1,"waitNum":0,"showType":0}, ...]
     * dir: 1 左转 / 2 直行 / 3 右转，其余 = 未知（会被 visible() 过滤）。
     * countdown<=0 记 -1（秒数未提供，valid() 仍保留灯态）。
     */
    private static TrafficSignal[] parseLights(String json) {
        if (json == null || json.length() == 0) return TrafficSignal.EMPTY;
        try {
            JSONArray arr = new JSONArray(json);
            ArrayList<TrafficSignal> out = new ArrayList<TrafficSignal>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                int dir = o.optInt("dir", 0);
                int direction = dir == 1 ? TrafficSignal.LEFT
                        : dir == 2 ? TrafficSignal.STRAIGHT
                        : dir == 3 ? TrafficSignal.RIGHT : TrafficSignal.UNKNOWN;
                int sec = o.optInt("countdown", -1);
                TrafficSignal s = new TrafficSignal(direction,
                        cameraStatus(o.optInt("status", -1)), sec > 0 ? sec : -1);
                if (s.valid()) out.add(s);
            }
            return out.toArray(new TrafficSignal[out.size()]);
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "lights parse: " + t);
            return TrafficSignal.EMPTY;
        }
    }

    // ---------------------------------------------------------------- TMC

    /**
     * v3.3.3: 13011 EXTRA_TMC_SEGMENT - per-segment traffic on the route ahead.
     * Field names support snake/camel fallbacks; the raw payload is logged
     * by DataHub.updateTmc so a real-car run can confirm them.
     */
    private boolean tmcRawLogged;

    private void parseTmc(String json) {
        if (json == null || json.length() == 0) return;
        if (!tmcRawLogged) {
            // one-off: pins the real field names down from a car log
            tmcRawLogged = true;
            hub.logPublic("TMC", "原始 " + (json.length() > 400
                    ? json.substring(0, 400) + "…" : json));
        }
        try {
            JSONObject root = new JSONObject(json);
            boolean enabled = optBool(root, true,
                    "tmc_segment_enabled", "tmcSegmentEnabled");
            int finish = optInt(root, -1, "finish_distance", "finishDistance");
            int residual = optInt(root, -1, "residual_distance", "residualDistance");
            int total = optInt(root, -1, "total_distance", "totalDistance");
            DataHub.TmcSeg[] segs = new DataHub.TmcSeg[0];
            if (enabled) {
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
            hub.updateTmc(enabled, finish, residual, total, segs);
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "tmc parse: " + t);
        }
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

    private void parseLanes(String json) {
        if (json == null) return;
        try {
            JSONObject root = new JSONObject(json);
            // v2.6.0 (DUOGU parity): the payload carries a master switch.
            // v3.5.4: a disabled frame no longer wipes the bar - real-car
            // log-20260916 shows valid/disabled frames alternating every
            // 20~60 s, and wiping on each disabled frame is what made the
            // lane card blink away. The 120 s freshness gate in HomeActivity
            // is the single place that hides the card.
            if (!root.optBoolean("drive_way_enabled", true)) {
                return;
            }
            JSONArray arr = root.getJSONArray("drive_way_info");
            DataHub.Lane[] lanes = new DataHub.Lane[arr.length()];
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                DataHub.Lane l = new DataHub.Lane();
                l.number = o.optInt("drive_way_number", i);
                l.type = o.optInt("trafficLaneType", -1);
                // v2.4.0: the real per-lane turn icon (trafficLaneType is
                // useless on this Amap build - only ever -1/0)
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
            hub.updateLanes(lanes);
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "lane parse: " + t);
        }
    }
}
