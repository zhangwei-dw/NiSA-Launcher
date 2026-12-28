package io.github.ybshayu.ns.recv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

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
    // 10019 EXTRA_STATE: 8/9 guide, 10/12 simulation, 13/14 TTS, 40 alive.
    private static final int KEY_CRUISE_ROAD = 60021;
    private static final int KEY_AMAP_STATE = 10019;
    private static final int KEY_VEHICLE_REQUEST = 10016;
    private static final int KEY_DAY_NIGHT_REQUEST = 60020;

    private final DataHub hub;

    public ANaviReceiver(DataHub hub) {
        this.hub = hub;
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
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        int keyType = intExtra(intent, "KEY_TYPE", -1);
        if (keyType <= 0) return;
        hub.onAmapFrameReceived(keyType == KEY_DAY_NIGHT_REQUEST);
        hub.countKeyType(keyType);
        String testSession = textExtra(intent, "NISA_TEST_SESSION");
        if (testSession != null) hub.logPublic("TEST", "回放测试=" + testSession + " KEY_TYPE=" + keyType);
        if (keyType == KEY_VEHICLE_REQUEST) {
            // 只有明确的类型 0 查询大灯。类型 1 询问的是另一项车辆状态。
            double type = doubleExtra(intent, "EXTRA_TYPE", -1);
            hub.logPublic("DN", "车辆状态查询 10016 EXTRA_TYPE=" + type);
            if (type == 0) hub.onAmapHeadlightRequest();
        } else if (keyType == KEY_TRAFFIC_LIGHT) {
            if (hub.loggingEnabled()) {
                hub.logPublic("TL", "原始 " + dumpExtras(intent, 4096));
            }
            /* v3.10.0：补丁帧的 CameraLightInfo 语义（0=红、1/2=绿，dir=1/2/3）
             * 和原厂导航帧（1=红、4=绿）不同，必须先分流；否则会把补丁绿灯当红灯，
             * 并把补丁红灯（0）当成无效帧丢掉。 */
            if (DataHub.isPatchedFrame(intent)) {
                hub.updatePatchedTrafficLight(intent);
            } else {
                // v3.3.3: tolerant extras. getIntExtra returned the default
                // (-1 = "no light") whenever the value arrived as a string, which
                // actively blanked a lamp we already knew about.
                int status = intExtra(intent, "trafficLightStatus", Integer.MIN_VALUE);
                if (status == Integer.MIN_VALUE) {
                    hub.logPublic("TL", "标准单灯缺少有效状态");
                    return;
                }
                hub.updateTrafficLight(status,
                        intExtra(intent, "redLightCountDownSeconds", 0),
                        intExtra(intent, "greenLightLastSecond", 0),
                        intExtra(intent, "dir", 0),
                        intExtra(intent, "waitRound", 0));
            }
            hub.notePatchedFrame(intent);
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
                    textExtra(intent, "CUR_ROAD_NAME"),
                    textExtra(intent, "NEXT_ROAD_NAME"),
                    textExtra(intent, "NEXT_NEXT_ROAD_NAME"),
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
            String laneJson = textExtra(intent, "EXTRA_DRIVE_WAY");
            if (hub.loggingEnabled()) {
                hub.logPublic("LANE", "原始 " + (laneJson == null ? "null"
                        : laneJson.length() > 8192 ? laneJson.substring(0, 8192)
                                + " [截断，原始字符数=" + laneJson.length() + "]" : laneJson));
            }
            parseLanes(laneJson);
        } else if (keyType == KEY_TMC) {
            parseTmc(textExtra(intent, "EXTRA_TMC_SEGMENT"));
        } else if (keyType == KEY_CRUISE_ROAD) {
            hub.updateCruiseRoad(textExtra(intent, "curRoadName"));
        } else if (keyType == KEY_AMAP_STATE) {
            int state = intExtra(intent, "EXTRA_STATE", -1);
            if (state == 201 || intent.hasExtra("EXTRA_SETTING_RESULT_BACKGROUND_DOG")) {
                hub.logPublic("AMAP_SETTING", "高德播报开关回复 " + dumpExtras(intent));
            } else if (state >= 0) {
                hub.updateAmapState(state);
            }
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
        if (json == null) {
            hub.noteLaneFrame("缺少数据", 0);
            return;
        }
        try {
            JSONObject root = new JSONObject(json);
            // DataHub debounces short gaps and expires the bar if disabled persists.
            if (!root.optBoolean("drive_way_enabled", true)) {
                hub.noteLaneFrame("未启用", 0);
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
            hub.noteLaneFrame(lanes.length == 0 ? "清除" : "有效", lanes.length);
            hub.updateLanes(lanes);
        } catch (Throwable t) {
            hub.noteLaneFrame("解析失败", 0);
            hub.logPublic("LANE", "解析失败 " + t);
            android.util.Log.w("ANavi", "lane parse: " + t);
        }
    }
}
