package com.rs.frameengine;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import net.minecraft.client.Minecraft;

import java.nio.ByteBuffer;

/**
 * Opt-in asynchronous readback of Minecraft's completed RGBA8 world-pass target.
 *
 * Uses Minecraft's CommandEncoder.copyTextureToBuffer path. Minecraft inserts
 * and polls its own GPU fence before this class maps a completed buffer. No
 * synchronous glReadPixels call or manual framebuffer binding is performed here.
 *
 * Captured images are source frames only; this class does not synthesize or
 * present generated frames.
 */
public final class FrameCaptureReadback {
    private static final int SLOT_COUNT = 3;
    private static final long MAX_FRAME_BYTES = 12L * 1024L * 1024L;
    // Three GPU readback buffers plus two reusable CPU frames.
    private static final long MAX_TOTAL_BUFFER_BYTES = 48L * 1024L * 1024L;
    private static final long BASE_CAPTURE_INTERVAL_NANOS = 66_666_667L; // 15 FPS ceiling

    private static final Slot[] SLOTS = { new Slot(), new Slot(), new Slot() };

    private static GpuDevice ownerDevice;
    private static int width;
    private static int height;
    private static long frameBytes;
    private static long resourceGeneration;
    private static long lastSubmissionNanos;
    private static long submittedFrames;
    private static long completedFrames;
    private static long droppedFrames;
    private static long failedFrames;
    private static long mapCopyTotalNanos;
    private static long mapCopyMaxNanos;
    private static long mapCopySamples;
    private static final long[] recentMapCopyNanos = new long[8];
    private static int recentMapCopyIndex;
    private static int recentMapCopyCount;
    private static long recentMapCopyTotalNanos;
    private static String failureStatus = "";

    private static ByteBuffer[] cpuFrames;
    private static int latestFrameIndex = -1;
    private static int previousFrameIndex = -1;
    private static int nextCpuFrameIndex;
    private static final long[] cpuFrameSequences = new long[2];
    private static final long[] cpuFrameTimestampsNanos = new long[2];
    private static long latestCompletedSequence;

    private FrameCaptureReadback() {}

    /** Called at renderLevel RETURN, before GameRenderer composes HUD and GUI layers. */
    public static void captureCompletedWorldFrame(Minecraft client) {
        if (!EngineConfig.isFrameCaptureEnabled() || client == null || client.noRender
                || client.level == null || client.player == null || client.screen != null) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastSubmissionNanos < getAdaptiveCaptureIntervalNanos()) return;

