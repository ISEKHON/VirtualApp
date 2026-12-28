package io.virtualapp.hook;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import java.io.File;

import io.virtualapp.camera.CameraReplaceConfig;

/**
 * Loads and validates the host-owned camera replacement configuration
 * inside each VirtualApp client process.
 *
 * This class deliberately does not hook Android's Camera/Camera2 APIs.
 * The actual frame-source integration is implemented in a later step.
 */
public final class CameraHookManager {

    private static final String TAG = "CodeOrbitCamera";
    private static volatile CameraHookManager instance;

    private final String processPackage;
    private final boolean enabledForProcess;
    private final String videoPath;
    private final boolean mirrorFront;
    private final int rotationDegrees;

    private CameraHookManager(Context context, String currentPackage) {
        processPackage = currentPackage == null ? "" : currentPackage;

        boolean configuredEnabled = CameraReplaceConfig.isEnabled(context);
        String targetPackage = CameraReplaceConfig.getTargetPackage(context);
        String configuredVideo = CameraReplaceConfig.getVideoPath(context);

        boolean packageMatches = TextUtils.isEmpty(targetPackage)
                || targetPackage.equals(processPackage);
        boolean videoAvailable = !TextUtils.isEmpty(configuredVideo)
                && new File(configuredVideo).isFile()
                && new File(configuredVideo).canRead();

        enabledForProcess = configuredEnabled && packageMatches && videoAvailable;
        videoPath = videoAvailable ? configuredVideo : "";
        mirrorFront = CameraReplaceConfig.isMirrorFront(context);
        rotationDegrees = CameraReplaceConfig.getRotationDegrees(context);

        Log.i(TAG, "Configuration loaded: package=" + processPackage
                + ", enabled=" + enabledForProcess
                + ", targetMatches=" + packageMatches
                + ", videoAvailable=" + videoAvailable
                + ", rotation=" + rotationDegrees);
    }

    /**
     * Called from MyVirtualInitializer.onVirtualProcess().
     * VirtualCore supplies the host application context; settings are stored
     * by the host app and are therefore read from that context.
     */
    public static synchronized void init(Context context, String currentPackage) {
        if (context == null) {
            Log.w(TAG, "Initialization skipped: context is null");
            instance = null;
            return;
        }

        Context appContext = context.getApplicationContext();
        if (appContext == null) {
            appContext = context;
        }
        instance = new CameraHookManager(appContext, currentPackage);
    }

    public static CameraHookManager getInstance() {
        return instance;
    }

    public boolean isEnabledForCurrentProcess() {
        return enabledForProcess;
    }

    public boolean isConfiguredForPackage(String packageName) {
        return enabledForProcess && processPackage.equals(packageName);
    }

    public String getVideoPath() {
        return videoPath;
    }

    public boolean isMirrorFront() {
        return mirrorFront;
    }

    public int getRotationDegrees() {
        return rotationDegrees;
    }

    public String getProcessPackage() {
        return processPackage;
    }
}
