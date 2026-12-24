package com.nexachat.feature.camera.model;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class FilterPresetTest {

    @Test
    public void everyPresetHasValidLabelMatrixAndOffset() {
        for (FilterPreset preset : FilterPreset.values()) {
            assertTrue(preset.getLabelRes() != 0);
            float[] matrix = preset.colorMatrix4x4();
            float[] offset = preset.colorOffset4();
            assertEquals(16, matrix.length);
            assertEquals(4, offset.length);
            for (float v : matrix) {
                assertFalse(Float.isNaN(v) || Float.isInfinite(v));
            }
            for (float v : offset) {
                assertFalse(Float.isNaN(v) || Float.isInfinite(v));
            }
        }
    }

    @Test
    public void originalPresetUsesIdentityMatrixAndZeroOffset() {
        assertArrayEquals(
                new float[] {
                    1f, 0f, 0f, 0f,
                    0f, 1f, 0f, 0f,
                    0f, 0f, 1f, 0f,
                    0f, 0f, 0f, 1f
                },
                FilterPreset.ORIGINAL.colorMatrix4x4(),
                1e-6f);
        assertArrayEquals(new float[] {0f, 0f, 0f, 0f}, FilterPreset.ORIGINAL.colorOffset4(), 1e-6f);
    }

    @Test
    public void fragmentShaderExposesColorUniformsAndOesExtension() {
        assertTrue(FilterPreset.FRAGMENT_SHADER_OES.contains("GL_OES_EGL_image_external"));
        assertTrue(FilterPreset.FRAGMENT_SHADER_OES.contains("uColorMatrix"));
        assertTrue(FilterPreset.FRAGMENT_SHADER_OES.contains("uColorOffset"));
    }
}
