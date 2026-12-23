package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.graphics.Canvas;
import android.graphics.Paint;
import org.junit.Test;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;

/** Verifies rounded pill bounds, horizontal breathing room and clean text-only mode. */
public final class RoundedMentionSpanTest {

    @Test
    public void pillSpanAddsHorizontalBreathingRoomAndDrawsRoundedBackground() {
        Paint paint = measuringPaint();
        Canvas canvas = mock(Canvas.class);
        RoundedMentionSpan span = new RoundedMentionSpan(
                0xFF75436D, 0xFFFFFFFF, 8f, 10f, 2f, true);

        assertEquals(81, span.getSize(paint, "@An nhé", 0, 3, null));

        try (MockedConstruction<Paint> paints = mockConstruction(Paint.class)) {
            span.draw(canvas, "@An nhé", 0, 3, 5f, 0, 50, 70, paint);
            assertEquals(1, paints.constructed().size());
            Paint fill = paints.constructed().get(0);
            verify(fill).setColor(0xFF75436D);
            verify(canvas).drawRoundRect(eq(5f), eq(18f), eq(85f), eq(60f),
                    eq(8f), eq(8f), eq(fill));
            verify(canvas).drawText(org.mockito.ArgumentMatchers.<CharSequence>eq("@An nhé"),
                    eq(0), eq(3), eq(15f), eq(50f), eq(paint));
        }

        InOrder order = inOrder(paint);
        order.verify(paint).setColor(0xFFFFFFFF);
        order.verify(paint).setColor(0xFF112233);
    }

    @Test
    public void textOnlySpanDrawsColoredBoldTextWithoutBackgroundPillOrExtraWidth() {
        Paint paint = measuringPaint();
        Canvas canvas = mock(Canvas.class);
        RoundedMentionSpan span = new RoundedMentionSpan(
                0, 0xFF75436D, 8f, 10f, 2f, false);

        assertEquals(61, span.getSize(paint, "@An nhé", 0, 3, null));

        try (MockedConstruction<Paint> paints = mockConstruction(Paint.class)) {
            span.draw(canvas, "@An nhé", 0, 3, 5f, 0, 50, 70, paint);
            assertTrue("no fill paint is allocated for text-only mentions",
                    paints.constructed().isEmpty());
            verify(canvas, never()).drawRoundRect(
                    anyFloat(), anyFloat(), anyFloat(), anyFloat(),
                    anyFloat(), anyFloat(), any(Paint.class));
            verify(canvas).drawText(org.mockito.ArgumentMatchers.<CharSequence>eq("@An nhé"),
                    eq(0), eq(3), eq(5f), eq(50f), eq(paint));
        }

        InOrder order = inOrder(paint);
        order.verify(paint).setColor(0xFF75436D);
        order.verify(paint).setColor(0xFF112233);
    }

    private static Paint measuringPaint() {
        Paint paint = mock(Paint.class);
        when(paint.measureText(any(CharSequence.class), anyInt(), anyInt())).thenReturn(60f);
        when(paint.ascent()).thenReturn(-30f);
        when(paint.descent()).thenReturn(8f);
        when(paint.getColor()).thenReturn(0xFF112233);
        when(paint.isFakeBoldText()).thenReturn(false);
        return paint;
    }
}
