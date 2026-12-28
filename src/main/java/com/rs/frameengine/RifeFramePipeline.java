package com.rs.frameengine;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.TextureFormat;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import org.lwjgl.system.MemoryStack;

/**
 * Render-thread bridge between completed Minecraft world readbacks and the
 * asynchronous RIFE session.
 *
 * Session creation/model verification runs on a dedicated setup thread.
 * Per-tick work is bounded to copying the newest pair into preallocated
 * buffers and polling an already-published neural result. There is no queue
 * and no render-thread wait for model loading or inference.
 *
 * This bridge is deliberately opt-in: a caller must provide a model directory
 * and the independently verified SHA-256 of the exact TFLite artifact.
 */
public final class RifeFramePipeline {
    private static final Object LOCK = new Object();
    private static final long[] OUTPUT_SEQUENCE = new long[1];

    private static RifeNeuralSession session;
    private static Thread setupThread;
    private static Path pendingModelDirectory;
    private static ByteBuffer generatedFirst;
    private static ByteBuffer generatedSecond;
    private static GpuDevice textureOwnerDevice;
    private static GpuTexture generatedTextureFirst;
    private static GpuTexture generatedTextureSecond;
    private static GpuTextureView generatedTextureFirstView;
    private static GpuTextureView generatedTextureSecondView;
    private static GpuBuffer presentationConfig;
    private static GpuSampler presentationSampler;
    private static boolean presentationPipelineTried;
    private static boolean presentationPipelineReady;
    private static boolean gpuCleanupPending;
    private static int sourceWidth;
    private static int sourceHeight;
    private static long lifecycleGeneration;
    private static long lastSubmittedSequence;
    private static long lastRejectedSequence;
    private static long lastPublishedSequence;
    private static long submitted;
    private static long rejected;
    private static long published;
    private static String status = "OFF";

    private RifeFramePipeline() {}

    /**
     * Starts session setup off-thread. Call after GPU readback has allocated
     * its source buffers and produced a complete frame pair.
     *
     * @return false when capture is not ready, setup is already active, or
     *         dimensions/workspace are invalid.
     */
    public static boolean requestStart(Path modelDirectory) {
        if (modelDirectory == null) return false;
        synchronized (LOCK) {
            if (session != null || (setupThread != null && setupThread.isAlive())) return false;
            pendingModelDirectory = modelDirectory;
            status = "waiting for two captured frames; RIFE model will be verified";
        }
        return true;
    }

    /** Starts with a publisher-provided checksum manifest when expected SHA is null. */
    public static boolean start(Path modelDirectory, String verifiedModelSha256) {
        if (modelDirectory == null
                || (verifiedModelSha256 != null && verifiedModelSha256.isBlank())
                || !FrameCaptureReadback.hasFramePair()) {
            return false;
        }

        final int width = FrameCaptureReadback.getWidth();
        final int height = FrameCaptureReadback.getHeight();
        try {
            NeuralFrameWorker.validateSourceDimensions(width, height);
        } catch (IllegalArgumentException invalidDimensions) {
            synchronized (LOCK) {
                status = "invalid source dimensions: " + invalidDimensions.getMessage();
            }
            return false;
        }

        final long generation;
        synchronized (LOCK) {
            if (session != null || (setupThread != null && setupThread.isAlive())) return false;
            try {
                // Readback owns the source pair; only small model-output slots are duplicated here.
                generatedFirst = ByteBuffer.allocateDirect(RifeFrameCodec.BYTES_PER_RGBA_FRAME);
                generatedSecond = ByteBuffer.allocateDirect(RifeFrameCodec.BYTES_PER_RGBA_FRAME);
            } catch (RuntimeException | OutOfMemoryError allocationFailure) {
                clearBuffersLocked();
                status = "not enough memory for RIFE bridge buffers";
                return false;
            }
            sourceWidth = width;
            sourceHeight = height;
            lastSubmittedSequence = 0L;
            lastRejectedSequence = 0L;
            lastPublishedSequence = 0L;
            status = "opening model and LiteRT on background thread";
            generation = ++lifecycleGeneration;
            setupThread = new Thread(() -> openSession(
                    generation, modelDirectory, verifiedModelSha256, width, height),
                    "RS-RIFE-Session-Setup");
            setupThread.setDaemon(true);
            setupThread.start();
        }
        return true;
    }

