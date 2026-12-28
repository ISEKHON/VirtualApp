package io.virtualapp.camera;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Creates a valid external-OES texture and drains the private camera
 * SurfaceTexture on a dedicated EGL thread so its BufferQueue cannot stall.
 */
public final class SurfaceTextureDrain {

    private static final String TAG = "CodeOrbitCameraDrain";

    private HandlerThread thread;
    private Handler handler;
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    private SurfaceTexture surfaceTexture;
    private volatile boolean started;

    public SurfaceTexture createAndStart() {
        final CountDownLatch ready = new CountDownLatch(1);
        thread = new HandlerThread("CodeOrbitCameraDrain");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> {
            try {
                if (initializeEgl()) {
                    int[] textureIds = new int[1];
                    GLES20.glGenTextures(1, textureIds, 0);
                    int textureId = textureIds[0];
                    if (textureId != 0) {
                        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
                        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                        surfaceTexture = new SurfaceTexture(textureId);
                        surfaceTexture.setDefaultBufferSize(2, 2);
                        surfaceTexture.setOnFrameAvailableListener(texture -> {
                            try {
                                texture.updateTexImage();
                            } catch (RuntimeException error) {
                                Log.w(TAG, "Unable to drain camera frame", error);
                            }
                        }, handler);
                        started = true;
                    }
                }
            } catch (Throwable error) {
                Log.e(TAG, "EGL camera sink initialization failed", error);
            } finally {
                ready.countDown();
            }
        });

        try {
            if (!ready.await(3, TimeUnit.SECONDS)) {
                Log.e(TAG, "Timed out while initializing camera sink drain");
                stop();
                return null;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            stop();
            return null;
        }

        if (!started) {
            stop();
            return null;
        }
        return surfaceTexture;
    }

    private boolean initializeEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY) {
            return false;
        }

        int[] major = new int[1];
        int[] minor = new int[1];
        if (!EGL14.eglInitialize(display, major, 0, minor, 0)) {
            return false;
        }

        int[] configAttributes = {
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] configCount = new int[1];
        if (!EGL14.eglChooseConfig(display, configAttributes, 0,
                configs, 0, configs.length, configCount, 0) || configCount[0] == 0) {
            return false;
        }

        int[] contextAttributes = {
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
        };
        context = EGL14.eglCreateContext(display, configs[0],
                EGL14.EGL_NO_CONTEXT, contextAttributes, 0);
        if (context == EGL14.EGL_NO_CONTEXT) {
            return false;
        }

        int[] surfaceAttributes = {
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
        };
        pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0],
                surfaceAttributes, 0);
        if (pbuffer == EGL14.EGL_NO_SURFACE) {
            return false;
        }

        return EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
    }

    public void stop() {
        Handler activeHandler = handler;
        HandlerThread activeThread = thread;
        if (activeHandler != null && activeThread != null) {
            CountDownLatch stopped = new CountDownLatch(1);
            activeHandler.post(() -> {
                try {
                    if (surfaceTexture != null) {
                        surfaceTexture.setOnFrameAvailableListener(null);
                    }
                    if (display != EGL14.EGL_NO_DISPLAY) {
                        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                                EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                        if (pbuffer != EGL14.EGL_NO_SURFACE) {
                            EGL14.eglDestroySurface(display, pbuffer);
                        }
                        if (context != EGL14.EGL_NO_CONTEXT) {
                            EGL14.eglDestroyContext(display, context);
                        }
                        EGL14.eglTerminate(display);
                    }
                } catch (Throwable error) {
                    Log.w(TAG, "Error while releasing EGL drain", error);
                } finally {
                    display = EGL14.EGL_NO_DISPLAY;
                    context = EGL14.EGL_NO_CONTEXT;
                    pbuffer = EGL14.EGL_NO_SURFACE;
                    started = false;
                    stopped.countDown();
                }
            });
            try {
                stopped.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            activeThread.quitSafely();
            if (Thread.currentThread() != activeThread) {
                try {
                    activeThread.join(1_000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        handler = null;
        thread = null;
    }
}
