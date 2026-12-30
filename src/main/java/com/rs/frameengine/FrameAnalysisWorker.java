package com.rs.frameengine;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Bounded, opt-in CPU analysis worker for completed GPU readback frame pairs.
 *
 * The render thread performs one bounded copy into worker-owned buffers and
 * never waits for analysis. There is deliberately no pending queue: if the
 * worker is busy, the new pair is dropped rather than increasing latency.
 *
 * This class does not load JNI, change Minecraft settings, or present frames.
 */
public final class FrameAnalysisWorker {
    private static final int DOWNSAMPLE_FACTOR = 2;
    private static final int MOTION_BLOCK_SIZE = 8;
    private static final int MOTION_SEARCH_RADIUS = 8;
    // Motion SAD is a per-pixel mean absolute luma error (0..255), not a sum.
    private static final int MAX_MOTION_SAD = 48;
    private static final int MAX_ANALYSIS_BYTES = 32 * 1024 * 1024;

    private static final Object LOCK = new Object();
    private static Thread workerThread;
    private static boolean enabled;
    private static boolean busy;
    private static boolean hasPendingFrame;
    private static ByteBuffer previousRgba;
    private static ByteBuffer latestRgba;
    private static ByteBuffer midpointRgba;
    private static ByteBuffer previousLuma;
    private static ByteBuffer latestLuma;
    private static ByteBuffer previousSmall;
    private static ByteBuffer latestSmall;
    private static ByteBuffer motionDx;
    private static ByteBuffer motionDy;
    private static ByteBuffer motionSad;
    private static ByteBuffer backwardDx;
    private static ByteBuffer backwardDy;
    private static ByteBuffer backwardSad;
    private static ByteBuffer motionValidMask;
    private static int width;
    private static int height;
    private static int rgbaStride;
    private static int lumaStride;
    private static int smallWidth;
    private static int smallHeight;
    private static int smallStride;
    private static int motionCount;
    private static long submitted;
    private static long completed;
    private static long dropped;
    private static long failed;
    private static long lastSequence;
    private static long lastDurationNanos;
    private static int lastSceneMean;
    private static int lastSceneChangedPermille;
    private static int lastValidBlocks;
    private static int lastTotalBlocks;
    private static long lastMidpointSequence;
    private static boolean midpointReady;
    private static String status = "OFF";
    private static final int[] SCENE_METRICS = new int[2];

    private FrameAnalysisWorker() {}

    /** Enables analysis without attempting to load a native library. */
    public static void setEnabled(boolean value) {
        synchronized (LOCK) {
            enabled = value;
            if (!value) {
                hasPendingFrame = false;
                if (!busy) clearBuffersLocked();
                status = "OFF";
            } else if (!NativeFrameCore.isAvailable()) {
                status = "JNI недоступен; кадры не обрабатываются";
            } else {
                status = "ожидание пары кадров";
                ensureWorkerLocked();
            }
            LOCK.notifyAll();
        }
    }

    /**
     * Called on the render thread after readback completion.
     * Copies only when the worker is idle; never blocks waiting for the worker.
     */
    public static boolean submitLatestPair(long sequence) {
        synchronized (LOCK) {
            if (!enabled || !NativeFrameCore.isAvailable()) return false;
            if (busy || hasPendingFrame) {
                dropped++;
                status = "worker занят; пара пропущена";
                return false;
            }

            int sourceWidth = FrameCaptureReadback.getWidth();
            int sourceHeight = FrameCaptureReadback.getHeight();
            if (sourceWidth <= 0 || sourceHeight <= 0 || !FrameCaptureReadback.hasFramePair()) {
                return false;
            }
            if (!ensureBuffersLocked(sourceWidth, sourceHeight)) {
                failed++;
                status = "параметры кадра превышают лимит анализа 24 MiB";
                return false;
            }
            if (!FrameCaptureReadback.copyLatestPair(previousRgba, latestRgba)) {
                dropped++;
                status = "не удалось получить стабильную пару кадров";
                return false;
            }

            lastSequence = sequence;
            midpointReady = false;
            submitted++;
            hasPendingFrame = true;
            status = "пара передана worker";
            ensureWorkerLocked();
            LOCK.notifyAll();
            return true;
        }
    }

