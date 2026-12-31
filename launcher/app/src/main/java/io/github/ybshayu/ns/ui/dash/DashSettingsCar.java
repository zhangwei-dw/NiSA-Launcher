package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.CarModelStore;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 设置 · 车模（§5.10.1）：昼 / 夜双槽上传 + 去背开关 + 恢复默认。
 *
 * <p>本类是「设置页右侧内容区」的一个内容视图（不是整页）：左侧导航（7 组）与「车模高亮」
 * 由 {@code SettingsPage} 负责，这里只画右侧 978×616 里那一块。
 *
 * <pre>
 *   标题行 「车模」22px + 副标 13px
 *   两张上传卡（481×326，各占一半）：188 高预览 + 「白天车模 / 夜间车模」+ 文件名·尺寸·底色 + 更换图片 / 恢复默认
 *   三行开关（52/行）：跟随昼夜自动切换 / 纯黑底自动去背 / 仅在驻车态显示（只读）
 *   底部说明 12px
 * </pre>
 *
 * <p><b>数据全部走既有 + 2.0.0 新 API</b>：{@code Prefs.getCarKeying / setCarKeying}（去背开关）、
 * {@code Prefs.getCarModel / setCarModel}（跟随昼夜 ↔ 固定白天）、
 * {@code CarModelStore.loadSlot / loadRes / resFor / clearSlot / hasCustom(ctx, night)}。
 * 真正的选图 + 去背导入在 {@code SettingsPage}（复用已有的存储权限 + 扫描选择器）里做，
 * 导入完成后由它调 {@link #refresh()}，本类不持有 Activity / 不吃 onActivityResult。
 */
public class DashSettingsCar extends FrameLayout {

    public interface Listener {
        /** 车模实际变了（导入 / 恢复默认 / 切换昼夜档）：Activity 要让主页重新 load。 */
        void onCarChanged();

        void onToast(String msg);

        /**
         * 点「更换图片」：交设置页打开选图（存储权限 + 扫描浮层，车机上既有那套）。
         *
         * @param night true = 夜间槽 {@code car_night.png}，false = 白天槽 {@code car_day.png}
         */
        void onPickImage(boolean night);

        /** 点「‹ 全部设置」：回设置总览（Page 头部已隐藏，返回键由 Activity 接管回桌面）。 */
        void onBack();
    }

    private final Prefs prefs;
    private Listener listener;
    private final TextView back;

    private final TextView title;
    private final TextView sub;

    private final FrameLayout dayBox;
    private final FrameLayout nightBox;
    private final ImageView dayImg;
    private final ImageView nightImg;
    private final TextView dayName;
    private final TextView nightName;
    private final TextView dayMeta;
    private final TextView nightMeta;
    private final TextView dayPick;
    private final TextView nightPick;
    private final TextView dayReset;
    private final TextView nightReset;

    private final LinearLayout optCard;
    private final FrameLayout[] switchRows = new FrameLayout[3];
    private final FrameLayout[] switches = new FrameLayout[3];
    private final View[] rowDividers = new View[3];
    private final TextView optTitle0, optSub0, optTitle1, optSub1, optTitle2, optSub2;
    private final TextView hint;

    public DashSettingsCar(Context c, Prefs prefs) {
        super(c);
        this.prefs = prefs;
        setBackground(null);

        title = Ui.text(c, "车模", DashTokens.T_CARD_TITLE, DashTokens.tx(), true);
        title.setSingleLine(true);
        title.setIncludeFontPadding(false);
        sub = Ui.text(c, "主页驻车态显示的车模照片 · 白天与夜间分别上传", 13f, DashTokens.tx3(), false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);

        back = Ui.text(c, "‹ 全部设置", 13f, DashTokens.tx2(), false);
        back.setGravity(Gravity.CENTER);
        back.setSingleLine(true);
        back.setPadding(14, 6, 14, 6);
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onBack();
            }
        });

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(title);
        head.addView(sub, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 16, 0, 16, 0));
        head.addView(Ui.spacer(c), Ui.lp(0, 1, 1f));
        head.addView(back);
        addView(head, Ui.flpm(LayoutParams.MATCH_PARENT, 34, Gravity.TOP | Gravity.START, 0, 0, 0, 0));

        /* ---- 两张上传卡 ---- */
        dayBox = Ui.frame(c);
        dayImg = new ImageView(c);
        dayImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        dayName = Ui.text(c, "白天车模", 15f, DashTokens.tx(), true);
        dayMeta = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx3(), false);
        dayPick = Ui.text(c, "更换图片", 14f, DashTokens.acc2(), true);
        dayReset = Ui.text(c, "恢复默认", 14f, DashTokens.tx2(), false);
        buildCard(c, dayBox, dayImg, dayName, dayMeta, dayPick, dayReset, false);

        nightBox = Ui.frame(c);
        nightImg = new ImageView(c);
        nightImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        nightName = Ui.text(c, "夜间车模", 15f, DashTokens.tx(), true);
        nightMeta = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx3(), false);
        nightPick = Ui.text(c, "更换图片", 14f, DashTokens.acc2(), true);
        nightReset = Ui.text(c, "恢复默认", 14f, DashTokens.tx2(), false);
        buildCard(c, nightBox, nightImg, nightName, nightMeta, nightPick, nightReset, true);

        LinearLayout cards = Ui.row(c);
        cards.addView(dayBox, Ui.lp(0, DashTokens.CAR_CARD_H, 1f));
        cards.addView(nightBox, Ui.lpm(0, DashTokens.CAR_CARD_H, 1f, 16, 0, 0, 0));
        addView(cards, Ui.flpm(LayoutParams.MATCH_PARENT, DashTokens.CAR_CARD_H,
                Gravity.TOP | Gravity.START, 0, 42, 0, 0));

        /* ---- 三行开关 ---- */
        optCard = Ui.col(c);
        optTitle0 = Ui.text(c, "跟随昼夜自动切换", 15f, DashTokens.tx(), true);
        optSub0 = Ui.text(c, "白天用「白天车模」，夜间用「夜间车模」", DashTokens.T_SUB,
                DashTokens.tx3(), false);
        optTitle1 = Ui.text(c, "纯黑底自动去背", 15f, DashTokens.tx(), true);
        optSub1 = Ui.text(c, "上传的图片是纯黑背景时，导入按亮度抠成透明", DashTokens.T_SUB,
                DashTokens.tx3(), false);
        optTitle2 = Ui.text(c, "仅在驻车态显示", 15f, DashTokens.tx(), true);
        optSub2 = Ui.text(c, "行车与巡航时车模位让给导航信息", DashTokens.T_SUB,
                DashTokens.tx3(), false);

        addOptRow(c, 0, optTitle0, optSub0, true, new OnClickListener() {
            public void onClick(View v) {
                toggleFollow();
            }
        });
        addOptRow(c, 1, optTitle1, optSub1, true, new OnClickListener() {
            public void onClick(View v) {
                toggleKeying();
            }
        });
        /* 第 3 行：只读展示（§5.10.1 明确「默认开，只读展示」）。 */
        addOptRow(c, 2, optTitle2, optSub2, false, null);
        addView(optCard, Ui.flpm(LayoutParams.MATCH_PARENT, DashTokens.OPT_CARD_H,
                Gravity.TOP | Gravity.START, 0, 360, 0, 0));

        hint = Ui.text(c,
                "支持 PNG / JPG / WebP，建议 262×420 竖版；黑底或透明底均可，导入时按开关自动去背",
                DashTokens.T_SUB, DashTokens.tx3(), false);
        hint.setSingleLine(true);
        addView(hint, Ui.flpm(LayoutParams.MATCH_PARENT, 18, Gravity.TOP | Gravity.START,
                0, 518, 0, 0));

        refresh();
        applyTheme();
    }

    private void buildCard(Context c, FrameLayout card, ImageView img, TextView name,
                           TextView meta, TextView pick, TextView reset, final boolean night) {
        card.setBackground(DashTokens.cardBg(DashTokens.R_CARD));

        FrameLayout preview = Ui.frame(c);
        preview.setBackground(Ui.glass(18f, DashTokens.tile2(), DashTokens.line2()));
        preview.setPadding(6, 6, 6, 6);
        preview.addView(img, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        card.addView(preview, Ui.flpm(LayoutParams.MATCH_PARENT, 176, Gravity.TOP | Gravity.START,
                16, 16, 16, 0));

        name.setSingleLine(true);
        card.addView(name, Ui.flpm(LayoutParams.MATCH_PARENT, 20, Gravity.TOP | Gravity.START,
                16, 198, 16, 0));

        meta.setSingleLine(true);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(meta, Ui.flpm(LayoutParams.MATCH_PARENT, 16, Gravity.TOP | Gravity.START,
                16, 222, 16, 0));

        LinearLayout btns = Ui.row(c);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        pick.setGravity(Gravity.CENTER);
        pick.setSingleLine(true);
        pick.setClickable(true);
        pick.setFocusable(true);
        pick.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onPickImage(night);
            }
        });
        btns.addView(pick, Ui.lp(0, 40, 1f));
        reset.setGravity(Gravity.CENTER);
        reset.setSingleLine(true);
        reset.setClickable(true);
        reset.setFocusable(true);
        reset.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                restore(night);
            }
        });
        btns.addView(reset, Ui.lpm(0, 40, 1f, 10, 0, 0, 0));
        card.addView(btns, Ui.flpm(LayoutParams.MATCH_PARENT, 40, Gravity.TOP | Gravity.START,
                16, 246, 16, 0));
    }

    private void addOptRow(Context c, int idx, TextView name, TextView desc, boolean clickable,
                           OnClickListener click) {
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(19, 0, 19, 0);

        LinearLayout texts = Ui.col(c);
        texts.addView(name);
        textSub(desc);
        texts.addView(desc, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 2, 0, 0));
        row.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout sw = Ui.frame(c);
        sw.setBackground(Ui.glass(13f, DashTokens.tile2(), 0));
        View knob = new View(c);
        knob.setBackground(Ui.oval(0xFFFFFFFF, 0));
        sw.addView(knob, Ui.flpm(20, 20, Gravity.START | Gravity.CENTER_VERTICAL, 3, 0, 0, 0));
        switches[idx] = sw;
        row.addView(sw, Ui.lpm(46, 26, 0, 12, 0, 0, 0));
        if (clickable) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(click);
        } else {
            sw.setAlpha(0.55f);   // 只读：视觉上退一档，不可点
        }

        FrameLayout box = Ui.frame(c);
        box.addView(row, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        if (idx < 2) {
            View line = new View(c);
            line.setBackgroundColor(DashTokens.line2());
            box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM | Gravity.START,
                    19, 0, 19, 0));
            rowDividers[idx] = line;
        }
        switchRows[idx] = box;
        optCard.addView(box, Ui.lp(LayoutParams.MATCH_PARENT, DashTokens.OPT_ROW_H));
    }

    private void textSub(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
    }

    /* ==================== 交互 ==================== */

    private void toggleFollow() {
        if (prefs == null) return;
        boolean on = followOn();
        if (on) {
            /* 关：双槽不生效，回内置车模（CAR_AUTO = 内置随昼夜）。 */
            prefs.setCarModel(Prefs.CAR_AUTO);
        } else {
            /* 开：走昼 / 夜双槽；某槽没传图 → 该槽 load() 自动回退内置，不会黑屏。 */
            prefs.setCarModel(Prefs.CAR_CUSTOM);
        }
        paintSwitches();
        if (listener != null) {
            listener.onCarChanged();
            listener.onToast(on ? "已关闭：不再按昼夜切换自定义车模" : "已跟随昼夜自动切换");
        }
    }

    private void toggleKeying() {
        if (prefs == null) return;
        boolean on = !prefs.getCarKeying();
        prefs.setCarKeying(on);
        paintSwitches();
        if (listener != null) listener.onToast(on ? "导入时自动去背：开" : "导入时自动去背：关");
    }

    private void restore(boolean night) {
        Context app = getContext().getApplicationContext();
        boolean removed;
        try {
            removed = CarModelStore.clearSlot(app, night);
        } catch (Throwable t) {
            removed = false;
        }
        if (!removed) {
            if (listener != null) listener.onToast("该槽位已是默认车模");
            return;
        }
        /* 两槽都空了且当前走自定义 → 回 CAR_AUTO（否则 CAR_CUSTOM 也会回退内置，等价，但保持语义干净）。 */
        if (prefs != null && prefs.getCarModel() == Prefs.CAR_CUSTOM
                && !CarModelStore.hasCustom(app, false) && !CarModelStore.hasCustom(app, true)) {
            prefs.setCarModel(Prefs.CAR_AUTO);
        }
        refresh();
        if (listener != null) {
            listener.onCarChanged();
            listener.onToast("已恢复默认" + (night ? "夜间" : "白天") + "车模");
        }
    }

    /**
     * 跟随昼夜开关的当前值：只有落在 {@code CAR_CUSTOM}（昼 / 夜双槽）才算开。
     *
     * <p>旧值 {@code CAR_WHITE} / {@code CAR_NIGHT}（v1.x 手选档）读到一律当作关，
     * 但不主动改档（换成 CAR_AUTO 会改变老用户看到的图）。
     */
    private boolean followOn() {
        if (prefs == null) return false;
        return prefs.getCarModel() == Prefs.CAR_CUSTOM;
    }

    /* ==================== 刷新 ==================== */

    /** 重读 Prefs + 重载两张预览（导入 / 恢复默认 / 进入本页时调用）。 */
    public void refresh() {
        Context app = getContext().getApplicationContext();
        loadSlotPreview(app, false, dayImg, dayMeta, dayPick);
        loadSlotPreview(app, true, nightImg, nightMeta, nightPick);
        paintSwitches();
    }

    private void loadSlotPreview(Context app, boolean night, ImageView img, TextView meta,
                                 TextView pick) {
        CarModelStore.Loaded custom = null;
        try {
            custom = CarModelStore.loadSlot(app, night);
        } catch (Throwable ignored) {
        }
        boolean isCustom = custom != null && custom.bitmap != null && !custom.bitmap.isRecycled();
        CarModelStore.Loaded shown = custom;
        if (!isCustom) {
            try {
                shown = CarModelStore.loadRes(app, CarModelStore.resFor(Prefs.CAR_AUTO, night));
            } catch (Throwable ignored) {
            }
        }
        Bitmap b = shown == null ? null : shown.bitmap;
        if (b != null && b.isRecycled()) b = null;
        img.setImageBitmap(b);
        String name = isCustom ? (night ? "car_night.png" : "car_day.png")
                : (night ? "内置夜间车模" : "内置白天车模");
        StringBuilder sb = new StringBuilder(name);
        if (b != null) {
            sb.append(" · ").append(b.getWidth()).append('×').append(b.getHeight());
        }
        if (isCustom) sb.append(b != null && b.hasAlpha() ? " · 透明底" : " · 原样");
        Ui.setText(meta, sb.toString());
        /* §5.10.1：该槽位无自定义 → 按钮文案变「从存储导入…」。 */
        Ui.setText(pick, isCustom ? "更换图片" : "从存储导入…");
    }

    private void paintSwitches() {
        paintSwitch(switches[0], followOn());
        paintSwitch(switches[1], prefs != null && prefs.getCarKeying());
        paintSwitch(switches[2], true);   // 仅在驻车态显示：恒开（只读）
    }

    private void paintSwitch(FrameLayout sw, boolean on) {
        if (sw == null) return;
        sw.setBackground(Ui.glass(13f, on ? DashTokens.acc() : DashTokens.trackOff(), 0));
        View knob = sw.getChildAt(0);
        if (knob == null) return;
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) knob.getLayoutParams();
        p.gravity = (on ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL;
        p.leftMargin = on ? 0 : 3;
        p.rightMargin = on ? 3 : 0;
        knob.setLayoutParams(p);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /* ==================== 主题 ==================== */

    public void applyTheme() {
        title.setTextColor(DashTokens.tx());
        sub.setTextColor(DashTokens.tx3());
        back.setTextColor(DashTokens.tx2());
        back.setBackground(Ui.glass(16f, DashTokens.tile2(), DashTokens.line2()));
        applyCardTheme(dayBox, dayImg, dayName, dayMeta, dayPick, dayReset);
        applyCardTheme(nightBox, nightImg, nightName, nightMeta, nightPick, nightReset);
        optCard.setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        optTitle0.setTextColor(DashTokens.tx());
        optTitle1.setTextColor(DashTokens.tx());
        optTitle2.setTextColor(DashTokens.tx());
        optSub0.setTextColor(DashTokens.tx3());
        optSub1.setTextColor(DashTokens.tx3());
        optSub2.setTextColor(DashTokens.tx3());
        for (int i = 0; i < rowDividers.length; i++) {
            if (rowDividers[i] != null) rowDividers[i].setBackgroundColor(DashTokens.line2());
        }
        for (int i = 0; i < switches.length; i++) {
            if (switches[i] != null) paintSwitch(switches[i], i == 0 ? followOn()
                    : i == 1 ? (prefs != null && prefs.getCarKeying()) : true);
        }
        hint.setTextColor(DashTokens.tx3());
    }

    private void applyCardTheme(FrameLayout card, ImageView img, TextView name, TextView meta,
                                TextView pick, TextView reset) {
        card.setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        View preview = card.getChildAt(0);
        if (preview != null) {
            preview.setBackground(Ui.glass(18f, DashTokens.tile2(), DashTokens.line2()));
        }
        name.setTextColor(DashTokens.tx());
        meta.setTextColor(DashTokens.tx3());
        pick.setBackground(Ui.glass(20f, DashTokens.accSoft(), 0));
        pick.setTextColor(DashTokens.acc2());
        reset.setBackground(Ui.glass(20f, DashTokens.tile2(), DashTokens.line2()));
        reset.setTextColor(DashTokens.tx2());
    }
}
