package com.rs.frameengine;

import net.minecraft.client.Minecraft;

/**
 * Measures frames rendered by the Minecraft client HUD pipeline.
 *
 * Generated and presented-output counters deliberately remain unavailable
 * until a real frame-generation backend is connected.
 */
public final class FrameTelemetry {
    private static long windowStartNanos = System.nanoTime();
    private static int framesInWindow;
    private static int realFps;

    private FrameTelemetry() {}

    public static void onHudFrame() {
        long now = System.nanoTime();
        framesInWindow++;

        long elapsed = now - windowStartNanos;
        if (elapsed >= 1_000_000_000L) {
            realFps = Math.round(framesInWindow * 1_000_000_000.0f / elapsed);
            framesInWindow = 0;
            windowStartNanos = now;
        }
    }

    public static int getRealFps() {
        return realFps;
    }

    public static boolean isInWorld() {
        return Minecraft.getInstance().level != null;
    }
}
