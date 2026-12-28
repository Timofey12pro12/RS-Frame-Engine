package com.rs.frameengine;

import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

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
    private static ByteBuffer generatedFirst;
    private static ByteBuffer generatedSecond;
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
    public static boolean start(Path modelDirectory, String verifiedModelSha256) {
        if (modelDirectory == null || verifiedModelSha256 == null
                || verifiedModelSha256.isBlank() || !FrameCaptureReadback.hasFramePair()) {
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
            opened = RifeNeuralSession.open(modelDirectory, sha256, width, height);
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
        if (client == null || client.noRender || client.level == null || client.player == null) return;
        synchronized (LOCK) {
            if (session == null || generatedFirst == null || generatedSecond == null) return;

            if (FrameCaptureReadback.getWidth() != sourceWidth
                    || FrameCaptureReadback.getHeight() != sourceHeight) {
                session.close();
                session = null;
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
                lastPublishedSequence = readySequence;
                published++;
                status = "two neural frames ready for GPU presentation";
            } else if (session.getFailed() > 0L && !session.isBusy()) {
                status = session.getStatus();
            }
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
            oldSession = session;
            session = null;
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

    public static boolean isActive() {
        synchronized (LOCK) { return session != null || (setupThread != null && setupThread.isAlive()); }
    }
    public static long getSubmitted() { synchronized (LOCK) { return submitted; } }
    public static long getRejected() { synchronized (LOCK) { return rejected; } }
    public static long getPublished() { synchronized (LOCK) { return published; } }
    public static long getLastPublishedSequence() { synchronized (LOCK) { return lastPublishedSequence; } }
    public static String getStatus() { synchronized (LOCK) { return status; } }
}
