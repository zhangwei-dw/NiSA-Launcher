package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.CarModelStore;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Ui;

import java.util.Locale;

/**
 * 驻车态主舞台（§5.3，{@code navState() == NAV_IDLE}）。
 *
 * <p>布局（舞台内 800×540，内边距 28）：
 * <pre>
 *   [28,28]    档位胶囊「P 挡 · 已驻车」+「ACC 已上电」
 *   [28,26]    车模位 400×418（与胶囊在视觉上错开：车模底对齐、上缘 30px 透明）
 *   [rx,34]    时钟 120px（rx = 车模右侧 452，无车模时左移到 28）
 *   [rx,180]   日期 24px
 *   [rx,244]   三目的地 320×224（3 行 × 68 + 2 × 10）
 *   [28,478]   车况条：油量 / 总里程 / 车门 / 车灯
 * </pre>
 *
 * <p>空态规则（§5.3）：档位未知不带 P；时间无来源显示 {@code --:--}；车模
 * {@code load} 返回 null 时隐藏车模并把右侧列左移占满；车况任一项未知即该项 GONE，
 * 其余靠左排（不留空位）。
 */
public class StageIdle extends FrameLayout {

    private final View pillDot;
    private final TextView pillText;
    private final TextView accText;
    private final DashCarStage carStage;
    private final TextView clock;
    private final TextView date;
    private final DashDestRow dests;
    private final LinearLayout carInfo;
    private final LinearLayout[] infoCells = new LinearLayout[4];
    private final TextView[] infoTexts = new TextView[4];
    private final IconView[] infoIcons = new IconView[4];

    private boolean carVisible = true;
    private boolean nightLoaded;
    private boolean modelLoaded;

