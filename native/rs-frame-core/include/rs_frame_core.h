#ifndef RS_FRAME_CORE_H
#define RS_FRAME_CORE_H

#include <stddef.h>
#include <stdint.h>

#define RSFE_CORE_ABI_VERSION 5u

/* Shared C ABI return codes. */
#define RSFE_STATUS_OK 0
#define RSFE_STATUS_NULL_POINTER -1
#define RSFE_STATUS_INVALID_ARGUMENT -2

#ifdef __cplusplus
extern "C" {
#endif

uint32_t rsfe_core_abi_version(void);

/*
 * Blend two RGBA8 images.
 * pixel_count is pixels (not bytes); buffers must each hold pixel_count * 4
 * bytes and must be valid and non-overlapping.
 * Returns 0 on success, -1 for null pointers, -2 on size overflow.
 * This is cross-dissolve, not motion-compensated frame interpolation.
 */
int32_t rsfe_blend_rgba8(
    const uint8_t *frame_a,
    const uint8_t *frame_b,
    uint8_t *output,
    size_t pixel_count,
    float weight_b
);

/*
 * Convert RGBA8 pixels to luma using (54R + 183G + 19B) >> 8.
 * Input/output use independent byte strides; output row padding is untouched.
 * Returns 0 on success, -1 for null pointers, -2 for invalid dimensions/strides.
 */
int32_t rsfe_rgba8_to_luma_u8(
    const uint8_t *rgba,
    size_t width,
    size_t height,
    size_t rgba_stride,
    uint8_t *luma,
    size_t luma_stride
);

/*
 * Box-average downsample a grayscale plane by factor 2..4.
 * Output dimensions are ceil(width/factor) x ceil(height/factor).
 * Input and output use independent byte strides; output padding is untouched.
 * Input and output allocations must not overlap.
 * Returns 0 on success, -1 for null pointers, -2 for invalid dimensions/strides.
 */
int32_t rsfe_downsample_luma_box_u8(
    const uint8_t *input,
    size_t width,
    size_t height,
    size_t input_stride,
    size_t factor,
    uint8_t *output,
    size_t output_stride
);

/*
 * Measure global luma change. out_mean_sad receives mean absolute difference;
 * out_changed_permille receives the fraction of pixels at/above pixel_threshold
 * in permille (0..1000). pixel_threshold must be 1..255.
 */
int32_t rsfe_measure_scene_change_u8(
    const uint8_t *previous,
    const uint8_t *current,
    size_t width,
    size_t height,
    size_t stride,
    uint8_t pixel_threshold,
    uint32_t *out_mean_sad,
    uint32_t *out_changed_permille
);

/*
 * Exhaustive integer block matching on grayscale images. Output arrays must
 * hold ceil(width/block_size) * ceil(height/block_size) elements and must not
 * overlap each other or either input image.
 * Returns 0 on success, -1 for null pointers, -2 for invalid parameters.
 * CPU reference only; search radius is limited to 32 pixels.
 */
int32_t rsfe_estimate_motion_u8(
    const uint8_t *previous,
    const uint8_t *current,
    size_t width,
    size_t height,
    size_t stride,
    size_t block_size,
    size_t search_radius,
    int16_t *out_dx,
    int16_t *out_dy,
    uint32_t *out_sad
);


/*
 * Apply a per-block validity mask to motion_sad in place. Invalid entries
 * become UINT32_MAX, which midpoint reconstruction treats as unreliable.
 */
int32_t rsfe_apply_motion_validity_mask_u8(
    uint32_t *motion_sad,
    const uint8_t *motion_valid,
    size_t block_count
);

/*
 * Validate forward/backward motion consistency. Each block is marked 1 when
 * both SAD values are within max_sad and the L1 round-trip vector error is
 * within max_roundtrip_error; otherwise it is marked 0.
 */
int32_t rsfe_validate_bidirectional_motion_u8(
    const int16_t *forward_dx,
    const int16_t *forward_dy,
    const uint32_t *forward_sad,
    const int16_t *backward_dx,
    const int16_t *backward_dy,
    const uint32_t *backward_sad,
    size_t width,
    size_t height,
    size_t block_size,
    uint32_t max_sad,
    uint16_t max_roundtrip_error,
    uint8_t *out_valid
);

/*
 * Approximate coarse-to-fine 8-neighbour block-motion search.
 * Same arguments/output sizing as rsfe_estimate_motion_u8; search_radius <= 32.
 * Faster bounded search, but may miss motion in repetitive textures/local minima.
 */
int32_t rsfe_estimate_motion_fast_u8(
    const uint8_t *previous,
    const uint8_t *current,
    size_t width,
    size_t height,
    size_t stride,
    size_t block_size,
    size_t search_radius,
    int16_t *out_dx,
    int16_t *out_dy,
    uint32_t *out_sad
);

/*
 * Experimental CPU midpoint reconstruction from an RGBA8 frame pair and
 * grayscale block-motion vectors. Image buffers share one byte stride;
 * motion_count must equal ceil(width/block_size) * ceil(height/block_size).
 * All buffers must be valid. Input/output and motion/output buffers must not
 * overlap. max_sad controls when motion is trusted; unreliable blocks fall
 * back to same-pixel cross-dissolve. Not occlusion-aware or real-time mobile
 * frame generation.
 * Returns RSFE_STATUS_OK, RSFE_STATUS_NULL_POINTER, or\n * RSFE_STATUS_INVALID_ARGUMENT.
 */
int32_t rsfe_interpolate_midpoint_rgba8(
    const uint8_t *frame_a,
    const uint8_t *frame_b,
    size_t width,
    size_t height,
    size_t stride,
    size_t block_size,
    const int16_t *motion_dx,
    const int16_t *motion_dy,
    const uint32_t *motion_sad,
    size_t motion_count,
    uint32_t max_sad,
    uint8_t *output
);

#ifdef __cplusplus
}
#endif

#endif
