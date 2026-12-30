package com.rs.frameengine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Optional JNI facade for the standalone rs-frame-core ABI.
 *
 * Loading is explicit: the Fabric mod must not assume that an Android launcher
 * extracts or exposes native libraries through the mod class loader. No native
 * method is called until load() succeeds and the ABI version matches.
 */
public final class NativeFrameCore {
    public static final int ABI_VERSION = 5;
    public static final int STATUS_OK = 0;
    public static final int STATUS_UNAVAILABLE = -3;

    private static volatile int loadState; // 0 = not attempted, 1 = compatible, -1 = unavailable/incompatible
    private static volatile int detectedAbiVersion = -1;

    private NativeFrameCore() {}

    public static synchronized boolean load() {
        if (loadState != 0) return loadState == 1;
        try {
            try {
                System.loadLibrary("rs_frame_jni");
            } catch (LinkageError | SecurityException systemPathFailure) {
                loadBundledAndroidLibraries();
            }
            detectedAbiVersion = nativeAbiVersion();
            loadState = detectedAbiVersion == ABI_VERSION ? 1 : -1;
        } catch (IOException | LinkageError | SecurityException exception) {
            detectedAbiVersion = -1;
            loadState = -1;
        }
        return loadState == 1;
    }

    /**
     * Best-effort fallback for launchers that do not add mod resources to
     * java.library.path. Both libraries are extracted to the process temp
     * directory and loaded by absolute path; failure remains non-fatal.
     */
    private static void loadBundledAndroidLibraries() throws IOException {
        String architecture = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String abi;
        if (architecture.equals("aarch64") || architecture.equals("arm64")) {
            abi = "arm64-v8a";
        } else {
            throw new IOException("Unsupported bundled native ABI: " + architecture);
        }

        String resourceRoot = "/META-INF/native/" + abi + "/";
        Path directory = Files.createTempDirectory("rs-frame-engine-native-");
        Path core = extractNativeResource(resourceRoot + "librs_frame_core.so", directory);
        Path bridge = extractNativeResource(resourceRoot + "librs_frame_jni.so", directory);

        // Load the Rust dependency first so the JNI bridge can resolve its SONAME.
        System.load(core.toAbsolutePath().toString());
        System.load(bridge.toAbsolutePath().toString());
    }

