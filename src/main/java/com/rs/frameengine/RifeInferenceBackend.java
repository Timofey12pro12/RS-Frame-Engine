package com.rs.frameengine;

/**
 * Runtime-neutral contract for a RIFE 4.25 Lite inference adapter.
 *
 * Implementations may wrap LiteRT or another compatible runtime, but must
 * validate the model signature during load and must not silently report an
 * accelerator that the runtime did not actually select.
 *
 * All methods are called by the neural worker, never by Minecraft's render
 * thread. Input and output arrays are reusable worker-owned NCHW float buffers;
 * implementations must finish reading/writing them before infer() returns and
 * must not retain their references.
 */
public interface RifeInferenceBackend extends AutoCloseable {
    enum Accelerator {
        CPU,
        GPU,
        MEDIATEK_NPU,
        QUALCOMM_NPU,
        UNKNOWN
    }

    /**
     * Loads and initializes the model/runtime. Called once on the worker thread.
     * Must inspect the selected model signature and validate its actual tensor
     * metadata with RifeModelContract before reporting a successful load. Must
     * throw when the model, tensor signature, runtime, or selected delegate is
     * unavailable; callers then keep the non-neural fallback active.
     */
    void load() throws Exception;

    /**
     * Runs one interpolation evaluation.
     *
     * @param frame0Nchw earlier RGB frame, [1,3,256,512], values [0,1]
     * @param frame1Nchw later RGB frame, [1,3,256,512], values [0,1]
     * @param timestep interpolation fraction in [0,1]
     * @param outputNchw destination RGB frame, [1,3,256,512], values [0,1]
     */
    void infer(float[] frame0Nchw, float[] frame1Nchw,
               float timestep, float[] outputNchw) throws Exception;

    /** Accelerator actually selected by the runtime after successful load. */
    Accelerator getSelectedAccelerator();

    /** Short diagnostic name, e.g. LiteRT GPU or LiteRT CPU. */
    String getRuntimeName();

    /** Releases runtime/model resources. Called on the worker thread. */
    @Override
    void close();
}
