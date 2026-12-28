package com.rs.frameengine;

import java.nio.ByteBuffer;

/**
 * Single-flight, runtime-neutral RIFE worker.
 *
 * The caller submits completed RGBA8 frame pairs from the render thread. This
 * method only copies into bounded worker-owned staging buffers; preprocessing,
 * model loading, inference and output conversion happen on the daemon worker.
 *
 * The worker never waits for a queued backlog: submissions while loading or
 * processing are dropped. Generated frames are published as a pair and can be
 * copied by the render thread without waiting for inference.
 *
 * This class is not wired into Minecraft rendering yet. A concrete
 * RifeInferenceBackend and explicit lifecycle integration are still required.
 */
public final class NeuralFrameWorker implements AutoCloseable {
    private static final long MAX_WORKSPACE_BYTES = 32L * 1024L * 1024L;
    private static final float FIRST_TIMESTEP = 1.0f / 3.0f;
    private static final float SECOND_TIMESTEP = 2.0f / 3.0f;

    private final Object lock = new Object();
    private final RifeInferenceBackend backend;
    private final int width;
    private final int height;
    private final int rgbaStride;
    private final int frameBytes;
    private final int outputFrameBytes;
    private final ByteBuffer inputPrevious;
    private final ByteBuffer inputLatest;
    private final float[] tensorPrevious;
    private final float[] tensorLatest;
    private final float[] tensorOutput;
    private ByteBuffer workingFirst;
    private ByteBuffer workingSecond;
    private ByteBuffer publishedFirst;
    private ByteBuffer publishedSecond;
    private final Thread thread;

    private boolean pending;
    private boolean busy;
    private boolean stopping;
    private boolean loaded;
    private long submitted;
    private long completed;
    private long dropped;
    private long failed;
    private long lastSubmittedSequence;
    private long publishedSequence;
    private long preprocessNanos;
    private long inferenceNanos;
    private long postprocessNanos;
    private String status = "LOADING";
    private RifeInferenceBackend.Accelerator accelerator = RifeInferenceBackend.Accelerator.UNKNOWN;
    private String runtimeName = "not loaded";

    public NeuralFrameWorker(RifeInferenceBackend backend, int width, int height) {
        if (backend == null) {
            throw new IllegalArgumentException("A RIFE inference backend is required");
        }
        validateSourceDimensions(width, height);
        long stride = (long) width * 4L;
        long bytes = stride * height;

        this.backend = backend;
        this.width = width;
        this.height = height;
        this.rgbaStride = (int) stride;
        this.frameBytes = (int) bytes;
        this.outputFrameBytes = RifeFrameCodec.BYTES_PER_RGBA_FRAME;
        this.inputPrevious = ByteBuffer.allocateDirect(frameBytes);
        this.inputLatest = ByteBuffer.allocateDirect(frameBytes);
        this.tensorPrevious = new float[RifeFrameCodec.FLOATS_PER_FRAME];
        this.tensorLatest = new float[RifeFrameCodec.FLOATS_PER_FRAME];
        this.tensorOutput = new float[RifeFrameCodec.FLOATS_PER_FRAME];
        this.workingFirst = ByteBuffer.allocateDirect(outputFrameBytes);
        this.workingSecond = ByteBuffer.allocateDirect(outputFrameBytes);
        this.publishedFirst = ByteBuffer.allocateDirect(outputFrameBytes);
        this.publishedSecond = ByteBuffer.allocateDirect(outputFrameBytes);
        this.thread = new Thread(this::runWorker, "RS-RIFE-Inference");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /**
     * Validates the bounded RGBA8 staging workspace without allocating buffers.
     * Call before downloading a model or constructing the worker.
     */
    public static void validateSourceDimensions(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Positive source frame dimensions are required");
        }
        long stride = (long) width * 4L;
        if (stride > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Neural worker source row is too large");
        }
        long bytes = stride * height;
        if (bytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Neural worker source frame is too large");
        }
        long tensorBytes = (long) RifeFrameCodec.FLOATS_PER_FRAME * Float.BYTES * 3L;
        long outputBytes = (long) RifeFrameCodec.BYTES_PER_RGBA_FRAME;
        long workspace = bytes * 2L + outputBytes * 4L + tensorBytes;
        if (workspace > MAX_WORKSPACE_BYTES) {
            throw new IllegalArgumentException("Neural worker workspace exceeds 32 MiB");
        }
    }

