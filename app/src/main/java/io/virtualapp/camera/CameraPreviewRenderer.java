package io.virtualapp.camera;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLDisplay;
import android.opengl.EGLContext;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Decoded-video fan-out renderer.
 *
 * The decoder writes to inputSurface. Frames are sampled once from an external
 * OES texture and rendered to every registered output Surface on one EGL
 * context. Output Surface objects remain owned by their caller.
 */
public final class CameraPreviewRenderer {
    private static final String TAG = "CodeOrbitPreviewGL";
    private static final float[] QUAD = {
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f
    };
    private static final String VERTEX_SHADER =
            "attribute vec4 aPosition; attribute vec2 aTexCoord; " +
            "uniform mat4 uTextureMatrix; varying vec2 vTexCoord; " +
            "void main(){ gl_Position=aPosition; " +
            "vTexCoord=(uTextureMatrix*vec4(aTexCoord,0.0,1.0)).xy; }";
    private static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 vTexCoord; " +
            "uniform samplerExternalOES uTexture; " +
            "void main(){ gl_FragColor=texture2D(uTexture,vTexCoord); }";

    private final List<Surface> outputSurfaces = new ArrayList<>();
    // Window EGL surfaces are expensive to create; keep one per guest Surface
    // for the lifetime of this renderer and release them during teardown.
    private final Map<Surface, EGLSurface> windowSurfaces = new IdentityHashMap<>();
    private final HandlerThread thread;
    private final Handler handler;
    private final CountDownLatch initialized = new CountDownLatch(1);

    private volatile boolean ready;
    private volatile boolean stopped;
    private volatile boolean mirror;
    private volatile int rotation;
    private volatile String failure = "not_initialized";

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLConfig config;
    private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    private SurfaceTexture inputTexture;
    private Surface inputSurface;
    private int textureId;
    private int program;
    private int positionHandle;
    private int texCoordHandle;
    private int matrixHandle;
    private int samplerHandle;
    private FloatBuffer vertices;
    private final float[] surfaceMatrix = new float[16];
    private final float[] userMatrix = new float[16];
    private final float[] finalMatrix = new float[16];

