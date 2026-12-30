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
 * The controller keeps two completed RGBA8 frames on the GPU and schedules
 * intermediate output slots according to the selected output factor. The
 * mobile shaders use a small five-point local correspondence search; this is
 * only a motion hint, not full optical flow or object-aware reprojection.
 * No pixels are read back to the CPU.
 */
public final class FrameGenerationController {
    private static final int UNIFORM_BYTES = 32;
    private static final long MAX_FRAME_BYTES = 12L * 1024L * 1024L;
    private static final long MAX_HISTORY_BYTES = 24L * 1024L * 1024L;
    private static final long MAX_PAIR_AGE_NS = 250_000_000L;
    // Let the local shader correspondence pass handle small motion; reject only
    // source pairs whose world/camera displacement exceeds its small search window.
    private static final double MAX_PLAYER_TRANSLATION_BLOCKS = 4.0;
    private static final float MAX_CAMERA_ROTATION_DEGREES = 45.0f;

    private static GpuDevice ownerDevice;
    private static Object worldIdentity;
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
    private static int generatedTotal;
    private static double fractionalSlotCarry;
    private static long lastRealCaptureNs;
    private static float lastCameraYaw;
    private static float lastCameraPitch;
    private static boolean cameraPoseInitialized;
    private static double lastPlayerX;
    private static double lastPlayerY;
    private static double lastPlayerZ;
    private static boolean playerPositionInitialized;
    private static double cameraMotionDegreesPerFrame;
    private static long lastRealFrameIntervalNanos;
    private static long generatedFrames;
    private static long realFrames;
    private static long failedPasses;
    private static long skippedSlots;
    private static long playerMotionRejections;
    private static long cameraMotionRejections;
    private static boolean pipelineTried;
    private static boolean pipelineReady;
    private static boolean helioPipelineReady;
    private static boolean adrenoPipelineReady;
    private static boolean broken;
    private static boolean cleanupPending;
    private static boolean lastRenderGenerated;
    private static String status = "ожидание двух реальных кадров";

    private FrameGenerationController() {}

    /** Called at GameRenderer.renderLevel HEAD. True means a generated image was drawn and vanilla rendering can be skipped. */
    public static boolean onRenderHead(Minecraft client) {
        performDeferredCleanup();
        lastRenderGenerated = false;
        if (!EngineConfig.isFrameGenerationEnabled()) {
            generatedRemaining = 0;
            return false;
        }
        if (!validGameplayContext(client)) {
            worldIdentity = null;
            resetHistory();
            status = "ожидание игрового мира";
            return false;
        }
        if (worldIdentity != client.level) {
            worldIdentity = client.level;
            resetHistory();
            status = "новый мир • накопление двух кадров";
            return false;
        }
        if (broken || generatedRemaining <= 0 || olderTarget < 0 || newerTarget < 0) return false;
        if (lastRealCaptureNs == 0L || System.nanoTime() - lastRealCaptureNs > MAX_PAIR_AGE_NS) {
            resetHistory();
            status = "GPU-пара устарела • ожидание свежих кадров";
            return false;
        }

        // The local shader search can compensate small image-space shifts. Keep
        // rejecting only larger global movement, where a four-direction search
        // cannot establish reliable correspondence. Never carry discarded slots
        // into the next source pair.
        if (playerMovedSinceRealFrame(client, MAX_PLAYER_TRANSLATION_BLOCKS)) {
            playerMotionRejections++;
            skippedSlots += generatedRemaining;
            generatedRemaining = 0;
            generatedIndex = 0;
            fractionalSlotCarry = 0.0;
            status = "реальный кадр • сильное перемещение игрока";
            return false;
        }

        if (cameraMovedSinceRealFrame(client, MAX_CAMERA_ROTATION_DEGREES)) {
            cameraMotionRejections++;
            skippedSlots += generatedRemaining;
            generatedRemaining = 0;
            generatedIndex = 0;
            fractionalSlotCarry = 0.0;
            status = "реальный кадр • быстрый поворот камеры";
            return false;
        }

        float alpha = (generatedIndex + 1.0f) / (generatedTotal + 1.0f);
        long cpuSubmitStartedAt = System.nanoTime();
        boolean neuralPresented = RifeFramePipeline.presentGeneratedSlot(client, generatedIndex);
        boolean framePresented = neuralPresented || presentGenerated(client, alpha);
        FrameGenerationProfiler.recordCpuSubmission(System.nanoTime() - cpuSubmitStartedAt, framePresented);
        if (!framePresented) {
            failedPasses++;
            resetHistory();
            return false;
        }

        lastRenderGenerated = true;
        generatedIndex++;
        generatedRemaining--;
        generatedFrames++;
        String factor = "x" + EngineConfig.getOutputFactor();
        status = neuralPresented
                ? "RIFE neural interpolation " + factor + " • synthetic " + generatedFrames
                : RifeFramePipeline.isActive()
                        ? "GPU interpolation " + factor + " • RIFE fallback • synthetic " + generatedFrames
                        : "GPU interpolation " + factor + " • non-AI • synthetic " + generatedFrames;
        return true;
    }