    /**
     * Copies a complete pair into preallocated buffers. Never waits for a busy
     * worker and never retains caller-owned buffers.
     */
    public boolean submit(ByteBuffer previous, ByteBuffer latest, long sequence) {
        synchronized (lock) {
            if (stopping || !loaded || busy || pending) {
                dropped++;
                return false;
            }
            if (previous == null || latest == null || sequence <= lastSubmittedSequence
                    || previous.remaining() < frameBytes || latest.remaining() < frameBytes) {
                dropped++;
                status = "invalid or stale frame pair";
                return false;
            }

            copyInto(previous, inputPrevious, frameBytes);
            copyInto(latest, inputLatest, frameBytes);
            lastSubmittedSequence = sequence;
            submitted++;
            pending = true;
            status = "frame pair queued";
            lock.notifyAll();
            return true;
        }
    }

    private static void copyInto(ByteBuffer source, ByteBuffer destination, int byteCount) {
        ByteBuffer view = source.duplicate();
        view.limit(view.position() + byteCount);
        destination.clear();
        destination.limit(byteCount);
        destination.put(view);
        destination.flip();
    }

    private void runWorker() {
        try {
            backend.load();
            synchronized (lock) {
                if (stopping) return;
                loaded = true;
                accelerator = safeAccelerator();
                runtimeName = safeRuntimeName();
                status = "ready";
                lock.notifyAll();
            }

            while (true) {
                final long sequence;
                synchronized (lock) {
                    while (!pending && !stopping) {
                        try {
                            lock.wait();
                        } catch (InterruptedException interrupted) {
                            if (stopping) return;
                        }
                    }
                    if (stopping) return;
                    pending = false;
                    busy = true;
                    sequence = lastSubmittedSequence;
                }

                boolean success = processPair(sequence);
                synchronized (lock) {
                    busy = false;
                    if (success && !stopping) {
                        ByteBuffer oldFirst = publishedFirst;
                        ByteBuffer oldSecond = publishedSecond;
                        publishedFirst = workingFirst;
                        publishedSecond = workingSecond;
                        workingFirst = oldFirst;
                        workingSecond = oldSecond;
                        publishedSequence = sequence;
                        completed++;
                        status = "two neural frames ready";
                    } else if (!stopping) {
                        failed++;
                        status = "inference failed; fallback required";
                    }
                    lock.notifyAll();
                }
            }
        } catch (Throwable failure) {
            synchronized (lock) {
                loaded = false;
                failed++;
                status = "runtime unavailable: " + failure.getClass().getSimpleName();
                lock.notifyAll();
            }
        } finally {
            synchronized (lock) {
                loaded = false;
                busy = false;
                pending = false;
                if (stopping) status = "stopped";
                lock.notifyAll();
            }
            try {
                backend.close();
            } catch (RuntimeException ignored) {
                // Runtime teardown must not escape the daemon worker.
            }
        }
    }

    private boolean processPair(long sequence) {
        long started = System.nanoTime();
        try {
            RifeFrameCodec.encodeRgbaToNchw(inputPrevious, width, height, rgbaStride, tensorPrevious);
            RifeFrameCodec.encodeRgbaToNchw(inputLatest, width, height, rgbaStride, tensorLatest);
        } catch (RuntimeException failure) {
            return false;
        }
        long preprocessed = System.nanoTime();
        long inferenceTotal = 0L;
        long postprocessTotal = 0L;
        try {
            RifeModelContract.validateTimestep(FIRST_TIMESTEP);
            long inferenceStart = System.nanoTime();
            backend.infer(tensorPrevious, tensorLatest, FIRST_TIMESTEP, tensorOutput);
            inferenceTotal += Math.max(0L, System.nanoTime() - inferenceStart);
            long decodeStart = System.nanoTime();
            RifeFrameCodec.decodeNchwToModelRgba(tensorOutput, workingFirst);
            postprocessTotal += Math.max(0L, System.nanoTime() - decodeStart);

            RifeModelContract.validateTimestep(SECOND_TIMESTEP);
            inferenceStart = System.nanoTime();
            backend.infer(tensorPrevious, tensorLatest, SECOND_TIMESTEP, tensorOutput);
            inferenceTotal += Math.max(0L, System.nanoTime() - inferenceStart);
            decodeStart = System.nanoTime();
            RifeFrameCodec.decodeNchwToModelRgba(tensorOutput, workingSecond);
            postprocessTotal += Math.max(0L, System.nanoTime() - decodeStart);
        } catch (Exception | LinkageError failure) {
            return false;
        }
        synchronized (lock) {
            preprocessNanos = Math.max(0L, preprocessed - started);
            inferenceNanos = inferenceTotal;
            postprocessNanos = postprocessTotal;
        }
        return !Thread.currentThread().isInterrupted() && sequence == lastSubmittedSequence;
    }