    private static void openSession(long generation, Path modelDirectory, String sha256,
                                    int width, int height) {
        RifeNeuralSession opened = null;
        try {
            opened = sha256 == null
                    ? RifeNeuralSession.openLatest(modelDirectory, width, height)
                    : RifeNeuralSession.open(modelDirectory, sha256, width, height);
            synchronized (LOCK) {
                if (generation != lifecycleGeneration) {
                    opened.close();
                    if (Thread.currentThread() == setupThread) setupThread = null;
                    return;
                }
                session = opened;
                setupThread = null;
                status = "session created; waiting for LiteRT worker";
            }
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError failure) {
            if (opened != null) opened.close();
            synchronized (LOCK) {
                if (Thread.currentThread() == setupThread) setupThread = null;
                if (generation == lifecycleGeneration) {
                    status = "session setup failed: " + failure.getClass().getSimpleName();
                    clearBuffersLocked();
                }
            }
        }
    }

    /**
     * Called from the client tick. Never waits for inference and never allocates
     * frame-sized buffers after start().
     */
    public static void tick(Minecraft client) {
        if (!RenderSystem.isOnRenderThread()) return;
        synchronized (LOCK) {
            if (gpuCleanupPending) releaseGpuTexturesOnCurrentDevice();
            if (client == null || client.noRender || client.level == null || client.player == null) return;
            if (pendingModelDirectory != null && session == null
                    && (setupThread == null || !setupThread.isAlive())
                    && FrameCaptureReadback.hasFramePair()) {
                Path requestedDirectory = pendingModelDirectory;
                pendingModelDirectory = null;
                start(requestedDirectory, null);
            }
            if (session == null || generatedFirst == null || generatedSecond == null) return;

            if (FrameCaptureReadback.getWidth() != sourceWidth
                    || FrameCaptureReadback.getHeight() != sourceHeight) {
                session.close();
                session = null;
                gpuCleanupPending = true;
                clearBuffersLocked();
                lifecycleGeneration++;
                status = "capture dimensions changed; restart RIFE session";
                return;
            }

            if (!session.isReady()) {
                status = session.getStatus();
                return;
            }

            if (FrameCaptureReadback.hasFramePair()) {
                long sequence = FrameCaptureReadback.getLatestFrameSequence();
                if (sequence > lastSubmittedSequence) {
                    if (session.isBusy()) {
                        if (sequence > lastRejectedSequence) {
                            lastRejectedSequence = sequence;
                            rejected++;
                        }
                    } else {
                        // Read-only views wrap the two reusable readback buffers. The
                        // worker copies them into its own staging pair immediately.
                        ByteBuffer previous = FrameCaptureReadback.getPreviousFrame();
                        ByteBuffer latest = FrameCaptureReadback.getLatestFrame();
                        if (session.submit(previous, latest, sequence)) {
                            lastSubmittedSequence = sequence;
                            submitted++;
                            status = "RIFE inference running";
                        }
                    }
                }
            }

            long readySequence = session.getPublishedSequence();
            if (readySequence > lastPublishedSequence
                    && session.copyLatestPair(generatedFirst, generatedSecond, OUTPUT_SEQUENCE)
                    && OUTPUT_SEQUENCE[0] == readySequence) {
                if (uploadGeneratedPair()) {
                    lastPublishedSequence = readySequence;
                    published++;
                    status = "RIFE GPU textures ready";
                } else {
                    status = "RIFE output ready; GPU texture upload failed";
                }
            } else if (session.getFailed() > 0L && !session.isBusy()) {
                status = session.getStatus();
            }
        }
    }