    public StageIdle(Context c) {
        super(c);

        /* ---- 车模位 ---- */
        carStage = new DashCarStage(c);
        addView(carStage, Ui.flpm(400, 418, Gravity.TOP | Gravity.START, 28, 26, 0, 0));

        /* ---- 时钟 / 日期 ---- */
        clock = Ui.text(c, "--:--", DashTokens.T_CLOCK, DashTokens.tx(), true);
        clock.setIncludeFontPadding(false);
        clock.setSingleLine(true);
        clock.setTypeface(Typeface.create(DashTokens.FONT_MEDIUM, Typeface.NORMAL));
        addView(clock, Ui.flpm(320, 140, Gravity.TOP | Gravity.START, 452, 34, 0, 0));

        date = Ui.text(c, "", 24f, DashTokens.tx2(), false);
        date.setSingleLine(true);
        addView(date, Ui.flpm(320, 34, Gravity.TOP | Gravity.START, 452, 180, 0, 0));

        /* ---- 三目的地 ---- */
        dests = new DashDestRow(c, false);
        addView(dests, Ui.flpm(320, 224, Gravity.TOP | Gravity.START, 452, 244, 0, 0));

        /* ---- 车况条（4 枚胶囊，未知即隐藏） ---- */
        carInfo = Ui.row(c);
        carInfo.setGravity(Gravity.CENTER_VERTICAL);
        String[] paths = {IconPaths.PULSE, IconPaths.ROAD, IconPaths.CAR, IconPaths.SUN};
        for (int i = 0; i < 4; i++) {
            LinearLayout cell = Ui.row(c);
            cell.setGravity(Gravity.CENTER_VERTICAL);
            cell.setBackground(Ui.glass(15f, DashTokens.tile2(), DashTokens.line2()));
            cell.setPadding(10, 0, 12, 0);
            IconView ico = new IconView(c, paths[i], IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
            ico.setColor(DashTokens.tx3());
            cell.addView(ico, Ui.lp(14, 14));
            TextView t = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx2(), false);
            t.setSingleLine(true);
            cell.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 6, 0, 0, 0));
            infoCells[i] = cell;
            infoIcons[i] = ico;
            infoTexts[i] = t;
            carInfo.addView(cell, Ui.lpm(LayoutParams.WRAP_CONTENT, 30, 0, i == 0 ? 0 : 8, 0, 0, 0));
        }
        addView(carInfo, Ui.flpm(744, 30, Gravity.TOP | Gravity.START, 28, 478, 0, 0));

        /* ---- 头部胶囊（最后加，压在车模位之上） ---- */
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        pillDot = new View(c);
        pillDot.setBackground(Ui.oval(DashTokens.grn(), 0));
        head.addView(pillDot, Ui.lp(8, 8));
        pillText = Ui.text(c, "驻车", DashTokens.T_BODY, DashTokens.tx(), true);
        pillText.setSingleLine(true);
        head.addView(pillText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 7, 0, 0, 0));
        accText = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx3(), false);
        accText.setSingleLine(true);
        head.addView(accText, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        addView(head, Ui.flpm(560, 28, Gravity.TOP | Gravity.START, 28, 28, 0, 0));

        applyTheme();
    }

    public void setDestListener(DashDestRow.Listener l) {
        dests.setListener(l);
    }

    /** 左侧车模区域点按（DashHome 接上「打开高德」）。 */
    void setCarClickListener(OnClickListener l) {
        carStage.setClickable(true);
        carStage.setFocusable(true);
        carStage.setOnClickListener(l);
    }

    public void setDest(int which, String name, String sub) {
        dests.setDest(which, name, sub);
    }

    /** 时钟与日期（DashHome 的 1s 节拍驱动，对齐整秒）。 */
    public void setClock(String hhmm, String dateLine) {
        Ui.setText(clock, hhmm);
        Ui.setText(date, dateLine);
    }

    /** 数据刷新：只更新文本与可见性，不重建 View。 */
    public void refresh(DataHub hub) {
        DataHub.Car car = hub.car;
        boolean parked = car.parkState == 1;
        Ui.setText(pillText, parked ? "P 挡 · 已驻车" : "驻车");
        Ui.setText(accText, car.acc ? "ACC 已上电" : "");
        accText.setVisibility(car.acc ? VISIBLE : GONE);

        /* 档位颜色：P 挡绿点，其余中性点。 */
        int dot = parked ? DashTokens.grn() : DashTokens.tx3();
        if (pillDot.getBackground() == null
                || pillDot.getTag() == null || ((Integer) pillDot.getTag()) != dot) {
            pillDot.setTag(dot);
            pillDot.setBackground(Ui.oval(dot, 0));
        }

        /* 车况条：未知项 GONE，其余靠左排。 */
        setInfo(0, car.fuelPercent >= 0,
                car.fuelPercent >= 0 ? "油量 " + car.fuelPercent + "%" : "", null);
        setInfo(1, car.totalMileage >= 0,
                car.totalMileage >= 0
                        ? String.format(Locale.US, "%,d km 总里程", car.totalMileage) : "", null);
        boolean doorsKnown = car.doorsKnown && car.doors != null;
        boolean anyOpen = false;
        if (doorsKnown) {
            for (int i = 0; i < car.doors.length; i++) {
                if (car.doors[i]) anyOpen = true;
            }
        }
        setInfo(2, doorsKnown, doorsKnown ? (anyOpen ? "车门 未关" : "车门 已关") : "",
                anyOpen ? DashTokens.red() : null);
        boolean lightsKnown = car.illKnown || car.lights >= 0;
        boolean lampOn = car.beamLight || car.highBeam || car.frontFog;
        setInfo(3, lightsKnown, lightsKnown ? (lampOn ? "车灯 已开" : "车灯 已关") : "", null);
    }

    private void setInfo(int i, boolean show, String text, Integer colorOverride) {
        LinearLayout cell = infoCells[i];
        if (cell == null) return;
        int want = show ? VISIBLE : GONE;
        if (cell.getVisibility() != want) cell.setVisibility(want);
        if (!show) return;
        Ui.setText(infoTexts[i], text);
        int color = colorOverride != null ? colorOverride : DashTokens.tx2();
        if (infoTexts[i].getCurrentTextColor() != color) infoTexts[i].setTextColor(color);
    }

    /**
     * 车模：只在昼夜变化或显式调用时才 {@code load}（缓存命中，零读盘）。
     *
     * @param force true = 忽略「已加载过」判断强制重取（如刚导入新车模）
     */
    public void refreshCarModel(Context ctx, boolean night, boolean force) {
        if (modelLoaded && !force && nightLoaded == night) return;
        modelLoaded = true;
        nightLoaded = night;
        CarModelStore.Loaded l = null;
        try {
            l = CarModelStore.load(ctx, night);
        } catch (Throwable ignored) {
        }
        Bitmap bmp = l == null ? null : l.bitmap;
        if (bmp == null || bmp.isRecycled()) {
            setCarVisible(false);
            return;
        }
        setCarVisible(true);
        carStage.setCar(bmp, l.bbox, night);
    }

    /** 无车模 → 隐藏车模位，右侧列左移占满（§5.3）。 */
    private void setCarVisible(boolean visible) {
        if (carVisible == visible && carStage.getVisibility() == (visible ? VISIBLE : GONE)) {
            return;
        }
        carVisible = visible;
        carStage.setVisibility(visible ? VISIBLE : GONE);
        int x = visible ? 452 : 28;
        int w = visible ? 320 : 744;
        place(clock, x, 34, w, 140);
        place(date, x, 180, w, 34);
        place(dests, x, 244, w, 224);
    }

    private void place(View v, int x, int y, int w, int h) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        if (lp == null) {
            lp = new FrameLayout.LayoutParams(w, h);
            v.setLayoutParams(lp);
        }
        if (lp.leftMargin == x && lp.topMargin == y && lp.width == w && lp.height == h) return;
        lp.width = w;
        lp.height = h;
        lp.setMargins(x, y, 0, 0);
        lp.gravity = Gravity.TOP | Gravity.START;
        v.setLayoutParams(lp);
    }

    /** 昼夜切换后重刷配色。 */
    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_STAGE));
        clock.setTextColor(DashTokens.tx());
        date.setTextColor(DashTokens.tx2());
        pillText.setTextColor(DashTokens.tx());
        accText.setTextColor(DashTokens.tx3());
        for (int i = 0; i < 4; i++) {
            if (infoCells[i] == null) continue;
            infoCells[i].setBackground(Ui.glass(15f, DashTokens.tile2(), DashTokens.line2()));
            infoIcons[i].setColor(DashTokens.tx3());
            infoTexts[i].setTextColor(DashTokens.tx2());
        }
        dests.applyTheme();
    }
}
