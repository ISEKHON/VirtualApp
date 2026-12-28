package io.virtualapp.delegate;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.core.VirtualCore;

import io.virtualapp.hook.CameraHookManager;

public class MyVirtualInitializer extends BaseVirtualInitializer {

    private static final String TAG = "CodeOrbitCamera";

    public MyVirtualInitializer(Application application, VirtualCore core) {
        super(application, core);
    }

    @Override
    public void onMainProcess() {
        super.onMainProcess();
    }

    @Override
    public void onChildProcess() {
        super.onChildProcess();
    }

    @Override
    public void onVirtualProcess() {
        super.onVirtualProcess();

        Context hostContext = application.getApplicationContext();
        String virtualPackage = null;
        try {
            virtualPackage = VClientImpl.get().getCurrentPackage();
        } catch (Throwable error) {
            Log.e(TAG, "Unable to resolve virtual package; camera replacement remains disabled", error);
        }

        if (virtualPackage == null || virtualPackage.trim().isEmpty()) {
            Log.w(TAG, "Virtual package name unavailable; skipping camera initialization");
            CameraHookManager.init(null, null);
            return;
        }

        Log.i(TAG, "Initializing camera configuration for virtual package: " + virtualPackage);
        CameraHookManager.init(hostContext, virtualPackage);
    }
}
