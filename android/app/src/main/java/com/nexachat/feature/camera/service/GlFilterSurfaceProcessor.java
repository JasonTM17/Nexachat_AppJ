package com.nexachat.feature.camera.service;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Surface;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.core.CameraEffect;
import androidx.camera.core.SurfaceOutput;
import androidx.camera.core.SurfaceProcessor;
import androidx.camera.core.SurfaceRequest;
import androidx.core.util.Consumer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import com.nexachat.feature.camera.model.FilterPreset;
/**
 * Single-pass OpenGL ES 2.0 {@link SurfaceProcessor} applying {@link FilterPreset} color grading
 * identically across CameraX {@code PREVIEW}, {@code VIDEO_CAPTURE}, and {@code IMAGE_CAPTURE}
 * outputs on one dedicated GL thread. Degrades safely to identity passthrough on shader errors.
 */
public final class GlFilterSurfaceProcessor implements SurfaceProcessor {

    private static final Logger LOGGER = Logger.getLogger("GlFilterSurfaceProcessor");
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private static final String VERTEX_SHADER =
            "attribute vec4 aPosition;\n"
                    + "attribute vec4 aTexCoord;\n"
                    + "uniform mat4 uTexMatrix;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    gl_Position = aPosition;\n"
                    + "    vTexCoord = (uTexMatrix * aTexCoord).xy;\n"
                    + "}\n";

    private static final float[] QUAD_COORDS = {
        -1f, -1f, 0f, 1f,
         1f, -1f, 0f, 1f,
        -1f,  1f, 0f, 1f,
         1f,  1f, 0f, 1f,
    };

    private static final float[] TEX_COORDS = {
        0f, 0f, 0f, 1f,
        1f, 0f, 0f, 1f,
        0f, 1f, 0f, 1f,
        1f, 1f, 0f, 1f,
    };

    private final HandlerThread glThread;
    private final Handler glHandler;
    private final Executor glExecutor;
    private final AtomicReference<FilterPreset> preset = new AtomicReference<>(FilterPreset.ORIGINAL);
    private final AtomicBoolean released = new AtomicBoolean(false);
    private final Map<SurfaceOutput, OutputSurfaceState> outputSurfaces = new LinkedHashMap<>();
    private final float[] inputMatrix = new float[16];
    private final float[] outputMatrix = new float[16];

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLConfig eglConfig;
    private EGLSurface pbufferSurface = EGL14.EGL_NO_SURFACE;
    private int glProgram;
    private int positionAttr;
    private int texCoordAttr;
    private int texMatrixUniform;
    private int colorMatrixUniform;
    private int colorOffsetUniform;
    private FloatBuffer quadBuffer;
    private FloatBuffer texBuffer;
    private boolean glReady;
    @Nullable private SurfaceTexture activeInputTexture;
    @Nullable private Surface activeInputSurface;
    private int activeInputTextureId;

    public GlFilterSurfaceProcessor() {
        glThread = new HandlerThread("nexachat-camera-gl");
        glThread.start();
        glHandler = new Handler(glThread.getLooper());
        glExecutor = glHandler::post;
        glHandler.post(this::initGl);
    }

    @NonNull
    public Executor executor() {
        return glExecutor;
    }

    @NonNull
    public CameraEffect createCameraEffect(int targets, @NonNull Consumer<Throwable> errorListener) {
        return new CameraEffect(targets, glExecutor, this, errorListener) { };
    }

    public void setPreset(@NonNull FilterPreset next) {
        preset.set(next);
    }

    @NonNull
    public FilterPreset getPreset() {
        return preset.get();
    }

