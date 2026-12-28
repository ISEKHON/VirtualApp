# CodeOrbit-CAM

An Android virtualization engine with in-host camera preview replacement experiments. This project is under active development and is not production-ready.

## Camera replacement scope

Camera replacement applies only to guest applications running inside this VirtualApp host. It does not replace Android's system camera or affect apps running outside this container.

### Implemented code paths

- **Camera1:** intercepts `setPreviewTexture(SurfaceTexture)` and `setPreviewDisplay(SurfaceHolder)`; redirects the physical camera preview to a private sink and renders the selected video into the guest preview output.
- **Camera1 lifecycle:** `startPreview()` resumes the video feeder, `stopPreview()` pauses it, and `release()` tears down decoder, EGL, and sink resources.
- **Camera2:** intercepts legacy `List<Surface>` capture sessions, `OutputConfiguration` sessions, and API 28+ `SessionConfiguration` sessions.
- **Camera2 capture targets:** maps both `CaptureRequest.Builder.addTarget()` and `removeTarget()` to the replacement sink surfaces.
- **Camera2 output routing:** on API 26+, routed output configurations retain the original surface-sharing membership when replacement surfaces are substituted. Other output metadata (including physical camera ID) is not currently copied.
- **Video pipeline:** MediaExtractor/MediaCodec decodes the selected local video file to an EGL input surface; the renderer applies front-camera mirroring/rotation and fans frames out to guest preview surfaces.
- **Renderer lifecycle:** EGL window surfaces are reused across frames and released with the renderer instead of being recreated for every frame.
- **Diagnostics:** reports device/API/ABI, runtime state, camera IDs, hardware levels, and supported SurfaceTexture output sizes where permission allows inspection.

### Runtime and compatibility limits

- Camera hooks require the bundled VirtualApp Exposed/Epic method-hook runtime. A successful Gradle build does **not** prove that ART method hooks work on a device.
- To avoid unstable ART inline hooks, this project auto-disables Exposed/Epic on Android 14+ (API 34+) by default. In that default state, Camera1/Camera2 replacement hooks are **not installed**. The advanced Settings toggle can re-enable the runtime for controlled testing, but doing so is experimental and may crash guest processes or the host.
- Camera1 and Camera2 interception code is present, but end-to-end camera replacement has not been certified across all OEM camera stacks, apps, and Android releases.
- **Android 16 / Realme 12 Pro (RMX3842) is not physically validated.** It must be tested on the actual device before claiming support.
- Camera2 deferred outputs, unusual multi-resolution streams, constrained high-speed sessions, and vendor-specific output configurations may not be replaceable by the current routing layer.
- Apps that use proprietary camera SDKs, direct native camera access, or non-preview ImageReader pipelines may bypass the preview paths covered here.

## Android 17 compatibility port (API 37)

Initial compatibility work has been ported from the BlackBoxReborn research findings without replacing the CodeOrbit-CAM application UI or camera pipeline:

- The virtual service-connection delegate now handles the Android 17 `IServiceConnection` Binder transaction that includes an `IBinderSession` argument, while retaining the older callback path on earlier Android releases.
- The native UID callback now has a per-thread re-entry guard to avoid recursive `Binder.getCallingUid()` paths through Android 17's package/cache internals.
- The app's existing branding, screens, and camera replacement implementation are unchanged.
- BlackBoxReborn is a separate virtualization engine rather than a drop-in module; its Android 17 compatibility work is used as a technical reference while CodeOrbit-CAM keeps its existing VirtualApp-based core.

**This is not yet a full Android 17 compatibility certification.** Two core items still require work before claiming complete support:

- The current `PackageParserCompat34` path still relies on hidden `android.content.pm.PackageParser` reflection. It needs a complete public-API APK parser that preserves component metadata, intent filters, permissions, signing information, and split-APK handling.
- The current Exposed/Epic hook backend is not validated on Android 14–17 and is disabled by default on API 34+. Camera replacement therefore cannot yet be claimed to work on Android 17.

CI compilation and real-device testing are separate gates. The target device for final validation is Realme 12 Pro (RMX3842); no Android 17 device test has been completed yet.

## Build

Requirements: JDK 17, Android SDK API 34, Android NDK 21.4.7075529.

```bash
git clone https://github.com/Mr-CodeOrbitDev/CodeOrbit-CAM.git
cd CodeOrbit-CAM
./gradlew assembleDebug
```

Artifacts are generated under `app/build/outputs/apk/debug/`.

## Device validation checklist

1. Install the ARM64 APK on the target device.
2. Confirm Runtime Diagnostics reports the expected model, API level, ABI, and Exposed runtime state.
3. Do not enable Exposed hooks on API 34+ unless testing on a recoverable test device.
4. Test a Camera1 texture-preview app.
5. Test a Camera1 SurfaceView/SurfaceHolder-preview app.
6. Verify normal camera behavior when replacement is disabled.
7. Verify stop/release and repeated open/close cycles do not leak or stall surfaces.
8. Capture `CodeOrbitCamera`, `CodeOrbitCameraDrain`, and `CodeOrbitVideoFeeder` logcat output for failures.

A successful CI build is not evidence of physical-camera or ART compatibility.
