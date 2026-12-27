package com.rs.frameengine;

import java.util.Arrays;

import net.minecraft.client.Minecraft;

/**
 * Measures frames reaching Minecraft's HUD render callback.
 * Generated and presented-output counters remain unavailable until a real
 * frame-generation backend is connected.
 */
public final class FrameTelemetry {
    private static final int SAMPLE_CAPACITY = 120;
    private static final long[] FRAME_TIMES_NANOS = new long[SAMPLE_CAPACITY];

    private static long lastFrameNanos;
    private static long windowStartNanos = System.nanoTime();
    private static int framesInWindow;
    private static int sampleIndex;
    private static int sampleCount;
    private static int realFps;
    private static int onePercentLowFps;
    private static double averageFrameTimeMs;

    private FrameTelemetry() {}

    public static void onHudFrame() {
        long now = System.nanoTime();
        if (lastFrameNanos != 0L) {
            long frameTime = now - lastFrameNanos;
            if (frameTime > 0L) {
                FRAME_TIMES_NANOS[sampleIndex] = frameTime;
                sampleIndex = (sampleIndex + 1) % SAMPLE_CAPACITY;
                sampleCount = Math.min(sampleCount + 1, SAMPLE_CAPACITY);
            }
        }
        lastFrameNanos = now;
        framesInWindow++;

        long elapsed = now - windowStartNanos;
        if (elapsed >= 1_000_000_000L) {
            realFps = Math.round(framesInWindow * 1_000_000_000.0f / elapsed);
            updateFrameTimeStatistics();
            framesInWindow = 0;
            windowStartNanos = now;
        }
    }

    private static void updateFrameTimeStatistics() {
        if (sampleCount == 0) return;

        long[] sorted = new long[sampleCount];
        long total = 0L;
        for (int i = 0; i < sampleCount; i++) {
            long value = FRAME_TIMES_NANOS[i];
            sorted[i] = value;
            total += value;
        }
        Arrays.sort(sorted);

        averageFrameTimeMs = total / (double) sampleCount / 1_000_000.0;
        int slowCount = Math.max(1, (int) Math.ceil(sampleCount * 0.01));
        long slowFrameTimeTotal = 0L;
        for (int i = sampleCount - slowCount; i < sampleCount; i++) {
            slowFrameTimeTotal += sorted[i];
        }
        onePercentLowFps = slowFrameTimeTotal > 0L
                ? (int) Math.round(slowCount * 1_000_000_000.0 / slowFrameTimeTotal)
                : 0;
    }

    public static int getRealFps() {
        return realFps;
    }

    public static double getAverageFrameTimeMs() {
        return averageFrameTimeMs;
    }

    public static int getOnePercentLowFps() {
        return onePercentLowFps;
    }

    public static boolean isInWorld() {
        return Minecraft.getInstance().level != null;
    }
}
