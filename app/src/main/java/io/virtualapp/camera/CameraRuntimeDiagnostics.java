package io.virtualapp.camera;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;

import com.lody.virtual.client.core.VirtualCore;

import java.util.Locale;

/** Collects non-invasive camera/runtime diagnostics for support reports. */
public final class CameraRuntimeDiagnostics {
    private CameraRuntimeDiagnostics() { }

    public static String collect(Context context, String processPackage, String hookStatus) {
        StringBuilder report = new StringBuilder();
        report.append("Device: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append('\n');
        report.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        report.append("Build fingerprint: ").append(Build.FINGERPRINT).append('\n');
        report.append("ABIs: ");
        if (Build.SUPPORTED_ABIS != null) {
            for (int i = 0; i < Build.SUPPORTED_ABIS.length; i++) {
                if (i > 0) report.append(", ");
                report.append(Build.SUPPORTED_ABIS[i]);
            }
        }
        report.append('\n');
        report.append("Virtual package: ").append(valueOrUnknown(processPackage)).append('\n');
        report.append("Hook status: ").append(valueOrUnknown(hookStatus)).append('\n');

        boolean xposedEnabled = false;
        try {
            xposedEnabled = VirtualCore.get().isXposedEnabled();
            report.append("Exposed/Xposed runtime: ")
                    .append(xposedEnabled ? "enabled" : "disabled").append('\n');
        } catch (Throwable error) {
            report.append("Exposed/Xposed runtime: unavailable (")
                    .append(error.getClass().getSimpleName()).append(")\n");
        }

        if (Build.VERSION.SDK_INT >= 34) {
            report.append("ART compatibility: experimental; bundled Exposed/Epic hooks are not validated on API 34+\n");
            report.append("Camera hook safety: ")
                    .append(xposedEnabled
                            ? "hooks may be installed, but ART compatibility is unverified"
                            : "disabled by the Android 14+ safety default; camera replacement is inactive")
                    .append('\n');
        } else {
            report.append("ART compatibility: legacy runtime path (device validation still required)\n");
        }
        report.append("Camera1 routing: setPreviewTexture / setPreviewDisplay interception is implemented; device validation required\n");
        report.append("Camera2 routing: legacy Surface, OutputConfiguration and SessionConfiguration interception is implemented; device validation required\n");
        report.append("Video source: app-private copied file; decoder and EGL fan-out are runtime-dependent\n");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            appendCamera2(report, context);
        } else {
            report.append("Camera2: not available on this Android version\n");
        }
        return report.toString();
    }

    private static void appendCamera2(StringBuilder report, Context context) {
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) {
                report.append("Camera2: CameraManager unavailable\n");
                return;
            }
            String[] cameraIds = manager.getCameraIdList();
            report.append("Camera2 devices: ").append(cameraIds.length).append('\n');
            for (String cameraId : cameraIds) {
                CameraCharacteristics characteristics = manager.getCameraCharacteristics(cameraId);
                Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
                Integer level = characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
                report.append("  Camera ").append(cameraId)
                        .append(": facing=").append(facingName(facing))
                        .append(", hardwareLevel=").append(levelName(level));
                StreamConfigurationMap map = characteristics.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    android.util.Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
                    report.append(", SurfaceTexture sizes=");
                    if (sizes == null || sizes.length == 0) {
                        report.append("none");
                    } else {
                        int limit = Math.min(sizes.length, 8);
                        for (int i = 0; i < limit; i++) {
                            if (i > 0) report.append(';');
                            report.append(sizes[i].getWidth()).append('x').append(sizes[i].getHeight());
                        }
                        if (sizes.length > limit) report.append(";...");
                    }
                } else {
                    report.append(", streamMap=unavailable");
                }
                report.append('\n');
            }
        } catch (SecurityException error) {
            report.append("Camera2: permission denied; grant camera access to inspect devices\n");
        } catch (Throwable error) {
            report.append("Camera2: inspection failed (")
                    .append(error.getClass().getSimpleName()).append(")\n");
        }
    }

    private static String facingName(Integer facing) {
        if (facing == null) return "unknown";
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) return "front";
        if (facing == CameraCharacteristics.LENS_FACING_BACK) return "back";
        if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL) return "external";
        return String.format(Locale.US, "value-%d", facing);
    }

    private static String levelName(Integer level) {
        if (level == null) return "unknown";
        switch (level) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY: return "LEGACY";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED: return "LIMITED";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL: return "FULL";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3: return "LEVEL_3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: return "EXTERNAL";
            default: return String.format(Locale.US, "value-%d", level);
        }
    }

    private static String valueOrUnknown(String value) {
        return value == null || value.trim().isEmpty() ? "unknown" : value;
    }
}
