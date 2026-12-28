package io.virtualapp.camera;

import android.content.Context;
import android.content.SharedPreferences;

public final class CameraReplaceConfig {

    private static final String PREF_NAME = "codeorbit_camera_replace";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_VIDEO_PATH = "video_path";
    private static final String KEY_MIRROR_FRONT = "mirror_front";
    private static final String KEY_ROTATION = "rotation_deg";
    private static final String KEY_TARGET_PACKAGE = "target_package";

    private CameraReplaceConfig() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static String getVideoPath(Context context) {
        return prefs(context).getString(KEY_VIDEO_PATH, "");
    }

    public static void setVideoPath(Context context, String path) {
        prefs(context).edit().putString(KEY_VIDEO_PATH, path).apply();
    }

    public static boolean isMirrorFront(Context context) {
        return prefs(context).getBoolean(KEY_MIRROR_FRONT, true);
    }

    public static void setMirrorFront(Context context, boolean mirror) {
        prefs(context).edit().putBoolean(KEY_MIRROR_FRONT, mirror).apply();
    }

    public static int getRotationDegrees(Context context) {
        return prefs(context).getInt(KEY_ROTATION, 0);
    }

    public static void setRotationDegrees(Context context, int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        prefs(context).edit().putInt(KEY_ROTATION, normalized).apply();
    }

    public static String getTargetPackage(Context context) {
        return prefs(context).getString(KEY_TARGET_PACKAGE, "");
    }

    public static void setTargetPackage(Context context, String packageName) {
        prefs(context).edit().putString(KEY_TARGET_PACKAGE, packageName).apply();
    }
}
