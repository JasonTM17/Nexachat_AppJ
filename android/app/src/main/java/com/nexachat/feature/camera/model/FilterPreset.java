package com.nexachat.feature.camera.model;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import com.nexachat.R;
import java.util.Arrays;
/**
 * Color-grading presets for CameraX real-time OpenGL ES 2.0 fragment shaders.
 * Matrices use OpenGL column-major 4x4 ordering so a single uniform upload
 * transforms preview, snapped photo, and recorded MP4 frames identically.
 */
public enum FilterPreset {

    ORIGINAL(
            R.string.filter_preset_original,
            new float[] {
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 0f, 0f, 1f
            },
            new float[] {0f, 0f, 0f, 0f}),

    WARM(
            R.string.filter_preset_warm,
            new float[] {
                1.12f, 0f, 0f, 0f,
                0f, 1.03f, 0f, 0f,
                0f, 0f, 0.86f, 0f,
                0f, 0f, 0f, 1f
            },
            new float[] {0.04f, 0.01f, -0.02f, 0f}),

    COOL(
            R.string.filter_preset_cool,
            new float[] {
                0.88f, 0f, 0f, 0f,
                0f, 1.02f, 0f, 0f,
                0f, 0f, 1.15f, 0f,
                0f, 0f, 0f, 1f
            },
            new float[] {-0.02f, 0.01f, 0.05f, 0f}),

    VIVID(
            R.string.filter_preset_vivid,
            // Boost saturation (+35%) and contrast around mid-gray.
            new float[] {
                1.25f, -0.08f, -0.08f, 0f,
                -0.18f, 1.25f, -0.18f, 0f,
                -0.07f, -0.07f, 1.25f, 0f,
                0f, 0f, 0f, 1f
            },
            new float[] {-0.02f, -0.02f, -0.02f, 0f}),

    BW(
            R.string.filter_preset_bw,
            // BT.709 luminance weights broadcast equally to R, G, B channels.
            new float[] {
                0.2126f, 0.2126f, 0.2126f, 0f,
                0.7152f, 0.7152f, 0.7152f, 0f,
                0.0722f, 0.0722f, 0.0722f, 0f,
                0f, 0f, 0f, 1f
            },
            new float[] {0f, 0f, 0f, 0f}),

    VINTAGE(
            R.string.filter_preset_vintage,
            // Soft sepia-matte curve with gently lifted shadows.
            new float[] {
                0.35f, 0.30f, 0.24f, 0f,
                0.62f, 0.56f, 0.44f, 0f,
                0.17f, 0.14f, 0.11f, 0f,
                0f, 0f, 0f, 1f
            },
            new float[] {0.06f, 0.04f, 0.02f, 0f});

    /** Fragment shader sampling CameraX OES external surface with live color LUT matrix. */
    public static final String FRAGMENT_SHADER_OES =
            "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "uniform samplerExternalOES sTexture;\n"
                    + "uniform mat4 uColorMatrix;\n"
                    + "uniform vec4 uColorOffset;\n"
                    + "void main() {\n"
                    + "    vec4 src = texture2D(sTexture, vTexCoord);\n"
                    + "    vec4 graded = clamp(uColorMatrix * src + uColorOffset, 0.0, 1.0);\n"
                    + "    gl_FragColor = vec4(graded.rgb, src.a);\n"
                    + "}\n";

    @StringRes private final int labelRes;
    private final float[] colorMatrix4x4;
    private final float[] colorOffset4;

    FilterPreset(@StringRes int labelRes, float[] colorMatrix4x4, float[] colorOffset4) {
        this.labelRes = labelRes;
        this.colorMatrix4x4 = colorMatrix4x4;
        this.colorOffset4 = colorOffset4;
    }

    @StringRes
    public int getLabelRes() {
        return labelRes;
    }

    @NonNull
    public float[] colorMatrix4x4() {
        return Arrays.copyOf(colorMatrix4x4, colorMatrix4x4.length);
    }

    @NonNull
    public float[] colorOffset4() {
        return Arrays.copyOf(colorOffset4, colorOffset4.length);
    }
}
