package com.rs.frameengine;

import java.nio.ByteBuffer;

/**
 * Allocation-free frame conversion for the published RIFE 4.25 Lite FP32
 * signature: RGB NCHW [1,3,256,512], values normalized to [0,1].
 *
 * The source image is aspect-fitted into the model canvas. Unused model pixels
 * extend the nearest edge pixel; the inverse transform maps model output back
 * to the original source aspect ratio without stretching or cropping.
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
     * Encodes a bottom-row-first RGBA8 readback frame into top-left-origin RGB
     * NCHW float32 [0,1]. Source position is treated as the start of the image
     * and is not modified.
     * The destination array is caller-owned and should be reused.
     */
    public static void encodeRgbaToNchw(
            ByteBuffer rgba, int sourceWidth, int sourceHeight, int sourceStrideBytes,
            float[] destination) {
        validateSource(rgba, sourceWidth, sourceHeight, sourceStrideBytes, destination);
        final int sourceBase = rgba.position();
        final int plane = PIXELS;
        final float scale = fitScale(sourceWidth, sourceHeight);
        final float offsetX = (MODEL_WIDTH - sourceWidth * scale) * 0.5f;
        final float offsetY = (MODEL_HEIGHT - sourceHeight * scale) * 0.5f;

        for (int y = 0; y < MODEL_HEIGHT; y++) {
            float sourceY = clamp((y + 0.5f - offsetY) / scale - 0.5f,
                    0.0f, sourceHeight - 1.0f);
            int y0 = (int) sourceY;
            int y1 = Math.min(y0 + 1, sourceHeight - 1);
            float fy = sourceY - y0;

            for (int x = 0; x < MODEL_WIDTH; x++) {
                float sourceX = clamp((x + 0.5f - offsetX) / scale - 0.5f,
                        0.0f, sourceWidth - 1.0f);
                int x0 = (int) sourceX;
                int x1 = Math.min(x0 + 1, sourceWidth - 1);
                float fx = sourceX - x0;

                // Minecraft's asynchronous texture readback is bottom-row first.
                // RIFE tensors use conventional top-left image row order.
                int bufferY0 = sourceHeight - 1 - y0;
                int bufferY1 = sourceHeight - 1 - y1;
                int p00 = sourceBase + bufferY0 * sourceStrideBytes + x0 * 4;
                int p10 = sourceBase + bufferY0 * sourceStrideBytes + x1 * 4;
                int p01 = sourceBase + bufferY1 * sourceStrideBytes + x0 * 4;
                int p11 = sourceBase + bufferY1 * sourceStrideBytes + x1 * 4;
                int out = y * MODEL_WIDTH + x;
                destination[out] = sample(rgba, p00, p10, p01, p11, 0, fx, fy) / 255.0f;
                destination[plane + out] = sample(rgba, p00, p10, p01, p11, 1, fx, fy) / 255.0f;
                destination[plane * 2 + out] = sample(rgba, p00, p10, p01, p11, 2, fx, fy) / 255.0f;
            }
        }
    }

    /**
     * Decodes the model tensor directly to a tightly packed 512x256 RGBA8 image.
     * The image remains in model-canvas coordinates; callers must apply the
     * source-aspect UV rectangle when presenting it, so padded edge columns or
     * rows are not stretched into the Minecraft viewport.
     */
    public static void decodeNchwToModelRgba(float[] rgbNchw, ByteBuffer rgbaDestination) {
        if (rgbNchw == null || rgbaDestination == null
                || rgbNchw.length < FLOATS_PER_FRAME
                || rgbaDestination.remaining() < BYTES_PER_RGBA_FRAME) {
            throw new IllegalArgumentException("Invalid RIFE model output or destination");
        }
        final int base = rgbaDestination.position();
        for (int pixel = 0; pixel < PIXELS; pixel++) {
            int out = base + pixel * 4;
            rgbaDestination.put(out, toByte(rgbNchw[pixel]));
            rgbaDestination.put(out + 1, toByte(rgbNchw[PIXELS + pixel]));
            rgbaDestination.put(out + 2, toByte(rgbNchw[PIXELS * 2 + pixel]));
            rgbaDestination.put(out + 3, (byte) 0xFF);
        }
    }

    /**
     * Decodes the model output to a tightly packed RGBA8 frame at the original
     * source dimensions. The model's padded edge area is excluded by the exact
     * inverse aspect transform. Destination position is not modified.
     */
    public static void decodeNchwToRgba(
            float[] rgbNchw, int outputWidth, int outputHeight, ByteBuffer rgbaDestination) {
        if (rgbNchw == null || rgbaDestination == null || outputWidth <= 0 || outputHeight <= 0
                || rgbNchw.length < FLOATS_PER_FRAME
                || rgbaDestination.remaining() < (long) outputWidth * outputHeight * 4L) {
            throw new IllegalArgumentException("Invalid RIFE output dimensions or destination");
        }

        final int base = rgbaDestination.position();
        final int plane = PIXELS;
        final float scale = fitScale(outputWidth, outputHeight);
        final float offsetX = (MODEL_WIDTH - outputWidth * scale) * 0.5f;
        final float offsetY = (MODEL_HEIGHT - outputHeight * scale) * 0.5f;

        for (int y = 0; y < outputHeight; y++) {
            float modelY = clamp(offsetY + (y + 0.5f) * scale - 0.5f,
                    0.0f, MODEL_HEIGHT - 1.0f);
            int y0 = (int) modelY;
            int y1 = Math.min(y0 + 1, MODEL_HEIGHT - 1);
            float fy = modelY - y0;
            for (int x = 0; x < outputWidth; x++) {
                float modelX = clamp(offsetX + (x + 0.5f) * scale - 0.5f,
                        0.0f, MODEL_WIDTH - 1.0f);
                int x0 = (int) modelX;
                int x1 = Math.min(x0 + 1, MODEL_WIDTH - 1);
                float fx = modelX - x0;
                int p00 = y0 * MODEL_WIDTH + x0;
                int p10 = y0 * MODEL_WIDTH + x1;
                int p01 = y1 * MODEL_WIDTH + x0;
                int p11 = y1 * MODEL_WIDTH + x1;
                int out = base + (y * outputWidth + x) * 4;
                rgbaDestination.put(out, toByte(sample(rgbNchw, p00, p10, p01, p11, 0, fx, fy)));
                rgbaDestination.put(out + 1, toByte(sample(rgbNchw, p00, p10, p01, p11, 1, fx, fy)));
                rgbaDestination.put(out + 2, toByte(sample(rgbNchw, p00, p10, p01, p11, 2, fx, fy)));
                rgbaDestination.put(out + 3, (byte) 0xFF);
            }
        }
    }

    private static void validateSource(ByteBuffer rgba, int width, int height, int stride, float[] destination) {
        if (rgba == null || destination == null) {
            throw new IllegalArgumentException("Frame buffers must not be null");
        }
        if (width <= 0 || height <= 0 || stride < (long) width * 4L) {
            throw new IllegalArgumentException("Invalid RGBA dimensions or stride");
        }
        long required = (long) stride * height;
        if (required > rgba.remaining() || destination.length < FLOATS_PER_FRAME) {
            throw new IllegalArgumentException("RGBA source or RIFE destination is too small");
        }
    }

    /** Normalized left edge of the source image inside the 2:1 model canvas. */
    public static float contentUvLeft(int sourceWidth, int sourceHeight) {
        validateDimensions(sourceWidth, sourceHeight);
        float scale = fitScale(sourceWidth, sourceHeight);
        return ((MODEL_WIDTH - sourceWidth * scale) * 0.5f) / MODEL_WIDTH;
    }

    /** Normalized top edge in top-left-origin image coordinates. */
    public static float contentUvTop(int sourceWidth, int sourceHeight) {
        validateDimensions(sourceWidth, sourceHeight);
        float scale = fitScale(sourceWidth, sourceHeight);
        return ((MODEL_HEIGHT - sourceHeight * scale) * 0.5f) / MODEL_HEIGHT;
    }

    /** Normalized right edge of the source image inside the model canvas. */
    public static float contentUvRight(int sourceWidth, int sourceHeight) {
        validateDimensions(sourceWidth, sourceHeight);
        float scale = fitScale(sourceWidth, sourceHeight);
        float offset = (MODEL_WIDTH - sourceWidth * scale) * 0.5f;
        return (offset + sourceWidth * scale) / MODEL_WIDTH;
    }

    /** Normalized bottom edge in top-left-origin image coordinates. */
    public static float contentUvBottom(int sourceWidth, int sourceHeight) {
        validateDimensions(sourceWidth, sourceHeight);
        float scale = fitScale(sourceWidth, sourceHeight);
        float offset = (MODEL_HEIGHT - sourceHeight * scale) * 0.5f;
        return (offset + sourceHeight * scale) / MODEL_HEIGHT;
    }

    private static void validateDimensions(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Source dimensions must be positive");
        }
    }

    private static float fitScale(int width, int height) {
        return Math.min((float) MODEL_WIDTH / width, (float) MODEL_HEIGHT / height);
    }

    private static int sample(ByteBuffer source, int p00, int p10, int p01, int p11,
                              int channel, float fx, float fy) {
        float top = lerp(source.get(p00 + channel) & 0xFF,
                source.get(p10 + channel) & 0xFF, fx);
        float bottom = lerp(source.get(p01 + channel) & 0xFF,
                source.get(p11 + channel) & 0xFF, fx);
        return Math.round(lerp(top, bottom, fy));
    }

    private static float sample(float[] source, int p00, int p10, int p01, int p11,
                                int channel, float fx, float fy) {
        int plane = PIXELS;
        float top = lerp(source[channel * plane + p00], source[channel * plane + p10], fx);
        float bottom = lerp(source[channel * plane + p01], source[channel * plane + p11], fx);
        return lerp(top, bottom, fy);
    }

    private static byte toByte(float value) {
        if (!Float.isFinite(value)) return 0;
        return (byte) (Math.round(clamp(value, 0.0f, 1.0f) * 255.0f) & 0xFF);
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
