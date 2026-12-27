package com.rs.frameengine;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;

/**
 * Read-only diagnostics for Minecraft's main composition target.
 *
 * This deliberately does not bind framebuffers, read pixels, allocate PBOs,
 * create fences, or claim that a presentation-ready frame is available.
 */
public final class FrameCaptureDiagnostics {
    private static RenderTarget observedTarget;
    private static int targetWidth;
    private static int targetHeight;
    private static long observedFrames;
    private static long targetGeneration;
    private static boolean targetObserved;

    private FrameCaptureDiagnostics() {}

    /** Called at GameRenderer.render return, after world + GUI composition. */
    public static void observeCompletedRender(Minecraft client) {
        if (client == null || client.noRender) {
            resetActiveTarget();
            return;
        }

        RenderTarget target = client.getMainRenderTarget();
        if (target == null || target.width <= 0 || target.height <= 0) {
            resetActiveTarget();
            return;
        }

        if (!targetObserved || observedTarget != target
                || targetWidth != target.width || targetHeight != target.height) {
            targetGeneration++;
        }

        observedTarget = target;
        targetWidth = target.width;
        targetHeight = target.height;
        targetObserved = true;
        observedFrames++;
    }

    /** Clears world-target observations when Minecraft is not rendering a world. */
    public static void refreshClientState(Minecraft client) {
        if (client == null || client.noRender || client.level == null) {
            resetActiveTarget();
        }
    }

    private static void resetActiveTarget() {
        observedTarget = null;
        targetWidth = 0;
        targetHeight = 0;
        targetObserved = false;
    }

    public static boolean hasObservedTarget() {
        return targetObserved;
    }

    public static int getTargetWidth() {
        return targetWidth;
    }

    public static int getTargetHeight() {
        return targetHeight;
    }

    public static long getObservedFrameCount() {
        return observedFrames;
    }

    /** Increments when the target object or its dimensions change. */
    public static long getTargetGeneration() {
        return targetGeneration;
    }

    /**
     * Informational OpenGL capability visibility only. Minecraft's GPU-device
     * copy API is backend-managed and does not require these GL flags; transfer
     * correctness and performance still need validation on the active renderer.
     */
    public static boolean hasBasicReadbackCapabilities() {
        return targetObserved;
    }

    public static String getStatus() {
        if (!targetObserved) return "основная цель Minecraft не наблюдается";
        if (!RendererProbe.isCaptured()) return "GL-контекст не проверен";
        return "GPU target наблюдается; copy API проверяется отдельно";
    }
}
