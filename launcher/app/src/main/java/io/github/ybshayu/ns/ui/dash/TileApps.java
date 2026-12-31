package io.github.ybshayu.ns.ui.dash;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Ui;

import java.util.ArrayList;
import java.util.List;

/**
 * 常用应用卡（§5.6，[1048,332,208,284]）。
 *
 * <p>2×2 四宫格，每格 48 图标 + 12.5px 名称 + 48 触控热区（设计空间 ≥ 48×48 的规范）。
 * 数据来自 {@code Prefs.getQuickApps()}（与两侧上滑「快捷面板」共用同一份 4 格列表），
 * 图标走 {@code AppRepo.iconOf}（命中缓存直接返回，未命中异步加载并回调刷新）。
 *
 * <p>空态：包名为空、或 {@code AppRepo} 里解析不到（应用被卸载）→ 退化为「＋」，
 * 点击走 {@link Listener#onPick(int)} 打开现有的「更换第 N 格」选择器，不显示死图标。
 */
public class TileApps extends FrameLayout {

    public interface Listener {
        /** 右上角「全部 ›」。 */
        void onAll();

        void onApp(String pkg, String label);

        /** 空槽点击：打开第 slot 格的选择器（复用 QuickPanel 的更换面板）。 */
        void onPick(int slot);
    }

    private static final int CELL_W = 81, CELL_H = 100, CELL_GAP = 8;

    private final AppRepo repo;
    private final Prefs prefs;
    private final FrameLayout[] cells = new FrameLayout[4];
    private final FrameLayout[] iconBoxes = new FrameLayout[4];
    private final ImageView[] images = new ImageView[4];
    private final IconView[] plus = new IconView[4];
    private final TextView[] names = new TextView[4];
    private final String[] pkgs = new String[4];
    private final String[] labels = new String[4];

    private Listener listener;
    private String lastSig = "";

    public TileApps(Context c, AppRepo repo, Prefs prefs) {
        super(c);
        this.repo = repo;
        this.prefs = prefs;
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(c, "常用", 14f, DashTokens.tx(), true);
        title.setSingleLine(true);
        head.addView(title);
        head.addView(Ui.spacer(c));
        TextView all = Ui.text(c, "全部 ›", 13f, DashTokens.acc2(), false);
        all.setSingleLine(true);
        all.setPadding(8, 6, 0, 6);
        all.setClickable(true);
        all.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onAll();
            }
        });
        head.addView(all);
        addView(head, Ui.flpm(170, 22, Gravity.TOP | Gravity.START, 19, 19, 0, 0));

        for (int i = 0; i < 4; i++) {
            cells[i] = buildCell(c, i);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(CELL_W, CELL_H);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = 19 + (i % 2) * (CELL_W + CELL_GAP);
            lp.topMargin = 56 + (i / 2) * (CELL_H + CELL_GAP);
            addView(cells[i], lp);
        }

        refresh();
    }

    private FrameLayout buildCell(Context c, final int slot) {
        FrameLayout cell = Ui.frame(c);
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener == null) return;
                if (pkgs[slot] != null && pkgs[slot].length() > 0) {
                    listener.onApp(pkgs[slot], labels[slot] == null ? "" : labels[slot]);
                } else {
                    listener.onPick(slot);
                }
            }
        });

        FrameLayout box = Ui.frame(c);
        box.setBackground(Ui.glass(14f, DashTokens.tile2(), DashTokens.line2()));
        ImageView img = new ImageView(c);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        img.setVisibility(GONE);
        box.addView(img, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        IconView add = new IconView(c, IconPaths.PLUS, IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        add.setColor(DashTokens.tx3());
        box.addView(add, Ui.flGravity(20, 20, Gravity.CENTER));
        cell.addView(box, Ui.flpm(48, 48, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 6, 0, 0));

        TextView name = Ui.text(c, "", DashTokens.T_SUB, DashTokens.tx2(), false);
        name.setSingleLine(true);
        name.setGravity(Gravity.CENTER);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cell.addView(name, Ui.flpm(CELL_W, 20, Gravity.TOP | Gravity.START, 0, 62, 0, 0));

        iconBoxes[slot] = box;
        images[slot] = img;
        plus[slot] = add;
        names[slot] = name;
        return cell;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 重新读 QuickApps 并解析图标（进入时 / 常用应用变更后调用）。
     *
     * <p>1s 节拍也会调到这里（为了捕捉 AppRepo 异步到位的图标），所以先用
     * 「包名 + 名称 + 图标对象身份」拼一个签名，没变就直接返回，避免每秒
     * 重复 setImageDrawable 触发整格重绘。
     */
    public void refresh() {
        ArrayList<String> quick = prefs == null ? new ArrayList<String>() : prefs.getQuickApps();
        List<AppRepo.Entry> apps = repo == null ? null : repo.apps();
        String[] nextPkg = new String[4];
        String[] nextLabel = new String[4];
        Drawable[] nextIcon = new Drawable[4];
        StringBuilder sig = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            String pkg = i < quick.size() ? quick.get(i) : "";
            AppRepo.Entry e = (pkg == null || pkg.length() == 0) ? null : find(apps, pkg);
            if (e == null) {
                nextPkg[i] = "";
                nextLabel[i] = "";
                nextIcon[i] = null;
                sig.append(i).append("||");
                continue;
            }
            nextPkg[i] = e.pkg;
            nextLabel[i] = e.label;
            nextIcon[i] = repo.iconOf(e);
            sig.append(i).append('|').append(e.pkg).append('|').append(e.label).append('|')
                    .append(nextIcon[i] == null ? 0 : System.identityHashCode(nextIcon[i])).append('\n');
        }
        if (sig.toString().equals(lastSig)) return;
        lastSig = sig.toString();

        for (int i = 0; i < 4; i++) {
            pkgs[i] = nextPkg[i];
            labels[i] = nextLabel[i];
            Drawable d = nextIcon[i];
            if (pkgs[i] == null || pkgs[i].length() == 0) {
                images[i].setVisibility(GONE);
                plus[i].setVisibility(VISIBLE);
                Ui.setText(names[i], "");
                continue;
            }
            Ui.setText(names[i], labels[i]);
            if (d != null) {
                images[i].setImageDrawable(d);
                images[i].setVisibility(VISIBLE);
                plus[i].setVisibility(GONE);
            } else {
                /* 图标还在后台加载：先显示「＋」占位，加载完成后下一拍会补上。 */
                images[i].setVisibility(GONE);
                plus[i].setVisibility(VISIBLE);
            }
        }
    }

    private static AppRepo.Entry find(List<AppRepo.Entry> apps, String pkg) {
        if (apps == null) return null;
        for (int i = 0; i < apps.size(); i++) {
            AppRepo.Entry e = apps.get(i);
            if (e != null && pkg.equals(e.pkg)) return e;
        }
        return null;
    }

    public void applyTheme() {
        setBackground(DashTokens.cardBg(DashTokens.R_CARD));
        for (int i = 0; i < 4; i++) {
            iconBoxes[i].setBackground(Ui.glass(14f, DashTokens.tile2(), DashTokens.line2()));
            plus[i].setColor(DashTokens.tx3());
            names[i].setTextColor(DashTokens.tx2());
        }
    }
}
