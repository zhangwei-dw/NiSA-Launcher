package io.github.ybshayu.ns.amapcheck;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.view.View;
import io.github.ybshayu.ns.HsaeService;
import io.github.ybshayu.ns.binder.SettingsClient;
import io.github.ybshayu.ns.binder.SourceClient;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.TrafficLightMux;
import io.github.ybshayu.ns.data.TrafficSignal;
import io.github.ybshayu.ns.diag.FlightLog;
import io.github.ybshayu.ns.recv.ANaviReceiver;
import io.github.ybshayu.ns.ui.LaneStripView;
import io.github.ybshayu.ns.ui.home.NavPanels;
import io.github.ybshayu.ns.ui.home.NavZone;
import io.github.ybshayu.ns.ui.home.TrafficSignalStrip;
import io.github.ybshayu.ns.ui.minim.MinimNavCard;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class InteropCheck extends Instrumentation {
    private final StringBuilder report = new StringBuilder();
    private Context context;
    private int count;
    private Throwable failure;
    private String observation;
    private static final String THREE_LIGHTS = "[{\"status\":1,\"countdown\":7,\"dir\":1,\"waitNum\":0,\"showType\":0},"
            + "{\"status\":1,\"countdown\":6,\"dir\":2,\"waitNum\":0,\"showType\":0},"
            + "{\"status\":1,\"countdown\":7,\"dir\":3,\"waitNum\":0,\"showType\":0}]";
    private static final String RED_LIGHTS = "[{\"status\":0,\"countdown\":38,\"dir\":1,\"waitNum\":0,\"showType\":0},"
            + "{\"status\":0,\"countdown\":39,\"dir\":2,\"waitNum\":0,\"showType\":0},"
            + "{\"status\":0,\"countdown\":38,\"dir\":3,\"waitNum\":0,\"showType\":0}]";
    private static final String THREE_LANES = "{\"drive_way_info\":["
            + "{\"drive_way_number\":0,\"trafficLaneType\":-1,\"drive_way_lane_Back_icon\":\"17\",\"trafficLaneAdvised\":false},"
            + "{\"drive_way_number\":1,\"trafficLaneType\":-1,\"drive_way_lane_Back_icon\":\"15\",\"trafficLaneAdvised\":false},"
            + "{\"drive_way_number\":2,\"trafficLaneType\":-1,\"drive_way_lane_Back_icon\":\"18\",\"trafficLaneAdvised\":false}]}";

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        observation = arguments == null ? null : arguments.getString("observe");
        start();
    }

    private void observeMap() {
        final long started = SystemClock.elapsedRealtime();
        final TreeMap<Integer, Integer> totals = new TreeMap<Integer, Integer>();
        BroadcastReceiver monitor = new BroadcastReceiver() {
            @Override public void onReceive(Context target, Intent intent) {
                int key = intent.getIntExtra("KEY_TYPE", -1);
                Integer previous = totals.get(key);
                totals.put(key, previous == null ? 1 : previous + 1);
                Bundle extras = intent.getExtras();
                if (extras == null) return;
                StringBuilder line = new StringBuilder();
                for (String name : extras.keySet()) {
                    if (name.startsWith("EXTRA_SETTING_") || name.equals("EXTRA_STATE")
                            || (key == 10016 && name.equals("EXTRA_TYPE"))
                            || name.equals("EXTRA_STATUS_DETAILS") || name.equals("EXTRA_RESPONSE_CODE")
                            || name.equals("ROUTE_REMAIN_DIS") || name.equals("ROUTE_ALL_DIS")
                            || name.equals("lightsData") || name.equals("trafficLightStatus")
                            || name.equals("EXTRA_DRIVE_WAY")) {
                        line.append(' ').append(name).append('=').append(extras.get(name));
                    }
                }
                if (line.length() == 0 && previous != null) return;
                report.append(SystemClock.elapsedRealtime() - started).append("ms KEY_TYPE=")
                        .append(key).append(line).append('\n');
            }
        };
        report.append("Observation ").append(observation).append(" time=")
                .append(System.currentTimeMillis()).append('\n');
        context.registerReceiver(monitor, new IntentFilter(ANaviReceiver.ACTION));
        context.sendBroadcast(frame(10019).putExtra("EXTRA_STATE", 40));
        context.sendBroadcast(frame(60021).putExtra("curRoadName", "回放巡航道路"));
        context.sendBroadcast(frame(60073).putExtra("lightsData", RED_LIGHTS)
                .putExtra("lightsCount", 3));
        try {
            SystemClock.sleep(2000);
            report.append("2000ms query 12007 EXTRA_SETTING_TYPE=1\n");
            context.sendBroadcast(new Intent("AUTONAVI_STANDARD_BROADCAST_RECV")
                    .setPackage("com.autonavi.amapauto").addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                    .putExtra("KEY_TYPE", 12007).putExtra("EXTRA_SETTING_TYPE", 1));
            SystemClock.sleep(14000);
        } finally {
            context.unregisterReceiver(monitor);
        }
        waitForIdleSync();
        report.append("received=").append(totals).append('\n');
        Bundle result = new Bundle();
        result.putString("stream", report.toString());
        finish(Activity.RESULT_OK, result);
    }

    private void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        count++;
        report.append("PASS ").append(description).append('\n');
    }

    private DataHub newHub(Context target) throws Exception {
        Constructor<DataHub> constructor = DataHub.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        return constructor.newInstance(target);
    }

    private Object field(Object owner, String name) throws Exception {
        Field declared = owner.getClass().getDeclaredField(name);
        declared.setAccessible(true);
        return declared.get(owner);
    }

    private Intent frame(int key) {
        return new Intent(ANaviReceiver.ACTION).putExtra("KEY_TYPE", key)
                .putExtra("NISA_TEST_SESSION", "isolated-amap-r4");
    }

    private void cruise(DataHub hub) {
        hub.updateGuide("测试道路", "", "", 0, 0, -1, -1, -1, 0, 0,
                0, -1, -1, -1, 48, 217, 0, 0, 0);
        hub.updateAmapState(40);
    }

    private void render(View view, int width, int height, String name) throws Exception {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(0xFF243342);
        view.draw(canvas);
        File directory = new File(context.getFilesDir(), "amapcheck");
        directory.mkdirs();
        FileOutputStream output = new FileOutputStream(new File(directory, name + ".png"));
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
        output.close();
        bitmap.recycle();
    }

    private void lightChecks() throws Exception {
        DataHub hub = newHub(context);
        cruise(hub);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        receiver.onReceive(context, frame(60073).putExtra("lightsData", THREE_LIGHTS).putExtra("lightsCount", 3));
        check(hub.trafficSignals().length == 3, "real-car three-light payload decoded");
        receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 1)
                .putExtra("redLightCountDownSeconds", 34).putExtra("dir", 4));
        check(hub.trafficSignals().length == 3, "standard single frame does not overwrite live three lights");
        for (TrafficSignal signal : hub.trafficSignals()) {
            check(signal.status == 4, "cruise patch green retained for direction " + signal.direction);
        }
        TrafficSignalStrip strip = new TrafficSignalStrip(context);
        strip.update(hub);
        check(strip.getContentDescription().toString().contains("左转")
                && strip.getContentDescription().toString().contains("直行")
                && strip.getContentDescription().toString().contains("右转"), "UI exposes all three directions");
        render(strip, 480, 100, "three-lights-after-single");
        receiver.onReceive(context, frame(60073).putExtra("lightsData", "[broken").putExtra("lightsCount", 3));
        check(hub.trafficSignals().length == 3, "malformed patch does not erase valid lights");
        hub.updateTrafficLight(-1, 0, 0, 0, 0);
        check(hub.trafficSignals().length == 3, "single-source clear does not erase valid patch");
        hub.updateTrafficLight(1, 34, 0, 4, 0);
        receiver.onReceive(context, frame(60073).putExtra("lightsData", "[]").putExtra("lightsCount", 0));
        check(hub.trafficSignals().length == 1 && !hub.tl.patched && hub.tl.status == 1,
                "patch clear falls back to fresh standard red");
        hub.clearNavigation();
        check(hub.trafficSignals().length == 0, "explicit navigation exit clears both sources");
        receiver.onReceive(context, frame(60073).putExtra("lightsData",
                "[{\"status\":0,\"countdown\":30,\"dir\":2}]").putExtra("lightsCount", 1));
        check(hub.trafficSignals().length == 1 && hub.tl.status == 1,
                "patch status 0 is red and one-light payload stays one light");
    }

    private void carSequenceChecks() throws Exception {
        DataHub hub = newHub(context);
        cruise(hub);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        TrafficSignalStrip strip = new TrafficSignalStrip(context);
        receiver.onReceive(context, frame(60073).putExtra("lightsData", THREE_LIGHTS)
                .putExtra("trafficLightStatus", 1).putExtra("lightsCount", 3));
        strip.update(hub);
        check(strip.getSignalCount() == 3 && hub.tl.status == 4, "14:11:48 three greens, 7/6/7 seconds");
        receiver.onReceive(context, frame(60073).putExtra("lightsData",
                "[{\"status\":1,\"countdown\":0,\"dir\":1},{\"status\":1,\"countdown\":0,\"dir\":3}]"));
        strip.update(hub);
        check(strip.getSignalCount() == 0, "14:11:54 zero countdown hides both directions");
        receiver.onReceive(context, frame(60073).putExtra("clearLights", true));
        check(!hub.tlVisible(), "14:11:55 explicit clear");
        receiver.onReceive(context, frame(60073).putExtra("lightsData",
                "[{\"status\":0,\"countdown\":40,\"dir\":2}]").putExtra("trafficLightStatus", 0));
        strip.update(hub);
        check(strip.getSignalCount() == 1 && strip.getContentDescription().toString().contains("直行，红灯"),
                "14:11:57.024 one red straight light is visible");
        receiver.onReceive(context, frame(60073).putExtra("lightsData", RED_LIGHTS).putExtra("lightsCount", 3));
        strip.update(hub);
        check(strip.getSignalCount() == 3 && strip.getContentDescription().toString().contains("直行，红灯，39秒"),
                "14:11:57.955 three reds, 38/39/38 seconds");
        render(strip, 320, 75, "cruise-red-three");
        NavZone cards = new NavZone(context);
        cards.updateNav(hub);
        render(cards, 1280, 280, "modified-cruise");
        receiver.onReceive(context, frame(60073).putExtra("lightsData",
                "[{\"status\":0,\"countdown\":14,\"dir\":1},{\"status\":1,\"countdown\":10,\"dir\":2}]"));
        TrafficSignal[] mixed = hub.trafficSignals();
        check(mixed.length == 2 && mixed[0].status == 1 && mixed[1].status == 4,
                "14:45:27 mixed pair stays left red, straight green, no invented right");
        receiver.onReceive(context, frame(60073).putExtra("lightsData",
                "[{\"status\":0,\"countdown\":0,\"dir\":1},{\"status\":1,\"countdown\":10,\"dir\":2}]"));
        check(hub.trafficSignals().length == 1 && hub.trafficSignals()[0].direction == 2,
                "expired first direction does not suppress the remaining one");
        receiver.onReceive(context, frame(60073).putExtra("lightsCount", "0"));
        check(!hub.tlVisible(), "string count zero clears patched signal");
    }

    private void expiryChecks() {
        TrafficLightMux mux = new TrafficLightMux();
        TrafficSignal[] lights = {new TrafficSignal(1, 4, 7), new TrafficSignal(2, 4, 6),
                new TrafficSignal(3, 4, 7)};
        mux.updatePatched(lights, 1000, false, 0);
        mux.updateStandard(1, 34, 0, 4, 0, 6000, false, 0);
        check(mux.select(7999).patched, "multi-light stays while last direction is live");
        check(!mux.select(8000).patched && mux.select(8000).receivedMs == 6000,
                "multi-light expiry falls back without refreshing standard timestamp");
        check(mux.select(16000) == null, "ten second timeout expires fallback");
        mux.updatePatched(lights, 17000, false, 0);
        mux.updateStandard(4, 5, 3, 4, 0, 18000, false, 0);
        mux.clearPatched();
        check(mux.select(20000) == null, "expired single light cannot return after patch clear");
        mux.updateStandard(1, 30, 0, 4, 0, 22000, false, 0);
        mux.updatePatched(lights, 23000, false, 0);
        mux.clearPatched();
        check(mux.select(24000) == null, "single received before newer patch does not resurface");
        mux.updatePatched(new TrafficSignal[]{new TrafficSignal(1, 1, -1)}, 25000, false, 0);
        check(mux.select(25001) != null && mux.select(35000) == null, "color-only frame has bounded lifetime");
    }

    private void countdownChecks() throws Exception {
        TrafficLightMux mux = new TrafficLightMux();
        mux.updateStandard(4, 5, 3, 4, 0, 1000, true, 0);
        mux.updateStandard(4, 5, 3, 4, 0, 2200, true, 0);
        check(mux.select(2999) != null && mux.select(3000) == null,
                "duplicate green countdown does not extend the calibrated deadline");
        mux.updateStandard(4, 5, 3, 4, 0, 3100, true, 0);
        check(mux.select(3100) == null, "a repeated expired green cannot restart the clock");
        mux.updateStandard(1, 15, 0, 4, 0, 3200, true, 0);
        mux.updateStandard(4, 17, 0, 4, 0, 3150, true, 0);
        check(mux.select(3200).signals[0].status == 1, "an older timestamp cannot restore green over red");

        final DataHub hub = newHub(context);
        final ANaviReceiver receiver = new ANaviReceiver(hub);
        for (int seconds = 15; seconds >= 10; seconds--) {
            receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 1)
                    .putExtra("dir", 4).putExtra("redLightCountDownSeconds", seconds));
            if (seconds == 15) check(hub.tl.leftNow() == 12, "standard countdown retains the three second calibration");
            else check(hub.tlVisible() && hub.trafficSignals()[0].seconds == -1 && hub.tl.status == 1,
                    "16:29:46 red remains visible while delayed values arrive, raw=" + seconds);
            if (seconds > 10) SystemClock.sleep(120);
        }
        waitForIdleSync();
        final CountDownLatch refresh = new CountDownLatch(1);
        hub.addNavListener(new DataHub.NavListener() {
            @Override public void onNav() {
                TrafficSignal[] visible = hub.trafficSignals();
                if (visible.length == 1 && visible[0].seconds == 7) refresh.countDown();
            }
        });
        check(refresh.await(800, TimeUnit.MILLISECONDS) && hub.tl.leftNow() == 7,
                "the page refreshes to 10 minus 3 on its own after the burst");
        hub.updateTrafficLight(1, 6, 0, 4, 0);
        check(hub.trafficSignals()[0].seconds == -1, "a same-phase step down waits for stable seconds");
        hub.updateTrafficLight(4, 0, 25, 4, 0);
        check(hub.trafficSignals()[0].seconds == 22 && hub.tl.status == 4,
                "green phase and greenLast take effect immediately");
        hub.updateTrafficLight(4, 8, 0, 4, 0);
        receiver.onReceive(context, frame(60073).putExtra("lightsData", RED_LIGHTS));
        check(hub.trafficSignals().length == 3 && hub.trafficSignals()[1].seconds == 39,
                "a patch replaces settling single light without inheriting the delay or offset");
        hub.clearTrafficLight();
        SystemClock.sleep(300);
        check(!hub.tlVisible() && hub.trafficSignals().length == 0, "cleared data stays clear after the deadline");
    }

    private void routeChecks() throws Exception {
        DataHub hub = newHub(context);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        cruise(hub);
        Intent lanes = frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES);
        Intent disabled = frame(13012).putExtra("EXTRA_DRIVE_WAY", "{\"drive_way_enabled\":false}");
        receiver.onReceive(context, lanes);
        hub.lanes[0].updatedMs -= 250;
        receiver.onReceive(context, frame(10001).putExtra("CUR_ROAD_NAME", "新路").putExtra("ROUTE_REMAIN_DIS", 0));
        check(hub.laneVisible() && "新路".equals(hub.laneCurRoad), "cruise lanes 250 ms before 10001 are kept");
        receiver.onReceive(context, lanes);
        hub.lanes[0].updatedMs -= 98;
        receiver.onReceive(context, frame(60021).putExtra("curRoadName", "再下一路"));
        check(hub.laneVisible() && "再下一路".equals(hub.laneCurRoad), "cruise lanes 98 ms before 60021 are kept");
        receiver.onReceive(context, disabled);
        check(hub.laneVisible(), "a single disabled frame has a grace period");
        SystemClock.sleep(400);
        receiver.onReceive(context, disabled);
        SystemClock.sleep(1200);
        waitForIdleSync();
        check(!hub.laneVisible() && hub.lanes.length == 0, "repeated disabled frames cannot extend the 1.5 s grace");
        for (int start : new int[]{8, 10}) {
            receiver.onReceive(context, lanes);
            receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", start));
            Intent guide = frame(10001).putExtra("CUR_ROAD_NAME", "原路").putExtra("NEXT_ROAD_NAME", "路口")
                    .putExtra("ICON", 2).putExtra("ROUTE_REMAIN_DIS", 3400).putExtra("SEG_REMAIN_DIS", 50);
            if (start == 10) {
                receiver.onReceive(context, lanes);
                SystemClock.sleep(4);
            }
            receiver.onReceive(context, guide);
            check(hub.laneVisible() == (start == 10),
                    "first guide rejects pre-start cruise lanes and keeps post-start lanes arriving 4 ms early, start=" + start);
            receiver.onReceive(context, lanes);
            hub.lanes[0].updatedMs -= 232;
            receiver.onReceive(context, new Intent(guide).putExtra("CUR_ROAD_NAME", "目的地路")
                    .putExtra("ROUTE_REMAIN_DIS", 3200).putExtra("SEG_REMAIN_DIS", 350));
            check(hub.navigating() && hub.laneVisible() && "目的地路".equals(hub.laneCurRoad),
                    "navigation lanes 232 ms before the guide are kept, start=" + start);
            receiver.onReceive(context, frame(60073).putExtra("lightsData", RED_LIGHTS));
            receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", start == 8 ? 9 : 12));
            check(hub.cruising() && !hub.laneVisible() && hub.trafficSignals().length == 0
                    && "目的地路".equals(hub.guide.currentRoad()), "ending guide preserves only cruise road, start=" + start);
            receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 15));
            receiver.onReceive(context, guide);
            check(!hub.navigating() && hub.guide.routeRemainDis < 0,
                    "a late guide after state 15 cannot revive a stopped route, start=" + start);
        }
        receiver.onReceive(context, lanes);
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 9));
        check(hub.laneVisible(), "a status reply during cruise preserves its lanes");
        SystemClock.sleep(1550);
        receiver.onReceive(context, frame(10001).putExtra("ROUTE_REMAIN_DIS", 3000));
        check(hub.navigating(), "an unannounced new guide is accepted outside the late-frame window");
    }

    private void navigationChecks() throws Exception {
        // 12-21 22:16:06，原版导航的标准单灯和引导字段。
        DataHub standard = newHub(context);
        ANaviReceiver stock = new ANaviReceiver(standard);
        stock.onReceive(context, frame(10001).putExtra("CUR_ROAD_NAME", "无名道路")
                .putExtra("NEXT_ROAD_NAME", "无名道路").putExtra("ICON", 2).putExtra("NEW_ICON", 2)
                .putExtra("NEXT_SEG_REMAIN_DIS", 158).putExtra("ROUTE_ALL_DIS", 37998)
                .putExtra("ROUTE_REMAIN_DIS", 37998).putExtra("ROUTE_REMAIN_TIME", 2537));
        stock.onReceive(context, frame(60073).putExtra("trafficLightStatus", 1)
                .putExtra("redLightCountDownSeconds", 14).putExtra("greenLightLastSecond", 0)
                .putExtra("dir", 1).putExtra("waitRound", 0));
        NavZone cards = new NavZone(context);
        cards.updateNav(standard);
        TrafficSignalStrip single = (TrafficSignalStrip) field(cards, "lamp");
        check(standard.navigating() && single.getSignalCount() == 1
                && single.getContentDescription().toString().contains("红灯") && !standard.laneVisible(),
                "22:16:06 original navigation renders one standard red and no invented lanes");
        render(cards, 1280, 280, "standard-navigation");

        DataHub hub = newHub(context);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        hub.updateCruiseRoad("测试道路");
        receiver.onReceive(context, frame(60073).putExtra("lightsData", THREE_LIGHTS));
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        hub.updateCruiseRoad("另一条道路");
        check(hub.trafficSignals().length == 0 && !hub.laneVisible(), "60021 road change clears intersection");
        receiver.onReceive(context, frame(10001).putExtra("CUR_ROAD_NAME", "另一条道路")
                .putExtra("NEXT_ROAD_NAME", "测试路口").putExtra("ICON", 3)
                .putExtra("ROUTE_REMAIN_DIS", 3095).putExtra("ROUTE_ALL_DIS", 3367)
                .putExtra("ROUTE_ALL_TIME", 480).putExtra("SEG_REMAIN_DIS", 18));
        check(hub.navigating(), "14:15:47 route distances indicate real navigation mode");
        receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", "1")
                .putExtra("redLightCountDownSeconds", "34").putExtra("dir", 4));
        check(hub.trafficSignals().length == 1 && hub.tl.status == 1 && hub.tl.leftNow() == 31,
                "14:15:48 standard frame means one red, including string extras");
        receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", "broken"));
        check(hub.tl.status == 1, "malformed standard frame does not clear a valid red");
        receiver.onReceive(context, frame(60073).putExtra("lightsData", THREE_LIGHTS));
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 4)
                .putExtra("redLightCountDownSeconds", 8).putExtra("dir", 4));
        NavZone nav = new NavZone(context);
        nav.updateNav(hub);
        TrafficSignalStrip lamp = (TrafficSignalStrip) field(nav, "lamp");
        check(lamp.getSignalCount() == 3 && lamp.getContentDescription().toString().contains("本次导航方向"),
                "synthetic navigation with three matching lights preserves all three");
        render(nav, 1280, 720, "navigation-combined");
        receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 1)
                .putExtra("redLightCountDownSeconds", 21).putExtra("dir", 4));
        nav.updateNav(hub);
        check(lamp.getSignalCount() == 2 && !lamp.getContentDescription().toString().contains("右转"),
                "route conflict suppresses uncertain right arrow, no direction guessed from standard dir=4");
        nav.setUserEnabled(false);
        nav.updateNav(hub);
        check(!lamp.isVisible() && ((View) field(nav, "laneBox")).getVisibility() == View.GONE,
                "page switch hides lamps and lanes");
        hub.lanes[0].updatedMs -= 1000;
        receiver.onReceive(context, frame(10001).putExtra("CUR_ROAD_NAME", "另一条道路")
                .putExtra("NEXT_ROAD_NAME", "第二路口").putExtra("ICON", 9)
                .putExtra("ROUTE_REMAIN_DIS", 3077).putExtra("SEG_REMAIN_DIS", 240));
        check(hub.trafficSignals().length == 0 && !hub.laneVisible(), "same-road crossing clears both lights and lanes");
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        hub.lanes[0].updatedMs -= 18;
        receiver.onReceive(context, frame(10001).putExtra("CUR_ROAD_NAME", "新路段")
                .putExtra("NEXT_ROAD_NAME", "第三路口").putExtra("ICON", 3)
                .putExtra("ROUTE_REMAIN_DIS", 2850).putExtra("SEG_REMAIN_DIS", 500));
        check(hub.laneVisible() && "新路段".equals(hub.laneCurRoad) && "第三路口".equals(hub.laneNextRoad),
                "13012 arriving 18 ms before new guide is assigned to the new segment");
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", "{\"drive_way_enabled\":false}"));
        receiver.onReceive(context, frame(10001).putExtra("CUR_ROAD_NAME", "后续路段")
                .putExtra("NEXT_ROAD_NAME", "第三路口").putExtra("ICON", 3)
                .putExtra("ROUTE_REMAIN_DIS", 2600).putExtra("SEG_REMAIN_DIS", 250));
        check(!hub.laneVisible(), "disabled packet prevents carrying previous lanes over a crossing");
        receiver.onReceive(context, frame(10001).putExtra("ICON", 8).putExtra("NEXT_ROAD_NAME", "掉头路口")
                .putExtra("SEG_REMAIN_DIS", 45));
        check(hub.navigating() && TrafficSignal.navigationDirection(hub.guide.icon) == 0,
                "missing route total still allows an actual turn, U-turn is not straight");
        Intent oldGuide = frame(10001).putExtra("CUR_ROAD_NAME", "人民南路一段")
                .putExtra("NEXT_ROAD_NAME", "人民南路一段").putExtra("ICON", 2)
                .putExtra("ROUTE_ALL_DIS", 4775).putExtra("ROUTE_REMAIN_DIS", 3929)
                .putExtra("SEG_REMAIN_DIS", 156);
        receiver.onReceive(context, oldGuide);
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        receiver.onReceive(context, new Intent(oldGuide).putExtra("NEXT_ROAD_NAME", "西御街")
                .putExtra("ROUTE_REMAIN_DIS", 3904).putExtra("SEG_REMAIN_DIS", 237));
        receiver.onReceive(context, oldGuide);
        check(hub.guide.routeRemainDis == 3904 && hub.laneVisible(),
                "22:56:46 late 3929 m guide does not undo new 3904 m guide or hide lanes");
        hub.guide.updatedMs -= 200;
        receiver.onReceive(context, oldGuide);
        check(hub.guide.routeRemainDis == 3929, "route correction outside the batch remains accepted");
    }

    private void laneChecks() throws Exception {
        DataHub hub = newHub(context);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        hub.updateAmapState(40);
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        check(hub.lanes.length == 3 && hub.lanes[0].backIcon == 17 && hub.lanes[1].backIcon == 15
                && hub.lanes[2].backIcon == 18, "reconstructed lane payload preserves car icons despite type -1");
        check(hub.laneVisible(), "cruise state can show lanes without a 60021 road name");
        cruise(hub);
        check(hub.cruising() && !hub.navigating(), "zero-route guide is classified as cruise");
        receiver.onReceive(context, frame(60073).putExtra("lightsData", THREE_LIGHTS));
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        NavZone cards = new NavZone(context);
        NavPanels information = new NavPanels(context);
        NavZone infoZone = (NavZone) field(information, "zone");
        MinimNavCard minimal = new MinimNavCard(context);
        cards.updateNav(hub);
        information.updateNav(hub);
        minimal.update(hub);
        check(((TrafficSignalStrip) field(cards, "lamp")).getSignalCount() == 3
                && ((TrafficSignalStrip) field(infoZone, "lamp")).getSignalCount() == 3
                && ((TrafficSignalStrip) field(minimal, "hldRow")).getSignalCount() == 3,
                "all three pages combine cruise lights with the lane row");
        check(((LaneStripView) field(cards, "laneRow")).getLaneCount() == 3, "card page shows cruise lanes");
        check(((LaneStripView) field(infoZone, "laneRow")).getLaneCount() == 3, "information page shows cruise lanes");
        check(((LaneStripView) field(minimal, "laneRow")).getLaneCount() == 3, "minimal page shows cruise lanes");
        check(((View) field(cards, "laneBox")).getVisibility() == View.VISIBLE
                && ((View) field(infoZone, "laneBox")).getVisibility() == View.VISIBLE
                && ((View) field(minimal, "laneRow")).getVisibility() == View.VISIBLE,
                "cruise lane rows are visible rather than only populated");
        render(cards, 1280, 720, "cruise-lanes-cards");
        render(information, 1280, 720, "cruise-lanes-information");
        render(minimal, 396, 688, "cruise-lanes-minimal");
        long laneTime = hub.lanes[0].updatedMs;
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY",
                "{\"drive_way_enabled\":false,\"drive_way_info\":[]}"));
        check(hub.lanes.length == 3 && hub.lanes[0].updatedMs == laneTime,
                "disabled packet neither blinks lanes nor refreshes stale data");
        hub.updateGuide("另一条道路", "", "", 0, 0, -1, -1, -1, 0, 0,
                0, -1, -1, -1, 48, 217, 0, 0, 0);
        check(!hub.laneVisible(), "old cruise lanes do not follow a different road");
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        check(hub.laneVisible(), "fresh lanes restore on the new road");
        hub.updateGuide("另一条道路", "测试路口", "", 3, 3, -1, 32, 5, 3078, 480,
                60, -1, -1, -1, 35, 27, 3367, 500, 0);
        check(!hub.laneVisible(), "cruise lanes do not leak into a new navigation route");
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        check(hub.laneVisible(), "new route lane packet is displayed");
        cruise(hub);
        check(!hub.laneVisible(), "navigation lanes do not leak back into cruise");
    }

    private void receiverChecks() throws Exception {
        DataHub hub = newHub(context);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        receiver.onReceive(context, new Intent("com.android.music.metachanged").putExtra("KEY_TYPE", 60073));
        check(((Integer) field(hub, "anaviTotal")) == 0, "music is not counted as AMap data");
        check(((Long) field(hub, "lastAmapFrameAt")) == 0L, "music does not keep AMap alive");
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 40));
        check(((Integer) field(hub, "anaviTotal")) == 1 && hub.guide.amapState == 40,
                "simulated AMap action is counted");
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 201)
                .putExtra("EXTRA_SETTING_RESULT_BACKGROUND_DOG", true));
        check(hub.guide.cruiseActive(), "12007 reply does not replace cruise state");
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 4));
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 9));
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 15));
        check(hub.cruising() && "后台".equals(field(hub, "amapWindow"))
                && "未导航".equals(field(hub, "amapGuidance")),
                "background and transient speech broadcasts keep recent cruise state without a road name");
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 3));
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 10));
        check("前台".equals(field(hub, "amapWindow")) && "模拟导航".equals(field(hub, "amapGuidance")),
                "foreground and AMap simulation flags are independent");
        hub.updateCruiseRoad("测试道路");
        receiver.onReceive(context, frame(13012).putExtra("EXTRA_DRIVE_WAY", THREE_LANES));
        receiver.onReceive(context, frame(60073).putExtra("lightsData", THREE_LIGHTS));
        NavZone cards = new NavZone(context);
        hub.car.speed = 40;
        cards.updateNav(hub);
        View road = (View) field(cards, "navStrip");
        TrafficSignalStrip strip = (TrafficSignalStrip) field(cards, "lamp");
        check(road.getVisibility() == View.VISIBLE && strip.getSignalCount() == 3 && hub.laneVisible(),
                "modified cruise starts with road, lights and lanes on the card page");
        hub.guide.cruiseRoadAt -= 31000;
        cards.updateNav(hub);
        check(road.getVisibility() == View.VISIBLE, "ordinary gaps while driving retain the last road");
        FlightLog log = FlightLog.get(context);
        Field generation = FlightLog.class.getDeclaredField("amapGeneration");
        generation.setAccessible(true);
        long previous = log.amapGeneration();
        try {
            generation.setLong(log, previous + 1);
            receiver.onReceive(context, frame(12205));
            check(hub.trafficSignals().length == 0 && hub.lanes.length == 0 && !hub.driving(),
                    "simulated AMap package switch resets old traffic, road and lanes");
            check(((Integer) field(hub, "anaviTotal")) == 1 && hub.tl.framesPatched == 0
                    && ((Integer) field(hub, "laneFrames")) == 0, "only new package frame remains in counters");
            cards.updateNav(hub);
            check(road.getVisibility() == View.GONE && strip.getSignalCount() == 0
                    && ((View) field(cards, "laneBox")).getVisibility() == View.GONE,
                    "switching packages while moving removes the old road, lamps and lane row from the page");
            receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", 40));
            receiver.onReceive(context, frame(60021).putExtra("curRoadName", "新道路"));
            cards.updateNav(hub);
            check(road.getVisibility() == View.VISIBLE && strip.getSignalCount() == 0 && !hub.laneVisible(),
                    "original cruise with road data alone has no leftover lamp or lanes");
            receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 1)
                    .putExtra("redLightCountDownSeconds", 15).putExtra("dir", 1));
            strip.update(hub);
            check(strip.getSignalCount() == 1 && strip.getContentDescription().toString().contains("红灯")
                    && !hub.tl.patched, "first standard 1 after switching to original immediately shows one red");
            receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 4)
                    .putExtra("redLightCountDownSeconds", 19).putExtra("greenLightLastSecond", 3));
            strip.update(hub);
            check(strip.getSignalCount() == 1 && strip.getContentDescription().toString().contains("绿灯"),
                    "standard 4 shows one green");
            generation.setLong(log, previous + 2);
            receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 1)
                    .putExtra("lightsData", THREE_LIGHTS).putExtra("lightsCount", 3));
            strip.update(hub);
            check(strip.getSignalCount() == 3 && hub.tl.status == 4 && hub.tl.framesVanilla == 0,
                    "switching back to modified reads patch 1 as green and forgets the previous standard signal");
            receiver.onReceive(context, frame(60073).putExtra("clearLights", true));
            receiver.onReceive(context, frame(60073).putExtra("trafficLightStatus", 1)
                    .putExtra("redLightCountDownSeconds", 34));
            cards.updateNav(hub);
            check(strip.getSignalCount() == 1 && hub.tl.status == 1 && !hub.tl.patched,
                    "same modified package can immediately show standard 1 as red after clearing its patch");
        } finally {
            generation.setLong(log, previous);
        }
    }

    private static final class CaptureContext extends ContextWrapper {
        final ArrayList<Intent> broadcasts = new ArrayList<Intent>();

        CaptureContext(Context base) { super(base); }
        @Override public Context getApplicationContext() { return this; }
        @Override public void sendBroadcast(Intent intent) { broadcasts.add(new Intent(intent)); }
    }

    private void dayNightChecks() throws Exception {
        CaptureContext captured = new CaptureContext(context);
        DataHub hub = newHub(captured);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        receiver.onReceive(captured, frame(60020));
        check(captured.broadcasts.isEmpty(), "cold 60020 waits for a known mode instead of inventing one");
        hub.bridgeDayNightToAmap(true, "isolated-test");
        hub.bridgeDayNightToAmap(false, "isolated-test");
        check(captured.broadcasts.size() == 2, "day/night changes produce two requests");
        check(captured.broadcasts.get(0).getIntExtra("EXTRA_DAY_NIGHT_MODE", -1) == 2
                && captured.broadcasts.get(1).getIntExtra("EXTRA_DAY_NIGHT_MODE", -1) == 1,
                "day/night request values match the verified AMap protocol");
        Runnable retry = (Runnable) field(hub, "dayNightRetry");
        retry.run();
        check(captured.broadcasts.get(2).getIntExtra("EXTRA_DAY_NIGHT_MODE", -1) == 1,
                "delayed retry uses current day state instead of stale night state");
        Field lastFrame = DataHub.class.getDeclaredField("lastAmapFrameAt");
        lastFrame.setAccessible(true);
        lastFrame.setLong(hub, 0);
        receiver.onReceive(captured, frame(60020));
        check(captured.broadcasts.size() == 4 && captured.broadcasts.get(3).getIntExtra("EXTRA_DAY_NIGHT_MODE", -1) == 1,
                "cold-start 60020 resends the current state exactly once");
        receiver.onReceive(captured, frame(10019).putExtra("EXTRA_STATE", 40));
        int sent = captured.broadcasts.size();
        receiver.onReceive(captured, frame(10019).putExtra("EXTRA_STATE", 38));
        retry.run();
        check(captured.broadcasts.size() == sent + 1, "stale night feedback cannot cancel a daytime retry");
        receiver.onReceive(captured, frame(10019).putExtra("EXTRA_STATE", 37));
        retry.run();
        check(captured.broadcasts.size() == sent + 1 && hub.guide.amapState == 40,
                "matching daytime feedback stops retries and preserves cruise state");
        receiver.onReceive(captured, frame(60020));
        Intent day = captured.broadcasts.get(captured.broadcasts.size() - 1);
        check(captured.broadcasts.size() == sent + 2 && day.getIntExtra("KEY_TYPE", -1) == 10048
                && day.getIntExtra("EXTRA_DAY_NIGHT_MODE", -1) == 1,
                "60020 resends current mode during a continuous AMap session");
        hub.bridgeDayNightToAmap(true, "isolated-test");
        sent = captured.broadcasts.size();
        receiver.onReceive(captured, frame(10019).putExtra("EXTRA_STATE", 38));
        retry.run();
        check(captured.broadcasts.size() == sent, "matching night feedback stops retries");
        receiver.onReceive(captured, frame(10016).putExtra("EXTRA_TYPE", 0));
        check(captured.broadcasts.size() == sent, "a theme alone does not establish the physical lamp state");
        hub.car.lights = 1;
        hub.onLightChanged();
        Intent lights = captured.broadcasts.get(captured.broadcasts.size() - 1);
        check(captured.broadcasts.size() == sent + 1 && "com.autonavi.amapauto".equals(lights.getPackage())
                && "AUTONAVI_STANDARD_BROADCAST_RECV".equals(lights.getAction())
                && lights.getIntExtra("KEY_TYPE", -1) == 10017 && lights.getIntExtra("EXTRA_TYPE", -1) == 0
                && lights.getIntExtra("EXTRA_STATE", -1) == 0 && lights.getIntExtra("EXTRA_HEADLIGHT_STATE", -1) == 0,
                "deferred type 0 query replies to AMap with lights on once known");
        receiver.onReceive(captured, frame(10016).putExtra("EXTRA_TYPE", 1));
        receiver.onReceive(captured, frame(10016).putExtra("EXTRA_TYPE", "bad"));
        receiver.onReceive(captured, frame(10016).putExtra("EXTRA_TYPE", 0.5));
        receiver.onReceive(captured, frame(10016));
        check(captured.broadcasts.size() == sent + 1, "unrelated and unspecified vehicle queries do not get lamp replies");
        hub.bridgeDayNightToAmap(false, "Settings");
        receiver.onReceive(captured, frame(60020));
        check(captured.broadcasts.size() == sent + 2
                && captured.broadcasts.get(sent + 1).getIntExtra("EXTRA_DAY_NIGHT_MODE", -1) == 2,
                "real headlights take priority over a conflicting fallback mode");
        hub.car.lights = 0;
        hub.onLightChanged();
        receiver.onReceive(captured, frame(10016).putExtra("EXTRA_TYPE", "0"));
        Intent off = captured.broadcasts.get(captured.broadcasts.size() - 1);
        check(off.getIntExtra("KEY_TYPE", -1) == 10017 && off.getIntExtra("EXTRA_STATE", -1) == 1
                && off.getIntExtra("EXTRA_HEADLIGHT_STATE", -1) == 1, "type 0 query replies with lights off");
        sent = captured.broadcasts.size();
        for (int i = 0; i < 5; i++) retry.run();
        check(captured.broadcasts.size() == sent + 3, "day/night retries are bounded without feedback");
        ((Handler) field(hub, "main")).removeCallbacks(retry);

        captured.broadcasts.clear();
        hub = newHub(captured);
        receiver = new ANaviReceiver(hub);
        receiver.onReceive(captured, frame(10016).putExtra("EXTRA_TYPE", 0));
        FlightLog log = FlightLog.get(context);
        Field generation = FlightLog.class.getDeclaredField("amapGeneration");
        generation.setAccessible(true);
        long previous = log.amapGeneration();
        try {
            generation.setLong(log, previous + 1);
            receiver.onReceive(captured, frame(60020));
            hub.car.illKnown = true;
            hub.car.beamLight = true;
            hub.onLightChanged();
            check(captured.broadcasts.size() == 1 && captured.broadcasts.get(0).getIntExtra("KEY_TYPE", -1) == 10048,
                    "a package switch drops the previous map's pending headlight query");
            receiver.onReceive(captured, frame(10016).putExtra("EXTRA_TYPE", 0));
            check(captured.broadcasts.size() == 2 && captured.broadcasts.get(1).getIntExtra("EXTRA_STATE", -1) == 0,
                    "ILL reports real headlights when diagnosis is unavailable");
        } finally {
            generation.setLong(log, previous);
            ((Handler) field(hub, "main")).removeCallbacks((Runnable) field(hub, "dayNightRetry"));
        }
    }

    private static final class MockHmi extends Binder {
        final StringBuffer calls = new StringBuffer();
        volatile int failedReleases;

        MockHmi() { attachInterface(null, "com.hsae.autosdk.hmi.IHmi"); }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code != 3 || flags != 0) return false;
            data.enforceInterface("com.hsae.autosdk.hmi.IHmi");
            int state = data.readInt();
            if (data.dataAvail() != 0 || (state != 0 && state != 1)) return false;
            calls.append(state);
            if (state == 0 && failedReleases > 0) {
                failedReleases--;
                return false;
            }
            reply.writeNoException();
            return true;
        }
    }

    private static MockHmi hmi;
    private static volatile int sourceId = 4;
    private static final Binder source = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code != 1) return false;
            data.enforceInterface("com.hsae.autosdk.source.ISource");
            reply.writeNoException();
            reply.writeInt(sourceId);
            return true;
        }
    };

    public static IBinder mockService(String name) {
        if ("com.hsae.auto.IBINDER_HMI".equals(name)) return hmi;
        if ("com.hsae.auto.IBINDER_SOURCE".equals(name)) return source;
        return null;
    }

    private void callbackChecks() throws Exception {
        final StringBuilder events = new StringBuilder();
        Constructor<SettingsClient> constructor = SettingsClient.class.getDeclaredConstructor(
                IBinder.class, SettingsClient.Listener.class);
        constructor.setAccessible(true);
        SettingsClient client = constructor.newInstance(null, new SettingsClient.Listener() {
            @Override public void onDayNight(boolean night) { events.append("night=").append(night); }
            @Override public void onVolume(int type, int volume) {
                events.append("/").append(type).append("=").append(volume);
            }
        });
        IBinder stub = (IBinder) field(client, "stub");
        for (int[] event : new int[][]{{4, 1}, {6, 10, 5}, {6, 1, 23}, {6, 10}}) {
            Parcel data = Parcel.obtain();
            try {
                data.writeInterfaceToken("com.hsae.autosdk.settings.IAutoSettingsCallback");
                for (int index = 1; index < event.length; index++) data.writeInt(event[index]);
                stub.transact(event[0], data, null, IBinder.FLAG_ONEWAY);
            } finally {
                data.recycle();
            }
        }
        check("night=true/10=5/1=23".equals(events.toString()),
                "settings callback 4 remains valid, 6 decodes type then volume and ignores short data");
    }

    private void awaitVolume(DataHub hub) throws Exception {
        Handler worker = (Handler) field(field(hub, "naviVolumeBridge"), "worker");
        final CountDownLatch drained = new CountDownLatch(1);
        worker.post(new Runnable() {
            @Override public void run() { drained.countDown(); }
        });
        if (!drained.await(4, TimeUnit.SECONDS)) throw new AssertionError("volume queue stalled");
    }

    private void speech(ANaviReceiver receiver, int state) {
        receiver.onReceive(context, frame(10019).putExtra("EXTRA_STATE", state));
    }

    private void volumeChecks() throws Exception {
        callbackChecks();
        Field service = HsaeService.class.getDeclaredField("sGetService");
        service.setAccessible(true);
        Object original = service.get(null);
        SharedPreferences recovery = context.getSharedPreferences("nisa_navigation_volume", Context.MODE_PRIVATE);
        String pending = "pendingHmiRelease";
        recovery.edit().remove(pending).commit();
        DataHub hub = newHub(context);
        ANaviReceiver receiver = new ANaviReceiver(hub);
        try {
            service.set(null, InteropCheck.class.getMethod("mockService", String.class));
            hub.setNaviVoiceVolumeEnabled(true);
            speech(receiver, 13);
            speech(receiver, 14);
            awaitVolume(hub);
            check(!(Boolean) field(field(hub, "naviVolumeBridge"), "speaking") && !recovery.contains(pending),
                    "missing HMI leaves no pending release on a phone");
            hmi = new MockHmi();
            StringBuilder expected = new StringBuilder();
            for (int pair = 0; pair < 64; pair++) {
                speech(receiver, 13);
                speech(receiver, 13);
                speech(receiver, 14);
                speech(receiver, 14);
                expected.append("10");
                if (pair == 0) SystemClock.sleep(24);
            }
            awaitVolume(hub);
            check(expected.toString().equals(hmi.calls.toString()) && !recovery.contains(pending),
                    "64 synthetic phrases with duplicate starts and ends, including a 24 ms gap, send exactly 64 ordered pairs");
            hmi.calls.setLength(0);
            speech(receiver, 8);
            speech(receiver, 13);
            speech(receiver, 9);
            awaitVolume(hub);
            check("1".equals(hmi.calls.toString()) && recovery.getBoolean(pending, false),
                    "arrival speech can continue across guide stop");
            speech(receiver, 14);
            speech(receiver, 13);
            awaitVolume(hub);
            hub.setNaviVoiceVolumeEnabled(false);
            speech(receiver, 14);
            speech(receiver, 13);
            speech(receiver, 14);
            awaitVolume(hub);
            check("1010".equals(hmi.calls.toString()) && !recovery.contains(pending),
                    "disabling during speech releases once and subsequent disabled speech sends nothing");
            hub.setNaviVoiceVolumeEnabled(true);
            hmi.calls.setLength(0);
            for (int protectedSource : new int[]{5, 11, 14, 19, 20, 21, 22}) {
                sourceId = protectedSource;
                speech(receiver, 13);
                speech(receiver, 14);
                awaitVolume(hub);
                check(SourceClient.isCallOrVoice(protectedSource) && hmi.calls.length() == 0,
                        "phone or voice source has priority, source=" + protectedSource);
            }
            sourceId = 4;
            speech(receiver, 13);
            speech(receiver, 2);
            awaitVolume(hub);
            check("10".equals(hmi.calls.toString()), "map process exit releases volume selection");
            hmi.calls.setLength(0);
            hmi.failedReleases = 3;
            speech(receiver, 13);
            speech(receiver, 14);
            awaitVolume(hub);
            check(recovery.getBoolean(pending, false), "failed release retains the recovery flag");
            SystemClock.sleep(3800);
            awaitVolume(hub);
            check("10000".equals(hmi.calls.toString()) && !recovery.contains(pending),
                    "failed release retries after 0.5, 1 and 2 seconds and clears the recovery flag");
            hmi.calls.setLength(0);
            recovery.edit().putBoolean(pending, true).commit();
            DataHub restored = newHub(context);
            awaitVolume(restored);
            check("0".equals(hmi.calls.toString()) && !recovery.contains(pending),
                    "an interrupted previous session is released on startup");
            hmi.calls.setLength(0);
            speech(receiver, 13);
            SystemClock.sleep(29000);
            check("1".equals(hmi.calls.toString()) && recovery.contains(pending), "no premature timeout at 29 seconds");
            SystemClock.sleep(1400);
            awaitVolume(hub);
            check("10".equals(hmi.calls.toString()) && !recovery.contains(pending),
                    "missing speech end resets after the real 30-second timeout");
        } finally {
            hub.setNaviVoiceVolumeEnabled(true);
            hub.stop();
            service.set(null, original);
            hmi = null;
        }
    }

    @Override
    public void onStart() {
        context = getTargetContext();
        if (observation != null) {
            observeMap();
            return;
        }
        runOnMainSync(new Runnable() {
            @Override
            public void run() {
                try {
                    lightChecks();
                    carSequenceChecks();
                    expiryChecks();
                    navigationChecks();
                    laneChecks();
                    receiverChecks();
                    dayNightChecks();
                } catch (Throwable error) {
                    failure = error;
                }
            }
        });
        if (failure == null) {
            try {
                countdownChecks();
                routeChecks();
                volumeChecks();
            } catch (Throwable error) {
                failure = error;
            }
        }
        Bundle result = new Bundle();
        if (failure != null) report.append("FAIL ").append(android.util.Log.getStackTraceString(failure));
        result.putString("result", failure == null ? "PASS" : "FAIL");
        result.putInt("checks", count);
        result.putString("stream", report.toString());
        try {
            FileOutputStream output = new FileOutputStream(new File(context.getFilesDir(), "amap-check.txt"));
            output.write(report.toString().getBytes("UTF-8"));
            output.close();
        } catch (Exception error) {
            result.putString("report_error", error.toString());
        }
        finish(failure == null ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
}
