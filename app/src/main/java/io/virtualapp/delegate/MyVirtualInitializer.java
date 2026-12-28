package io.virtualapp.delegate;

import android.app.Application;
import android.content.Context;

import com.lody.virtual.client.core.VirtualCore;

import io.virtualapp.hook.CameraHookManager;

public class MyVirtualInitializer extends BaseVirtualInitializer {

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
        Context context = application.getApplicationContext();
        String processName = Application.getProcessName();
        CameraHookManager.init(context, processName);
    }
}
