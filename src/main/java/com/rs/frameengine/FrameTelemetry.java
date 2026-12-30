package com.rs.frameengine;

import java.util.Arrays;

import net.minecraft.client.Minecraft;

/**
 * Measures completed GameRenderer render-loop callbacks after world and GUI
 * composition. The count can include generated renderLevel slots, but it is
 * not a physical display-present counter and does not prove a buffer swap.
 */
public final class FrameTelemetry {
    private static final int SAMPLE_CAPACITY = 120;
    private static final long HITCH_THRESHOLD_NANOS = 50_000_000L;
    // Longer gaps usually mean app suspension, world pause, or a debugger stop—not a rendered frame.
    private static final long MAX_TRACKED_FRAME_INTERVAL_NANOS = 1_000_000_000L;
    private static final long[] FRAME_TIMES_NANOS = new long[SAMPLE_CAPACITY];

    private static long lastFrameNanos;
    private static long windowStartNanos;
    private static boolean worldStateInitialized;
    private static boolean lastInWorld;
    private static int framesInWindow;
    private static int realFramesInWindow;
    private static int generatedFramesInWindow;
    private static int realFps;
    private static int generatedFps;
    private static int sampleIndex;
    private static int sampleCount;
    private static int completedRenderFps;
    private static int onePercentLowFps;
    private static int hitchCount;
    private static double averageFrameTimeMs;
    private static double frameTimeJitterMs;

    private FrameTelemetry() {}

    /** Counts completed outer render callbacks, separating original and synthetic world slots. */
    public static void onCompletedRenderFrame(boolean generatedFrame) {
        long now = System.nanoTime();
        boolean inWorld = isInWorld();
        if (!worldStateInitialized || inWorld != lastInWorld) {
            worldStateInitialized = true;
            lastInWorld = inWorld;
            resetWindow(now);
            return;
        }
        if (!inWorld) {
            windowStartNanos = now;
            lastFrameNanos = now;
            return;
        }
        if (windowStartNanos == 0L) {
            resetWindow(now);
            return;
        }
        if (lastFrameNanos != 0L) {
            long frameTime = now - lastFrameNanos;
            if (frameTime > MAX_TRACKED_FRAME_INTERVAL_NANOS) {
                // Do not let background suspension or a debugger pause poison FPS and benchmark samples.
                resetWindow(now);
                return;
            }
            if (frameTime > 0L) {
                FRAME_TIMES_NANOS[sampleIndex] = frameTime;
                BenchmarkRecorder.recordFrame(frameTime);
                sampleIndex = (sampleIndex + 1) % SAMPLE_CAPACITY;
                sampleCount = Math.min(sampleCount + 1, SAMPLE_CAPACITY);
                framesInWindow++;
                if (generatedFrame) generatedFramesInWindow++;
                else realFramesInWindow++;
            }
        }
        lastFrameNanos = now;

        long elapsed = now - windowStartNanos;
        if (elapsed >= 1_000_000_000L) {
            double seconds = elapsed / 1_000_000_000.0;
            completedRenderFps = (int) Math.round(framesInWindow / seconds);
            realFps = (int) Math.round(realFramesInWindow / seconds);
            generatedFps = (int) Math.round(generatedFramesInWindow / seconds);
            updateFrameTimeStatistics();
            framesInWindow = 0;
            realFramesInWindow = 0;
            generatedFramesInWindow = 0;
            windowStartNanos = now;
        }
    }

    private static void resetWindow(long now) {
        lastFrameNanos = now;
        windowStartNanos = now;
        framesInWindow = 0;
        realFramesInWindow = 0;
        generatedFramesInWindow = 0;
        realFps = 0;
        generatedFps = 0;
        sampleIndex = 0;
        sampleCount = 0;
        completedRenderFps = 0;
        onePercentLowFps = 0;
        hitchCount = 0;
        averageFrameTimeMs = 0.0;
        frameTimeJitterMs = 0.0;
        Arrays.fill(FRAME_TIMES_NANOS, 0L);
    }

    private static void updateFrameTimeStatistics() {
        if (sampleCount == 0) return;

        long[] sorted = new long[sampleCount];
        long total = 0L;
        int hitches = 0;
        for (int i = 0; i < sampleCount; i++) {
            long value = FRAME_TIMES_NANOS[i];
            sorted[i] = value;
            total += value;
            if (value >= HITCH_THRESHOLD_NANOS) hitches++;
        }
        Arrays.sort(sorted);

        double meanNanos = total / (double) sampleCount;
        double squaredDeviationTotal = 0.0;
        for (int i = 0; i < sampleCount; i++) {
            double difference = FRAME_TIMES_NANOS[i] - meanNanos;
            squaredDeviationTotal += difference * difference;
        }

        averageFrameTimeMs = meanNanos / 1_000_000.0;
        frameTimeJitterMs = Math.sqrt(squaredDeviationTotal / sampleCount) / 1_000_000.0;
        hitchCount = hitches;

        int slowCount = Math.max(1, (int) Math.ceil(sampleCount * 0.01));
        long slowFrameTimeTotal = 0L;
        for (int i = sampleCount - slowCount; i < sampleCount; i++) {
            slowFrameTimeTotal += sorted[i];
        }
        onePercentLowFps = slowFrameTimeTotal > 0L
                ? (int) Math.round(slowCount * 1_000_000_000.0 / slowFrameTimeTotal)
                : 0;
    }

    /** Approximate completed GameRenderer render-pass rate, not display-present FPS. */
    public static int getCompletedRenderFps() {
        return completedRenderFps;
    }

    /** Original Minecraft world-frame rate, excluding generated interpolation slots. */
    public static int getRealFps() { return realFps; }

    /** Successfully presented synthetic render slots per second, not AI inference output. */
    public static int getGeneratedFps() { return generatedFps; }

    /** Combined completed GameRenderer callback rate (real + synthetic). */
    public static int getTotalFps() { return completedRenderFps; }

    public static double getAverageFrameTimeMs() {
        return averageFrameTimeMs;
    }

    public static int getOnePercentLowFps() {
        return onePercentLowFps;
    }

    /** Standard deviation of recent frame intervals; lower is more consistent. */
    public static double getFrameTimeJitterMs() {
        return frameTimeJitterMs;
    }

    /** Number of recent frame intervals at or above 50 ms in the 120-sample window. */
    public static int getHitchCount() {
        return hitchCount;
    }

    public static boolean isInWorld() {
        return Minecraft.getInstance().level != null;
    }
}