    public CameraPreviewRenderer(List<Surface> outputs, boolean mirror, int rotationDegrees) {
        if (outputs == null || outputs.isEmpty()) {
            throw new IllegalArgumentException("At least one output Surface is required");
        }
        for (Surface surface : outputs) {
            if (surface == null || !surface.isValid()) {
                throw new IllegalArgumentException("Every output Surface must be valid");
            }
            outputSurfaces.add(surface);
        }
        this.mirror = mirror;
        this.rotation = normalizeRotation(rotationDegrees);
        thread = new HandlerThread("CodeOrbitPreviewRenderer");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(this::initialize);
        try {
            if (!initialized.await(5, TimeUnit.SECONDS) || !ready) {
                stop();
                throw new IllegalStateException("EGL renderer initialization failed: " + failure);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            stop();
            throw new IllegalStateException("Interrupted while starting EGL renderer", interrupted);
        }
    }

    public Surface getInputSurface() {
        if (!ready || inputSurface == null || !inputSurface.isValid()) {
            throw new IllegalStateException("Renderer input Surface is unavailable");
        }
        return inputSurface;
    }

    public void setTransform(boolean mirrorFront, int rotationDegrees) {
        mirror = mirrorFront;
        rotation = normalizeRotation(rotationDegrees);
        handler.post(this::drawLatestFrame);
    }

    private void initialize() {
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (display == EGL14.EGL_NO_DISPLAY) throw new IllegalStateException("No EGL display");
            int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                throw new IllegalStateException("eglInitialize failed");
            }
            int[] attrs = {
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT | EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0)
                    || count[0] == 0) throw new IllegalStateException("No EGLConfig");
            config = configs[0];
            int[] contextAttrs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                    contextAttrs, 0);
            if (context == EGL14.EGL_NO_CONTEXT) throw new IllegalStateException("eglCreateContext failed");
            int[] pbAttrs = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
            pbuffer = EGL14.eglCreatePbufferSurface(display, config, pbAttrs, 0);
            if (pbuffer == EGL14.EGL_NO_SURFACE
                    || !EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) {
                throw new IllegalStateException("Unable to make EGL context current");
            }

            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            textureId = ids[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER);
            positionHandle = GLES20.glGetAttribLocation(program, "aPosition");
            texCoordHandle = GLES20.glGetAttribLocation(program, "aTexCoord");
            matrixHandle = GLES20.glGetUniformLocation(program, "uTextureMatrix");
            samplerHandle = GLES20.glGetUniformLocation(program, "uTexture");
            ByteBuffer bytes = ByteBuffer.allocateDirect(QUAD.length * 4)
                    .order(ByteOrder.nativeOrder());
            vertices = bytes.asFloatBuffer();
            vertices.put(QUAD).position(0);

            inputTexture = new SurfaceTexture(textureId);
            inputTexture.setDefaultBufferSize(1280, 720);
            inputTexture.setOnFrameAvailableListener(texture -> drawLatestFrame(), handler);
            inputSurface = new Surface(inputTexture);
            ready = true;
            failure = "none";
        } catch (Throwable error) {
            failure = error.getClass().getSimpleName() + ": " + error.getMessage();
            Log.e(TAG, "Renderer initialization failed", error);
            releaseEgl();
        } finally {
            initialized.countDown();
        }
    }

    private void drawLatestFrame() {
        if (!ready || stopped || inputTexture == null) return;
        try {
            inputTexture.updateTexImage();
            inputTexture.getTransformMatrix(surfaceMatrix);
            Matrix.setIdentityM(userMatrix, 0);
            Matrix.translateM(userMatrix, 0, 0.5f, 0.5f, 0f);
            Matrix.rotateM(userMatrix, 0, rotation, 0f, 0f, 1f);
            Matrix.scaleM(userMatrix, 0, mirror ? -1f : 1f, 1f, 1f);
            Matrix.translateM(userMatrix, 0, -0.5f, -0.5f, 0f);
            Matrix.multiplyMM(finalMatrix, 0, surfaceMatrix, 0, userMatrix, 0);

            for (Surface output : outputSurfaces) {
                if (output == null || !output.isValid()) continue;
                EGLSurface window = windowSurfaces.get(output);
                if (window == null || window == EGL14.EGL_NO_SURFACE) {
                    window = EGL14.eglCreateWindowSurface(display, config, output,
                            new int[]{EGL14.EGL_NONE}, 0);
                    if (window == EGL14.EGL_NO_SURFACE) {
                        Log.w(TAG, "Unable to create EGL window surface: 0x"
                                + Integer.toHexString(EGL14.eglGetError()));
                        continue;
                    }
                    windowSurfaces.put(output, window);
                }
                try {
                    if (!EGL14.eglMakeCurrent(display, window, window, context)) {
                        Log.w(TAG, "Unable to bind guest EGL surface: 0x"
                                + Integer.toHexString(EGL14.eglGetError()));
                        windowSurfaces.remove(output);
                        EGL14.eglDestroySurface(display, window);
                        continue;
                    }
                    int[] size = new int[2];
                    EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, size, 0);
                    EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, size, 1);
                    GLES20.glViewport(0, 0, Math.max(1, size[0]), Math.max(1, size[1]));
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                    GLES20.glUseProgram(program);
                    vertices.position(0);
                    GLES20.glEnableVertexAttribArray(positionHandle);
                    GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT,
                            false, 16, vertices);
                    vertices.position(2);
                    GLES20.glEnableVertexAttribArray(texCoordHandle);
                    GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT,
                            false, 16, vertices);
                    GLES20.glUniformMatrix4fv(matrixHandle, 1, false, finalMatrix, 0);
                    GLES20.glUniform1i(samplerHandle, 0);
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                    if (!EGL14.eglSwapBuffers(display, window)) {
                        Log.w(TAG, "eglSwapBuffers failed: 0x"
                                + Integer.toHexString(EGL14.eglGetError()));
                        windowSurfaces.remove(output);
                        EGL14.eglDestroySurface(display, window);
                    }
                } finally {
                    EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "Preview frame render failed", error);
        }
    }

    private static int createProgram(String vertex, String fragment) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vertex);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment);
        int linked = GLES20.glCreateProgram();
        GLES20.glAttachShader(linked, vs);
        GLES20.glAttachShader(linked, fs);
        GLES20.glLinkProgram(linked);
        int[] status = new int[1];
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, status, 0);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        if (status[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(linked);
            GLES20.glDeleteProgram(linked);
            throw new IllegalStateException("GL program link failed: " + log);
        }
        return linked;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("GL shader compile failed: " + log);
        }
        return shader;
    }

    private void releaseEgl() {
        try {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
                for (EGLSurface window : windowSurfaces.values()) {
                    if (window != null && window != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(display, window);
                    }
                }
                windowSurfaces.clear();
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer);
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
                EGL14.eglTerminate(display);
            }
        } catch (Throwable error) {
            Log.w(TAG, "EGL release failed", error);
        }
        display = EGL14.EGL_NO_DISPLAY;
        context = EGL14.EGL_NO_CONTEXT;
        pbuffer = EGL14.EGL_NO_SURFACE;
    }

    public void stop() {
        if (stopped) return;
        stopped = true;
        if (handler != null && thread.isAlive()) {
            CountDownLatch done = new CountDownLatch(1);
            handler.post(() -> {
                try {
                    ready = false;
                    if (inputTexture != null) {
                        inputTexture.setOnFrameAvailableListener(null);
                        inputTexture.release();
                        inputTexture = null;
                    }
                    if (inputSurface != null) {
                        inputSurface.release();
                        inputSurface = null;
                    }
                    if (program != 0) GLES20.glDeleteProgram(program);
                    if (textureId != 0) GLES20.glDeleteTextures(1, new int[]{textureId}, 0);
                    releaseEgl();
                } finally {
                    done.countDown();
                }
            });
            try { done.await(2, TimeUnit.SECONDS); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            thread.quitSafely();
            if (Thread.currentThread() != thread) {
                try { thread.join(1000L); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            }
        }
        // Deliberately do not release outputSurfaces: they belong to the guest app.
    }

    private static int normalizeRotation(int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        return normalized == 90 || normalized == 180 || normalized == 270 ? normalized : 0;
    }
}
