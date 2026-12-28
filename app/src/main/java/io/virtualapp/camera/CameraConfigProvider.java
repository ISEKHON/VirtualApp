package io.virtualapp.camera;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;

import android.support.annotation.NonNull;
import android.support.annotation.Nullable;

public final class CameraConfigProvider extends ContentProvider {

    public static final String AUTHORITY = "io.va.exposed64.camera.config.provider";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/config");

    private static final String METHOD_GET_CONFIG = "get_config";
    private static final String METHOD_SET_CONFIG = "set_config";

    public static final String EXTRA_ENABLED = "enabled";
    public static final String EXTRA_VIDEO_PATH = "video_path";
    public static final String EXTRA_MIRROR_FRONT = "mirror_front";
    public static final String EXTRA_ROTATION_DEG = "rotation_deg";
    public static final String EXTRA_TARGET_PACKAGE = "target_package";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Nullable
    @Override
    public Bundle call(@NonNull String method, @Nullable String arg, @Nullable Bundle extras) {
        Context context = getContext();
        if (context == null) {
            return null;
        }

        if (METHOD_GET_CONFIG.equals(method)) {
            Bundle out = new Bundle();
            out.putBoolean(EXTRA_ENABLED, CameraReplaceConfig.isEnabled(context));
            out.putString(EXTRA_VIDEO_PATH, CameraReplaceConfig.getVideoPath(context));
            out.putBoolean(EXTRA_MIRROR_FRONT, CameraReplaceConfig.isMirrorFront(context));
            out.putInt(EXTRA_ROTATION_DEG, CameraReplaceConfig.getRotationDegrees(context));
            out.putString(EXTRA_TARGET_PACKAGE, CameraReplaceConfig.getTargetPackage(context));
            return out;
        }

        if (METHOD_SET_CONFIG.equals(method) && extras != null) {
            if (extras.containsKey(EXTRA_ENABLED)) {
                CameraReplaceConfig.setEnabled(context, extras.getBoolean(EXTRA_ENABLED));
            }
            if (extras.containsKey(EXTRA_VIDEO_PATH)) {
                String path = extras.getString(EXTRA_VIDEO_PATH, "");
                CameraReplaceConfig.setVideoPath(context, path);
            }
            if (extras.containsKey(EXTRA_MIRROR_FRONT)) {
                CameraReplaceConfig.setMirrorFront(context, extras.getBoolean(EXTRA_MIRROR_FRONT));
            }
            if (extras.containsKey(EXTRA_ROTATION_DEG)) {
                CameraReplaceConfig.setRotationDegrees(context, extras.getInt(EXTRA_ROTATION_DEG));
            }
            if (extras.containsKey(EXTRA_TARGET_PACKAGE)) {
                String pkg = extras.getString(EXTRA_TARGET_PACKAGE, "");
                CameraReplaceConfig.setTargetPackage(context, pkg);
            }
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            return out;
        }

        return null;
    }

    public static Bundle fetchConfig(Context context) {
        return context.getContentResolver().call(CONTENT_URI, METHOD_GET_CONFIG, null, null);
    }

    public static void pushConfig(Context context, Bundle values) {
        context.getContentResolver().call(CONTENT_URI, METHOD_SET_CONFIG, null, values);
    }

    @Nullable
    @Override
    public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                        @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        Context context = getContext();
        if (context == null) {
            return null;
        }
        String[] cols = {
                EXTRA_ENABLED,
                EXTRA_VIDEO_PATH,
                EXTRA_MIRROR_FRONT,
                EXTRA_ROTATION_DEG,
                EXTRA_TARGET_PACKAGE
        };
        MatrixCursor cursor = new MatrixCursor(cols);
        cursor.addRow(new Object[]{
                CameraReplaceConfig.isEnabled(context) ? 1 : 0,
                CameraReplaceConfig.getVideoPath(context),
                CameraReplaceConfig.isMirrorFront(context) ? 1 : 0,
                CameraReplaceConfig.getRotationDegrees(context),
                CameraReplaceConfig.getTargetPackage(context)
        });
        return cursor;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        return "vnd.android.cursor.item/vnd.io.virtualapp.camera.config";
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
        return null;
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection,
                      @Nullable String[] selectionArgs) {
        return 0;
    }
}
