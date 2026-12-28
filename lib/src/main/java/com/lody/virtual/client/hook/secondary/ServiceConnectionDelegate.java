package com.lody.virtual.client.hook.secondary;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.collection.ArrayMap;
import com.lody.virtual.server.IBinderDelegateService;

import mirror.android.app.ActivityThread;
import mirror.android.app.ContextImpl;
import mirror.android.app.IServiceConnectionO;
import mirror.android.app.LoadedApk;

/**
 * @author Lody
 */

public class ServiceConnectionDelegate extends IServiceConnection.Stub {
    private final static ArrayMap<IBinder, ServiceConnectionDelegate> DELEGATE_MAP = new ArrayMap<>();
    private IServiceConnection mConn;

    private ServiceConnectionDelegate(IServiceConnection mConn) {
        this.mConn = mConn;
    }

    public static IServiceConnection getDelegate(Context context, ServiceConnection connection,int flags) {
        IServiceConnection sd = null;
        if (connection == null) {
            throw new IllegalArgumentException("connection is null");
        }
        try {
            Object activityThread = ActivityThread.currentActivityThread.call();
            Object loadApk = ContextImpl.mPackageInfo.get(VirtualCore.get().getContext());
            Handler handler = ActivityThread.getHandler.call(activityThread);
            sd = LoadedApk.getServiceDispatcher.call(loadApk, connection, context, handler, flags);
        } catch (Exception e) {
            Log.e("ConnectionDelegate", "getServiceDispatcher", e);
        }
        if (sd == null) {
            throw new RuntimeException("Not supported in system context");
        }
        return getDelegate(sd);
    }

    public static IServiceConnection removeDelegate(Context context, ServiceConnection conn) {
        IServiceConnection connection = null;
        try{
            Object loadApk = ContextImpl.mPackageInfo.get(VirtualCore.get().getContext());
            connection = LoadedApk.forgetServiceDispatcher.call(loadApk, context, conn);
        }catch (Exception e){
            Log.e("ConnectionDelegate", "forgetServiceDispatcher", e);
        }
        if(connection == null){
            return null;
        }
        return ServiceConnectionDelegate.removeDelegate(connection);
    }

    public static ServiceConnectionDelegate getDelegate(IServiceConnection conn) {
        if(conn instanceof ServiceConnectionDelegate){
            return (ServiceConnectionDelegate)conn;
        }
        IBinder binder = conn.asBinder();
        ServiceConnectionDelegate delegate = DELEGATE_MAP.get(binder);
        if (delegate == null) {
            delegate = new ServiceConnectionDelegate(conn);
            DELEGATE_MAP.put(binder, delegate);
        }
        return delegate;
    }

    public static ServiceConnectionDelegate removeDelegate(IServiceConnection conn) {
        return DELEGATE_MAP.remove(conn.asBinder());
    }

    @Override
    public void connected(ComponentName name, IBinder service) throws RemoteException {
        connected(name, service, false, null);
    }

    public void connected(ComponentName name, IBinder service, boolean dead) throws RemoteException {
        connected(name, service, dead, null);
    }

    /**
     * Android 17 adds an IBinderSession argument to the IServiceConnection Binder
     * transaction. Keep the callback binary-compatible with the older compile SDK by
     * decoding the transaction as raw Parcel data and resolving the new interface
     * method reflectively when it exists.
     */
    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (Build.VERSION.SDK_INT >= 37 && code == IBinder.FIRST_CALL_TRANSACTION) {
            data.enforceInterface("android.app.IServiceConnection");
            ComponentName name = null;
            if (data.readInt() != 0) {
                name = ComponentName.CREATOR.createFromParcel(data);
            }
            IBinder service = data.readStrongBinder();
            IBinder session = data.dataAvail() > 4 ? data.readStrongBinder() : null;
            boolean dead = data.readInt() != 0;
            connected(name, service, dead, session);
            if (reply != null) {
                reply.writeNoException();
            }
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    private void connected(ComponentName name, IBinder service, boolean dead,
                           IBinder sessionBinder) throws RemoteException {
        IBinderDelegateService delegateService = IBinderDelegateService.Stub.asInterface(service);
        if (delegateService != null) {
            name = delegateService.getComponent();
            service = delegateService.getService();
            IBinder proxy = ProxyServiceFactory.getProxyService(
                    VClientImpl.get().getCurrentApplication(), name, service);
            if (proxy != null) {
                service = proxy;
            }
        }

        if (Build.VERSION.SDK_INT >= 37 && invokeApi37Connected(name, service, sessionBinder, dead)) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            IServiceConnectionO.connected.call(mConn, name, service, dead);
        } else {
            mConn.connected(name, service);
        }
    }

    private boolean invokeApi37Connected(ComponentName name, IBinder service,
                                         IBinder sessionBinder, boolean dead)
            throws RemoteException {
        if (mConn == null) return false;
        for (Method method : mConn.getClass().getMethods()) {
            Class<?>[] types = method.getParameterTypes();
            if (!"connected".equals(method.getName()) || types.length != 4
                    || !types[0].isAssignableFrom(ComponentName.class)
                    || !types[1].isAssignableFrom(IBinder.class)
                    || (types[3] != boolean.class && types[3] != Boolean.class)) {
                continue;
            }
            try {
                Object session = toBinderSession(types[2], sessionBinder);
                method.invoke(mConn, name, service, session, dead);
                return true;
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                if (cause instanceof RemoteException) throw (RemoteException) cause;
                throw new RemoteException("Android 17 IServiceConnection callback failed: "
                        + cause.getMessage());
            } catch (Throwable error) {
                Log.w("ConnectionDelegate", "Could not invoke Android 17 connected callback", error);
                throw new RemoteException("Android 17 IServiceConnection callback failed: "
                        + error.getMessage());
            }
        }
        return false;
    }

    private static Object toBinderSession(Class<?> sessionType, IBinder sessionBinder) {
        if (sessionBinder == null) return null;
        if (sessionType.isInstance(sessionBinder)) return sessionBinder;
        try {
            Class<?> stub = Class.forName(sessionType.getName() + "$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, sessionBinder);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
