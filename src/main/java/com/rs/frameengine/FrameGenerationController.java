package com.rs.frameengine;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryStack;

import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * GPU-only mobile frame interpolation.
 *
 * The controller keeps two completed RGBA8 frames on the GPU and emits two
 * color-interpolated frames between real renders (3x output cadence). It does
 * not read pixels back to the CPU and does not claim motion-compensated quality.
 * This deliberately mirrors PureScale's low-cost MobileGL color path.
 */
public final class FrameGenerationController {
    // Keep the original low-cost cadence: two generated frames per three output frames.
    private static final int OUTPUT_FACTOR = 3;
    private static final int GENERATED_PER_PAIR = OUTPUT_FACTOR - 1;
    private static final int UNIFORM_BYTES = 32;
    private static final long MAX_FRAME_BYTES = 16L * 1024L * 1024L;

    private static GpuDevice ownerDevice;
    private static TextureTarget frameA;
    private static TextureTarget frameB;
    private static GpuBuffer frameConfig;
    private static GpuSampler linearSampler;
    private static int width;
    private static int height;
    private static int lastRealTarget = -1;
    private static int olderTarget = -1;
    private static int newerTarget = -1;
    private static int generatedRemaining;
    private static int generatedIndex;
    private static long generatedFrames;
    private static long realFrames;
    private static long skippedGeneratedSlots;
    private static long lastRealFrameCompletedNanos;
    private static long lastRealFrameIntervalNanos;
    private static boolean pipelineTried;
    private static boolean pipelineReady;
    private static boolean broken;
    private static boolean generatedFrameFlag;
    private static String status = "ожидание двух реальных кадров";

    private FrameGenerationController() {}

    /** Called at GameRenderer HEAD. True means a generated image was drawn and vanilla rendering can be skipped. */
    public static boolean onRenderHead(Minecraft client) {
        if (!EngineConfig.isFrameGenerationEnabled()) {
            generatedRemaining = 0;
            return false;
        }
        if (!validGameplayContext(client)) {
            resetHistory();
            status = "ожидание игрового мира";
            return false;
        }
        if (broken || generatedRemaining <= 0 || olderTarget < 0 || newerTarget < 0) return false;

        float alpha = (generatedIndex + 1.0f) / OUTPUT_FACTOR;
        if (!presentGenerated(client, alpha)) {
            skippedGeneratedSlots += generatedRemaining;
            generatedRemaining = 0;
            return false;
        }

        generatedIndex++;
        generatedRemaining--;
        generatedFrames++;
        generatedFrameFlag = true;
        status = "GPU interpolation x3 • synthetic " + generatedFrames + " • не motion-compensated";
        return true;
    }

    /** Called at GameRenderer RETURN, after a real game frame has completed. */
    public static void onRealFrameCompleted(Minecraft client) {
        if (!EngineConfig.isFrameGenerationEnabled() || !validGameplayContext(client) || broken) {
            resetHistory();
            return;
        }

        try {
            RenderTarget target = client.getMainRenderTarget();
            GpuTexture source = target == null ? null : target.getColorTexture();
            if (source == null || source.isClosed() || source.getFormat() != TextureFormat.RGBA8
                    || (source.usage() & GpuTexture.USAGE_COPY_SRC) == 0) {
                status = "основная цель не поддерживает RGBA8/COPY_SRC";
                generatedRemaining = 0;
                return;
            }

            int w = source.getWidth(0);
            int h = source.getHeight(0);
            long bytes = Math.multiplyExact(Math.multiplyExact((long) w, (long) h), 4L);
            if (w <= 0 || h <= 0 || bytes > MAX_FRAME_BYTES) {
                status = "размер кадра превышает безопасный лимит 16 MiB";
                generatedRemaining = 0;
                return;
            }

            GpuDevice device = RenderSystem.getDevice();
            if (!ensureResources(device, w, h)) return;

            int destination = lastRealTarget == 0 ? 1 : 0;
            TextureTarget destinationTarget = destination == 0 ? frameA : frameB;
            CommandEncoder encoder = device.createCommandEncoder();
            encoder.copyTextureToTexture(source, destinationTarget.getColorTexture(),
                    0, 0, 0, 0, 0, w, h);

            long completedAtNanos = System.nanoTime();
            if (lastRealFrameCompletedNanos > 0L) {
                lastRealFrameIntervalNanos = Math.max(0L, completedAtNanos - lastRealFrameCompletedNanos);
            }
            lastRealFrameCompletedNanos = completedAtNanos;

            // A newer real frame supersedes any generated slots that were not presented.
            skippedGeneratedSlots += generatedRemaining;
            generatedRemaining = 0;

            if (lastRealTarget >= 0) {
                olderTarget = lastRealTarget;
                newerTarget = destination;
                generatedRemaining = GENERATED_PER_PAIR;
                generatedIndex = 0;
            } else {
                generatedRemaining = 0;
                status = "первый GPU-кадр сохранён";
            }
            lastRealTarget = destination;
            realFrames++;
        } catch (RuntimeException exception) {
            broken = true;
            generatedRemaining = 0;
            status = "GPU frame generation error; disabled until F6 retry";
            RSFrameEngineClient.LOGGER.error("RS Frame Engine GPU frame capture failed", exception);
        }
    }

    private static boolean validGameplayContext(Minecraft client) {
        return client != null && !client.noRender && client.level != null
                && client.player != null && client.screen == null;
    }

