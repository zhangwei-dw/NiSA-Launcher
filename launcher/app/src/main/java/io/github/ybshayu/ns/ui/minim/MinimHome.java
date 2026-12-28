package io.github.ybshayu.ns.ui.minim;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ViewConfiguration;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 极简模式主页（三卡横排）。
 *
 * 结构：[卡0][白竖条][卡1][白竖条][卡2]，weight 1:1:1，
 * 最多一张展开成 2（50/25/25）。
 * 外观走 {@link MinimSkin}（昼夜两套"天光+远山"面板，按原型 v2 的 .card 实现）。
 *
 * 交互：
 * <ul>
 *   <li><b>轻点卡片</b>：展开/收起该卡（唯一的"改大小"入口）。</li>
 *   <li><b>长按卡片</b>：拾起（卡变半透明）——接着横拖 = 与最近的卡互换槽位。</li>
 *   <li>天气应用卡内的应用翻页区**不抢手势**（{@link MinimAppCard#handlesHorizontal}）。</li>
 * </ul>
 *
 * <p>v1.9.13：按用户要求把卡片之间的**白色竖条加回来**（和 v1.9.8 之前一样的外观），
 * 但它只作间隔，**不参与手势、不能拖宽**；同时删掉长按弹出的
 * 「收起此卡 / 换入：…」菜单（用户明确不要那类提示）。
 * 改宽度仍然只有"轻点放大"一条路。
 *
 * <p>为什么换位要"长按拾起"再拖：Activity 的翻页手势阈值是 10% 屏宽，
 * 不先拾起的话一次横滑会被翻页先吃掉，变成"既翻页又换卡"（2026-10-16 测试机实测）。
 * 拾起期间 {@link #isPickingUp()} 为真，Activity 那边靠它让路。
 *
 * 昼夜切换后颜色需要重刷：MinimSkin 的色值在构造期读取，
 * 所以主题变化时由 HomeScreen 调 {@link #rebuild()} 重建三张卡。
 */
public class MinimHome extends FrameLayout {

    public static final int NAV = 0, MUSIC = 1, WAPP = 2;

    /* 卡间白竖条：30px 间隔带 + 8×96px 胶囊（Phase 2 决策 3：抬升余光可辨度，仍不接收触摸）。 */
    private static final int GRIP_W = 30;
    private static final int PILL_W = 8;
    private static final int PILL_H = 96;

    public interface Listener {
        void onOpenNav();
        void onGoHome();
        void onGoCompany();
        /** v1.1.5：第三个快捷入口（自定义地址 / 学校）。 */
        void onGoCustom();
        void onOpenApp(AppRepo.Entry e);
        void onMusicToggle();
        void onMusicPrev();
        void onMusicNext();
        /** v2.9.11：点音源芯片切换音源（蓝牙/USB/FM）。 */
        void onMusicSource(int src);
        void onWeatherRefresh();
        /** 极简导航卡的 X：结束高德导航。 */
        void onExitNav();
        /** 极简页左上角 NiSA：切昼夜。 */
        void onBrandClick();
        void onHomeLockChanged(boolean locked);
    }

    private final AppRepo repo;
    private final Prefs prefs;
    private final LinearLayout row;
    private final BrandControl brand;

    private MinimNavCard navCard;
    private MinimMusicCard musicCard;
    private MinimAppCard appCard;
    private final View[] cardViews = new View[3];

    /** slots[i] = 第 i 槽的卡型。 */
    private final int[] slots = new int[3];
    /** -1 = 全收起，0..2 = 展开槽。 */
    private int expanded = -1;
    /** Phase 2 决策 3：导航中强制左卡展开、禁用双击重排，导航结束恢复用户上次选择。 */
    private boolean navDriving;
    private int savedExpand = -1;
    private int[] savedSlots;

    private Listener listener;

    /* 手势状态：只有"拾起换位"一条拖动路径（改宽度已改为纯点击） */
    private static final int IDLE = 0, SWAP = 2;
    private int mode = IDLE;
    private float downX, downY;
    private int downCard = -1;
    private int swapTo = -1;
    /** 长按拾起（拾起后横拖才换位）。 */
    private boolean pickedUp;

    /* v2.9.12 点击逻辑：
     *  · 双击卡片 = 展开/收起（原单击展开改掉，避免误触变两列）；
     *  · 单击左侧导航卡 = 进入高德地图；单击音乐/应用卡无动作；
     *  · 单击动作延迟 DOUBLE_TAP_MS 执行，期间若来了第二击就改判双击并取消单击动作。 */
    private static final long DOUBLE_TAP_MS = 350L;
    private final Handler tapHandler = new Handler(Looper.getMainLooper());
    private View lastTapCard;
    private long lastTapAt;
    private View pendingSingleCard;
    private final Runnable singleTapAction = new Runnable() {
        public void run() {
            View card = pendingSingleCard;
            pendingSingleCard = null;
            lastTapCard = null;
            lastTapAt = 0;
            if (card == null || pickedUp) return;
            /* 只有左侧导航卡单击有动作（进入高德地图）；音乐卡/应用卡单击不做事。 */
            if (card == navCard && listener != null) {
                listener.onOpenNav();
            }
        }
    };

    public MinimHome(Context c, AppRepo repo, Prefs prefs) {
        super(c);
        this.prefs = prefs;
        this.repo = repo;

        loadSlots();

        row = Ui.row(c);
        /* v1.9.29：去掉 LayoutTransition.CHANGING。
         * 换卡/展开时它会在 300ms 内动画子 View 的 bounds，而 RoundedCard 按当前
         * 卡片宽度裁切，过渡期间就会出现内容被切一半、文字贴边。
         * 结构变化一律即时完成，既正确又省主线程。 */
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        buildCards(c);
        brand = new BrandControl(c);
        addView(brand, Ui.flpm(88, 48, Gravity.TOP | Gravity.START, 22, 0, 0, 0));
    }

    /* ---------- 卡片装配 ---------- */

    private void buildCards(Context c) {
        navCard = new MinimNavCard(c);
        musicCard = new MinimMusicCard(c);
        appCard = new MinimAppCard(c, repo, prefs);
        cardViews[NAV] = navCard;
        cardViews[MUSIC] = musicCard;
        cardViews[WAPP] = appCard;

        navCard.setListener(new MinimNavCard.Listener() {
            public void onOpenNav() {
                if (listener != null) listener.onOpenNav();
            }

            public void onGoHome() {
                if (listener != null) listener.onGoHome();
            }

            public void onGoCompany() {
                if (listener != null) listener.onGoCompany();
            }

            public void onGoCustom() {
                if (listener != null) listener.onGoCustom();
            }

            public void onExitNav() {
                if (listener != null) listener.onExitNav();
            }

            public void onBrandClick() {
                if (listener != null) listener.onBrandClick();
            }
        });
        musicCard.setListener(new MinimMusicCard.Listener() {
            public void onToggle() {
                if (listener != null) listener.onMusicToggle();
            }

            public void onPrev() {
                if (listener != null) listener.onMusicPrev();
            }

            public void onNext() {
                if (listener != null) listener.onMusicNext();
            }

            public void onSource(int src) {
                if (listener != null) listener.onMusicSource(src);
            }
        });
        appCard.setListener(new MinimAppCard.Listener() {
            public void onApp(AppRepo.Entry e) {
                if (listener != null) listener.onOpenApp(e);
            }

            public void onWeatherRefresh() {
                if (listener != null) listener.onWeatherRefresh();
            }
        });
        bindCardTap(navCard);
        bindCardTap(musicCard);
        bindCardTap(appCard);

        buildRow();
        applyWallpaperTransparency();
    }

    private void applyWallpaperTransparency() {
        for (View card : cardViews) {
            if (card instanceof RoundedCard) {
                ((RoundedCard) card).applyWallpaperTransparency();
            }
        }
    }

    /** v2.9.8：壁纸/昼夜变了，让三张毛玻璃卡重画（模糊底图由 MinimBackdrop 按版本自动重建）。 */
    public void invalidateGlass() {
        for (int i = 0; i < cardViews.length; i++) {
            if (cardViews[i] != null) cardViews[i].invalidate();
        }
        invalidate();
    }

    /** 昼夜切换后重建（MinimSkin 色值在构造期读取）。 */
    public void rebuild() {        /* v1.9.29：旧应用卡还注册在 AppRepo 上，重建前必须摘掉，否则每次
         * 昼夜切换都会多留一个监听器，应用列表变化时越积越多的卡一起 rebuild。 */
        if (appCard != null) repo.removeListener(appCard);
        row.removeAllViews();
        buildCards(getContext());
        refreshHomeLock();
    }

    /** v1.1.1：设置页切换车辆模型后刷新极简导航卡车模。 */
    public void refreshCarModel() {
        if (navCard != null) navCard.refreshCarModel();
    }

    /** 页面重新可见时调用：极简页在 INVISIBLE 期间不会重建应用网格。 */
    public void onShown() {
        refreshHomeLock();
        if (appCard != null) appCard.onShown();
    }

    public void refreshHomeLock() {
        brand.setContentDescription(prefs.getHomeLock()
                ? "NiSA，主页已锁定。单击切换昼夜，长按解锁主页"
                : "NiSA，主页未锁定。单击切换昼夜，长按锁定主页");
        brand.invalidate();
    }

    public boolean isBrandLongPressed() {
        return brand.longPerformed;
    }

    private final class BrandControl extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF lockBody = new RectF(51, 10, 61, 18);
        private final RectF shackle = new RectF();
        private final int touchSlop;
        private float startX, startY;
        private boolean tracking;
        private boolean longPerformed;
        private final Runnable hold = new Runnable() {
            public void run() {
                if (tracking && isShown() && hasWindowFocus()) {
                    longPerformed = performLongClick();
                }
            }
        };

        BrandControl(Context context) {
            super(context);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setFocusable(true);
            setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    if (listener != null) listener.onBrandClick();
                }
            });
            setOnLongClickListener(new OnLongClickListener() {
                public boolean onLongClick(View view) {
                    boolean locked = !prefs.getHomeLock();
                    prefs.setHomeLock(locked);
                    refreshHomeLock();
                    if (listener != null) listener.onHomeLockChanged(locked);
                    return true;
                }
            });
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setColor(MinimSkin.tx2());
            paint.setStyle(Paint.Style.FILL);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setTextSize(14);
            canvas.drawText("NiSA", 6, 17, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.4f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawRoundRect(lockBody, 1.5f, 1.5f, paint);
            boolean locked = prefs.getHomeLock();
            shackle.set(locked ? 53 : 57, 4, locked ? 59 : 63, 14);
            canvas.drawArc(shackle, 180, 180, false, paint);
            canvas.drawLine(locked ? 53 : 63, 9, locked ? 53 : 63, 10, paint);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(56, 13, 1, paint);
            canvas.drawLine(56, 13, 56, 15, paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelHold();
                    longPerformed = false;
                    startX = event.getX();
                    startY = event.getY();
                    tracking = true;
                    setPressed(true);
                    postDelayed(hold, 800);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float deltaX = event.getX() - startX;
                    float deltaY = event.getY() - startY;
                    if (deltaX * deltaX + deltaY * deltaY > touchSlop * touchSlop) cancelHold();
                    return true;
                case MotionEvent.ACTION_UP:
                    boolean click = tracking && !longPerformed;
                    cancelHold();
                    longPerformed = false;
                    if (click) performClick();
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    cancelHold();
                    return true;
                default:
                    return true;
            }
        }

        private void cancelHold() {
            removeCallbacks(hold);
            tracking = false;
            setPressed(false);
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (hold != null && visibility != VISIBLE) {
                cancelHold();
                longPerformed = false;
            }
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            super.onWindowFocusChanged(hasFocus);
            if (!hasFocus) {
                cancelHold();
                longPerformed = false;
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelHold();
            longPerformed = false;
            super.onDetachedFromWindow();
        }
    }

    /* ---------- 持久化 ---------- */

    private void loadSlots() {
        String s = prefs.getMinimSlots();
        int[] def = {NAV, MUSIC, WAPP};   // 默认：导航｜音乐｜天气应用（对齐原型 v2.5 拍板）
        if (s == null || s.length() == 0) {
            slots[0] = def[0];
            slots[1] = def[1];
            slots[2] = def[2];
        } else {
            String[] parts = s.split(",");
            for (int i = 0; i < 3; i++) {
                slots[i] = i < parts.length ? parseInt(parts[i], def[i]) : def[i];
            }
        }
        expanded = prefs.getMinimExpand();
        if (expanded < -1 || expanded > 2) expanded = -1;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private void saveSlots() {
        prefs.setMinimSlots(slots[0] + "," + slots[1] + "," + slots[2]);
        prefs.setMinimExpand(expanded);
    }

    /* ---------- 布局 ---------- */

    private void buildRow() {
        row.removeAllViews();
        int[] vis = visibleSlots();
        for (int k = 0; k < vis.length; k++) {
            int i = vis[k];
            View v = cardViews[slots[i]];
            v.setVisibility(VISIBLE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LayoutParams.MATCH_PARENT, expanded == i ? 2f : 1f);
            row.addView(v, lp);
            if (k < vis.length - 1) {
                row.addView(makeGrip(getContext()),
                        new LinearLayout.LayoutParams(GRIP_W, LayoutParams.MATCH_PARENT));
            }
        }
        /* 被"吃掉位置"的相邻卡直接隐藏 */
        for (int i = 0; i < 3; i++) {
            boolean shown = false;
            for (int k : vis) if (k == i) { shown = true; break; }
            if (!shown) cardViews[slots[i]].setVisibility(GONE);
        }
        applyCardExpandedStates();
        /* v1.9.29：换槽/展开后应用卡可能被重新挂到 row 上，补一次网格检查。 */
        if (appCard != null && appCard.getVisibility() == VISIBLE) appCard.onShown();
    }

    /**
     * v1.9.22：展开时不是 2:1:1，而是**吃掉相邻卡的位置并把相邻卡隐藏**：
     * <ul>
     *   <li>展开槽 0（最左）：占 0+1，隐藏 1，显示 [0][2]</li>
     *   <li>展开槽 1（中间）：占 1+2，隐藏 2，显示 [0][1]</li>
     *   <li>展开槽 2（最右）：占 1+2，隐藏 1，显示 [0][2]</li>
     * </ul>
     * 全收起时显示三张。
     */
    private int[] visibleSlots() {
        if (expanded == 0) return new int[]{0, 2};
        if (expanded == 1) return new int[]{0, 1};
        if (expanded == 2) return new int[]{0, 2};
        return new int[]{0, 1, 2};
    }

    private void applyCardExpandedStates() {
        for (int i = 0; i < 3; i++) {
            View v = cardViews[slots[i]];
            boolean exp = expanded == i;
            if (v == navCard) navCard.setExpanded(exp);
            else if (v == musicCard) musicCard.setExpanded(exp);
            else if (v == appCard) appCard.setExpanded(exp);
        }
    }

    /** 卡间白竖条：只作间隔，不接收触摸、不参与拖宽。 */
    private View makeGrip(Context c) {
        FrameLayout band = new FrameLayout(c);
        /* 视图比胶囊大 20px，给日间投影留出不被裁掉的余量 */
        band.addView(new GripPill(c),
                Ui.flpm(PILL_W + 20, PILL_H + 20, Gravity.CENTER, 0, 0, 0, 0));
        return band;
    }

    /**
     * 白胶囊。昼间卡片本身接近纯白，纯白胶囊会"消失"，所以按原型
     * {@code --pillSh} 加一层柔和投影；夜间卡片是深色，投影反而脏，去掉。
     */
    private static final class GripPill extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        GripPill(Context c) {
            super(c);
            /* P2：去掉了 setLayerType(LAYER_TYPE_SOFTWARE, null)。
             * 原先为了 setShadowLayer 强制 CPU 离屏栅格化并分配软件位图，每帧多一次离屏绘制；
             * 现在投影用硬件加速的圆角矩形近似，不再需要软件层。 */
        }

        @Override
        protected void onDraw(Canvas cv) {
            float pad = 10f;
            float w = getWidth() - pad * 2, h = getHeight() - pad * 2, r = w / 2f;
            if (!MinimSkin.night()) {
                /* 昼间：用两层半透明圆角矩形近似原 8px 柔影（硬件加速，零离屏层）。 */
                p.setColor(0x142B3442);
                rect.set(pad - 2f, pad - 1f, pad + w + 2f, pad + h + 3f);
                cv.drawRoundRect(rect, r + 2f, r + 2f, p);
                p.setColor(0x1C2B3442);
                rect.set(pad - 1f, pad, pad + w + 1f, pad + h + 1f);
                cv.drawRoundRect(rect, r + 1f, r + 1f, p);
            }
            p.setColor(MinimSkin.pill());
            rect.set(pad, pad, pad + w, pad + h);
            cv.drawRoundRect(rect, r, r, p);
        }
    }

    /** v2.9.12：单击=导航卡进高德（延迟判定防与双击冲突）；双击=展开/收起；长按=拾起换位。 */
    private void bindCardTap(final View card) {
        card.setClickable(true);
        card.setLongClickable(true);
        card.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (pickedUp) return;   // 拾起后的抬手不当作点击
                onCardClicked(card);
            }
        });
        card.setOnLongClickListener(new OnLongClickListener() {
            public boolean onLongClick(View v) {
                cancelPendingTap();
                int i = indexOf(card);
                if (i < 0) return true;
                pickedUp = true;
                downCard = i;
                card.setAlpha(0.8f);
                return true;
            }
        });
    }

    /** 卡片点击判定：同一张卡在 DOUBLE_TAP_MS 内第二击 → 展开/收起；否则延迟执行单击动作。 */
    private void onCardClicked(View card) {
        long now = SystemClock.uptimeMillis();
        if (card == lastTapCard && now - lastTapAt <= DOUBLE_TAP_MS) {
            cancelPendingTap();
            lastTapCard = null;
            lastTapAt = 0;
            int i = indexOf(card);
            /* 导航中禁止双击重排整屏，避免驾驶分心。 */
            if (i >= 0 && !navDriving) setExpanded(expanded == i ? -1 : i);
            return;
        }
        lastTapCard = card;
        lastTapAt = now;
        pendingSingleCard = card;
        tapHandler.removeCallbacks(singleTapAction);
        tapHandler.postDelayed(singleTapAction, DOUBLE_TAP_MS);
    }

    /** 取消尚未执行的单击动作（双击/长按/页面隐藏时必须调，防止误开高德）。 */
    private void cancelPendingTap() {
        tapHandler.removeCallbacks(singleTapAction);
        pendingSingleCard = null;
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) {
            cancelPendingTap();
            lastTapCard = null;
            lastTapAt = 0;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPendingTap();
        super.onDetachedFromWindow();
    }

    /** 是否处于"长按拾起"状态（HomeActivity 的翻页手势靠它让路）。 */
    public boolean isPickingUp() {
        return pickedUp;
    }

    private int indexOf(View card) {
        for (int i = 0; i < 3; i++) if (cardViews[slots[i]] == card) return i;
        return -1;
    }

    /* ---------- 展开状态 ---------- */

    private void setExpanded(int idx) {
        expanded = idx;
        saveSlots();
        buildRow();
    }

    /* ---------- 手势：只剩"长按拾起后拖卡互换"（白竖条不参与手势） ---------- */

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                resetPickup();
                downCard = cardAt(ev.getX(), ev.getY());
                return false;      // 不抢 DOWN：轻点/长按交给卡片自己
            case MotionEvent.ACTION_MOVE:
                float dx = ev.getX() - downX, dy = ev.getY() - downY;
                /* 换位只在"长按拾起"之后触发（否则会和 Activity 的翻页手势打架） */
                if (pickedUp && downCard >= 0
                        && Math.abs(dx) > 24 && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                    startSwap();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                resetPickup();     // 长按后没拖就抬手：把半透明恢复
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (mode == SWAP) swapMove(ev.getX());
                return mode != IDLE;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (mode == SWAP) swapEnd();
                resetPickup();
                return true;
            default:
                return true;
        }
    }

    private int cardAt(float x, float y) {
        for (int i = 0; i < 3; i++) {
            View v = cardViews[slots[i]];
            if (v == null || v.getVisibility() != VISIBLE) continue;
            if (x >= v.getLeft() && x <= v.getRight() && y >= v.getTop() && y <= v.getBottom()) {
                if (v == appCard && appCard.handlesHorizontal((int) (x - v.getLeft()), (int) (y - v.getTop()))) {
                    return -1;   // 翻页区交还给卡片自己
                }
                return i;
            }
        }
        return -1;
    }

    private void startSwap() {
        mode = SWAP;
        View v = cardViews[slots[downCard]];
        v.setAlpha(0.55f);
        swapTo = downCard;
    }

    /** 清掉"长按拾起"的半透明状态（抬手/取消/新手势按下都走这里）。 */
    private void resetPickup() {
        pickedUp = false;
        mode = IDLE;
        downCard = -1;
        swapTo = -1;
        for (int i = 0; i < 3; i++) if (cardViews[i] != null) cardViews[i].setAlpha(1f);
    }

    private void swapMove(float x) {
        int best = downCard;
        float bd = Float.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            View v = cardViews[slots[i]];
            if (v == null || v.getVisibility() != VISIBLE) continue;
            float cx = (v.getLeft() + v.getRight()) / 2f;
            float d = Math.abs(x - cx);
            if (d < bd) {
                bd = d;
                best = i;
            }
        }
        swapTo = best;
    }

    private void swapEnd() {
        View v = cardViews[slots[downCard]];
        v.setAlpha(1f);
        if (swapTo >= 0 && swapTo != downCard) {
            int a = slots[downCard];
            slots[downCard] = slots[swapTo];
            slots[swapTo] = a;
            if (expanded == downCard) expanded = swapTo;
            else if (expanded == swapTo) expanded = downCard;
            saveSlots();
            buildRow();
        }
        swapTo = -1;
    }

    /* ---------- 数据分发 ---------- */

    /** v1.1.5：设置页修改常用地址名称后刷新极简导航卡快捷按钮。 */
    public void setCustomLabel(String label) {
        if (navCard != null) navCard.setCustomLabel(label);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void updateNav(DataHub hub) {
        navCard.update(hub);
        if (hub == null) return;
        boolean driving = hub.navigating();
        if (driving != navDriving) {
            navDriving = driving;
            if (driving) {
                savedExpand = expanded;
                savedSlots = new int[]{slots[0], slots[1], slots[2]};
                if (expanded != 0 || slots[0] != NAV) {
                    /* 强制左导航卡展开，槽位归位到 0（不落盘，导航结束恢复）。 */
                    slots[0] = NAV;
                    expanded = 0;
                    buildRow();
                }
            } else {
                expanded = savedExpand;
                if (savedSlots != null) {
                    slots[0] = savedSlots[0];
                    slots[1] = savedSlots[1];
                    slots[2] = savedSlots[2];
                    savedSlots = null;
                }
                buildRow();
            }
        }
    }

    public void updateMusic(DataHub hub) {
        musicCard.update(hub);
    }

    public void updateWeather(DataHub hub) {
        appCard.update(hub);
    }

    public void updateClock(String hhmm, String dateOnly, String week) {
        appCard.setDate(dateOnly + " " + week);
        appCard.setClock(hhmm);
    }

    public void refreshApps() {
        appCard.refresh();
    }
}
