package com.rs.frameengine;

import java.nio.ByteBuffer;

/**
 * Allocation-free frame conversion for the published RIFE 4.25 Lite FP32
 * signature: RGB NCHW [1,3,256,512], values normalized to [0,1].
 *
 * This class performs preprocessing/postprocessing only. It is not an inference
 * engine and must only be called from the neural worker, never the render thread.
 */
public final class RifeFrameCodec {
    public static final int MODEL_WIDTH = 512;
    public static final int MODEL_HEIGHT = 256;
    public static final int CHANNELS = 3;
    public static final int PIXELS = MODEL_WIDTH * MODEL_HEIGHT;
    public static final int FLOATS_PER_FRAME = CHANNELS * PIXELS;
    public static final int BYTES_PER_RGBA_FRAME = PIXELS * 4;

    private RifeFrameCodec() {}

    /**
     * Resamples an RGBA8 frame to the model's fixed input and writes planar
     * RGB float data in NCHW order. Source buffer position is not modified.
     * The caller owns and reuses the destination float array.
     */
    public static void encodeRgbaToNchw(
            ByteBuffer rgba, int sourceWidth, int sourceHeight, int sourceStrideBytes,
            float[] destination) {
        if (rgba == null || destination == null) {
            throw new IllegalArgumentException("Frame buffers must not be null");
        }
        if (sourceWidth <= 0 || sourceHeight <= 0
                || sourceStrideBytes < (long) sourceWidth * 4L) {
            throw new IllegalArgumentException("Invalid RGBA dimensions or stride");
        }
        long required = (long) sourceStrideBytes * sourceHeight;
        if (required > rgba.limit() || destination.length < FLOATS_PER_FRAME) {
            throw new IllegalArgumentException("RGBA source or RIFE destination is too small");
        }

        final int plane = PIXELS;
        for (int y = 0; y < MODEL_HEIGHT; y++) {
            float sourceY = ((y + 0.5f) * sourceHeight / MODEL_HEIGHT) - 0.5f;
            sourceY = clamp(sourceY, 0.0f, sourceHeight - 1.0f);
            int y0 = (int) sourceY;
            int y1 = Math.min(y0 + 1, sourceHeight - 1);
            float fy = sourceY - y0;

            for (int x = 0; x < MODEL_WIDTH; x++) {
                float sourceX = ((x + 0.5f) * sourceWidth / MODEL_WIDTH) - 0.5f;
                sourceX = clamp(sourceX, 0.0f, sourceWidth - 1.0f);
                int x0 = (int) sourceX;
                int x1 = Math.min(x0 + 1, sourceWidth - 1);
                float fx = sourceX - x0;

                int p00 = y0 * sourceStrideBytes + x0 * 4;
                int p10 = y0 * sourceStrideBytes + x1 * 4;
                int p01 = y1 * sourceStrideBytes + x0 * 4;
                int p11 = y1 * sourceStrideBytes + x1 * 4;
                int out = y * MODEL_WIDTH + x;
                destination[out] = sample(rgba, p00, p10, p01, p11, 0, fx, fy) / 255.0f;
                destination[plane + out] = sample(rgba, p00, p10, p01, p11, 1, fx, fy) / 255.0f;
                destination[plane * 2 + out] = sample(rgba, p00, p10, p01, p11, 2, fx, fy) / 255.0f;
            }
        }
    }

    /**
     * Converts a model RGB NCHW output into tightly packed RGBA8.
     * Alpha is set to fully opaque. Destination position is not modified.
     */
    public static void decodeNchwToRgba(float[] rgbNchw, ByteBuffer rgbaDestination) {
        if (rgbNchw == null || rgbaDestination == null
                || rgbNchw.length < FLOATS_PER_FRAME
                || rgbaDestination.remaining() < BYTES_PER_RGBA_FRAME) {
            throw new IllegalArgumentException("Invalid RIFE output or RGBA destination");
        }
        int plane = PIXELS;
        int base = rgbaDestination.position();
        for (int i = 0; i < PIXELS; i++) {
            rgbaDestination.put(base + i * 4, toByte(rgbNchw[i]));
            rgbaDestination.put(base + i * 4 + 1, toByte(rgbNchw[plane + i]));
            rgbaDestination.put(base + i * 4 + 2, toByte(rgbNchw[plane * 2 + i]));
            rgbaDestination.put(base + i * 4 + 3, (byte) 0xFF);
        }
    }

    private static int sample(ByteBuffer source, int p00, int p10, int p01, int p11,
                              int channel, float fx, float fy) {
        float top = lerp(source.get(p00 + channel) & 0xFF,
                source.get(p10 + channel) & 0xFF, fx);
        float bottom = lerp(source.get(p01 + channel) & 0xFF,
                source.get(p11 + channel) & 0xFF, fx);
        return Math.round(lerp(top, bottom, fy));
    }

    private static int toByte(float value) {
        if (!Float.isFinite(value)) return 0;
        return Math.round(clamp(value, 0.0f, 1.0f) * 255.0f) & 0xFF;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