    private static boolean ensureResources(GpuDevice device, int newWidth, int newHeight) {
        if (device == null) {
            status = "GPU device недоступен";
            return false;
        }

        if (ownerDevice != device) {
            // The old GPU context may already be gone. Do not destroy its objects through the new device.
            ownerDevice = device;
            frameA = null;
            frameB = null;
            frameConfig = null;
            linearSampler = null;
            width = 0;
            height = 0;
            lastRealTarget = olderTarget = newerTarget = -1;
            generatedRemaining = 0;
            pipelineTried = false;
            pipelineReady = false;
        }

        if (frameA == null || frameB == null) {
            frameA = new TextureTarget("RS Frame Engine history A", newWidth, newHeight, false);
            frameB = new TextureTarget("RS Frame Engine history B", newWidth, newHeight, false);
            width = newWidth;
            height = newHeight;
            resetHistory();
        } else if (width != newWidth || height != newHeight) {
            frameA.resize(newWidth, newHeight);
            frameB.resize(newWidth, newHeight);
            width = newWidth;
            height = newHeight;
            resetHistory();
        }

        if (frameConfig == null || frameConfig.isClosed()) {
            frameConfig = device.createBuffer(
                    () -> "RS Frame Engine interpolation config",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                    UNIFORM_BYTES
            );
        }
        if (linearSampler == null) {
            linearSampler = device.createSampler(
                    AddressMode.CLAMP_TO_EDGE,
                    AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR,
                    FilterMode.LINEAR,
                    1,
                    OptionalDouble.empty()
            );
        }
        if (!pipelineTried) {
            pipelineTried = true;
            try {
                pipelineReady = device.precompilePipeline(FrameGenerationPipelines.MOBILE_INTERPOLATION).isValid();
            } catch (RuntimeException exception) {
                pipelineReady = false;
                RSFrameEngineClient.LOGGER.warn("RS Frame Engine interpolation pipeline compilation failed", exception);
            }
        }
        if (!pipelineReady) {
            status = "GPU interpolation shader не скомпилирован";
            return false;
        }
        return true;
    }

    private static boolean presentGenerated(Minecraft client, float alpha) {
        try {
            RenderTarget output = client.getMainRenderTarget();
            GpuTextureView outputView = output == null ? null : output.getColorTextureView();
            TextureTarget older = olderTarget == 0 ? frameA : frameB;
            TextureTarget newer = newerTarget == 0 ? frameA : frameB;
            if (outputView == null || older == null || newer == null
                    || older.getColorTextureView() == null || newer.getColorTextureView() == null) {
                status = "GPU target view недоступен";
                return false;
            }

            GpuDevice device = RenderSystem.getDevice();
            if (!ensureResources(device, width, height)) return false;

            try (MemoryStack stack = MemoryStack.stackPush()) {
                var data = Std140Builder.onStack(stack, UNIFORM_BYTES)
                        .putVec4(width, height, alpha, 0.0f)
                        .putVec4(0.0f, 0.0f, 0.0f, 0.0f)
                        .get();
                CommandEncoder encoder = device.createCommandEncoder();
                encoder.writeToBuffer(frameConfig.slice(), data);
                try (RenderPass pass = encoder.createRenderPass(
                        () -> "RS Frame Engine generated frame", outputView, OptionalInt.empty())) {
                    pass.setPipeline(FrameGenerationPipelines.MOBILE_INTERPOLATION);
                    pass.bindTexture("FramePrevious", older.getColorTextureView(), linearSampler);
                    pass.bindTexture("FrameCurrent", newer.getColorTextureView(), linearSampler);
                    pass.setUniform("FrameConfig", frameConfig);
                    pass.draw(0, 3);
                }
            }
            return true;
        } catch (RuntimeException exception) {
            broken = true;
            RSFrameEngineClient.LOGGER.error("RS Frame Engine GPU interpolation pass failed", exception);
            status = "GPU interpolation error; disabled until F6 retry";
            return false;
        }
    }

    public static void toggle() {
        boolean enabled = !EngineConfig.isFrameGenerationEnabled();
        EngineConfig.setFrameGenerationEnabled(enabled);
        broken = false;
        pipelineTried = false;
        pipelineReady = false;
        resetHistory();
        status = enabled ? "включено • накопление двух кадров" : "выключено";
    }

    private static void resetHistory() {
        lastRealTarget = -1;
        olderTarget = -1;
        newerTarget = -1;
        generatedRemaining = 0;
        generatedIndex = 0;
        lastRealFrameCompletedNanos = 0L;
        lastRealFrameIntervalNanos = 0L;
    }

    public static boolean isEnabled() { return EngineConfig.isFrameGenerationEnabled(); }
    public static long getGeneratedFrames() { return generatedFrames; }
    public static long getRealFrames() { return realFrames; }
    public static String getStatus() { return status; }
    public static int getOutputFactor() { return OUTPUT_FACTOR; }

    // Compatibility telemetry retained for the settings screen and benchmark.
    public static long getSkippedSlots() { return skippedGeneratedSlots; }
    public static long getFailedPasses() { return broken ? 1L : 0L; }
    public static double getCameraMotionDegreesPerFrame() { return 0.0; }
    public static long getLastRealFrameIntervalNanos() { return lastRealFrameIntervalNanos; }
    public static boolean consumeGeneratedFrameFlag() {
        boolean generated = generatedFrameFlag;
        generatedFrameFlag = false;
        return generated;
    }
}
