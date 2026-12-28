package io.github.ybshayu.ns.binder;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

/**
 * Read-only day/night and volume events from com.hsae.auto.IBINDER_SETTINGS.
 *
 * Wire protocol of the HSAE autosdk service:
 *   Service:    ServiceManager.getService("com.hsae.auto.IBINDER_SETTINGS")
 *   Interface:  com.hsae.autosdk.settings.IAutoSettings
 *     transact(2)  getDayNightModeIndex() -> int (0 = DAY, 1 = NIGHT)
 *     transact(15) setDayNightModeIndex(int)
 *     transact(29) registerAutoSetttingsCallback(cb)
 *     transact(30) unregisterAutoSetttingsCallback(cb)
 *
 * Callback com.hsae.autosdk.settings.IAutoSettingsCallback:
 *   code 4 = onDayNightAutoStateResponse(int state)
 *   code 6 = onSystemVolumeResponse(int type, int volume)
 *
 * ILL state via the vehicle ILL callback is the secondary source; this is
 * the primary one.
 */
public final class SettingsClient {

    private static final String TAG = "SettingsClient";
    private static final String DESCRIPTOR = "com.hsae.autosdk.settings.IAutoSettings";
    private static final String CB_DESCRIPTOR =
            "com.hsae.autosdk.settings.IAutoSettingsCallback";

    private static final int T_GET_DAY_NIGHT = 2;
    private static final int T_REGISTER = 29;
    private static final int T_UNREGISTER = 30;

    private static final int CB_DAY_NIGHT = 4;
    private static final int CB_SYSTEM_VOLUME = 6;

    public interface Listener {
        /** @param night true = NIGHT */
        void onDayNight(boolean night);
        void onVolume(int type, int volume);
    }

    private final IBinder remote;
    private final Listener listener;
    private final CallbackStub stub = new CallbackStub();
    private boolean registered;

    private SettingsClient(IBinder remote, Listener listener) {
        this.remote = remote;
        this.listener = listener;
    }

    public static SettingsClient connect(Listener listener) {
        IBinder b = io.github.ybshayu.ns.HsaeService.get(
                io.github.ybshayu.ns.HsaeService.SETTINGS);
        if (b == null) return null;
        return new SettingsClient(b, listener);
    }

    public boolean register() {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(stub);
            if (!DESCRIPTOR.equals(remote.getInterfaceDescriptor())
                    || !remote.transact(T_REGISTER, data, reply, 0)) return false;
            reply.readException();
            registered = true;
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "register failed: " + t);
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    public void unregister() {
        if (!registered) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(stub);
            remote.transact(T_UNREGISTER, data, reply, 0);
            reply.readException();
        } catch (Throwable ignored) {
        } finally {
            reply.recycle();
            data.recycle();
        }
        registered = false;
    }

    /** @return 0 = DAY, 1 = NIGHT, -1 = unavailable */
    public int getDayNightIndex() {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            remote.transact(T_GET_DAY_NIGHT, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (Throwable t) {
            return -1;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private final class CallbackStub extends Binder {
        CallbackStub() {
            attachInterface(null, CB_DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != CB_DAY_NIGHT && code != CB_SYSTEM_VOLUME) {
                return super.onTransact(code, data, reply, flags);
            }
            try {
                data.enforceInterface(CB_DESCRIPTOR);
                if (data.dataAvail() < (code == CB_DAY_NIGHT ? 4 : 8)) return false;
                if (code == CB_DAY_NIGHT) {
                    int state = data.readInt();
                    listener.onDayNight(state == 1);
                } else {
                    listener.onVolume(data.readInt(), data.readInt());
                }
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "callback error code=" + code + " " + t);
                return false;
            }
        }
    }
}