        try {
            RenderTarget target = client.getMainRenderTarget();
            GpuTexture texture = target == null ? null : target.getColorTexture();
            if (texture == null || texture.isClosed()) {
                droppedFrames++;
                failureStatus = "основная текстура недоступна";
                return;
            }
            if (texture.getFormat() != TextureFormat.RGBA8
                    || (texture.usage() & GpuTexture.USAGE_COPY_SRC) == 0) {
                droppedFrames++;
                failureStatus = "цель не RGBA8/COPY_SRC";
                return;
            }

            int targetWidth = texture.getWidth(0);
            int targetHeight = texture.getHeight(0);
            long requiredBytes = Math.multiplyExact(
                    Math.multiplyExact((long) targetWidth, (long) targetHeight), 4L);
            long totalBufferBytes = Math.multiplyExact(requiredBytes, SLOT_COUNT + 2L);
            if (targetWidth <= 0 || targetHeight <= 0 || requiredBytes > MAX_FRAME_BYTES
                    || totalBufferBytes > MAX_TOTAL_BUFFER_BYTES) {
                droppedFrames++;
                failureStatus = "превышен лимит кадра 12 MiB или общей памяти 48 MiB";
                return;
            }

            GpuDevice device = RenderSystem.getDevice();
            if (!ensureResources(device, targetWidth, targetHeight, requiredBytes)) {
                droppedFrames++;
                return;
            }

            int slotIndex = findFreeSlot();
            if (slotIndex < 0) {
                droppedFrames++;
                failureStatus = "GPU ring занят; кадр пропущен";
                return;
            }

            Slot slot = SLOTS[slotIndex];
            slot.pending = true;
            slot.generation = resourceGeneration;
            slot.sequence = ++submittedFrames;
            slot.submittedAtNanos = now;
            lastSubmissionNanos = now;
            failureStatus = "";

            final long callbackGeneration = resourceGeneration;
            try {
                device.createCommandEncoder().copyTextureToBuffer(
                        texture,
                        slot.buffer,
                        0L,
                        () -> completeSlot(slotIndex, callbackGeneration),
                        0
                );
            } catch (RuntimeException exception) {
                // The encoder may reject the request before queuing its fence.
                // If a callback was queued before a later validation error, its
                // generation/state guard makes that callback a harmless no-op.
                slot.pending = false;
                throw exception;
            }
        } catch (RuntimeException exception) {
            failedFrames++;
            failureStatus = "ошибка GPU readback";
            RSFrameEngineClient.LOGGER.warn("RS Frame Engine asynchronous texture readback failed", exception);
            EngineConfig.setFrameCaptureEnabled(false);
        }
    }

    private static boolean ensureResources(GpuDevice device, int newWidth, int newHeight, long newFrameBytes) {
        if (ownerDevice != null && ownerDevice != device) {
            if (hasPendingSlots()) {
                failureStatus = "смена GPU device; ожидаются старые fence";
                return false;
            }
            // A replaced device owns the old GL context. Do not delete its buffers
            // through the new context; dropping the Java references is safer.
            clearResourceReferences();
        }

        if (ownerDevice == device && width == newWidth && height == newHeight
                && cpuFrames != null && allBuffersAllocated()) {
            return true;
        }
        if (hasPendingSlots()) {
            failureStatus = "смена разрешения; ждём завершения readback";
            return false;
        }

        releaseBuffersOnCurrentDevice(device);
        resourceGeneration++;
        ownerDevice = device;
        width = newWidth;
        height = newHeight;
        frameBytes = newFrameBytes;

        GpuBuffer[] created = new GpuBuffer[SLOT_COUNT];
        try {
            for (int i = 0; i < SLOT_COUNT; i++) {
                final int slotNumber = i;
                created[i] = device.createBuffer(
                        () -> "RS Frame Engine readback slot " + slotNumber,
                        GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST,
                        frameBytes
                );
            }
            cpuFrames = new ByteBuffer[] {
                    ByteBuffer.allocateDirect((int) frameBytes),
                    ByteBuffer.allocateDirect((int) frameBytes)
            };
            for (int i = 0; i < SLOT_COUNT; i++) {
                SLOTS[i].buffer = created[i];
                SLOTS[i].pending = false;
                SLOTS[i].generation = resourceGeneration;
                SLOTS[i].sequence = 0L;
                SLOTS[i].submittedAtNanos = 0L;
            }
            latestFrameIndex = -1;
            previousFrameIndex = -1;
            nextCpuFrameIndex = 0;
            failureStatus = "";
            return true;
        } catch (RuntimeException | OutOfMemoryError exception) {
            for (GpuBuffer buffer : created) {
                if (buffer != null) {
                    try { buffer.close(); }
                    catch (RuntimeException ignored) {}
                }
            }
            clearResourceReferences();
            failedFrames++;
            failureStatus = exception instanceof OutOfMemoryError
                    ? "недостаточно памяти для readback"
                    : "не удалось выделить readback buffers";
            RSFrameEngineClient.LOGGER.warn("Could not allocate RS Frame Engine readback buffers", exception);
            EngineConfig.setFrameCaptureEnabled(false);
            return false;
        }
    }

    private static void completeSlot(int slotIndex, long callbackGeneration) {
        Slot slot = SLOTS[slotIndex];
        if (!slot.pending || slot.generation != callbackGeneration
                || callbackGeneration != resourceGeneration || slot.buffer == null) {
            return;
        }
        if (RenderSystem.tryGetDevice() != ownerDevice) {
            slot.pending = false;
            droppedFrames++;
            failureStatus = "GPU device сменился до чтения";
            return;
        }

        if (slot.sequence <= latestCompletedSequence) {
            // A late callback must never move the published frame pair backwards.
            slot.pending = false;
            droppedFrames++;
            return;
        }

        long mapCopyStartedNanos = System.nanoTime();
        try (GpuBuffer.MappedView mapped = RenderSystem.getDevice()
                .createCommandEncoder().mapBuffer(slot.buffer, true, false)) {
            ByteBuffer source = mapped.data().duplicate();
            source.position(0);
            source.limit((int) frameBytes);

            ByteBuffer destination = cpuFrames[nextCpuFrameIndex];
            destination.clear();
            destination.put(source);
            destination.flip();
            long mapCopyElapsedNanos = Math.max(0L, System.nanoTime() - mapCopyStartedNanos);
            mapCopyTotalNanos += mapCopyElapsedNanos;
            mapCopyMaxNanos = Math.max(mapCopyMaxNanos, mapCopyElapsedNanos);
            mapCopySamples++;
            if (recentMapCopyCount == recentMapCopyNanos.length) {
                recentMapCopyTotalNanos -= recentMapCopyNanos[recentMapCopyIndex];
            } else {
                recentMapCopyCount++;
            }
            recentMapCopyNanos[recentMapCopyIndex] = mapCopyElapsedNanos;
            recentMapCopyTotalNanos += mapCopyElapsedNanos;
            recentMapCopyIndex = (recentMapCopyIndex + 1) % recentMapCopyNanos.length;

            previousFrameIndex = latestFrameIndex;
            latestFrameIndex = nextCpuFrameIndex;
            cpuFrameSequences[latestFrameIndex] = slot.sequence;
            cpuFrameTimestampsNanos[latestFrameIndex] = slot.submittedAtNanos;
            latestCompletedSequence = slot.sequence;
            nextCpuFrameIndex = 1 - nextCpuFrameIndex;
            completedFrames++;
            slot.pending = false;
        } catch (RuntimeException exception) {
            slot.pending = false;
            failedFrames++;
            failureStatus = "не удалось прочитать готовый GPU buffer";
            RSFrameEngineClient.LOGGER.warn("RS Frame Engine could not map a completed readback buffer", exception);
            EngineConfig.setFrameCaptureEnabled(false);
        }
    }

    /** Releases idle buffers after capture is disabled. Pending callbacks own their slots. */
    public static void tick(Minecraft client) {
        if (ownerDevice == null || !RenderSystem.isOnRenderThread()) return;

        GpuDevice current = RenderSystem.tryGetDevice();
        if (current != ownerDevice) {
            // The old GPU context may never deliver its queued callbacks. Invalidate
            // their generation and drop Java references without deleting old-context
            // resources through a different (or absent) device.
            clearResourceReferences();
            failureStatus = "GPU device/context сменился; старый readback сброшен";
            return;
        }

        boolean gameplayUnavailable = client == null || client.noRender
                || client.level == null || client.player == null;
        if ((EngineConfig.isFrameCaptureEnabled() && !gameplayUnavailable) || hasPendingSlots()) {
            return;
        }

        releaseBuffersOnCurrentDevice(current);
        ownerDevice = null;
    }

    private static void releaseBuffersOnCurrentDevice(GpuDevice device) {
        for (Slot slot : SLOTS) {
            if (slot.buffer != null) {
                try { slot.buffer.close(); }
                catch (RuntimeException exception) {
                    RSFrameEngineClient.LOGGER.debug("Could not release an idle readback buffer", exception);
                }
            }
            slot.buffer = null;
            slot.pending = false;
            slot.generation = 0L;
            slot.sequence = 0L;
            slot.submittedAtNanos = 0L;
        }
        clearCpuFrames();
        ownerDevice = device;
        width = 0;
        height = 0;
        frameBytes = 0L;
        latestFrameIndex = -1;
        previousFrameIndex = -1;
        nextCpuFrameIndex = 0;
        cpuFrameSequences[0] = 0L;
        cpuFrameSequences[1] = 0L;
        cpuFrameTimestampsNanos[0] = 0L;
        cpuFrameTimestampsNanos[1] = 0L;
        latestCompletedSequence = 0L;
        resourceGeneration++;
    }

    private static void clearResourceReferences() {
        for (Slot slot : SLOTS) {
            slot.buffer = null;
            slot.pending = false;
            slot.generation = 0L;
            slot.sequence = 0L;
            slot.submittedAtNanos = 0L;
        }
        clearCpuFrames();
        ownerDevice = null;
        width = 0;
        height = 0;
        frameBytes = 0L;
        latestFrameIndex = -1;
        previousFrameIndex = -1;
        nextCpuFrameIndex = 0;
        cpuFrameSequences[0] = 0L;
        cpuFrameSequences[1] = 0L;
        cpuFrameTimestampsNanos[0] = 0L;
        cpuFrameTimestampsNanos[1] = 0L;
        latestCompletedSequence = 0L;
        resourceGeneration++;
    }

    private static void clearCpuFrames() {
        cpuFrames = null;
    }

    private static boolean allBuffersAllocated() {
        for (Slot slot : SLOTS) if (slot.buffer == null) return false;
        return true;
    }

    private static boolean hasPendingSlots() {
        for (Slot slot : SLOTS) if (slot.pending) return true;
        return false;
    }

    private static int findFreeSlot() {
        for (int i = 0; i < SLOTS.length; i++) if (!SLOTS[i].pending) return i;
        return -1;
    }

    public static boolean hasFramePair() {
        return previousFrameIndex >= 0 && latestFrameIndex >= 0;
    }

    /** Read-only RGBA8 bytes, bottom row first as returned by OpenGL readback. */
    public static ByteBuffer getPreviousFrame() {
        if (previousFrameIndex < 0 || cpuFrames == null) return null;
        ByteBuffer view = cpuFrames[previousFrameIndex].asReadOnlyBuffer();
        view.position(0);
        return view;
    }

    /** Read-only RGBA8 bytes, bottom row first as returned by OpenGL readback. */
    public static ByteBuffer getLatestFrame() {
        if (latestFrameIndex < 0 || cpuFrames == null) return null;
        ByteBuffer view = cpuFrames[latestFrameIndex].asReadOnlyBuffer();
        view.position(0);
        return view;
    }

    /**
     * Copies the latest completed pair into caller-owned, preallocated buffers.
     * Call on the render thread; destination buffers must not alias each other.
     * No allocation is performed by this method.
     */
    public static boolean copyLatestPair(ByteBuffer previousDestination, ByteBuffer latestDestination) {
        if (!hasFramePair() || cpuFrames == null || previousDestination == null || latestDestination == null
                || previousDestination.isReadOnly() || latestDestination.isReadOnly()
                || previousDestination.capacity() < frameBytes || latestDestination.capacity() < frameBytes) {
            return false;
        }
        ByteBuffer previousSource = cpuFrames[previousFrameIndex];
        ByteBuffer latestSource = cpuFrames[latestFrameIndex];
        previousSource.position(0);
        latestSource.position(0);
        previousSource.limit((int) frameBytes);
        latestSource.limit((int) frameBytes);
        previousDestination.clear();
        latestDestination.clear();
        previousDestination.limit((int) frameBytes);
        latestDestination.limit((int) frameBytes);
        try {
            previousDestination.put(previousSource);
            latestDestination.put(latestSource);
        } finally {
            previousSource.position(0);
            latestSource.position(0);
        }
        return true;
    }

    public static long getPreviousFrameSequence() {
        return previousFrameIndex < 0 ? 0L : cpuFrameSequences[previousFrameIndex];
    }

    public static long getLatestFrameSequence() {
        return latestFrameIndex < 0 ? 0L : cpuFrameSequences[latestFrameIndex];
    }

    /** Age of the newest completed readback frame, in nanoseconds. */
    public static long getLatestFrameAgeNanos() {
        if (latestFrameIndex < 0) return Long.MAX_VALUE;
        return Math.max(0L, System.nanoTime() - cpuFrameTimestampsNanos[latestFrameIndex]);
    }

    public static double getFramePairIntervalMs() {
        if (!hasFramePair()) return 0.0;
        long interval = cpuFrameTimestampsNanos[latestFrameIndex]
                - cpuFrameTimestampsNanos[previousFrameIndex];
        return interval > 0L ? interval / 1_000_000.0 : 0.0;
    }

    public static double getRecentAverageMapCopyMs() {
        return recentMapCopyCount == 0 ? 0.0
                : recentMapCopyTotalNanos / (double) recentMapCopyCount / 1_000_000.0;
    }

    private static long getAdaptiveCaptureIntervalNanos() {
        double averageCopyMs = getRecentAverageMapCopyMs();
        if (averageCopyMs >= 8.0) return 200_000_000L; // 5 FPS under heavy CPU readback cost
        if (averageCopyMs >= 4.0) return 133_333_334L; // 7.5 FPS under moderate cost
        // Once LiteRT is ready, capture every completed world frame so the
        // neural pair cadence matches the real-frame cadence. Adaptive map-copy
        // backoff above still throttles capture if readback becomes expensive.
        return RifeFramePipeline.isInferenceReady() ? 0L : BASE_CAPTURE_INTERVAL_NANOS;
    }

    public static double getAdaptiveCaptureRateLimitFps() {
        double averageCopyMs = getRecentAverageMapCopyMs();
        if (averageCopyMs >= 8.0) return 5.0;
        if (averageCopyMs >= 4.0) return 7.5;
        return 15.0;
    }

    public static long getFrameBytes() { return frameBytes; }
    /** Total reserved capacity across three GPU slots and two CPU frame buffers. */
    public static long getAllocatedBufferBytes() {
        return ownerDevice == null || frameBytes <= 0L ? 0L : frameBytes * (SLOT_COUNT + 2L);
    }

    public static int getWidth() { return width; }
    public static int getHeight() { return height; }
    public static long getSubmittedFrames() { return submittedFrames; }
    public static long getCompletedFrames() { return completedFrames; }
    public static long getDroppedFrames() { return droppedFrames; }
    public static long getFailedFrames() { return failedFrames; }
    public static long getMapCopyTotalNanos() { return mapCopyTotalNanos; }
    public static long getMapCopySamples() { return mapCopySamples; }
    public static double getAverageMapCopyMs() {
        return mapCopySamples == 0L ? 0.0 : mapCopyTotalNanos / (double) mapCopySamples / 1_000_000.0;
    }
    public static double getMaxMapCopyMs() { return mapCopyMaxNanos / 1_000_000.0; }

    public static String getStatus() {
        if (!EngineConfig.isFrameCaptureEnabled()) {
            return failureStatus.isEmpty() ? "OFF" : "OFF • " + failureStatus;
        }
        if (!failureStatus.isEmpty()) return failureStatus;
        if (hasFramePair()) return "2 RGBA8 кадра готовы; генерация не подключена";
        if (latestFrameIndex >= 0) return "1 кадр получен; ждём второй";
        return "ожидание первого кадра";
    }

    private static final class Slot {
        private GpuBuffer buffer;
        private boolean pending;
        private long generation;
        private long sequence;
        private long submittedAtNanos;
    }
}
