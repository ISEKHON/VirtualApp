package io.virtualapp.delegate;

import android.content.Context;

import com.lody.virtual.client.core.VirtualCore;

import io.virtualapp.hook.CameraHookManager;

public class MyVirtualInitializer extends BaseVirtualInitializer {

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
        Context ctx = VirtualCore.get().getContext();
        String currentPkg = VirtualCore.get().getCurrentPackage();
        CameraHookManager.init(ctx, currentPkg);
    }
}