    @Override
    public void onInputSurface(@NonNull SurfaceRequest request) {
        if (released.get() || !glReady) {
            request.willNotProvideSurface();
            return;
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)) {
            request.willNotProvideSurface();
            return;
        }
        int texId = createExternalTexture();
        if (texId == 0) {
            request.willNotProvideSurface();
            return;
        }
        Size resolution = request.getResolution();
        SurfaceTexture texture = new SurfaceTexture(texId);
        texture.setDefaultBufferSize(resolution.getWidth(), resolution.getHeight());
        Surface surface = new Surface(texture);
        activeInputTexture = texture;
        activeInputSurface = surface;
        activeInputTextureId = texId;
        texture.setOnFrameAvailableListener(this::onFrameAvailable, glHandler);
        request.provideSurface(surface, glExecutor, result -> {
            texture.setOnFrameAvailableListener(null);
            if (activeInputTexture == texture) {
                activeInputTexture = null;
            }
            if (activeInputSurface == surface) {
                activeInputSurface = null;
            }
            if (activeInputTextureId == texId) {
                activeInputTextureId = 0;
            }
            texture.release();
            surface.release();
            if (glReady && eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext);
                GLES20.glDeleteTextures(1, new int[] {texId}, 0);
            }
        });
    }

    @Override
    public void onOutputSurface(@NonNull SurfaceOutput surfaceOutput) {
        if (released.get() || !glReady) {
            surfaceOutput.close();
            return;
        }
        Surface targetSurface = surfaceOutput.getSurface(glExecutor, event -> releaseOutputSurface(surfaceOutput));
        EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        try {
            int[] surfaceAttribs = {EGL14.EGL_NONE};
            eglSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay, eglConfig, targetSurface, surfaceAttribs, 0);
        } catch (RuntimeException ignored) {
            eglSurface = EGL14.EGL_NO_SURFACE;
        }
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
            LOGGER.warning("Unable to create EGL window surface for CameraX output");
            surfaceOutput.close();
            return;
        }
        outputSurfaces.put(surfaceOutput, new OutputSurfaceState(eglSurface));
    }

    public void release() {
        if (!released.compareAndSet(false, true)) {
            return;
        }
        glHandler.post(() -> {
            for (Map.Entry<SurfaceOutput, OutputSurfaceState> entry : outputSurfaces.entrySet()) {
                destroyEglSurface(entry.getValue().eglSurface);
                entry.getKey().close();
            }
            outputSurfaces.clear();
            if (activeInputTexture != null) {
                activeInputTexture.setOnFrameAvailableListener(null);
                activeInputTexture.release();
                activeInputTexture = null;
            }
            if (activeInputSurface != null) {
                activeInputSurface.release();
                activeInputSurface = null;
            }
            if (glReady) {
                if (activeInputTextureId != 0) {
                    EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext);
                    GLES20.glDeleteTextures(1, new int[] {activeInputTextureId}, 0);
                    activeInputTextureId = 0;
                }
                if (glProgram != 0) {
                    GLES20.glDeleteProgram(glProgram);
                    glProgram = 0;
                }
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, pbufferSurface);
                    pbufferSurface = EGL14.EGL_NO_SURFACE;
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                    eglContext = EGL14.EGL_NO_CONTEXT;
                }
                if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglTerminate(eglDisplay);
                    eglDisplay = EGL14.EGL_NO_DISPLAY;
                }
                glReady = false;
            }
            glThread.quitSafely();
        });
    }

    private void releaseOutputSurface(@NonNull SurfaceOutput output) {
        OutputSurfaceState state = outputSurfaces.remove(output);
        if (state != null) {
            destroyEglSurface(state.eglSurface);
        }
        output.close();
    }

    private void onFrameAvailable(@NonNull SurfaceTexture texture) {
        if (released.get() || !glReady || texture != activeInputTexture) {
            return;
        }
        try {
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext);
            texture.updateTexImage();
            texture.getTransformMatrix(inputMatrix);
            long timestampNs = texture.getTimestamp();
            FilterPreset activePreset = preset.get();
            for (Map.Entry<SurfaceOutput, OutputSurfaceState> entry : outputSurfaces.entrySet()) {
                renderToOutput(entry.getKey(), entry.getValue(), activePreset, timestampNs);
            }
        } catch (RuntimeException error) {
            LOGGER.warning("Skipping GL frame due to transient surface error: " + error.getMessage());
        }
    }

    private void renderToOutput(
            @NonNull SurfaceOutput output,
            @NonNull OutputSurfaceState state,
            @NonNull FilterPreset activePreset,
            long timestampNs) {
        if (!EGL14.eglMakeCurrent(eglDisplay, state.eglSurface, state.eglSurface, eglContext)) {
            return;
        }
        Size size = output.getSize();
        GLES20.glViewport(0, 0, size.getWidth(), size.getHeight());
        Matrix.setIdentityM(outputMatrix, 0);
        output.updateTransformMatrix(outputMatrix, inputMatrix);

        GLES20.glUseProgram(glProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, activeInputTextureId);

        GLES20.glEnableVertexAttribArray(positionAttr);
        GLES20.glVertexAttribPointer(positionAttr, 4, GLES20.GL_FLOAT, false, 0, quadBuffer);
        GLES20.glEnableVertexAttribArray(texCoordAttr);
        GLES20.glVertexAttribPointer(texCoordAttr, 4, GLES20.GL_FLOAT, false, 0, texBuffer);

        GLES20.glUniformMatrix4fv(texMatrixUniform, 1, false, outputMatrix, 0);
        GLES20.glUniformMatrix4fv(colorMatrixUniform, 1, false, activePreset.colorMatrix4x4(), 0);
        GLES20.glUniform4fv(colorOffsetUniform, 1, activePreset.colorOffset4(), 0);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(positionAttr);
        GLES20.glDisableVertexAttribArray(texCoordAttr);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);

        android.opengl.EGLExt.eglPresentationTimeANDROID(eglDisplay, state.eglSurface, timestampNs);
        EGL14.eglSwapBuffers(eglDisplay, state.eglSurface);
    }

    private void initGl() {
        setupEglAndProgram();
    }

    private void setupEglAndProgram() {
        try {
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
                if (eglDisplay == EGL14.EGL_NO_DISPLAY) return;
                int[] version = new int[2];
                if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return;
            }
            int[] configAttribs = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
                    || numConfigs[0] <= 0) {
                return;
            }
            eglConfig = configs[0];
            int[] contextAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
            if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) {
                return;
            }
            int[] pbufferAttribs = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
            pbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufferAttribs, 0);
            if (pbufferSurface == null || pbufferSurface == EGL14.EGL_NO_SURFACE) {
                return;
            }
            if (!EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)) {
                return;
            }
            glProgram = buildProgram(VERTEX_SHADER, FilterPreset.FRAGMENT_SHADER_OES);
            if (glProgram == 0) {
                preset.set(FilterPreset.ORIGINAL);
                return;
            }
            positionAttr = GLES20.glGetAttribLocation(glProgram, "aPosition");
            texCoordAttr = GLES20.glGetAttribLocation(glProgram, "aTexCoord");
            texMatrixUniform = GLES20.glGetUniformLocation(glProgram, "uTexMatrix");
            colorMatrixUniform = GLES20.glGetUniformLocation(glProgram, "uColorMatrix");
            colorOffsetUniform = GLES20.glGetUniformLocation(glProgram, "uColorOffset");

            quadBuffer = floatBuffer(QUAD_COORDS);
            texBuffer = floatBuffer(TEX_COORDS);
            glReady = true;
        } catch (Throwable error) {
            LOGGER.warning("Camera GL filter initialization failed; falling back: " + error.getMessage());
            glReady = false;
        }
    }

    private static int createExternalTexture() {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        int texId = tex[0];
        if (texId == 0) {
            return 0;
        }
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return texId;
    }

    private static int buildProgram(String vertexSource, String fragmentSource) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES20.glDeleteShader(vs);
            if (fs != 0) GLES20.glDeleteShader(fs);
            return 0;
        }
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] != GLES20.GL_TRUE) {
            GLES20.glDeleteProgram(program);
            return 0;
        }
        return program;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] != GLES20.GL_TRUE) {
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private static FloatBuffer floatBuffer(float[] values) {
        ByteBuffer bb = ByteBuffer.allocateDirect(values.length * 4).order(ByteOrder.nativeOrder());
        FloatBuffer fb = bb.asFloatBuffer();
        fb.put(values);
        fb.position(0);
        return fb;
    }

    private void destroyEglSurface(@Nullable EGLSurface surface) {
        if (surface != null && surface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglDestroySurface(eglDisplay, surface);
        }
    }

    private static final class OutputSurfaceState {
        public final EGLSurface eglSurface;

        public OutputSurfaceState(EGLSurface eglSurface) {
            this.eglSurface = eglSurface;
        }
    }
}
