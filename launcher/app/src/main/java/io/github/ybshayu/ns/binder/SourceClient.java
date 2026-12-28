package io.github.ybshayu.ns.binder;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import io.github.ybshayu.ns.HsaeService;

/**
 * 音源服务极简客户端：只做两件事 —— 读「当前音源」和试切音源。
 *
 * <p><b>为什么只需要这两个</b>：桌面要「自动识别当前在放什么」，靠的就是
 * {@code getCurrentSource()}。实测它是准的：蓝牙时为 4、收音机时为 1、USB 时为 2。
 * 这比「谁推数据就显示谁」可靠 —— 因为实测音源切走后 USB 回调仍在推。
 *
 * <p><b>切源能力有限，别抱期望</b>：{@code tryToSwitchSource()} 只改音源标记，
 * 两次实测都返回 true 但标记没变、没声音、不跳前台。真正切音频通路的是方控
 * {@code SOURCE} 键（走 MCU）。所以这个方法仅用于自检探路，不做成用户按钮。
 *
 * <p>wire 协议（通过实车探针验证）：
 * <pre>
 * 服务   com.hsae.auto.IBINDER_SOURCE
 * 接口   com.hsae.autosdk.source.ISource
 *   transact(1)  getCurrentSource()      -> int
 *   transact(5)  tryToSwitchSource(int)  -> boolean
 *   transact(17) getPrevSource()         -> int
 * </pre>
 * 返回值是 {@code SourceConst.App} 的枚举 ordinal，已实测：
 * 0=EMPTY 1=RADIO 2=USB_MUSIC 3=USB_VIDEO 4=BT_MUSIC …
 */
public final class SourceClient {

    private static final String TAG = "SourceClient";
    private static final String DESC = "com.hsae.autosdk.source.ISource";

    private static final int T_GET_CURRENT = 1;
    private static final int T_SWITCH = 5;
    private static final int T_MAIN_AUDIO_CHANGED = 10;
    private static final int T_GET_PREV = 17;

    /** 与 autosdk 的 SourceConst.App 序号一一对应（只列桌面用得到的）。 */
    public static final int SRC_EMPTY = 0;
    public static final int SRC_RADIO = 1;
    public static final int SRC_USB_MUSIC = 2;
    public static final int SRC_BT_MUSIC = 4;
    private static final int SRC_BT_PHONE = 5;
    private static final int SRC_VOICE = 11;
    private static final int SRC_VOICE_REMINDER = 14;
    private static final int SRC_CARLIFE_VR = 19;
    private static final int SRC_CARLIFE_PHONE = 20;
    private static final int SRC_CARPLAY_SIRI = 21;
    private static final int SRC_CARPLAY_PHONE = 22;

    public static boolean isCallOrVoice(int src) {
        return src == SRC_BT_PHONE || src == SRC_VOICE || src == SRC_VOICE_REMINDER
                || src == SRC_CARLIFE_VR || src == SRC_CARLIFE_PHONE
                || src == SRC_CARPLAY_SIRI || src == SRC_CARPLAY_PHONE;
    }

    private final IBinder svc;

    private SourceClient(IBinder b) {
        this.svc = b;
    }

    public static SourceClient connect() {
        IBinder b = HsaeService.get(HsaeService.SOURCE);
        return b == null ? null : new SourceClient(b);
    }

    public boolean hasService() {
        return svc != null;
    }

    /** 当前音源。读失败返回 -1（不要当成 EMPTY，两者含义不同）。 */
    public int current() {
        return intCall(T_GET_CURRENT, -1);
    }

    /** 上一个音源。 */
    public int prev() {
        return intCall(T_GET_PREV, -1);
    }

    /**
     * v2.9.11：真正切换主音源——对应 autosdk 的 ISource.mainAudioChanged(int appOrdinal, boolean state)，
     * 即车机方控 SOURCE 键走的那条系统音源切换通道（transact 10，one-way）。
     * appOrdinal 取 {@link SourceConst.App} 序号：1=RADIO(FM/AM) 2=USB_MUSIC 4=BT_MUSIC。
     * 返回 false 只表示 binder 调用抛异常，不代表系统是否接受。
     */
    public boolean mainAudioChanged(int appOrdinal, boolean active) {
        if (svc == null) return false;
        Parcel d = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESC);
            d.writeInt(appOrdinal);
            d.writeInt(active ? 1 : 0);
            svc.transact(T_MAIN_AUDIO_CHANGED, d, null, 1);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "mainAudioChanged(" + appOrdinal + ") failed: " + t);
            return false;
        } finally {
            d.recycle();
        }
    }

    /** 试切音源。<b>别指望它出声</b>，见类注释。 */
    public boolean trySwitch(int appOrdinal) {
        if (svc == null) return false;
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESC);
            d.writeInt(appOrdinal);
            svc.transact(T_SWITCH, d, r, 0);
            r.readException();
            return r.readInt() != 0;
        } catch (Throwable t) {
            Log.w(TAG, "trySwitch(" + appOrdinal + ") failed: " + t);
            return false;
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    private int intCall(int code, int def) {
        if (svc == null) return def;
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESC);
            svc.transact(code, d, r, 0);
            r.readException();
            return r.readInt();
        } catch (Throwable t) {
            return def;
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    public static String name(int src) {
        switch (src) {
            case SRC_EMPTY: return "无";
            case SRC_RADIO: return "收音机";
            case SRC_USB_MUSIC: return "USB";
            case SRC_BT_MUSIC: return "蓝牙";
            default: return "其它(" + src + ")";
        }
    }
}
