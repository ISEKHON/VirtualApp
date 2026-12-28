package io.virtualapp.delegate;

import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Looper;
import android.util.Log;

import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.core.CrashHandler;

/**
 * author: weishu on 18/3/10.
 */
public class BaseCrashHandler implements CrashHandler {

    protected static final String TAG = "XApp";

    @Override
    public void handleUncaughtException(Thread t, Throwable e) {
        String report = "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), "
                + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "Thread: " + t.getName() + "\n"
                + Log.getStackTraceString(e);
        if (report.length() > 8000) {
            report = report.substring(0, 8000);
        }
        Log.e(TAG, report);

        try {
            Application app = VClientImpl.get().getCurrentApplication();
            if (app != null) {
                ClipboardManager clipboard =
                        (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText("crash", report));
            }
        } catch (Throwable t2) {
            Log.e(TAG, "Could not copy crash report", t2);
        }

        if (t == Looper.getMainLooper().getThread()) {
            System.exit(0);
        } else {
            Log.e(TAG, "ignore uncaught exception of sub thread: " + t);
        }
    }
}
