package io.github.ybshayu.ns.ui.page;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 场景助手（规范 §9）：每行独立开关，真实触发、每程一次。
 */
public class ScenarioPage extends Page {

    /**
     * v1.7.7：只列**本车真的能做的**六件事（原来那些"手刹""来电状态"本车拿不到——
     * 诊断通道的门/手刹原始值语义未验证，蓝牙电话通道也没接）。
     */
    private static final String[][] SCN = {
            {"上车问候", "ACC 上电 → 按时段问候（早上好 / 下午好 / 晚上好）", "ACC 上电"},
            {"下班回家", "工作日 17:00–20:00 上电 → 提示并打开高德", "工作日", "17:00 后"},
            {"夜间自动", "车灯点亮 → 夜间壁纸（关掉则只按 18:00–06:00 时段）", "车灯信号"},
            {"停车暂停音乐", "P 挡静止 1 分钟 → 自动暂停蓝牙音乐", "P 挡", "静止 1 分钟"},
            {"蓝牙连接提示", "手机蓝牙连上 → 提示设备名", "A2DP / 蓝牙音乐"},
            {"超速提醒", "车速超过高德报的限速 → 提示（60 秒最多一次）", "高德限速", "实时车速"},
    };

    private Prefs prefs;
    private final View[] switches = new View[SCN.length];

    public ScenarioPage(Context c) {
        super(c, "场景助手", "真实触发 · 只列本车做得到的");

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout grid = Ui.col(c);
        sv.addView(grid, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        body.addView(sv, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        for (int i = 0; i < SCN.length; i += 3) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < 3; j++) {
                int idx = i + j;
                if (idx < SCN.length) {
                    row.addView(card(c, idx),
                            Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, j == 0 ? 0 : 14, 0, 0, 0));
                } else {
                    row.addView(Ui.spacer(c), Ui.lpm(0, 1, 1f, j == 0 ? 0 : 14, 0, 0, 0));
                }
            }
            grid.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, i == 0 ? 0 : 14, 0, 0));
        }
    }

    private View card(Context c, final int idx) {
        String[] s = SCN[idx];
        LinearLayout box = Ui.col(c);
        box.setTag(Ui.TAG_CARD);
        box.setBackground(Ui.glass(18f, Palette.card(), Palette.cardBd()));
        box.setPadding(18, 18, 18, 18);

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(c, s[0], 15, Palette.TX, true);
        head.addView(t);
        head.addView(Ui.spacer(c));
        switches[idx] = toggle(c, false, new OnClickListener() {
            public void onClick(View v) {
                boolean on = !toggleOn(v);
                setToggleState(v, on);
                if (prefs != null) prefs.setScenario(idx, on);
            }
        });
        head.addView(switches[idx], Ui.lp(46, 26));
        box.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView p = Ui.text(c, s[1], 12, Palette.TX, false);
        p.setAlpha(0.6f);
        p.setLineSpacing(0, 1.7f);
        /* v2.7.2（P1-7）：说明文字统一占 2 行 —— 原来「下班回家」多一行字把整行卡片撑高，
         * 一行里三张卡高度不一致。 */
        p.setMinLines(2);
        box.addView(p, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

        LinearLayout trig = Ui.row(c);
        for (int i = 2; i < s.length; i++) {
            TextView tag = Ui.text(c, s[i], 11, Palette.TX, false);
            tag.setAlpha(0.65f);
            tag.setBackground(Ui.glass(8f, 0x0FFFFFFF, 0x2EFFFFFF));
            tag.setPadding(10, 3, 10, 3);
            trig.addView(tag, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    0, i == 2 ? 0 : 6, 0, 0, 0));
        }
        box.addView(trig, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        return box;
    }

    public void bind(Prefs p) {
        prefs = p;
        for (int i = 0; i < switches.length; i++) {
            if (switches[i] != null) setToggleState(switches[i], p.getScenario(i));
        }
    }
}
