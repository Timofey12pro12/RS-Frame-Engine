package com.rs.frameengine.core;

import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe counters for future renderer integration.
 * These counters are not connected to Minecraft's renderer yet.
 */
public final class FrameTelemetry {
    private final LongAdder realFrames = new LongAdder();
    private final LongAdder generatedFrames = new LongAdder();
    private volatile long windowStartNanos = System.nanoTime();

    public void recordRealFrame() {
        realFrames.increment();
    }

    /** Call only after a generated frame has actually been submitted. */
    public void recordGeneratedFrameSubmitted() {
        generatedFrames.increment();
    }

    public Snapshot snapshotAndReset() {
        long now = System.nanoTime();
        long elapsed = Math.max(1L, now - windowStartNanos);
        long real = realFrames.sumThenReset();
        long generated = generatedFrames.sumThenReset();
        windowStartNanos = now;
        double seconds = elapsed / 1_000_000_000.0;

        return new Snapshot(real, generated, real / seconds,
                generated / seconds, (real + generated) / seconds);
    }

    public record Snapshot(long realFrameCount, long generatedFrameCount,
                           double realFps, double generatedFps,
                           double submittedOutputFps) {}
}
