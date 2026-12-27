#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include <limits.h>
#include <stdint.h>
#include "rs_frame_core.h"

static int checked_image_bytes(jint width, jint height, jint stride, size_t bytes_per_pixel,
                               size_t *out_length) {
    if (width <= 0 || height <= 0 || stride <= 0) return 0;
    if ((size_t)stride < (size_t)width * bytes_per_pixel) return 0;
    if ((size_t)stride > SIZE_MAX / (size_t)height) return 0;
    *out_length = (size_t)stride * (size_t)height;
    return *out_length <= (size_t)PTRDIFF_MAX;
}

static int get_direct_buffer(JNIEnv *env, jobject object, size_t required,
                             uint8_t **out_address) {
    if (object == NULL || out_address == NULL) return 0;
    void *address = (*env)->GetDirectBufferAddress(env, object);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, object);
    if (address == NULL || capacity < 0 || (uint64_t)capacity < (uint64_t)required) return 0;
    *out_address = (uint8_t *)address;
    return 1;
}

static int ranges_overlap(const void *a, size_t a_length, const void *b, size_t b_length) {
    uintptr_t a_start = (uintptr_t)a;
    uintptr_t b_start = (uintptr_t)b;
    if (a_length > UINTPTR_MAX - a_start || b_length > UINTPTR_MAX - b_start) return 1;
    uintptr_t a_end = a_start + a_length;
    uintptr_t b_end = b_start + b_length;
    return a_start < b_end && b_start < a_end;
}

JNIEXPORT jint JNICALL
Java_com_rs_frameengine_NativeFrameCore_nativeAbiVersion(JNIEnv *env, jclass type) {
    (void)env; (void)type;
    return (jint)rsfe_core_abi_version();
}

JNIEXPORT jint JNICALL
Java_com_rs_frameengine_NativeFrameCore_nativeRgbaToLuma(
        JNIEnv *env, jclass type, jobject rgba_buffer, jint width, jint height,
        jint rgba_stride, jobject luma_buffer, jint luma_stride) {
    (void)type;
    size_t rgba_length, luma_length;
    uint8_t *rgba, *luma;
    if (!checked_image_bytes(width, height, rgba_stride, 4, &rgba_length)
            || !checked_image_bytes(width, height, luma_stride, 1, &luma_length)
            || !get_direct_buffer(env, rgba_buffer, rgba_length, &rgba)
            || !get_direct_buffer(env, luma_buffer, luma_length, &luma)
            || ranges_overlap(rgba, rgba_length, luma, luma_length)) return RSFE_STATUS_INVALID_ARGUMENT;
    return (jint)rsfe_rgba8_to_luma_u8(rgba, (size_t)width, (size_t)height,
            (size_t)rgba_stride, luma, (size_t)luma_stride);
}

JNIEXPORT jint JNICALL
Java_com_rs_frameengine_NativeFrameCore_nativeDownsampleLuma(
        JNIEnv *env, jclass type, jobject input_buffer, jint width, jint height,
        jint input_stride, jint factor, jobject output_buffer, jint output_stride) {
    (void)type;
    size_t input_length, output_width, output_height, output_length;
    uint8_t *input, *output;
    if (width <= 0 || height <= 0 || input_stride < width || factor < 2 || factor > 4)
        return RSFE_STATUS_INVALID_ARGUMENT;
    output_width = ((size_t)width + (size_t)factor - 1u) / (size_t)factor;
    output_height = ((size_t)height + (size_t)factor - 1u) / (size_t)factor;
    if ((size_t)input_stride > SIZE_MAX / (size_t)height
            || output_stride <= 0 || (size_t)output_stride < output_width
            || (size_t)output_stride > SIZE_MAX / output_height) return RSFE_STATUS_INVALID_ARGUMENT;
    input_length = (size_t)input_stride * (size_t)height;
    output_length = (size_t)output_stride * output_height;
    if (input_length > (size_t)PTRDIFF_MAX || output_length > (size_t)PTRDIFF_MAX
            || !get_direct_buffer(env, input_buffer, input_length, &input)
            || !get_direct_buffer(env, output_buffer, output_length, &output)
            || ranges_overlap(input, input_length, output, output_length))
        return RSFE_STATUS_INVALID_ARGUMENT;
    return (jint)rsfe_downsample_luma_box_u8(input, (size_t)width, (size_t)height,
            (size_t)input_stride, (size_t)factor, output, (size_t)output_stride);
}

