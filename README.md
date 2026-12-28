# CodeOrbit-CAM

An Android virtualization engine with in-host camera preview replacement experiments. This project is under active development and is not production-ready.

## Camera replacement scope

Camera replacement applies only to guest applications running inside this VirtualApp host. It does not replace the Android system camera globally.

### Implemented code paths

- Camera1 `setPreviewTexture(SurfaceTexture)` interception.
- Camera1 `setPreviewDisplay(SurfaceHolder)` interception.
- Physical Camera1 output is redirected to a private sink; the selected video is decoded to the guest app's original preview output.
- Camera1 `release()` tears down the associated decoder and sink resources.
- Runtime diagnostics report device/API/ABI, build fingerprint, Exposed runtime state, Camera2 camera IDs, hardware levels, and supported SurfaceTexture output sizes where camera permission allows inspection.
- On API 34+, the hook status explicitly reports that the bundled Exposed/Epic ART path is experimental and unverified. Hook installation is not represented as proof of runtime compatibility.

### Not implemented / not verified

- Camera2 output routing is **not implemented**. Diagnostics only enumerate Camera2 devices and stream capabilities; they do not intercept Camera2 sessions or replace capture-session outputs.
- Front-camera mirroring and rotation are **not applied to decoded frames**. The settings are stored, but no GL frame-transform pipeline is connected.
- Multiple preview-surface fan-out is **not implemented**. There is no EGL fan-out renderer or per-output synchronization yet.
- Android 16 / Realme 12 Pro (RMX3842) compatibility has not been confirmed on physical hardware.
- Camera1 SurfaceHolder proxy behavior and all Camera1 routing still require real-device validation.

## Android runtime compatibility

The camera hooks require the VirtualApp Exposed/Epic runtime. This project auto-disables that runtime on Android 14+ by default due to ART compatibility risk. If an advanced user re-enables it, API 34+ diagnostics report the runtime as **unverified**; the app does not claim ART compatibility based only on a successful build. SandHook/Epic native integration and hidden-API behavior require device-specific validation before enabling hooks on Android 16.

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
