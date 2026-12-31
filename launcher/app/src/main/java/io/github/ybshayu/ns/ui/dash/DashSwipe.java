package io.github.ybshayu.ns.ui.dash;

import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;

/**
 * 驾驶舱 2.0 的手势判定（开发文档 §9.5 / §9.6）。
 *
 * <p>四件事，都按「先判方向、再分发」的原则：
 * <ul>
 *   <li><b>左右滑翻页</b>：位移 ≥ 128 设计 px（10% 屏宽）或速度 ≥ 600 px/s；
 *       跟手位移带边界橡皮筋（0.3 阻尼）；两端不绕回（只有两页，第 1 页左滑 /
 *       第 2 页右滑只给阻尼、松手归位）。</li>
 *   <li><b>上滑拉壁纸库</b>：只在壁纸页（page 1），位移 ≥ 60 px 且 vy &lt; -600。</li>
 *   <li><b>下滑关壁纸库</b>：托盘内下滑 ≥ 80 px 或 vy &gt; 800。</li>
 *   <li><b>双击换下一张</b>：间隔 &lt; 300 ms，且双击前水平位移 &lt; 24 px。</li>
 * </ul>
 *
 * <p>托盘打开时翻页手势整体禁用（互斥，§5.8 验收条），只响应托盘内的下滑。
 *
 * <p>本类不持有任何 View / 数据，只做判定；调用方（{@code DashHome}）在自己的
 * {@code dispatchTouchEvent} 里先喂给 {@link #dispatch}，返回 true 就吃掉这次事件。
 * 之所以放在 dispatch 层而不是 {@code onTouchListener}：子 View（卡片、按钮）会先
 * 拿到事件，放在 dispatch 才能保证「一次滑动不会既点了按钮又翻了页」（旧
 * {@code HomeActivity} 也是这个原因把翻页放在 dispatchTouchEvent 里）。
 */
public class DashSwipe {

    public interface Callback {
        /** 水平跟手位移（设计 px，已含边界阻尼），用于平移两页。 */
        void onDrag(float dx);

        /** 松手后翻到目标页（0 = 信息主页 / 1 = 壁纸页）。 */
        void onFlip(int toPage);

        /** 松手但不翻页，归位到当前页。 */
        void onSettle(int page);

        /** 托盘下滑跟手（dy > 0，设计 px）；dy = 0 表示回弹到全开。 */
        void onSheetDrag(float dy);

        /** 上滑拉出托盘。 */
        void onSheetOpen();

        /** 下滑收起托盘。 */
        void onSheetClose();

        /** 双击（壁纸页换下一张）。 */
        void onDoubleTap();
    }

    private static final int AXIS_NONE = 0;
    private static final int AXIS_H = 1;
    private static final int AXIS_V = 2;

    private final Callback cb;
    private VelocityTracker vt;

    private float width = DashTokens.PAGE_W;
    private int page = 0;
    private boolean sheetOpen;

    private float downX, downY, lastX, lastY;
    private boolean dragging;
    private boolean consumed;
    private boolean sheetFired;
    private int axis = AXIS_NONE;
    private float maxAbsDx;
    private long lastTapAt;

    public DashSwipe(Callback cb) {
        this.cb = cb;
    }

    public void setPage(int p) {
        page = p;
    }

    public void setSheetOpen(boolean open) {
        sheetOpen = open;
        dragging = false;
        axis = AXIS_NONE;
    }

    /** 翻页位移的参照宽度（设计 px，通常是 1280）。 */
    public void setWidth(float w) {
        if (w > 0) width = w;
    }

