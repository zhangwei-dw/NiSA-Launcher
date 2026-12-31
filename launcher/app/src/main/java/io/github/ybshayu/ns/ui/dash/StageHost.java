package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.FrameLayout;

import io.github.ybshayu.ns.data.DataHub;

/**
 * 主舞台容器：三态（驾驶 / 巡航 / 驻车）+ 260ms 去抖 + 180ms 交叉淡入（§3.2 / §3.3 / §9.4）。
 *
 * <p>三条硬规则：
 * <ul>
 *   <li><b>唯一判据</b>：状态只来自 {@code DataHub.navState()}，容器自己不组合
 *       {@code hasRoute()/cruiseActive()}。</li>
 *   <li><b>去抖 260ms</b>：导航结束瞬间 ROUTE→CRUISE→IDLE 会连发三次，260ms 内再次
 *       变化就重置计时，只应用最终态。首次进入（还没有已显示态）不去抖，避免冷启动空舞台。</li>
 *   <li><b>不重建 View</b>：三个 Stage 常驻，切换只改 {@code VISIBLE/GONE} 与 alpha，
 *       避免 GC 抖动（§3.3 明确）。</li>
 * </ul>
 */
public class StageHost extends FrameLayout {

    public interface Listener {
        /** 三态真正切换完成后回调（调用方据此立刻刷一次目标态内容）。 */
        void onStageChanged(int state);
    }

    private final StageDrive drive;
    private final StageCruise cruise;
    private final StageIdle idle;
    private final View[] views = new View[3];

    private int pending = -1;
    private int shown = -1;
    private Listener listener;

    private final Runnable applyTask = new Runnable() {
        public void run() {
            apply();
        }
    };

    public StageHost(Context c) {
        super(c);
        setBackground(DashTokens.cardBg(DashTokens.R_STAGE));
        drive = new StageDrive(c);
        cruise = new StageCruise(c);
        idle = new StageIdle(c);
        views[DataHub.NAV_IDLE] = idle;
        views[DataHub.NAV_ROUTE] = drive;
        views[DataHub.NAV_CRUISE] = cruise;
        for (int i = 0; i < 3; i++) {
            View v = views[i];
            addView(v, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT));
            v.setVisibility(GONE);
        }
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /**
     * 左侧「车模 / 路牌 / 转弯砖」区域点按 → 打开高德（驻车 / 巡航 / 导航三态通用）。
     *
     * <p>整块舞台本来就有一个点击出口，这里把三态里占据左侧的那块主视觉单独设成可点，
     * 不依赖「点空处冒泡到父容器」，三态手感一致。
     */
    public void setNavClickListener(OnClickListener l) {
        if (l == null) return;
        idle.setCarClickListener(l);
        cruise.setNavClickListener(l);
        drive.setNavClickListener(l);
    }

    public StageIdle idle() {
        return idle;
    }

    public void setDestListener(DashDestRow.Listener l) {
        cruise.setDestListener(l);
        idle.setDestListener(l);
    }

    public void setDest(int which, String name, String sub) {
        cruise.setDest(which, name, sub);
        idle.setDest(which, name, sub);
    }

    public void setClock(String hhmm, String dateLine) {
        idle.setClock(hhmm, dateLine);
    }

    public int shownState() {
        return shown;
    }

    /** 三态入口（由 DashHome 在每次数据刷新里调用，传入 {@code hub.navState()}）。 */
    public void setNavState(int state) {
        if (state < 0 || state > 2) return;
        if (state == pending) return;
        pending = state;
        removeCallbacks(applyTask);
        if (shown < 0) {
            apply();
            return;
        }
        if (pending == shown) return;
        postDelayed(applyTask, DashTokens.STAGE_SWITCH_DEBOUNCE_MS);
    }

    private void apply() {
        removeCallbacks(applyTask);
        int target = pending;
        if (target < 0 || target == shown) return;
        show(target, shown >= 0);
    }

    private void show(int state, boolean animate) {
        View in = views[state];
        View out = shown >= 0 ? views[shown] : null;
        for (int i = 0; i < 3; i++) {
            views[i].animate().cancel();
        }
        /* 只用 getWindowToken() 判"已挂到窗口"：API 19 才有的那个挂窗判断不能用，
         * 而 minSdkVersion=16 —— 4.1~4.3 上会 NoSuchMethodError。 */
        if (!animate || out == null || out == in || getWindowToken() == null) {
            for (int i = 0; i < 3; i++) {
                views[i].setAlpha(1f);
                views[i].setVisibility(i == state ? VISIBLE : GONE);
            }
            shown = state;
            if (listener != null) listener.onStageChanged(state);
            return;
        }
        for (int i = 0; i < 3; i++) {
            View v = views[i];
            if (v == in || v == out) continue;
            v.setAlpha(1f);
            v.setVisibility(GONE);
        }
        in.setVisibility(VISIBLE);
        in.setAlpha(0f);
        in.animate().alpha(1f).setDuration(DashTokens.STAGE_FADE_MS).start();
        final View dying = out;
        final int dyingState = shown;
        dying.animate().alpha(0f).setDuration(DashTokens.STAGE_FADE_MS)
                .withEndAction(new Runnable() {
                    public void run() {
                        if (shown != dyingState) return;
                        dying.setVisibility(GONE);
                        dying.setAlpha(1f);
                    }
                }).start();
        shown = state;
        if (listener != null) listener.onStageChanged(state);
    }

    /** 数据刷新：只刷新当前已显示的那个 Stage（其余两个 GONE，不浪费主线程）。 */
    public void refresh(DataHub hub, boolean night, boolean forceCarModel) {
        if (shown == DataHub.NAV_ROUTE) drive.refresh(hub);
        else if (shown == DataHub.NAV_CRUISE) cruise.refresh(hub);
        else if (shown == DataHub.NAV_IDLE) {
            idle.refresh(hub);
            idle.refreshCarModel(getContext(), night, forceCarModel);
        }
    }

    /** 刚切到某态时立刻补一次内容（不等下一次 1s 节拍）。 */
    public void refreshNow(DataHub hub, boolean night, boolean forceCarModel) {
        refresh(hub, night, forceCarModel);
    }

    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_STAGE));
        drive.applyTheme();
        cruise.applyTheme();
        idle.applyTheme();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(applyTask);
        for (int i = 0; i < 3; i++) views[i].animate().cancel();
        super.onDetachedFromWindow();
    }
}
