package io.virtualapp.hook;

import android.content.Context;
import android.hardware.Camera;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.SessionConfiguration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.Surface;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import io.virtualapp.camera.CameraConfigProvider;
import io.virtualapp.camera.VideoFrameFeeder;

public final class CameraHookManager {

    private static volatile boolean initialized = false;
    private static final ConcurrentHashMap<Object, VideoFrameFeeder> ACTIVE_FEEDERS =
            new ConcurrentHashMap<>();

    private CameraHookManager() {
    }

    public static void init(Context context, String packageName) {
        if (initialized || context == null) {
            return;
        }
        initialized = true;

        if (!isEnabledForPackage(context, packageName)) {
            return;
        }

        hookCamera1(context);
        hookCamera2(context);
    }

    private static boolean isEnabledForPackage(Context context, String packageName) {
        try {
            Bundle cfg = CameraConfigProvider.fetchConfig(context);
            if (cfg == null) {
                return false;
            }
            boolean enabled = cfg.getBoolean(CameraConfigProvider.EXTRA_ENABLED, false);
            String targetPkg = cfg.getString(CameraConfigProvider.EXTRA_TARGET_PACKAGE, "");
            String videoPath = cfg.getString(CameraConfigProvider.EXTRA_VIDEO_PATH, "");
            if (!enabled || videoPath == null || videoPath.isEmpty()) {
                return false;
            }
            return targetPkg == null || targetPkg.isEmpty() || targetPkg.equals(packageName);
        } catch (Throwable t) {
            XposedBridge.log("CameraHookManager config error: " + t.getMessage());
            return false;
        }
    }

    private static String getVideoPath(Context context) {
        try {
            Bundle cfg = CameraConfigProvider.fetchConfig(context);
            return cfg != null ? cfg.getString(CameraConfigProvider.EXTRA_VIDEO_PATH, "") : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void hookCamera1(Context context) {
        try {
            XposedHelpers.findAndHookMethod(
                    Camera.class,
                    "setPreviewTexture",
                    android.graphics.SurfaceTexture.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object cam = param.thisObject;
                            Object surfaceTexture = param.args[0];
                            if (cam == null || surfaceTexture == null) {
                                return;
                            }
                            String path = getVideoPath(context);
                            if (path.isEmpty()) {
                                return;
                            }
                            stopFeeder(cam);
                            Surface surface = new Surface((android.graphics.SurfaceTexture) surfaceTexture);
                            VideoFrameFeeder feeder = new VideoFrameFeeder(path, surface);
                            ACTIVE_FEEDERS.put(cam, feeder);
                            feeder.start();
                        }
                    }
            );

            XposedHelpers.findAndHookMethod(
                    Camera.class,
                    "release",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            stopFeeder(param.thisObject);
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log("CameraHookManager Camera1 hook failed: " + t.getMessage());
        }
    }

    private static void hookCamera2(Context context) {
        try {
            Class<?> implClass = XposedHelpers.findClassIfExists(
                    "android.hardware.camera2.impl.CameraDeviceImpl",
                    CameraManager.class.getClassLoader()
            );
            if (implClass == null) {
                return;
            }

            Method[] methods = implClass.getDeclaredMethods();
            for (Method method : methods) {
                String name = method.getName();
                if ("createCaptureSession".equals(name)
                        || "createCaptureSessionByOutputConfigurations".equals(name)
                        || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        && "createCaptureSession".equals(name))) {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object device = param.thisObject;
                            if (device == null || param.args == null || param.args.length == 0) {
                                return;
                            }
                            Surface targetSurface = extractFirstSurface(param.args[0]);
                            if (targetSurface == null && param.args[0] instanceof SessionConfiguration && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                SessionConfiguration config = (SessionConfiguration) param.args[0];
                                if (!config.getOutputConfigurations().isEmpty()) {
                                    targetSurface = config.getOutputConfigurations().get(0).getSurface();
                                }
                            }
                            if (targetSurface == null) {
                                return;
                            }
                            String path = getVideoPath(context);
                            if (path.isEmpty()) {
                                return;
                            }
                            stopFeeder(device);
                            VideoFrameFeeder feeder = new VideoFrameFeeder(path, targetSurface);
                            ACTIVE_FEEDERS.put(device, feeder);
                            feeder.start();
                        }
                    });
                }
            }

            XposedHelpers.findAndHookMethod(
                    CameraDevice.class,
                    "close",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            stopFeeder(param.thisObject);
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log("CameraHookManager Camera2 hook failed: " + t.getMessage());
        }
    }

    private static Surface extractFirstSurface(Object arg) {
        if (arg instanceof List<?>) {
            List<?> list = (List<?>) arg;
            for (Object item : list) {
                if (item instanceof Surface) {
                    return (Surface) item;
                }
            }
        }
        return null;
    }

    private static void stopFeeder(Object key) {
        if (key == null) {
            return;
        }
        VideoFrameFeeder feeder = ACTIVE_FEEDERS.remove(key);
        if (feeder != null) {
            feeder.stop();
        }
    }
}