    private static Path extractNativeResource(String resource, Path directory) throws IOException {
        Path output = directory.resolve(resource.substring(resource.lastIndexOf('/') + 1));
        try (InputStream input = NativeFrameCore.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing bundled native resource: " + resource);
            Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING);
        }
        return output;
    }

    public static boolean isAvailable() {
        return loadState == 1;
    }

    public static int getDetectedAbiVersion() {
        return detectedAbiVersion;
    }

    public static int rgbaToLuma(ByteBuffer rgba, int width, int height, int rgbaStride,
                                 ByteBuffer luma, int lumaStride) {
        if (!isAvailable()) return STATUS_UNAVAILABLE;
        if (!isDirect(rgba) || !isWritableDirect(luma) || width <= 0 || height <= 0
                || rgbaStride < (long) width * 4L || lumaStride < width) return -2;
        return nativeRgbaToLuma(rgba, width, height, rgbaStride, luma, lumaStride);
    }

    public static int downsampleLuma(ByteBuffer input, int width, int height, int inputStride,
                                     int factor, ByteBuffer output, int outputStride) {
        if (!isAvailable()) return STATUS_UNAVAILABLE;
        if (!isDirect(input) || !isWritableDirect(output) || width <= 0 || height <= 0
                || inputStride < width || factor < 2 || factor > 4
                || outputStride < (int) (((long) width + factor - 1L) / factor)) return -2;
        return nativeDownsampleLuma(input, width, height, inputStride, factor, output, outputStride);
    }

    /** metrics[0] = mean absolute luma difference; metrics[1] = changed-pixel permille. */
    public static int measureSceneChange(ByteBuffer previous, ByteBuffer current,
                                         int width, int height, int stride, int pixelThreshold,
                                         int[] metrics) {
        if (!isAvailable()) return STATUS_UNAVAILABLE;
        if (!isDirect(previous) || !isDirect(current) || metrics == null || metrics.length < 2
                || width <= 0 || height <= 0 || stride < width
                || pixelThreshold < 1 || pixelThreshold > 255) return -2;
        return nativeMeasureSceneChange(previous, current, width, height, stride,
                pixelThreshold, metrics);
    }

    /**
     * Writes block vectors into direct byte buffers: dx/dy use native-endian int16,
     * SAD uses native-endian uint32. Required element count is ceil(width/blockSize)
     * * ceil(height/blockSize). Output buffers must be distinct and non-aliasing.
     */
    public static int estimateMotionFast(ByteBuffer previous, ByteBuffer current,
                                         int width, int height, int stride,
                                         int blockSize, int searchRadius,
                                         ByteBuffer dx, ByteBuffer dy, ByteBuffer sad) {
        if (!isAvailable()) return STATUS_UNAVAILABLE;
        if (!isDirect(previous) || !isDirect(current) || !isDirect(dx) || !isDirect(dy)
                || !isWritableDirect(dx) || !isWritableDirect(dy)
                || !isWritableDirect(sad) || width <= 0 || height <= 0 || stride < width
                || blockSize < 4 || blockSize > 32 || searchRadius < 0 || searchRadius > 32) return -2;
        return nativeEstimateMotionFast(previous, current, width, height, stride,
                blockSize, searchRadius, dx, dy, sad);
    }

    public static int validateBidirectionalMotion(ByteBuffer forwardDx, ByteBuffer forwardDy,
                                                         ByteBuffer forwardSad, ByteBuffer backwardDx,
                                                         ByteBuffer backwardDy, ByteBuffer backwardSad,
                                                         int width, int height, int blockSize, int maxSad,
                                                         int maxRoundtripError, ByteBuffer validMask) {
        if (!isAvailable()) return STATUS_UNAVAILABLE;
        if (!isDirect(forwardDx) || !isDirect(forwardDy) || !isDirect(forwardSad)
                || !isDirect(backwardDx) || !isDirect(backwardDy) || !isDirect(backwardSad)
                || !isWritableDirect(validMask) || width <= 0 || height <= 0
                || blockSize < 4 || blockSize > 32 || maxSad < 0
                || maxRoundtripError < 0 || maxRoundtripError > 65535) return -2;
        return nativeValidateBidirectionalMotion(forwardDx, forwardDy, forwardSad,
                backwardDx, backwardDy, backwardSad, width, height, blockSize,
                maxSad, maxRoundtripError, validMask);
    }

    /** Applies the validity mask in-place to the forward SAD array. */
    public static int applyMotionValidityMask(ByteBuffer forwardSad, ByteBuffer validMask, int blockCount) {
        if (!isAvailable()) return STATUS_UNAVAILABLE;
        if (!isWritableDirect(forwardSad) || !isDirect(validMask) || blockCount <= 0) return -2;
        return nativeApplyMotionValidityMask(forwardSad, validMask, blockCount);
    }

    public static int interpolateMidpoint(ByteBuffer frameA, ByteBuffer frameB,
                                          int width, int height, int rgbaStride, int blockSize,
                                          ByteBuffer dx, ByteBuffer dy, ByteBuffer sad,
                                          int motionCount, int maxSad, ByteBuffer output) {
        if (!isAvailable()) return STATUS_UNAVAILABLE;
        if (!isDirect(frameA) || !isDirect(frameB) || !isDirect(dx) || !isDirect(dy)
                || !isDirect(sad) || !isWritableDirect(output) || width <= 0 || height <= 0
                || rgbaStride < (long) width * 4L || blockSize < 4 || blockSize > 32
                || motionCount <= 0 || maxSad < 0) return -2;
        return nativeInterpolateMidpoint(frameA, frameB, width, height, rgbaStride,
                blockSize, dx, dy, sad, motionCount, maxSad, output);
    }

    private static boolean isDirect(ByteBuffer buffer) {
        return buffer != null && buffer.isDirect()
                && buffer.position() == 0 && buffer.limit() == buffer.capacity();
    }

    private static boolean isWritableDirect(ByteBuffer buffer) {
        return isDirect(buffer) && !buffer.isReadOnly();
    }

    private static native int nativeAbiVersion();
    private static native int nativeRgbaToLuma(ByteBuffer rgba, int width, int height, int rgbaStride,
                                                ByteBuffer luma, int lumaStride);
    private static native int nativeDownsampleLuma(ByteBuffer input, int width, int height,
                                                    int inputStride, int factor,
                                                    ByteBuffer output, int outputStride);
    private static native int nativeMeasureSceneChange(ByteBuffer previous, ByteBuffer current,
                                                        int width, int height, int stride,
                                                        int pixelThreshold, int[] metrics);
    private static native int nativeEstimateMotionFast(ByteBuffer previous, ByteBuffer current,
                                                         int width, int height, int stride,
                                                         int blockSize, int searchRadius,
                                                         ByteBuffer dx, ByteBuffer dy, ByteBuffer sad);
    private static native int nativeValidateBidirectionalMotion(ByteBuffer forwardDx, ByteBuffer forwardDy,
            ByteBuffer forwardSad, ByteBuffer backwardDx, ByteBuffer backwardDy, ByteBuffer backwardSad,
            int width, int height, int blockSize, int maxSad, int maxRoundtripError, ByteBuffer validMask);
    private static native int nativeApplyMotionValidityMask(ByteBuffer motionSad, ByteBuffer validMask, int blockCount);
    private static native int nativeInterpolateMidpoint(ByteBuffer frameA, ByteBuffer frameB,
            int width, int height, int rgbaStride, int blockSize, ByteBuffer dx, ByteBuffer dy,
            ByteBuffer sad, int motionCount, int maxSad, ByteBuffer output);
}
