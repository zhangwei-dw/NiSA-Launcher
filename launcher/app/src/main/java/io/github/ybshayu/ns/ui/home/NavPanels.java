package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.widget.FrameLayout;

import io.github.ybshayu.ns.data.DataHub;

/**
 * v2.9.19：信息页（第二屏幕）容器 ——「巡航信息板」。
 *
 * <p>按用户给的参考图，把原来 {@link NavZone} 那套悬浮卡布局换成整屏
 * {@link CruiseBoard}：左上三方向红绿灯胶囊、右上导航/巡航数据卡、
 * 左中车道与车速/电子眼、左下天气快捷入口、右下音乐卡。
 *
 * <p>保留本类的公开方法签名，{@link HomeScreen} 的调用一处都不用改；
 * 天气/时钟由顶栏与 {@link CruiseBoard#update(DataHub)} 直接读 DataHub。
 * 卡片主页（页 0）和极简页（页 2）仍用各自的组件，不受影响。
 */
public class NavPanels extends FrameLayout {

    public interface Listener {
        void onOpenNav();
        /** v2.9.19：巡航信息板左下三个快捷按钮。 */
        void onSearch();
        void onGoHome();
        void onGoCompany();
        /** v2.9.19：点击音乐卡切换播放。 */
        void onMusicToggle();
    }

    private final CruiseBoard board;

    public NavPanels(Context c) {
        super(c);
        board = new CruiseBoard(c);
        addView(board, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void setListener(final Listener l) {
        board.setListener(new CruiseBoard.Listener() {
            public void onOpenNav() { if (l != null) l.onOpenNav(); }
            public void onSearch() { if (l != null) l.onSearch(); }
            public void onGoHome() { if (l != null) l.onGoHome(); }
            public void onGoCompany() { if (l != null) l.onGoCompany(); }
            public void onMusicToggle() { if (l != null) l.onMusicToggle(); }
        });
    }

    /** 顶栏已经常驻时间/日期/星期，这里保留签名以免改动调用方。 */
    public void setClock(String time, String weekday, String date) {
    }

    /** 天气由 {@link CruiseBoard#update(DataHub)} 直接读 hub.weather，保留签名。 */
    public void setWeather(DataHub.Weather w) {
    }

    public void updateNav(DataHub hub) {
        board.update(hub);
    }

    /** 巡航信息板是深色玻璃，不随壁纸亮度翻转字色；保留签名。 */
    public void setNavTextLight(boolean light) {
    }

    /** v2.4.4：设置页「信息页显示导航信息」开关。 */
    public void setNavInfoEnabled(boolean on) {
        board.setNavInfoEnabled(on);
    }
}