    private static boolean ensureBuffersLocked(int newWidth, int newHeight) {
        if (width == newWidth && height == newHeight && previousRgba != null) return true;
        long rgbaStrideLong = (long) newWidth * 4L;
        long rgbaBytes = rgbaStrideLong * newHeight;
        long lumaBytes = (long) newWidth * newHeight;
        int newSmallWidth = (newWidth + DOWNSAMPLE_FACTOR - 1) / DOWNSAMPLE_FACTOR;
        int newSmallHeight = (newHeight + DOWNSAMPLE_FACTOR - 1) / DOWNSAMPLE_FACTOR;
        long smallBytes = (long) newSmallWidth * newSmallHeight;
        int blocksX = (newSmallWidth + MOTION_BLOCK_SIZE - 1) / MOTION_BLOCK_SIZE;
        int blocksY = (newSmallHeight + MOTION_BLOCK_SIZE - 1) / MOTION_BLOCK_SIZE;
        long newMotionCount = (long) blocksX * blocksY;
        // Three RGBA frames (pair + reconstructed midpoint), two luma planes,
        // two downsampled planes, forward/backward motion and validity mask.
        long workspaceBytes = newMotionCount * 17L;
        long totalBytes = rgbaBytes * 3L + lumaBytes * 2L + smallBytes * 2L + workspaceBytes;
        if (newWidth <= 0 || newHeight <= 0 || rgbaStrideLong > Integer.MAX_VALUE
                || newMotionCount <= 0 || newMotionCount > Integer.MAX_VALUE
                || totalBytes > MAX_ANALYSIS_BYTES || rgbaBytes > Integer.MAX_VALUE
                || lumaBytes > Integer.MAX_VALUE || smallBytes > Integer.MAX_VALUE) {
            return false;
        }

        try {
            int newRgbaStride = (int) rgbaStrideLong;
            int newLumaStride = newWidth;
            int newSmallStride = newSmallWidth;
            int count = (int) newMotionCount;
            previousRgba = direct((int) rgbaBytes);
            latestRgba = direct((int) rgbaBytes);
            midpointRgba = direct((int) rgbaBytes);
            previousLuma = direct((int) lumaBytes);
            latestLuma = direct((int) lumaBytes);
            previousSmall = direct((int) smallBytes);
            latestSmall = direct((int) smallBytes);
            motionDx = direct(count * 2).order(ByteOrder.nativeOrder());
            motionDy = direct(count * 2).order(ByteOrder.nativeOrder());
            motionSad = direct(count * 4).order(ByteOrder.nativeOrder());
            backwardDx = direct(count * 2).order(ByteOrder.nativeOrder());
            backwardDy = direct(count * 2).order(ByteOrder.nativeOrder());
            backwardSad = direct(count * 4).order(ByteOrder.nativeOrder());
            motionValidMask = direct(count);
            width = newWidth;
            height = newHeight;
            rgbaStride = newRgbaStride;
            lumaStride = newLumaStride;
            smallWidth = newSmallWidth;
            smallHeight = newSmallHeight;
            smallStride = newSmallStride;
            motionCount = count;
            return true;
        } catch (OutOfMemoryError error) {
            clearBuffersLocked();
            status = "недостаточно памяти для worker";
            return false;
        }
    }

    private static ByteBuffer direct(int capacity) {
        return ByteBuffer.allocateDirect(capacity);
    }

