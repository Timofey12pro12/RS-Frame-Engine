#ifndef RS_FRAME_CORE_H
#define RS_FRAME_CORE_H

#include <stddef.h>
#include <stdint.h>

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

#ifdef __cplusplus
}
#endif

#endif
