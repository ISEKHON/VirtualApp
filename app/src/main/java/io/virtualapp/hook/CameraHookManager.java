package io.virtualapp.hook;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import com.lody.virtual.client.core.VirtualCore;
import io.virtualapp.camera.CameraReplaceConfig;
import io.virtualapp.camera.SurfaceTextureDrain;
import io.virtualapp.camera.CameraPreviewRenderer;
import io.virtualapp.camera.VideoFrameFeeder;

/**
 * Camera1 and Camera2 preview replacement hooks for apps running inside VirtualApp.
 * Camera2 supports legacy Surface lists, OutputConfiguration lists, and API 28+ SessionConfiguration.
 */
public final class CameraHookManager {
    private static final String TAG = "CodeOrbitCamera";
    private static final Object HOOK_LOCK = new Object();
    private static final ConcurrentHashMap<Camera, CameraSession> CAMERA_SESSIONS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Camera, Boolean> CAMERA_FRONT_FACING =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Object, Camera2Session> CAMERA2_SESSIONS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Surface, Surface> CAMERA2_SURFACE_MAP =
            new ConcurrentHashMap<>();
    private static volatile boolean camera2HookInstalled;

    private static volatile CameraHookManager instance;
    private static volatile boolean camera1HookInstalled;

    private final Context appContext;
    private final String processPackage;
    private final boolean enabledForProcess;
    private final String videoPath;
    private final boolean mirrorFront;
    private final int rotationDegrees;
    private volatile String hookStatus = "not_started";