    private RifeInferenceBackend.Accelerator safeAccelerator() {
        try {
            RifeInferenceBackend.Accelerator value = backend.getSelectedAccelerator();
            return value == null ? RifeInferenceBackend.Accelerator.UNKNOWN : value;
        } catch (RuntimeException ignored) {
            return RifeInferenceBackend.Accelerator.UNKNOWN;
        }
    }

    private String safeRuntimeName() {
        try {
            String value = backend.getRuntimeName();
            return value == null || value.isBlank() ? "unknown runtime" : value;
        } catch (RuntimeException ignored) {
            return "unknown runtime";
        }
    }

    /**
     * Copies the latest generated pair to caller-owned buffers. Destination buffers
     * are cleared and flipped by this method. This operation is short and
     * synchronized; it never waits for inference.
     */
    public boolean copyLatestPair(ByteBuffer firstDestination, ByteBuffer secondDestination,
                                  long[] sequenceOut) {
        synchronized (lock) {
            if (stopping || !loaded || publishedSequence == 0L
                    || firstDestination == null || secondDestination == null
                    || sequenceOut == null || sequenceOut.length == 0
                    || firstDestination.isReadOnly() || secondDestination.isReadOnly()
                    || firstDestination == secondDestination
                    || firstDestination.remaining() < outputFrameBytes
                    || secondDestination.remaining() < outputFrameBytes) {
                return false;
            }
            copyInto(publishedFirst, firstDestination, outputFrameBytes);
            copyInto(publishedSecond, secondDestination, outputFrameBytes);
            sequenceOut[0] = publishedSequence;
            return true;
        }
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
    /** Packed RGBA8 byte count for each submitted source frame. */
    public int getFrameBytes() { return frameBytes; }
    /** Packed RGBA8 byte count for each published 512x256 model-canvas frame. */
    public int getOutputFrameBytes() { return outputFrameBytes; }
    public int getOutputWidth() { return RifeFrameCodec.MODEL_WIDTH; }
    public int getOutputHeight() { return RifeFrameCodec.MODEL_HEIGHT; }
    public float getOutputContentUvLeft() { return RifeFrameCodec.contentUvLeft(width, height); }
    public float getOutputContentUvTop() { return RifeFrameCodec.contentUvTop(width, height); }
    public float getOutputContentUvRight() { return RifeFrameCodec.contentUvRight(width, height); }
    public float getOutputContentUvBottom() { return RifeFrameCodec.contentUvBottom(width, height); }
    public long getWorkspaceBytes() {
        return (long) frameBytes * 2L + (long) outputFrameBytes * 4L
                + (long) RifeFrameCodec.FLOATS_PER_FRAME * Float.BYTES * 3L;
    }
    public boolean isReady() { synchronized (lock) { return loaded && !stopping; } }
    public boolean isBusy() { synchronized (lock) { return busy || pending; } }
    public long getSubmitted() { synchronized (lock) { return submitted; } }
    public long getCompleted() { synchronized (lock) { return completed; } }
    public long getDropped() { synchronized (lock) { return dropped; } }
    public long getFailed() { synchronized (lock) { return failed; } }
    public long getPublishedSequence() { synchronized (lock) { return publishedSequence; } }
    public double getPreprocessMs() { synchronized (lock) { return preprocessNanos / 1_000_000.0; } }
    public double getInferenceMs() { synchronized (lock) { return inferenceNanos / 1_000_000.0; } }
    public double getPostprocessMs() { synchronized (lock) { return postprocessNanos / 1_000_000.0; } }
    public String getStatus() { synchronized (lock) { return status; } }
    public String getRuntimeName() { synchronized (lock) { return runtimeName; } }
    public RifeInferenceBackend.Accelerator getAccelerator() {
        synchronized (lock) { return accelerator; }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (stopping) return;
            stopping = true;
            pending = false;
            status = "stopping";
            lock.notifyAll();
        }
        thread.interrupt();
    }
}
