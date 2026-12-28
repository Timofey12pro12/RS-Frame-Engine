package com.rs.frameengine;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Explicit composition of the verified model store, standalone CPU backend,
 * and bounded single-flight inference worker.
 *
 * Call open() from a background setup task: it may download and hash the model.
 * The worker then initializes LiteRT and performs inference on its own daemon
 * thread. This session does not connect itself to Minecraft render events.
 */
public final class RifeNeuralSession implements AutoCloseable {
    private final Path modelPath;
    private final NeuralFrameWorker worker;

    private RifeNeuralSession(Path modelPath, NeuralFrameWorker worker) {
        this.modelPath = modelPath;
        this.worker = worker;
    }

    /**
     * Verifies or downloads the published RIFE artifact, then starts the
     * CPU-only inference worker. The caller must provide the independently
     * verified SHA-256 for the exact .tflite artifact.
     */
    /** Resolves the exact artifact hash from the publisher manifest before downloading. */
    public static RifeNeuralSession openLatest(Path modelDirectory,
                                               int sourceWidth, int sourceHeight) throws IOException {
        Objects.requireNonNull(modelDirectory, "modelDirectory");
        NeuralFrameWorker.validateSourceDimensions(sourceWidth, sourceHeight);
        RifeModelStore.VerifiedArtifact artifact =
                RifeModelStore.downloadLatestOrVerify(modelDirectory);
        RifeLiteRtCpuBackend backend =
                new RifeLiteRtCpuBackend(artifact.path(), artifact.sha256());
        try {
            NeuralFrameWorker worker =
                    new NeuralFrameWorker(backend, sourceWidth, sourceHeight);
            return new RifeNeuralSession(artifact.path(), worker);
        } catch (RuntimeException | Error failure) {
            backend.close();
            throw failure;
        }
    }

    public static RifeNeuralSession open(Path modelDirectory, String expectedSha256,
                                         int sourceWidth, int sourceHeight) throws IOException {
        Objects.requireNonNull(modelDirectory, "modelDirectory");
        Objects.requireNonNull(expectedSha256, "expectedSha256");
        NeuralFrameWorker.validateSourceDimensions(sourceWidth, sourceHeight);

        Path verifiedModel = RifeModelStore.downloadOrVerify(modelDirectory, expectedSha256);
        RifeLiteRtCpuBackend backend =
                new RifeLiteRtCpuBackend(verifiedModel, expectedSha256);
        try {
            NeuralFrameWorker worker =
                    new NeuralFrameWorker(backend, sourceWidth, sourceHeight);
            return new RifeNeuralSession(verifiedModel, worker);
        } catch (RuntimeException | Error failure) {
            backend.close();
            throw failure;
        }
    }

    public Path getModelPath() {
        return modelPath;
    }

    public boolean submit(ByteBuffer previous, ByteBuffer latest, long sequence) {
        return worker.submit(previous, latest, sequence);
    }

    public boolean copyLatestPair(ByteBuffer firstDestination,
                                  ByteBuffer secondDestination, long[] sequenceOut) {
        return worker.copyLatestPair(firstDestination, secondDestination, sequenceOut);
    }

    public boolean isReady() { return worker.isReady(); }
    public boolean isBusy() { return worker.isBusy(); }
    public long getSubmitted() { return worker.getSubmitted(); }
    public long getCompleted() { return worker.getCompleted(); }
    public long getDropped() { return worker.getDropped(); }
    public long getFailed() { return worker.getFailed(); }
    public long getPublishedSequence() { return worker.getPublishedSequence(); }
    public double getPreprocessMs() { return worker.getPreprocessMs(); }
    public double getInferenceMs() { return worker.getInferenceMs(); }
    public double getPostprocessMs() { return worker.getPostprocessMs(); }
    public String getStatus() { return worker.getStatus(); }
    public String getRuntimeName() { return worker.getRuntimeName(); }
    public RifeInferenceBackend.Accelerator getAccelerator() {
        return worker.getAccelerator();
    }
    public int getSourceWidth() { return worker.getWidth(); }
    public int getSourceHeight() { return worker.getHeight(); }
    public int getSourceFrameBytes() { return worker.getFrameBytes(); }
    public long getWorkspaceBytes() { return worker.getWorkspaceBytes(); }
    public int getOutputWidth() { return worker.getOutputWidth(); }
    public int getOutputHeight() { return worker.getOutputHeight(); }
    public int getOutputFrameBytes() { return worker.getOutputFrameBytes(); }
    public float getOutputContentUvLeft() { return worker.getOutputContentUvLeft(); }
    public float getOutputContentUvTop() { return worker.getOutputContentUvTop(); }
    public float getOutputContentUvRight() { return worker.getOutputContentUvRight(); }
    public float getOutputContentUvBottom() { return worker.getOutputContentUvBottom(); }

    @Override
    public void close() {
        worker.close();
    }
}