    private CameraHookManager(Context context, String currentPackage) {
        appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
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
                + ", rotation=" + rotationDegrees
                + ", api=" + Build.VERSION.SDK_INT);
    }

    public static synchronized void init(Context context, String currentPackage) {
        if (context == null) {
            Log.w(TAG, "Initialization skipped: context is null");
            instance = null;
            return;
        }
        Context appContext = context.getApplicationContext();
        if (appContext == null) appContext = context;
        CameraHookManager manager = new CameraHookManager(appContext, currentPackage);
        instance = manager;

        if (!manager.enabledForProcess) {
            manager.hookStatus = "disabled_or_not_configured";
            return;
        }
        manager.installCameraOpenHooks();
        manager.installCamera1Hooks();
        manager.installCamera2Hooks();
    }

    /**
     * Camera2 legacy List<Surface> session routing. Each guest output is replaced
     * with a private drain Surface; decoded frames are rendered to the original
     * guest surfaces by the shared EGL renderer.
     */
    private void installCamera2Hooks() {
        try {
            if (!VirtualCore.get().isXposedEnabled()) return;
        } catch (Throwable error) {
            Log.w(TAG, "Camera2 hooks skipped: virtual hook runtime unavailable", error);
            return;
        }
        if (camera2HookInstalled) return;
        synchronized (HOOK_LOCK) {
            if (camera2HookInstalled) return;
            try {
                Class<?> impl = Class.forName("android.hardware.camera2.impl.CameraDeviceImpl");
                for (Method method : impl.getDeclaredMethods()) {
                    if (!"createCaptureSession".equals(method.getName())
                            || method.getParameterTypes().length == 0
                            || !java.util.List.class.isAssignableFrom(method.getParameterTypes()[0])) {
                        continue;
                    }
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            CameraHookManager manager = instance;
                            if (manager == null || !manager.enabledForProcess
                                    || param.args == null || param.args.length == 0
                                    || !(param.args[0] instanceof java.util.List<?>)) return;
                            java.util.List<?> raw = (java.util.List<?>) param.args[0];
                            java.util.List<Surface> guestOutputs = new java.util.ArrayList<>();
                            for (Object item : raw) if (item instanceof Surface) guestOutputs.add((Surface) item);
                            if (guestOutputs.isEmpty()) return;
                            stopCamera2Session(param.thisObject);
                            try {
                                Camera2Session session = createCamera2Session(param.thisObject, guestOutputs, manager);
                                if (session == null) return;
                                param.args[0] = session.getCameraSurfaces();
                                Log.i(TAG, "Camera2 legacy session redirected; outputs=" + guestOutputs.size());
                            } catch (Throwable error) {
                                Log.e(TAG, "Camera2 session routing failed; preserving original outputs", error);
                            }
                        }
                    });
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    for (Method method : impl.getDeclaredMethods()) {
                        Class<?>[] types = method.getParameterTypes();
                        if (!"createCaptureSessionByOutputConfigurations".equals(method.getName())
                                || types.length == 0
                                || !java.util.List.class.isAssignableFrom(types[0])) continue;
                        XposedBridge.hookMethod(method, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                CameraHookManager manager = instance;
                                if (manager == null || !manager.enabledForProcess
                                        || param.args == null || param.args.length == 0
                                        || !(param.args[0] instanceof java.util.List<?>)) return;
                                java.util.List<?> originalConfigs = (java.util.List<?>) param.args[0];
                                java.util.List<Surface> guestOutputs = new java.util.ArrayList<>();
                                for (Object item : originalConfigs) {
                                    if (item instanceof OutputConfiguration) {
                                        for (Surface surface : getOutputSurfacesCompat((OutputConfiguration) item)) {
                                            if (surface != null && !guestOutputs.contains(surface)) guestOutputs.add(surface);
                                        }
                                    }
                                }
                                if (guestOutputs.isEmpty()) return;
                                stopCamera2Session(param.thisObject);
                                try {
                                    Camera2Session session = createCamera2Session(param.thisObject, guestOutputs, manager);
                                    if (session == null) return;
                                    java.util.Map<Surface, Surface> replacements = new java.util.HashMap<>();
                                    for (int i = 0; i < guestOutputs.size(); i++) {
                                        replacements.put(guestOutputs.get(i), session.getCameraSurfaces().get(i));
                                    }
                                    java.util.List<OutputConfiguration> routedConfigs =
                                            routeOutputConfigurations(originalConfigs, replacements);
                                    param.args[0] = routedConfigs;
                                    Log.i(TAG, "Camera2 OutputConfiguration session routed; outputs=" + guestOutputs.size());
                                } catch (Throwable error) {
                                    stopCamera2Session(param.thisObject);
                                    Log.e(TAG, "Camera2 OutputConfiguration routing failed", error);
                                }
                            }
                        });
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    for (Method method : impl.getDeclaredMethods()) {
                        Class<?>[] types = method.getParameterTypes();
                        if (!"createCaptureSession".equals(method.getName())
                                || types.length != 1
                                || !SessionConfiguration.class.isAssignableFrom(types[0])) continue;
                        XposedBridge.hookMethod(method, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                CameraHookManager manager = instance;
                                if (manager == null || !manager.enabledForProcess
                                        || param.args == null || param.args.length != 1
                                        || !(param.args[0] instanceof SessionConfiguration)) return;
                                SessionConfiguration original = (SessionConfiguration) param.args[0];
                                java.util.List<Surface> guestOutputs = new java.util.ArrayList<>();
                                java.util.List<OutputConfiguration> replacementConfigs = new java.util.ArrayList<>();
                                for (OutputConfiguration output : original.getOutputConfigurations()) {
                                    for (Surface surface : getOutputSurfacesCompat(output)) {
                                        if (surface != null && !guestOutputs.contains(surface)) guestOutputs.add(surface);
                                    }
                                }
                                if (guestOutputs.isEmpty()) return;
                                stopCamera2Session(param.thisObject);
                                try {
                                    Camera2Session session = createCamera2Session(param.thisObject, guestOutputs, manager);
                                    if (session == null) return;
                                    java.util.Map<Surface, Surface> replacements = new java.util.HashMap<>();
                                    for (int i = 0; i < guestOutputs.size(); i++) {
                                        replacements.put(guestOutputs.get(i), session.getCameraSurfaces().get(i));
                                    }
                                    replacementConfigs.addAll(routeOutputConfigurations(
                                            original.getOutputConfigurations(), replacements));
                                    SessionConfiguration routed = new SessionConfiguration(
                                            original.getSessionType(), replacementConfigs,
                                            original.getExecutor(), original.getStateCallback());
                                    if (original.getSessionParameters() != null) {
                                        routed.setSessionParameters(original.getSessionParameters());
                                    }
                                    param.args[0] = routed;
                                    Log.i(TAG, "Camera2 SessionConfiguration routed; outputs=" + guestOutputs.size());
                                } catch (Throwable error) {
                                    stopCamera2Session(param.thisObject);
                                    Log.e(TAG, "Camera2 SessionConfiguration routing failed", error);
                                }
                            }
                        });
                    }
                }

                Method addTarget = CaptureRequest.Builder.class.getDeclaredMethod("addTarget", Surface.class);
                XposedBridge.hookMethod(addTarget, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        replaceCamera2CaptureTarget(param);
                    }
                });
                Method removeTarget = CaptureRequest.Builder.class.getDeclaredMethod("removeTarget", Surface.class);
                XposedBridge.hookMethod(removeTarget, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        replaceCamera2CaptureTarget(param);
                    }
                });

                Method close = impl.getDeclaredMethod("close");
                XposedBridge.hookMethod(close, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        stopCamera2Session(param.thisObject);
                    }
                });
                camera2HookInstalled = true;
                Log.i(TAG, "Camera2 legacy session hooks installed");
            } catch (Throwable error) {
                Log.e(TAG, "Camera2 hooks unavailable; Camera2 replacement remains inactive", error);
            }
        }
    }

    /**
     * OutputConfiguration.getSurfaces() and surface sharing are API 26+.
     * API 24-25 expose only the primary surface through getSurface().
     */
    private static java.util.List<Surface> getOutputSurfacesCompat(
            OutputConfiguration configuration) {
        if (configuration == null) return java.util.Collections.emptyList();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return configuration.getSurfaces();
        }
        Surface surface = configuration.getSurface();
        return surface == null
                ? java.util.Collections.<Surface>emptyList()
                : java.util.Collections.singletonList(surface);
    }

    /**
     * Rebuild Camera2 output configurations using APIs available in compileSdk 34.
     * OutputConfiguration has no public copy constructor in this SDK. Recreate
     * only configurations whose surfaces are routed, retain shared-surface
     * membership, and preserve the physical camera ID where the API supports it.
     */
    private static java.util.List<OutputConfiguration> routeOutputConfigurations(
            java.util.List<?> originals, java.util.Map<Surface, Surface> replacements) {
        java.util.List<OutputConfiguration> routed = new java.util.ArrayList<>();
        if (originals == null) return routed;
        for (Object item : originals) {
            if (!(item instanceof OutputConfiguration)) continue;
            OutputConfiguration original = (OutputConfiguration) item;
            java.util.List<Surface> originalSurfaces = getOutputSurfacesCompat(original);
            if (originalSurfaces == null || originalSurfaces.isEmpty()) {
                routed.add(original);
                continue;
            }

            java.util.List<Surface> routedSurfaces = new java.util.ArrayList<>();
            boolean changed = false;
            for (Surface guest : originalSurfaces) {
                Surface sink = replacements.get(guest);
                if (sink != null && sink.isValid()) {
                    routedSurfaces.add(sink);
                    changed = true;
                } else {
                    routedSurfaces.add(guest);
                }
            }
            if (!changed) {
                routed.add(original);
                continue;
            }

            OutputConfiguration replacement =
                    new OutputConfiguration(routedSurfaces.get(0));
            if (routedSurfaces.size() > 1) {
                replacement.enableSurfaceSharing();
                for (int i = 1; i < routedSurfaces.size(); i++) {
                    Surface surface = routedSurfaces.get(i);
                    if (surface != null && surface.isValid()) {
                        replacement.addSurface(surface);
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    String physicalCameraId = original.getPhysicalCameraId();
                    if (physicalCameraId != null) {
                        replacement.setPhysicalCameraId(physicalCameraId);
                    }
                } catch (Throwable error) {
                    Log.w(TAG, "Unable to preserve Camera2 physical camera ID", error);
                }
            }
            routed.add(replacement);
        }
        return routed;
    }

    private static void replaceCamera2CaptureTarget(XC_MethodHook.MethodHookParam param) {
        if (param.args == null || param.args.length != 1
                || !(param.args[0] instanceof Surface)) return;
        Surface replacement = CAMERA2_SURFACE_MAP.get((Surface) param.args[0]);
        if (replacement != null && replacement.isValid()) param.args[0] = replacement;
    }

    private static boolean isFrontCamera(Context context, Object device) {
        if (!(device instanceof CameraDevice) || context == null) return false;
        try {
            CameraManager cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (cameraManager == null) return false;
            CameraCharacteristics characteristics =
                    cameraManager.getCameraCharacteristics(((CameraDevice) device).getId());
            Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
            return facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;
        } catch (Throwable error) {
            Log.w(TAG, "Unable to determine Camera2 lens facing; mirror disabled", error);
            return false;
        }
    }

    private static Camera2Session createCamera2Session(Object device,
            java.util.List<Surface> guestOutputs, CameraHookManager manager) throws Throwable {
        Camera2Session session = new Camera2Session(device, guestOutputs);
        try {
            boolean mirror = manager.mirrorFront && isFrontCamera(manager.appContext, device);
            if (!session.start(manager.videoPath, mirror, manager.rotationDegrees)) {
                session.stop();
                return null;
            }
            CAMERA2_SESSIONS.put(device, session);
            return session;
        } catch (Throwable error) {
            session.stop();
            throw error;
        }
    }

    private static void stopCamera2Session(Object device) {
        Camera2Session session = CAMERA2_SESSIONS.remove(device);
        if (session != null) session.stop();
    }

    private static final class Camera2Session {
        private final Object device;
        private final java.util.List<Surface> guestOutputs;
        private final java.util.List<SurfaceTextureDrain> drains = new java.util.ArrayList<>();
        private final java.util.List<android.graphics.SurfaceTexture> textures = new java.util.ArrayList<>();
        private final java.util.List<Surface> cameraSurfaces = new java.util.ArrayList<>();
        private CameraPreviewRenderer renderer;
        private VideoFrameFeeder feeder;

        Camera2Session(Object device, java.util.List<Surface> outputs) {
            this.device = device;
            guestOutputs = new java.util.ArrayList<>(outputs);
        }

        boolean start(String path, boolean mirrorFront, int rotationDegrees) {
            if (TextUtils.isEmpty(path)) return false;
            for (Surface guest : guestOutputs) {
                if (guest == null || !guest.isValid()) throw new IllegalArgumentException("Invalid Camera2 output Surface");
                SurfaceTextureDrain drain = new SurfaceTextureDrain();
                android.graphics.SurfaceTexture texture = drain.createAndStart();
                if (texture == null) throw new IllegalStateException("Camera2 sink texture unavailable");
                Surface sink = new Surface(texture);
                if (!sink.isValid()) throw new IllegalStateException("Camera2 sink Surface invalid");
                drains.add(drain);
                textures.add(texture);
                cameraSurfaces.add(sink);
                CAMERA2_SURFACE_MAP.put(guest, sink);
            }
            renderer = new CameraPreviewRenderer(guestOutputs, mirrorFront, rotationDegrees);
            feeder = new VideoFrameFeeder(path, renderer.getInputSurface());
            feeder.start();
            return true;
        }

        java.util.List<Surface> getCameraSurfaces() { return cameraSurfaces; }

        void stop() {
            if (feeder != null) { feeder.stop(); feeder = null; }
            if (renderer != null) { renderer.stop(); renderer = null; }
            for (int i = 0; i < guestOutputs.size(); i++) {
                Surface guest = guestOutputs.get(i);
                Surface sink = CAMERA2_SURFACE_MAP.remove(guest);
                if (sink != null) sink.release();
            }
            for (android.graphics.SurfaceTexture texture : textures) {
                try { texture.release(); } catch (Throwable ignored) { }
            }
            for (SurfaceTextureDrain drain : drains) drain.stop();
            cameraSurfaces.clear();
            textures.clear();
            drains.clear();
        }
    }

    private void installCameraOpenHooks() {
        try {
            if (!VirtualCore.get().isXposedEnabled()) return;
            Method openDefault = Camera.class.getDeclaredMethod("open");
            XposedBridge.hookMethod(openDefault, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    recordCameraFacing(param, 0);
                }
            });
            Method openById = Camera.class.getDeclaredMethod("open", int.class);
            XposedBridge.hookMethod(openById, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    int cameraId = param.args != null && param.args.length > 0
                            ? (Integer) param.args[0] : 0;
                    recordCameraFacing(param, cameraId);
                }
            });
        } catch (Throwable error) {
            Log.w(TAG, "Camera facing detection hook unavailable; front mirror will remain disabled", error);
        }
    }

    private static void recordCameraFacing(XC_MethodHook.MethodHookParam param, int cameraId) {
        Object result = param.getResult();
        if (!(result instanceof Camera)) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(cameraId, info);
            CAMERA_FRONT_FACING.put((Camera) result,
                    info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT);
        } catch (Throwable error) {
            CAMERA_FRONT_FACING.put((Camera) result, false);
            Log.w(TAG, "Unable to determine camera facing for id=" + cameraId, error);
        }
    }

    private void installCamera1Hooks() {
        boolean xposedEnabled;
        try {
            xposedEnabled = VirtualCore.get().isXposedEnabled();
        } catch (Throwable error) {
            hookStatus = "xposed_runtime_check_failed";
            Log.e(TAG, "Unable to inspect Exposed/Epic runtime state", error);
            return;
        }
        if (!xposedEnabled) {
            hookStatus = "xposed_runtime_disabled";
            Log.w(TAG, "Camera hooks skipped because the VirtualApp Xposed/Epic runtime is disabled");
            return;
        }
        if (Build.VERSION.SDK_INT >= 34) {
            Log.w(TAG, "API " + Build.VERSION.SDK_INT
                    + " detected: camera hook runtime is experimental and not validated on this ART version");
        }
        if (camera1HookInstalled) {
            hookStatus = Build.VERSION.SDK_INT >= 34
                    ? "camera1_hook_ready_api34_plus_unverified" : "camera1_hook_ready";
            return;
        }

        synchronized (HOOK_LOCK) {
            if (camera1HookInstalled) {
                hookStatus = Build.VERSION.SDK_INT >= 34
                        ? "camera1_hook_ready_api34_plus_unverified" : "camera1_hook_ready";
                return;
            }
            try {
                Method setPreviewTexture = Camera.class.getDeclaredMethod(
                        "setPreviewTexture", SurfaceTexture.class);
                XposedBridge.hookMethod(setPreviewTexture, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        CameraHookManager manager = instance;
                        if (manager == null || !manager.enabledForProcess
                                || !(param.thisObject instanceof Camera)
                                || param.args == null || param.args.length != 1
                                || !(param.args[0] instanceof SurfaceTexture)) return;

                        Camera camera = (Camera) param.thisObject;
                        SurfaceTexture guestTexture = (SurfaceTexture) param.args[0];
                        stopCameraSession(camera);
                        try {
                            CameraSession session = new CameraSession(guestTexture);
                            if (!session.prepareCameraSink()) {
                                session.stop();
                                Log.e(TAG, "Camera sink drain unavailable; preserving original preview");
                                return;
                            }
                            CAMERA_SESSIONS.put(camera, session);
                            param.args[0] = session.getCameraSink();
                        } catch (Throwable error) {
                            Log.e(TAG, "Unable to create Camera1 sink texture", error);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        startSessionAfterPreviewCall(param, "texture");
                    }
                });

                Method setPreviewDisplay = Camera.class.getDeclaredMethod(
                        "setPreviewDisplay", SurfaceHolder.class);
                XposedBridge.hookMethod(setPreviewDisplay, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        CameraHookManager manager = instance;
                        if (manager == null || !manager.enabledForProcess
                                || !(param.thisObject instanceof Camera)
                                || param.args == null || param.args.length != 1
                                || !(param.args[0] instanceof SurfaceHolder)) return;

                        Camera camera = (Camera) param.thisObject;
                        SurfaceHolder guestHolder = (SurfaceHolder) param.args[0];
                        Surface guestSurface;
                        try {
                            guestSurface = guestHolder.getSurface();
                        } catch (Throwable error) {
                            Log.e(TAG, "Unable to read guest SurfaceHolder surface", error);
                            return;
                        }
                        if (guestSurface == null || !guestSurface.isValid()) {
                            Log.w(TAG, "SurfaceHolder preview is not ready; preserving original preview");
                            return;
                        }

                        stopCameraSession(camera);
                        try {
                            CameraSession session = new CameraSession(guestSurface, false);
                            if (!session.prepareCameraSink()) {
                                session.stop();
                                return;
                            }
                            Surface sinkSurface = new Surface(session.getCameraSink());
                            if (!sinkSurface.isValid()) {
                                sinkSurface.release();
                                session.stop();
                                return;
                            }
                            session.setCameraSinkSurface(sinkSurface);
                            CAMERA_SESSIONS.put(camera, session);
                            param.args[0] = createSinkHolder(guestHolder, sinkSurface);
                        } catch (Throwable error) {
                            Log.e(TAG, "Unable to create Camera1 SurfaceHolder sink", error);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        startSessionAfterPreviewCall(param, "surface_holder");
                    }
                });

                Method stopPreview = Camera.class.getDeclaredMethod("stopPreview");
                XposedBridge.hookMethod(stopPreview, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!param.hasThrowable() && param.thisObject instanceof Camera) {
                            CameraSession session = CAMERA_SESSIONS.get((Camera) param.thisObject);
                            if (session != null) session.pauseVideo();
                        }
                    }
                });

                Method startPreview = Camera.class.getDeclaredMethod("startPreview");
                XposedBridge.hookMethod(startPreview, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!param.hasThrowable() && param.thisObject instanceof Camera) {
                            CameraSession session = CAMERA_SESSIONS.get((Camera) param.thisObject);
                            if (session != null) {
                                try { session.resumeVideo(); }
                                catch (Throwable error) {
                                    Log.e(TAG, "Unable to resume virtual Camera1 preview", error);
                                }
                            }
                        }
                    }
                });

                Method release = Camera.class.getDeclaredMethod("release");
                XposedBridge.hookMethod(release, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof Camera) {
                            stopCameraSession((Camera) param.thisObject);
                            CAMERA_FRONT_FACING.remove((Camera) param.thisObject);
                        }
                    }
                });

                camera1HookInstalled = true;
                hookStatus = Build.VERSION.SDK_INT >= 34
                        ? "camera1_hook_ready_api34_plus_unverified" : "camera1_hook_ready";
                Log.i(TAG, "Camera1 hooks installed; API " + Build.VERSION.SDK_INT
                        + (Build.VERSION.SDK_INT >= 34 ? " is not runtime-validated" : ""));
            } catch (Throwable error) {
                hookStatus = "hook_install_failed: " + error.getClass().getSimpleName();
                Log.e(TAG, "Camera1 hook installation failed; replacement is inactive", error);
            }
        }
    }

    private static void startSessionAfterPreviewCall(XC_MethodHook.MethodHookParam param,
                                                      String outputType) {
        if (!(param.thisObject instanceof Camera)) return;
        Camera camera = (Camera) param.thisObject;
        CameraSession session = CAMERA_SESSIONS.get(camera);
        CameraHookManager manager = instance;
        if (session == null) return;
        if (param.hasThrowable() || manager == null || !manager.enabledForProcess) {
            stopCameraSession(camera);
            return;
        }
        try {
            boolean frontFacing = Boolean.TRUE.equals(CAMERA_FRONT_FACING.get(camera));
            session.start(manager.videoPath, manager.mirrorFront && frontFacing,
                    manager.rotationDegrees);
            Log.i(TAG, "Camera1 " + outputType + " preview redirected for "
                    + manager.processPackage);
        } catch (Throwable error) {
            stopCameraSession(camera);
            Log.e(TAG, "Camera1 " + outputType + " video feeder could not start", error);
        }
    }

    private static SurfaceHolder createSinkHolder(SurfaceHolder original, Surface sinkSurface) {
        return (SurfaceHolder) Proxy.newProxyInstance(
                SurfaceHolder.class.getClassLoader(),
                new Class<?>[]{SurfaceHolder.class},
                (proxy, method, args) -> {
                    if ("getSurface".equals(method.getName())) return sinkSurface;
                    try {
                        return method.invoke(original, args);
                    } catch (InvocationTargetException error) {
                        throw error.getCause();
                    }
                });
    }

    private static void stopCameraSession(Camera camera) {
        CameraSession old = CAMERA_SESSIONS.remove(camera);
        if (old != null) old.stop();
    }

    private static final class CameraSession {
        private final SurfaceTexture guestTexture;
        private final Surface guestSurface;
        private final boolean ownsGuestSurface;
        private SurfaceTexture cameraSink;
        private SurfaceTextureDrain cameraSinkDrain;
        private Surface decoderSurface;
        private Surface cameraSinkSurface;
        private VideoFrameFeeder feeder;
        private CameraPreviewRenderer renderer;
        private String activeVideoPath;

        CameraSession(SurfaceTexture guestTexture) {
            this.guestTexture = guestTexture;
            guestSurface = null;
            ownsGuestSurface = true;
        }

        CameraSession(Surface guestSurface, boolean ownsGuestSurface) {
            guestTexture = null;
            this.guestSurface = guestSurface;
            this.ownsGuestSurface = ownsGuestSurface;
        }

        void setCameraSinkSurface(Surface surface) {
            cameraSinkSurface = surface;
        }

        boolean prepareCameraSink() {
            cameraSinkDrain = new SurfaceTextureDrain();
            cameraSink = cameraSinkDrain.createAndStart();
            return cameraSink != null;
        }

        SurfaceTexture getCameraSink() {
            return cameraSink;
        }

        void start(String path, boolean mirrorFront, int rotationDegrees) {
            if (cameraSink == null || TextUtils.isEmpty(path)) {
                throw new IllegalStateException("Camera sink or video path is unavailable");
            }
            if (guestTexture != null && decoderSurface == null) {
                decoderSurface = new Surface(guestTexture);
            } else if (guestSurface != null) {
                decoderSurface = guestSurface;
            }
            if (decoderSurface == null || !decoderSurface.isValid()) {
                throw new IllegalStateException("Guest preview Surface is invalid");
            }
            // Decoder writes once into an EGL input; renderer applies transforms
            // and fans the same decoded frame out to the guest output Surface.
            activeVideoPath = path;
            if (renderer == null) {
                renderer = new CameraPreviewRenderer(
                        java.util.Collections.singletonList(decoderSurface),
                        mirrorFront, rotationDegrees);
            }
            resumeVideo();
        }

        void pauseVideo() {
            if (feeder != null) {
                feeder.stop();
                feeder = null;
            }
        }

        void resumeVideo() {
            if (renderer == null || feeder != null || TextUtils.isEmpty(activeVideoPath)) return;
            feeder = new VideoFrameFeeder(activeVideoPath, renderer.getInputSurface());
            feeder.start();
        }

        void stop() {
            pauseVideo();
            if (renderer != null) {
                renderer.stop();
                renderer = null;
            }
            if (decoderSurface != null && ownsGuestSurface) decoderSurface.release();
            decoderSurface = null;
            if (cameraSinkSurface != null) {
                cameraSinkSurface.release();
                cameraSinkSurface = null;
            }
            if (cameraSinkDrain != null) {
                cameraSinkDrain.stop();
                cameraSinkDrain = null;
            }
            if (cameraSink != null) {
                cameraSink.release();
                cameraSink = null;
            }
        }
    }

    public static CameraHookManager getInstance() { return instance; }
    public boolean isEnabledForCurrentProcess() { return enabledForProcess; }
    public boolean isConfiguredForPackage(String packageName) {
        return enabledForProcess && processPackage.equals(packageName);
    }
    public String getVideoPath() { return videoPath; }
    public boolean isMirrorFront() { return mirrorFront; }
    public int getRotationDegrees() { return rotationDegrees; }
    public String getProcessPackage() { return processPackage; }
    public String getHookStatus() { return hookStatus; }
}