    private static void ensureWorkerLocked() {
        if (workerThread != null && workerThread.isAlive()) return;
        workerThread = new Thread(FrameAnalysisWorker::workerLoop, "RS-Frame-Analysis");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    private static void workerLoop() {
        while (true) {
            synchronized (LOCK) {
                while (!hasPendingFrame && enabled) {
                    try {
                        LOCK.wait();
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        status = "worker остановлен";
                        return;
                    }
                }
                if (!enabled) return;
                hasPendingFrame = false;
                busy = true;
            }

            long started = System.nanoTime();
            int result = analyzePair();
            long elapsed = Math.max(0L, System.nanoTime() - started);

            synchronized (LOCK) {
                busy = false;
                lastDurationNanos = elapsed;
                if (result == NativeFrameCore.STATUS_OK) {
                    completed++;
                    midpointReady = true;
                    lastMidpointSequence = lastSequence;
                    status = "midpoint реконструирован; вывод не подключён";
                } else {
                    failed++;
                    status = result == NativeFrameCore.STATUS_UNAVAILABLE
                            ? "JNI стал недоступен"
                            : "ошибка нативного анализа: " + result;
                }
                if (!enabled) {
                    clearBuffersLocked();
                    status = "OFF";
                }
                LOCK.notifyAll();
            }
        }
    }

    private static int analyzePair() {
        if (!NativeFrameCore.isAvailable()) return NativeFrameCore.STATUS_UNAVAILABLE;
        int result = NativeFrameCore.rgbaToLuma(previousRgba, width, height, rgbaStride,
                previousLuma, lumaStride);
        if (result != NativeFrameCore.STATUS_OK) return result;
        result = NativeFrameCore.rgbaToLuma(latestRgba, width, height, rgbaStride,
                latestLuma, lumaStride);
        if (result != NativeFrameCore.STATUS_OK) return result;

        result = NativeFrameCore.measureSceneChange(previousLuma, latestLuma,
                width, height, lumaStride, 12, SCENE_METRICS);
        if (result != NativeFrameCore.STATUS_OK) return result;

        result = NativeFrameCore.downsampleLuma(previousLuma, width, height, lumaStride,
                DOWNSAMPLE_FACTOR, previousSmall, smallStride);
        if (result != NativeFrameCore.STATUS_OK) return result;
        result = NativeFrameCore.downsampleLuma(latestLuma, width, height, lumaStride,
                DOWNSAMPLE_FACTOR, latestSmall, smallStride);
        if (result != NativeFrameCore.STATUS_OK) return result;

        result = NativeFrameCore.estimateMotionFast(previousSmall, latestSmall,
                smallWidth, smallHeight, smallStride, MOTION_BLOCK_SIZE,
                MOTION_SEARCH_RADIUS, motionDx, motionDy, motionSad);
        if (result != NativeFrameCore.STATUS_OK) return result;

        // Reverse flow is required to reject vectors that do not return near
        // their source block. Invalid vectors are marked as unreliable so the
        // future reconstruction stage can use a conservative fallback.
        result = NativeFrameCore.estimateMotionFast(latestSmall, previousSmall,
                smallWidth, smallHeight, smallStride, MOTION_BLOCK_SIZE,
                MOTION_SEARCH_RADIUS, backwardDx, backwardDy, backwardSad);
        if (result != NativeFrameCore.STATUS_OK) return result;
        result = NativeFrameCore.validateBidirectionalMotion(motionDx, motionDy, motionSad,
                backwardDx, backwardDy, backwardSad, smallWidth, smallHeight,
                MOTION_BLOCK_SIZE, MAX_MOTION_SAD, 2, motionValidMask);
        if (result != NativeFrameCore.STATUS_OK) return result;
        result = NativeFrameCore.applyMotionValidityMask(motionSad, motionValidMask, motionCount);
        if (result != NativeFrameCore.STATUS_OK) return result;

        int valid = 0;
        for (int i = 0; i < motionCount; i++) {
            if (motionValidMask.get(i) != 0) valid++;
        }
        synchronized (LOCK) {
            lastSceneMean = SCENE_METRICS[0];
            lastSceneChangedPermille = SCENE_METRICS[1];
            lastValidBlocks = valid;
            lastTotalBlocks = motionCount;
        }

        // Motion was estimated on a 2x downsampled plane with 8px blocks.
        // Convert vectors and grid spacing back to full-resolution coordinates
        // before reconstructing against the original RGBA pair.
        for (int i = 0; i < motionCount; i++) {
            int offset = i * 2;
            motionDx.putShort(offset, (short) (motionDx.getShort(offset) * DOWNSAMPLE_FACTOR));
            motionDy.putShort(offset, (short) (motionDy.getShort(offset) * DOWNSAMPLE_FACTOR));
        }
        return NativeFrameCore.interpolateMidpoint(previousRgba, latestRgba,
                width, height, rgbaStride, MOTION_BLOCK_SIZE * DOWNSAMPLE_FACTOR,
                motionDx, motionDy, motionSad, motionCount, MAX_MOTION_SAD, midpointRgba);
    }

    public static void stop() {
        setEnabled(false);
    }

    private static void clearBuffersLocked() {
        previousRgba = null;
        latestRgba = null;
        midpointRgba = null;
        midpointReady = false;
        lastMidpointSequence = 0L;
        previousLuma = null;
        latestLuma = null;
        previousSmall = null;
        latestSmall = null;
        motionDx = null;
        motionDy = null;
        motionSad = null;
        backwardDx = null;
        backwardDy = null;
        backwardSad = null;
        motionValidMask = null;
        width = height = rgbaStride = lumaStride = 0;
        smallWidth = smallHeight = smallStride = motionCount = 0;
    }

    public static boolean isEnabled() { synchronized (LOCK) { return enabled; } }
    public static boolean isBusy() { synchronized (LOCK) { return busy || hasPendingFrame; } }
    public static long getSubmitted() { synchronized (LOCK) { return submitted; } }
    public static long getCompleted() { synchronized (LOCK) { return completed; } }
    public static long getDropped() { synchronized (LOCK) { return dropped; } }
    public static long getFailed() { synchronized (LOCK) { return failed; } }
    public static long getLastSequence() { synchronized (LOCK) { return lastSequence; } }
    public static double getLastDurationMs() { synchronized (LOCK) { return lastDurationNanos / 1_000_000.0; } }
    public static int getLastSceneMean() { synchronized (LOCK) { return lastSceneMean; } }
    public static int getLastSceneChangedPermille() { synchronized (LOCK) { return lastSceneChangedPermille; } }
    public static int getLastValidBlocks() { synchronized (LOCK) { return lastValidBlocks; } }
    public static int getLastTotalBlocks() { synchronized (LOCK) { return lastTotalBlocks; } }
    public static boolean hasMidpointFrame() { synchronized (LOCK) { return midpointReady && midpointRgba != null; } }
    public static long getLastMidpointSequence() { synchronized (LOCK) { return lastMidpointSequence; } }
    public static String getStatus() { synchronized (LOCK) { return status; } }

    public static long getWorkspaceBytes() {
        synchronized (LOCK) {
            if (previousRgba == null) return 0L;
            return (long) previousRgba.capacity() + latestRgba.capacity() + midpointRgba.capacity()
                    + previousLuma.capacity() + latestLuma.capacity()
                    + previousSmall.capacity() + latestSmall.capacity()
                    + motionDx.capacity() + motionDy.capacity() + motionSad.capacity()
                    + backwardDx.capacity() + backwardDy.capacity() + backwardSad.capacity()
                    + motionValidMask.capacity();
        }
    }
}