    /** Called at GameRenderer.renderLevel RETURN, after a real world frame has completed. */
    public static void onRealFrameCompleted(Minecraft client) {
        performDeferredCleanup();
        if (!EngineConfig.isFrameGenerationEnabled() || !validGameplayContext(client) || broken) {
            if (!validGameplayContext(client)) worldIdentity = null;
            resetHistory();
            return;
        }

        try {
            RenderTarget target = client.getMainRenderTarget();
            GpuTexture source = target == null ? null : target.getColorTexture();
            if (source == null || source.isClosed() || source.getFormat() != TextureFormat.RGBA8
                    || (source.usage() & GpuTexture.USAGE_COPY_SRC) == 0) {
                resetHistory();
                status = "основная цель не поддерживает RGBA8/COPY_SRC";
                return;
            }

            int w = source.getWidth(0);
            int h = source.getHeight(0);
            if (w <= 0 || h <= 0) {
                resetHistory();
                status = "некорректный размер GPU-кадра";
                return;
            }
            long bytes = Math.multiplyExact(Math.multiplyExact((long) w, (long) h), 4L);
            long historyBytes = Math.multiplyExact(bytes, 2L);
            if (bytes > MAX_FRAME_BYTES || historyBytes > MAX_HISTORY_BYTES) {
                resetHistory();
                status = "GPU history превышает лимит 24 MiB (две RGBA8-текстуры)";
                return;
            }

            GpuDevice device = RenderSystem.getDevice();
            if (!ensureResources(device, w, h)) return;

            int destination = lastRealTarget == 0 ? 1 : 0;
            TextureTarget destinationTarget = destination == 0 ? frameA : frameB;
            CommandEncoder encoder = device.createCommandEncoder();
            encoder.copyTextureToTexture(source, destinationTarget.getColorTexture(),
                    0, 0, 0, 0, 0, w, h);

            if (lastRealTarget >= 0) {
                olderTarget = lastRealTarget;
                newerTarget = destination;
                double requestedSlots = Math.max(0.0, EngineConfig.getOutputFactor() - 1.0) + fractionalSlotCarry;
                generatedTotal = (int) Math.floor(requestedSlots + 1.0e-9);
                fractionalSlotCarry = requestedSlots - generatedTotal;
                generatedRemaining = generatedTotal;
                generatedIndex = 0;

                // Validate the interval BETWEEN the two captured source frames.
                // Checking only live movement after the newest capture is too late:
                // the older/newer pair may already contain player/camera motion.
                boolean playerTranslated = playerMovedSinceRealFrame(client, MAX_PLAYER_TRANSLATION_BLOCKS);
                boolean cameraRotated = cameraMovedSinceRealFrame(client, MAX_CAMERA_ROTATION_DEGREES);
                if (playerTranslated || cameraRotated) {
                    if (playerTranslated) playerMotionRejections++;
                    if (cameraRotated) cameraMotionRejections++;
                    skippedSlots += generatedRemaining;
                    generatedRemaining = 0;
                    generatedIndex = 0;
                    fractionalSlotCarry = 0.0;
                    status = playerTranslated
                            ? "пара отклонена • игрок перемещался между кадрами"
                            : "пара отклонена • камера поворачивалась между кадрами";
                } else {
                    status = "GPU-пара готова • слотов: " + generatedTotal;
                }
            } else {
                generatedRemaining = 0;
                generatedTotal = 0;
                status = "первый GPU-кадр сохранён";
            }
            lastRealTarget = destination;
            long completedAt = System.nanoTime();
            if (lastRealCaptureNs > 0L) {
                lastRealFrameIntervalNanos = Math.max(0L, completedAt - lastRealCaptureNs);
            }
            lastRealCaptureNs = completedAt;
            updateCameraMotion(client);
            updatePlayerPosition(client);
            realFrames++;
        } catch (RuntimeException | OutOfMemoryError exception) {
            broken = true;
            failedPasses++;
            resetHistory();
            EngineConfig.setFrameGenerationEnabled(false);
            cleanupPending = true;
            status = exception instanceof OutOfMemoryError
                    ? "недостаточно памяти GPU/Java • генерация отключена"
                    : "ошибка GPU capture • генерация отключена";
            RSFrameEngineClient.LOGGER.error("RS Frame Engine GPU frame capture failed; generation disabled", exception);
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
            skippedSlots += generatedRemaining;
            // Best-effort close through each object's own handle. A lost context may reject
            // destruction; in that case discard stale references and rebuild on the new device.
            TextureTarget oldA = frameA;
            TextureTarget oldB = frameB;
            GpuBuffer oldConfig = frameConfig;
            GpuSampler oldSampler = linearSampler;
            frameA = null;
            frameB = null;
            frameConfig = null;
            linearSampler = null;
            width = 0;
            height = 0;
            resetHistory();
            releaseGpuResources(oldA, oldB, oldConfig, oldSampler);
            ownerDevice = device;
            pipelineTried = false;
            pipelineReady = false;
            helioPipelineReady = false;
            adrenoPipelineReady = false;
        }

        if (frameA == null || frameB == null || width != newWidth || height != newHeight) {
            // Allocate a complete replacement pair before publishing either target.
            // If the second allocation fails, the first temporary target is released
            // and the controller never exposes a half-sized/mismatched history pair.
            TextureTarget replacementA = null;
            TextureTarget replacementB = null;
            try {
                replacementA = new TextureTarget("RS Frame Engine history A", newWidth, newHeight, false);
                replacementB = new TextureTarget("RS Frame Engine history B", newWidth, newHeight, false);
            } catch (RuntimeException | OutOfMemoryError allocationFailure) {
                releaseGpuResources(replacementA, replacementB, null, null);
                throw allocationFailure;
            }

            TextureTarget previousA = frameA;
            TextureTarget previousB = frameB;
            frameA = replacementA;
            frameB = replacementB;
            width = newWidth;
            height = newHeight;
            resetHistory();
            releaseGpuResources(previousA, previousB, null, null);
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
                helioPipelineReady = device.precompilePipeline(
                        FrameGenerationPipelines.HELIO_MALI_INTERPOLATION).isValid();
            } catch (RuntimeException exception) {
                helioPipelineReady = false;
                RSFrameEngineClient.LOGGER.warn("RS Frame Engine Mali shader compilation failed", exception);
            }
            try {
                adrenoPipelineReady = device.precompilePipeline(
                        FrameGenerationPipelines.ADRENO_INTERPOLATION).isValid();
            } catch (RuntimeException exception) {
                adrenoPipelineReady = false;
                RSFrameEngineClient.LOGGER.warn("RS Frame Engine Adreno shader compilation failed", exception);
            }
            pipelineReady = helioPipelineReady || adrenoPipelineReady;
        }
        if (!pipelineReady || FrameGenerationPipelines.forCurrentProfile(
                helioPipelineReady, adrenoPipelineReady) == null) {
            status = "выбранный GPU shader не скомпилирован";
            return false;
        }
        return true;
    }

    private static boolean presentGenerated(Minecraft client, float alpha) {
        try {
            RenderTarget output = client.getMainRenderTarget();
            GpuTexture outputTexture = output == null ? null : output.getColorTexture();
            GpuTextureView outputView = output == null ? null : output.getColorTextureView();
            if (outputTexture == null || outputView == null || outputTexture.isClosed()
                    || outputTexture.getFormat() != TextureFormat.RGBA8) {
                status = "основная GPU texture недоступна";
                return false;
            }

            GpuDevice device = RenderSystem.getDevice();
            if (!ensureResources(device, outputTexture.getWidth(0), outputTexture.getHeight(0))) return false;
            if (olderTarget < 0 || newerTarget < 0) return false;

            TextureTarget older = olderTarget == 0 ? frameA : frameB;
            TextureTarget newer = newerTarget == 0 ? frameA : frameB;
            if (older == null || newer == null
                    || older.getColorTextureView() == null || newer.getColorTextureView() == null) {
                status = "GPU history view недоступен";
                return false;
            }

            try (MemoryStack stack = MemoryStack.stackPush()) {
                float strength = EngineConfig.isFrameSmoothingEnabled()
                        ? EngineConfig.getSmoothingStrength() / 100.0f : 0.0f;
                float profileBias = switch (EngineConfig.getRenderProfile()) {
                    case HELIO_MALI -> -0.035f;
                    case ADRENO -> 0.035f;
                    case AUTO -> switch (RendererProbe.getGpuFamily()) {
                        case "HELIO_MALI" -> -0.035f;
                        case "SNAPDRAGON_ADRENO" -> 0.035f;
                        default -> 0.0f;
                    };
                };
                float motionThreshold = Math.max(0.04f, Math.min(0.45f,
                        0.12f + strength * 0.18f + profileBias));
                var data = Std140Builder.onStack(stack, UNIFORM_BYTES)
                        .putVec4(width, height, alpha, 0.0f)
                        .putVec4(motionThreshold, strength, profileBias,
                                (float) EngineConfig.getSmoothingFactor())
                        .get();
                GpuTimerQueryRing.beginGeneratedPass();
                try {
                    CommandEncoder encoder = device.createCommandEncoder();
                    encoder.writeToBuffer(frameConfig.slice(), data);
                    try (RenderPass pass = encoder.createRenderPass(
                            () -> "RS Frame Engine generated frame", outputView, OptionalInt.empty())) {
                        var selectedPipeline = FrameGenerationPipelines.forCurrentProfile(
                                helioPipelineReady, adrenoPipelineReady);
                        if (selectedPipeline == null) {
                            status = "нет совместимого скомпилированного GPU shader";
                            return false;
                        }
                        pass.setPipeline(selectedPipeline);
                        pass.bindTexture("FramePrevious", older.getColorTextureView(), linearSampler);
                        pass.bindTexture("FrameCurrent", newer.getColorTextureView(), linearSampler);
                        pass.setUniform("FrameConfig", frameConfig);
                        pass.draw(0, 3);
                    }
                } finally {
                    GpuTimerQueryRing.endGeneratedPass();
                }
            }
            return true;
        } catch (RuntimeException | OutOfMemoryError exception) {
            broken = true;
            EngineConfig.setFrameGenerationEnabled(false);
            cleanupPending = true;
            RSFrameEngineClient.LOGGER.error("RS Frame Engine GPU interpolation pass failed; generation disabled", exception);
            status = exception instanceof OutOfMemoryError
                    ? "недостаточно памяти • GPU generation отключена"
                    : "ошибка GPU interpolation • генерация отключена";
            return false;
        }
    }

    /** Consumed from GameRenderer.render RETURN to keep CPU readback limited to real world frames. */
    public static boolean consumeGeneratedFrameFlag() {
        boolean generated = lastRenderGenerated;
        lastRenderGenerated = false;
        return generated;
    }

    public static void toggle() {
        boolean enabled = !EngineConfig.isFrameGenerationEnabled();
        EngineConfig.setFrameGenerationEnabled(enabled);
        broken = false;
        pipelineTried = false;
        pipelineReady = false;
        helioPipelineReady = false;
        adrenoPipelineReady = false;
        resetHistory();
        if (!enabled) {
            cleanupPending = true;
            performDeferredCleanup();
        }
        status = enabled ? "включено • накопление двух кадров" : "выключено";
    }

    /**
     * Releases resources only from a later render callback, never from a GPU/OOM
     * failure catch block. Each resource is detached before destruction so a
     * failed cleanup cannot leave the controller believing it is still usable.
     */
    private static void performDeferredCleanup() {
        if (!cleanupPending) return;
        cleanupPending = false;

        TextureTarget oldA = frameA;
        TextureTarget oldB = frameB;
        GpuBuffer oldConfig = frameConfig;
        GpuSampler oldSampler = linearSampler;
        frameA = null;
        frameB = null;
        frameConfig = null;
        linearSampler = null;
        width = 0;
        height = 0;
        ownerDevice = null;
        resetHistory();
        releaseGpuResources(oldA, oldB, oldConfig, oldSampler);
    }

    private static void releaseGpuResources(
            TextureTarget oldA, TextureTarget oldB, GpuBuffer oldConfig, GpuSampler oldSampler) {
        if (oldA != null) {
            try {
                oldA.destroyBuffers();
            } catch (RuntimeException exception) {
                RSFrameEngineClient.LOGGER.warn("Could not release RS Frame Engine history target A", exception);
            }
        }
        if (oldB != null) {
            try {
                oldB.destroyBuffers();
            } catch (RuntimeException exception) {
                RSFrameEngineClient.LOGGER.warn("Could not release RS Frame Engine history target B", exception);
            }
        }
        if (oldConfig != null) {
            try {
                if (!oldConfig.isClosed()) oldConfig.close();
            } catch (RuntimeException exception) {
                RSFrameEngineClient.LOGGER.warn("Could not release RS Frame Engine uniform buffer", exception);
            }
        }
        if (oldSampler != null) {
            try {
                oldSampler.close();
            } catch (RuntimeException exception) {
                RSFrameEngineClient.LOGGER.warn("Could not release RS Frame Engine sampler", exception);
            }
        }
    }

    private static void resetHistory() {
        skippedSlots += generatedRemaining;
        lastRealTarget = -1;
        olderTarget = -1;
        newerTarget = -1;
        generatedRemaining = 0;
        generatedIndex = 0;
        generatedTotal = 0;
        lastRealCaptureNs = 0L;
        lastRealFrameIntervalNanos = 0L;
        cameraPoseInitialized = false;
        playerPositionInitialized = false;
        cameraMotionDegreesPerFrame = 0.0;
    }

    private static void updateCameraMotion(Minecraft client) {
        if (client == null || client.player == null) {
            cameraPoseInitialized = false;
            cameraMotionDegreesPerFrame = 0.0;
            return;
        }
        float yaw = client.player.getYRot();
        float pitch = client.player.getXRot();
        if (cameraPoseInitialized) {
            float yawDelta = Math.abs(yaw - lastCameraYaw) % 360.0f;
            yawDelta = Math.min(yawDelta, 360.0f - yawDelta);
            float pitchDelta = Math.abs(pitch - lastCameraPitch);
            cameraMotionDegreesPerFrame = Math.hypot(yawDelta, pitchDelta);
        } else {
            cameraMotionDegreesPerFrame = 0.0;
            cameraPoseInitialized = true;
        }
        lastCameraYaw = yaw;
        lastCameraPitch = pitch;
    }

    private static boolean cameraMovedSinceRealFrame(Minecraft client, float thresholdDegrees) {
        if (client == null || client.player == null || !cameraPoseInitialized) return false;
        float yaw = client.player.getYRot();
        float pitch = client.player.getXRot();
        float yawDelta = Math.abs(yaw - lastCameraYaw) % 360.0f;
        yawDelta = Math.min(yawDelta, 360.0f - yawDelta);
        float pitchDelta = Math.abs(pitch - lastCameraPitch);
        return Math.hypot(yawDelta, pitchDelta) >= thresholdDegrees;
    }

    private static void updatePlayerPosition(Minecraft client) {
        if (client == null || client.player == null) {
            playerPositionInitialized = false;
            return;
        }
        lastPlayerX = client.player.getX();
        lastPlayerY = client.player.getY();
        lastPlayerZ = client.player.getZ();
        playerPositionInitialized = true;
    }

    private static boolean playerMovedSinceRealFrame(Minecraft client, double thresholdBlocks) {
        if (client == null || client.player == null || !playerPositionInitialized) return false;
        double dx = client.player.getX() - lastPlayerX;
        double dy = client.player.getY() - lastPlayerY;
        double dz = client.player.getZ() - lastPlayerZ;
        return dx * dx + dy * dy + dz * dz >= thresholdBlocks * thresholdBlocks;
    }

    public static double getCameraMotionDegreesPerFrame() {
        return cameraMotionDegreesPerFrame;
    }

    public static boolean isEnabled() { return EngineConfig.isFrameGenerationEnabled(); }
    public static long getGeneratedFrames() { return generatedFrames; }
    public static long getLastRealFrameIntervalNanos() { return lastRealFrameIntervalNanos; }
    public static long getRealFrames() { return realFrames; }
    public static long getFailedPasses() { return failedPasses; }
    public static long getSkippedSlots() { return skippedSlots; }
    public static long getPlayerMotionRejections() { return playerMotionRejections; }
    public static long getCameraMotionRejections() { return cameraMotionRejections; }
    /** Estimated bytes held by the two active RGBA8 history targets. */
    public static long getHistoryBytes() {
        if (frameA == null || frameB == null || width <= 0 || height <= 0) return 0L;
        try {
            return Math.multiplyExact(Math.multiplyExact((long) width, (long) height), 8L);
        } catch (ArithmeticException overflow) {
            return 0L;
        }
    }
    public static String getStatus() {
        return status + " • отказы: движение " + playerMotionRejections
                + " / поворот " + cameraMotionRejections;
    }
    public static double getOutputFactor() { return EngineConfig.getOutputFactor(); }
}