    /** @return true = 这次事件已被手势消费，调用方不要再往下传。 */
    public boolean dispatch(MotionEvent ev) {
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = ev.getX();
                downY = lastY = ev.getY();
                dragging = false;
                consumed = false;
                sheetFired = false;
                axis = AXIS_NONE;
                maxAbsDx = 0f;
                if (vt == null) vt = VelocityTracker.obtain();
                vt.clear();
                vt.addMovement(ev);
                return false;

            case MotionEvent.ACTION_MOVE: {
                if (vt != null) vt.addMovement(ev);
                lastX = ev.getX();
                lastY = ev.getY();
                float dx = lastX - downX;
                float dy = lastY - downY;
                if (Math.abs(dx) > maxAbsDx) maxAbsDx = Math.abs(dx);

                if (sheetOpen) {
                    /* 托盘打开：只认下滑（托盘内），横滑一律不翻页。 */
                    if ((axis == AXIS_NONE || axis == AXIS_V) && dy > 0
                            && Math.abs(dy) > Math.abs(dx)) {
                        axis = AXIS_V;
                        dragging = true;
                        consumed = true;
                        cb.onSheetDrag(dy);
                        return true;
                    }
                    return consumed;
                }

                if (axis == AXIS_NONE) {
                    if (Math.abs(dx) < DashTokens.DRAG_SLOP && Math.abs(dy) < DashTokens.DRAG_SLOP) {
                        return false;
                    }
                    /* 方向先判后分发：横向主导才翻页，纵向主导才拉托盘。 */
                    axis = Math.abs(dx) > Math.abs(dy) * 1.2f ? AXIS_H : AXIS_V;
                }
                if (axis == AXIS_H) {
                    dragging = true;
                    consumed = true;
                    float eff = dx;
                    if (page == 0 && dx > 0) eff = dx * DashTokens.EDGE_DAMP;
                    else if (page == 1 && dx < 0) eff = dx * DashTokens.EDGE_DAMP;
                    cb.onDrag(eff);
                    return true;
                }
                /* 纵向：只有壁纸页上滑才拉托盘（位移 60 且速度 -600）。 */
                if (axis == AXIS_V && !sheetFired && page == 1 && dy < 0) {
                    if (-dy >= DashTokens.SHEET_PULL_PX) {
                        float vy = vt == null ? 0f : vt.getYVelocity();
                        if (vy <= DashTokens.SHEET_PULL_V || -dy >= DashTokens.SHEET_PULL_PX * 2f) {
                            sheetFired = true;
                            dragging = false;
                            consumed = true;
                            cb.onSheetOpen();
                            return true;
                        }
                    }
                }
                return consumed;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float dx = lastX - downX;
                float dy = lastY - downY;
                float vx = 0f, vy = 0f;
                if (vt != null) {
                    vt.addMovement(ev);
                    vt.computeCurrentVelocity(1000);
                    vx = vt.getXVelocity();
                    vy = vt.getYVelocity();
                }
                boolean wasConsumed = consumed || dragging || sheetFired;
                boolean wasDragging = dragging;
                dragging = false;
                consumed = false;
                axis = AXIS_NONE;
                if (sheetOpen || sheetFired) {
                    if (sheetFired) {
                        sheetFired = false;
                        return true;
                    }
                    if (wasDragging) {
                        if (dy >= DashTokens.SHEET_CLOSE_PX || vy >= DashTokens.SHEET_CLOSE_V) {
                            cb.onSheetClose();
                        } else {
                            cb.onSheetDrag(0f);
                        }
                        return true;
                    }
                    return false;
                }
                if (wasDragging) {
                    boolean byDx = Math.abs(dx) >= DashTokens.SWIPE_FLIP_PX
                            || Math.abs(vx) >= DashTokens.SWIPE_FLIP_V;
                    if (byDx) {
                        int target = page + (dx < 0 ? 1 : -1);
                        if (target < 0) target = 0;
                        if (target > 1) target = 1;
                        if (target != page) {
                            page = target;
                            cb.onFlip(target);
                        } else {
                            cb.onSettle(page);
                        }
                    } else {
                        cb.onSettle(page);
                    }
                    return true;
                }
                /* 轻触 / 双击：位移 < 24px 才算点击；两次间隔 < 300ms 触发双击。 */
                if (!wasConsumed && maxAbsDx < DashTokens.DOUBLE_TAP_SLOP
                        && Math.abs(dy) < DashTokens.DOUBLE_TAP_SLOP) {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastTapAt < DashTokens.DOUBLE_TAP_MS) {
                        lastTapAt = 0L;
                        cb.onDoubleTap();
                        return true;
                    }
                    lastTapAt = now;
                }
                return wasConsumed;
            }

            default:
                return false;
        }
    }

    /** 页面不可见（被内页盖住）时重置手势状态，避免「拖到一半被切走」的残留。 */
    public void reset() {
        dragging = false;
        consumed = false;
        sheetFired = false;
        axis = AXIS_NONE;
        lastTapAt = 0L;
    }

    public void release() {
        if (vt != null) {
            vt.recycle();
            vt = null;
        }
    }
}