    /**
     * Uploads the newly decoded pair into two reusable RGBA8 textures.
     * Must be called on Minecraft's render thread; the source buffers are
     * already published by the inference worker and no model work happens here.
     */
    private static boolean uploadGeneratedPair() {
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return false;

        if (textureOwnerDevice != device) {
            // A replaced GPU device owns the old resources; never close them
            // through a different context.
            textureOwnerDevice = null;
            generatedTextureFirst = null;
            generatedTextureSecond = null;
            generatedTextureFirstView = null;
            generatedTextureSecondView = null;
            presentationConfig = null;
            presentationSampler = null;
            presentationPipelineTried = false;
            presentationPipelineReady = false;
        }

        if (generatedTextureFirst == null || generatedTextureSecond == null
                || generatedTextureFirst.isClosed() || generatedTextureSecond.isClosed()) {
            GpuTexture first = null;
            GpuTexture second = null;
            try {
                int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING;
                first = device.createTexture("RS RIFE generated frame 1", usage,
                        TextureFormat.RGBA8, RifeFrameCodec.MODEL_WIDTH,
                        RifeFrameCodec.MODEL_HEIGHT, 1, 1);
                second = device.createTexture("RS RIFE generated frame 2", usage,
                        TextureFormat.RGBA8, RifeFrameCodec.MODEL_WIDTH,
                        RifeFrameCodec.MODEL_HEIGHT, 1, 1);
                GpuTextureView firstView = device.createTextureView(first);
                GpuTextureView secondView = device.createTextureView(second);
                generatedTextureFirst = first;
                generatedTextureSecond = second;
                generatedTextureFirstView = firstView;
                generatedTextureSecondView = secondView;
                textureOwnerDevice = device;
            } catch (RuntimeException | OutOfMemoryError failure) {
                if (first != null) {
                    try { first.close(); } catch (RuntimeException ignored) {}
                }
                if (second != null) {
                    try { second.close(); } catch (RuntimeException ignored) {}
                }
                generatedTextureFirst = null;
                generatedTextureSecond = null;
                generatedTextureFirstView = null;
                generatedTextureSecondView = null;
                presentationConfig = null;
                presentationSampler = null;
                presentationPipelineTried = false;
                presentationPipelineReady = false;
                textureOwnerDevice = null;
                return false;
            }
        }

        try {
            ByteBuffer firstPixels = generatedFirst.asReadOnlyBuffer();
            ByteBuffer secondPixels = generatedSecond.asReadOnlyBuffer();
            firstPixels.position(0);
            secondPixels.position(0);
            firstPixels.limit(RifeFrameCodec.BYTES_PER_RGBA_FRAME);
            secondPixels.limit(RifeFrameCodec.BYTES_PER_RGBA_FRAME);
            CommandEncoder encoder = device.createCommandEncoder();
            encoder.writeToTexture(generatedTextureFirst, firstPixels, NativeImage.Format.RGBA,
                    0, 0, 0, 0, RifeFrameCodec.MODEL_WIDTH, RifeFrameCodec.MODEL_HEIGHT);
            encoder.writeToTexture(generatedTextureSecond, secondPixels, NativeImage.Format.RGBA,
                    0, 0, 0, 0, RifeFrameCodec.MODEL_WIDTH, RifeFrameCodec.MODEL_HEIGHT);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static void releaseGpuTexturesOnCurrentDevice() {
        GpuDevice current = RenderSystem.tryGetDevice();
        if (current == textureOwnerDevice) {
            if (generatedTextureFirst != null) {
                try { generatedTextureFirst.close(); } catch (RuntimeException ignored) {}
            }
            if (generatedTextureSecond != null) {
                try { generatedTextureSecond.close(); } catch (RuntimeException ignored) {}
            }
        }
        generatedTextureFirst = null;
        generatedTextureSecond = null;
        generatedTextureFirstView = null;
        generatedTextureSecondView = null;
        if (current == textureOwnerDevice) {
            if (presentationConfig != null) {
                try { presentationConfig.close(); } catch (RuntimeException ignored) {}
            }
            if (presentationSampler != null) {
                try { presentationSampler.close(); } catch (RuntimeException ignored) {}
            }
        }
        presentationConfig = null;
        presentationSampler = null;
        presentationPipelineTried = false;
        presentationPipelineReady = false;
        textureOwnerDevice = null;
        gpuCleanupPending = false;
    }

    /**
     * Draws one already-generated RIFE slot into Minecraft's main render target.
     * Returns false when the result is stale/misaligned or the RIFE GPU path is
     * unavailable; the caller must then use its non-neural fallback.
     */
    public static boolean presentGeneratedSlot(Minecraft client, int slotIndex) {
        if (client == null || slotIndex < 0 || slotIndex > 1
                || !RenderSystem.isOnRenderThread()) return false;
        synchronized (LOCK) {
            if (generatedTextureFirstView == null || generatedTextureSecondView == null
                    || !isCurrentPairAligned()) return false;

            GpuDevice device = RenderSystem.tryGetDevice();
            if (device == null || device != textureOwnerDevice) return false;
            if (!presentationPipelineTried) {
                presentationPipelineTried = true;
                try {
                    presentationPipelineReady = device.precompilePipeline(
                            FrameGenerationPipelines.RIFE_PRESENTATION).isValid();
                } catch (RuntimeException failure) {
                    presentationPipelineReady = false;
                }
            }
            if (!presentationPipelineReady) return false;

            try {
                if (presentationConfig == null || presentationConfig.isClosed()) {
                    presentationConfig = device.createBuffer(
                            () -> "RS RIFE presentation config",
                            GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                            16L);
                }
                if (presentationSampler == null) {
                    presentationSampler = device.createSampler(
                            AddressMode.CLAMP_TO_EDGE,
                            AddressMode.CLAMP_TO_EDGE,
                            FilterMode.LINEAR,
                            FilterMode.LINEAR,
                            1,
                            OptionalDouble.empty());
                }

                var output = client.getMainRenderTarget();
                GpuTextureView outputView = output == null ? null : output.getColorTextureView();
                if (outputView == null) return false;

                float left = RifeFrameCodec.contentUvLeft(sourceWidth, sourceHeight);
                float top = RifeFrameCodec.contentUvTop(sourceWidth, sourceHeight);
                float right = RifeFrameCodec.contentUvRight(sourceWidth, sourceHeight);
                float bottom = RifeFrameCodec.contentUvBottom(sourceWidth, sourceHeight);

                try (MemoryStack stack = MemoryStack.stackPush()) {
                    var config = Std140Builder.onStack(stack, 16)
                            .putVec4(left, top, right, bottom)
                            .get();
                    CommandEncoder encoder = device.createCommandEncoder();
                    encoder.writeToBuffer(presentationConfig.slice(), config);
                    try (RenderPass pass = encoder.createRenderPass(
                            () -> "RS RIFE generated frame", outputView, OptionalInt.empty())) {
                        pass.setPipeline(FrameGenerationPipelines.RIFE_PRESENTATION);
                        pass.bindTexture("RifeFrame",
                                slotIndex == 0 ? generatedTextureFirstView : generatedTextureSecondView,
                                presentationSampler);
                        pass.setUniform("RifeFrameConfig", presentationConfig);
                        pass.draw(0, 3);
                    }
                }
                return true;
            } catch (RuntimeException | OutOfMemoryError failure) {
                status = "RIFE GPU presentation failed; using shader fallback";
                return false;
            }
        }
    }

    private static boolean isCurrentPairAligned() {
        long latestSequence = FrameCaptureReadback.getLatestFrameSequence();
        if (lastPublishedSequence == 0L
                || latestSequence < lastPublishedSequence
                || latestSequence - lastPublishedSequence > 1L) {
            return false;
        }
        long realInterval = FrameGenerationController.getLastRealFrameIntervalNanos();
        double captureIntervalMs = FrameCaptureReadback.getFramePairIntervalMs();
        if (realInterval <= 0L || captureIntervalMs <= 0.0) return false;
        long captureInterval = (long) (captureIntervalMs * 1_000_000.0);
        long tolerance = Math.max(8_000_000L, realInterval / 4L);
        if (Math.abs(captureInterval - realInterval) > tolerance) return false;
        return FrameCaptureReadback.getLatestFrameAgeNanos()
                <= Math.max(100_000_000L, realInterval * 2L);
    }

    public static GpuTextureView getFirstGpuOutputView() {
        synchronized (LOCK) { return generatedTextureFirstView; }
    }

    public static GpuTextureView getSecondGpuOutputView() {
        synchronized (LOCK) { return generatedTextureSecondView; }
    }

    public static float getOutputContentUvLeft() {
        synchronized (LOCK) {
            return sourceWidth <= 0 || sourceHeight <= 0 ? 0.0f
                    : RifeFrameCodec.contentUvLeft(sourceWidth, sourceHeight);
        }
    }

    public static float getOutputContentUvTop() {
        synchronized (LOCK) {
            return sourceWidth <= 0 || sourceHeight <= 0 ? 0.0f
                    : RifeFrameCodec.contentUvTop(sourceWidth, sourceHeight);
        }
    }

    public static float getOutputContentUvRight() {
        synchronized (LOCK) {
            return sourceWidth <= 0 || sourceHeight <= 0 ? 1.0f
                    : RifeFrameCodec.contentUvRight(sourceWidth, sourceHeight);
        }
    }

    public static float getOutputContentUvBottom() {
        synchronized (LOCK) {
            return sourceWidth <= 0 || sourceHeight <= 0 ? 1.0f
                    : RifeFrameCodec.contentUvBottom(sourceWidth, sourceHeight);
        }
    }

    /**
     * Copies the latest generated pair to caller-owned buffers without waiting.
     * Each destination must have room for one 512x256 RGBA8 frame.
     */
    public static boolean copyLatestGeneratedPair(ByteBuffer firstDestination,
                                                   ByteBuffer secondDestination,
                                                   long[] sourceSequenceOut) {
        synchronized (LOCK) {
            if (session == null || generatedFirst == null || generatedSecond == null
                    || lastPublishedSequence == 0L || firstDestination == null
                    || secondDestination == null || sourceSequenceOut == null
                    || sourceSequenceOut.length == 0 || firstDestination.isReadOnly()
                    || secondDestination.isReadOnly()
                    || firstDestination == secondDestination
                    || firstDestination.remaining() < RifeFrameCodec.BYTES_PER_RGBA_FRAME
                    || secondDestination.remaining() < RifeFrameCodec.BYTES_PER_RGBA_FRAME) {
                return false;
            }
            copyBuffer(generatedFirst, firstDestination);
            copyBuffer(generatedSecond, secondDestination);
            sourceSequenceOut[0] = lastPublishedSequence;
            return true;
        }
    }

    private static void copyBuffer(ByteBuffer source, ByteBuffer destination) {
        ByteBuffer view = source.asReadOnlyBuffer();
        view.position(0);
        view.limit(RifeFrameCodec.BYTES_PER_RGBA_FRAME);
        destination.clear();
        destination.limit(RifeFrameCodec.BYTES_PER_RGBA_FRAME);
        destination.put(view);
        destination.flip();
    }

    public static void stop() {
        RifeNeuralSession oldSession;
        synchronized (LOCK) {
            lifecycleGeneration++;
            pendingModelDirectory = null;
            oldSession = session;
            session = null;
            gpuCleanupPending = true;
            clearBuffersLocked();
            lastSubmittedSequence = 0L;
            lastRejectedSequence = 0L;
            lastPublishedSequence = 0L;
            status = "OFF";
        }
        if (oldSession != null) oldSession.close();
    }

    private static void clearBuffersLocked() {
        generatedFirst = null;
        generatedSecond = null;
        sourceWidth = 0;
        sourceHeight = 0;
    }

    public static boolean isRequested() {
        synchronized (LOCK) {
            return pendingModelDirectory != null || setupThread != null && setupThread.isAlive()
                    || session != null;
        }
    }

    public static boolean isActive() {
        synchronized (LOCK) {
            if (pendingModelDirectory != null || setupThread != null && setupThread.isAlive()) return true;
            return session != null && !session.getStatus().startsWith("runtime unavailable");
        }
    }

    public static boolean isInferenceReady() {
        synchronized (LOCK) {
            return session != null && session.isReady();
        }
    }
    public static long getSubmitted() { synchronized (LOCK) { return submitted; } }
    public static long getRejected() { synchronized (LOCK) { return rejected; } }
    public static long getPublished() { synchronized (LOCK) { return published; } }
    public static long getLastPublishedSequence() { synchronized (LOCK) { return lastPublishedSequence; } }
    public static String getStatus() { synchronized (LOCK) { return status; } }
    public static double getInferenceMs() {
        synchronized (LOCK) { return session == null ? 0.0 : session.getInferenceMs(); }
    }
    public static double getPreprocessMs() {
        synchronized (LOCK) { return session == null ? 0.0 : session.getPreprocessMs(); }
    }
    public static String getRuntimeName() {
        synchronized (LOCK) { return session == null ? "not loaded" : session.getRuntimeName(); }
    }
    public static String getAcceleratorName() {
        synchronized (LOCK) {
            return session == null ? "UNKNOWN" : session.getAccelerator().name();
        }
    }
}
