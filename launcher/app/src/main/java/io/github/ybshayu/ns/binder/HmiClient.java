package io.github.ybshayu.ns.binder;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import io.github.ybshayu.ns.HsaeService;

/** The verified HSAE HMI operation used while a navigation phrase is speaking. */
public final class HmiClient {

    private static final String DESCRIPTOR = "com.hsae.autosdk.hmi.IHmi";
    private static final int T_SET_NAVIGATION_TTS_STATE = 3;

    // P350 autosdk IHmi.Stub: code 3, one boolean encoded as int, synchronous reply.
    public static boolean setNaviTtsPlayState(boolean speaking) throws RemoteException {
        IBinder remote = HsaeService.get(HsaeService.HMI);
        if (remote == null || !remote.isBinderAlive()
                || !DESCRIPTOR.equals(remote.getInterfaceDescriptor())) return false;

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(speaking ? 1 : 0);
            if (!remote.transact(T_SET_NAVIGATION_TTS_STATE, data, reply, 0)
                    || reply.dataAvail() < 4) return false;
            reply.readException();
            return true;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