JNIEXPORT jint JNICALL
Java_com_rs_frameengine_NativeFrameCore_nativeMeasureSceneChange(
        JNIEnv *env, jclass type, jobject previous_buffer, jobject current_buffer,
        jint width, jint height, jint stride, jint threshold, jintArray metrics) {
    (void)type;
    size_t image_length;
    uint8_t *previous, *current;
    uint32_t mean_sad = 0, changed_permille = 0;
    if (!checked_image_bytes(width, height, stride, 1, &image_length)
            || threshold < 1 || threshold > 255 || metrics == NULL
            || (*env)->GetArrayLength(env, metrics) < 2
            || !get_direct_buffer(env, previous_buffer, image_length, &previous)
            || !get_direct_buffer(env, current_buffer, image_length, &current))
        return RSFE_STATUS_INVALID_ARGUMENT;
    jint result = (jint)rsfe_measure_scene_change_u8(previous, current,
            (size_t)width, (size_t)height, (size_t)stride, (uint8_t)threshold,
            &mean_sad, &changed_permille);
    if (result == RSFE_STATUS_OK) {
        jint values[2] = {(jint)mean_sad, (jint)changed_permille};
        (*env)->SetIntArrayRegion(env, metrics, 0, 2, values);
        if ((*env)->ExceptionCheck(env)) return RSFE_STATUS_INVALID_ARGUMENT;
    }
    return result;
}

JNIEXPORT jint JNICALL
Java_com_rs_frameengine_NativeFrameCore_nativeEstimateMotionFast(
        JNIEnv *env, jclass type, jobject previous_buffer, jobject current_buffer,
        jint width, jint height, jint stride, jint block_size, jint search_radius,
        jobject dx_buffer, jobject dy_buffer, jobject sad_buffer) {
    (void)type;
    size_t image_length, blocks_x, blocks_y, block_count, vector_bytes, sad_bytes;
    uint8_t *previous, *current, *dx_bytes, *dy_bytes, *sad_bytes_ptr;
    if (!checked_image_bytes(width, height, stride, 1, &image_length)
            || block_size < 4 || block_size > 32 || search_radius < 0 || search_radius > 32)
        return RSFE_STATUS_INVALID_ARGUMENT;
    blocks_x = ((size_t)width + (size_t)block_size - 1u) / (size_t)block_size;
    blocks_y = ((size_t)height + (size_t)block_size - 1u) / (size_t)block_size;
    if (blocks_x > SIZE_MAX / blocks_y) return RSFE_STATUS_INVALID_ARGUMENT;
    block_count = blocks_x * blocks_y;
    if (block_count > SIZE_MAX / sizeof(int16_t) || block_count > SIZE_MAX / sizeof(uint32_t))
        return RSFE_STATUS_INVALID_ARGUMENT;
    vector_bytes = block_count * sizeof(int16_t);
    sad_bytes = block_count * sizeof(uint32_t);
    if (!get_direct_buffer(env, previous_buffer, image_length, &previous)
            || !get_direct_buffer(env, current_buffer, image_length, &current)
            || !get_direct_buffer(env, dx_buffer, vector_bytes, &dx_bytes)
            || !get_direct_buffer(env, dy_buffer, vector_bytes, &dy_bytes)
            || !get_direct_buffer(env, sad_buffer, sad_bytes, &sad_bytes_ptr))
        return RSFE_STATUS_INVALID_ARGUMENT;
    if (((uintptr_t)dx_bytes % _Alignof(int16_t)) != 0
            || ((uintptr_t)dy_bytes % _Alignof(int16_t)) != 0
            || ((uintptr_t)sad_bytes_ptr % _Alignof(uint32_t)) != 0
            || ranges_overlap(dx_bytes, vector_bytes, dy_bytes, vector_bytes)
            || ranges_overlap(dx_bytes, vector_bytes, sad_bytes_ptr, sad_bytes)
            || ranges_overlap(dy_bytes, vector_bytes, sad_bytes_ptr, sad_bytes)
            || ranges_overlap(dx_bytes, vector_bytes, previous, image_length)
            || ranges_overlap(dx_bytes, vector_bytes, current, image_length)
            || ranges_overlap(dy_bytes, vector_bytes, previous, image_length)
            || ranges_overlap(dy_bytes, vector_bytes, current, image_length)
            || ranges_overlap(sad_bytes_ptr, sad_bytes, previous, image_length)
            || ranges_overlap(sad_bytes_ptr, sad_bytes, current, image_length))
        return RSFE_STATUS_INVALID_ARGUMENT;
    return (jint)rsfe_estimate_motion_fast_u8(previous, current,
            (size_t)width, (size_t)height, (size_t)stride,
            (size_t)block_size, (size_t)search_radius,
            (int16_t *)dx_bytes, (int16_t *)dy_bytes, (uint32_t *)sad_bytes_ptr);
}
