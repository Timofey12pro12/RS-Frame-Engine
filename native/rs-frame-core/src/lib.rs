//! RS Frame Core: portable CPU reference primitives.
//! This crate does not capture Minecraft frames or access EGL/Vulkan.

use core::slice;

#[no_mangle]
pub extern "C" fn rsfe_core_abi_version() -> u32 { 1 }

/// Blend two RGBA8 images. pixel_count is pixels, not bytes.
/// Returns 0 on success, -1 for null pointers, -2 on size overflow.
/// Buffers must be valid and non-overlapping. This is cross-dissolve,
/// not motion-compensated interpolation; moving objects may ghost.
#[no_mangle]
pub unsafe extern "C" fn rsfe_blend_rgba8(
    frame_a: *const u8,
    frame_b: *const u8,
    output: *mut u8,
    pixel_count: usize,
    weight_b: f32,
) -> i32 {
    if frame_a.is_null() || frame_b.is_null() || output.is_null() { return -1; }
    let Some(byte_count) = pixel_count.checked_mul(4) else { return -2; };
    if byte_count > isize::MAX as usize { return -2; }
    let a = slice::from_raw_parts(frame_a, byte_count);
    let b = slice::from_raw_parts(frame_b, byte_count);
    let out = slice::from_raw_parts_mut(output, byte_count);
    let weight = if weight_b.is_finite() { weight_b.clamp(0.0, 1.0) } else { 0.5 };
    let inverse = 1.0 - weight;
    for i in 0..byte_count {
        out[i] = (a[i] as f32 * inverse + b[i] as f32 * weight)
            .round().clamp(0.0, 255.0) as u8;
    }
    0
}


/// Estimate integer block motion from previous to current grayscale frames.
///
/// Both images are tightly packed rows with the supplied stride (stride >= width).
/// The output arrays must hold ceil(width/block_size) * ceil(height/block_size)
/// entries. dx/dy are pixel offsets; sad is the mean absolute difference.
/// Returns 0 on success, -1 for null pointers, -2 for invalid dimensions/limits.
/// This exhaustive CPU reference is intentionally capped at a 32-pixel search radius.
#[no_mangle]
pub unsafe extern "C" fn rsfe_estimate_motion_u8(
    previous: *const u8,
    current: *const u8,
    width: usize,
    height: usize,
    stride: usize,
    block_size: usize,
    search_radius: usize,
    out_dx: *mut i16,
    out_dy: *mut i16,
    out_sad: *mut u32,
) -> i32 {
    if previous.is_null() || current.is_null() || out_dx.is_null()
        || out_dy.is_null() || out_sad.is_null() { return -1; }
    if width == 0 || height == 0 || stride < width
        || width > isize::MAX as usize || height > isize::MAX as usize
        || stride > isize::MAX as usize
        || !(4..=32).contains(&block_size) || search_radius > 32 { return -2; }
    let Some(required_len) = stride.checked_mul(height) else { return -2; };
    if required_len > isize::MAX as usize { return -2; }
    let prev = slice::from_raw_parts(previous, required_len);
    let curr = slice::from_raw_parts(current, required_len);
    let blocks_x = width.div_ceil(block_size);
    let blocks_y = height.div_ceil(block_size);
    let Some(block_count) = blocks_x.checked_mul(blocks_y) else { return -2; };
    let Some(dx_bytes) = block_count.checked_mul(core::mem::size_of::<i16>()) else { return -2; };
    let Some(sad_bytes) = block_count.checked_mul(core::mem::size_of::<u32>()) else { return -2; };
    if dx_bytes > isize::MAX as usize || sad_bytes > isize::MAX as usize { return -2; }
    let dx_out = slice::from_raw_parts_mut(out_dx, block_count);
    let dy_out = slice::from_raw_parts_mut(out_dy, block_count);
    let sad_out = slice::from_raw_parts_mut(out_sad, block_count);

    let mut index = 0usize;
    for by in 0..blocks_y {
        for bx in 0..blocks_x {
            let x0 = bx * block_size;
            let y0 = by * block_size;
            let bw = block_size.min(width - x0);
            let bh = block_size.min(height - y0);
            let mut best_sad = u64::MAX;
            let mut best_dx = 0i16;
            let mut best_dy = 0i16;

            for dy in -(search_radius as isize)..=(search_radius as isize) {
                for dx in -(search_radius as isize)..=(search_radius as isize) {
                    let sx = x0 as isize + dx;
                    let sy = y0 as isize + dy;
                    if sx < 0 || sy < 0 || sx as usize + bw > width || sy as usize + bh > height {
                        continue;
                    }
                    let mut sad = 0u64;
                    for row in 0..bh {
                        let a_start = (y0 + row) * stride + x0;
                        let b_start = (sy as usize + row) * stride + sx as usize;
                        for col in 0..bw {
                            sad += prev[a_start + col].abs_diff(curr[b_start + col]) as u64;
                        }
                    }
                    if sad < best_sad {
                        best_sad = sad;
                        best_dx = dx as i16;
                        best_dy = dy as i16;
                    }
                }
            }
            dx_out[index] = best_dx;
            dy_out[index] = best_dy;
            sad_out[index] = if best_sad == u64::MAX {
                u32::MAX
            } else {
                (best_sad / (bw * bh) as u64).min(u32::MAX as u64) as u32
            };
            index += 1;
        }
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn midpoint_blend() {
        let a = [0u8, 20, 40, 255];
        let b = [100u8, 120, 140, 255];
        let mut out = [0u8; 4];
        let status = unsafe { rsfe_blend_rgba8(a.as_ptr(), b.as_ptr(), out.as_mut_ptr(), 1, 0.5) };
        assert_eq!(status, 0);
        assert_eq!(out, [50, 70, 90, 255]);
    }
    #[test]
    fn rejects_null_buffers() {
        let status = unsafe { rsfe_blend_rgba8(core::ptr::null(), core::ptr::null(), core::ptr::null_mut(), 1, 0.5) };
        assert_eq!(status, -1);
    }

    #[test]
    fn rejects_blend_size_overflow_before_dereferencing() {
        let pointer = 1usize as *const u8;
        let output = 1usize as *mut u8;
        let status = unsafe { rsfe_blend_rgba8(pointer, pointer, output, usize::MAX, 0.5) };
        assert_eq!(status, -2);
    }

    #[test]
    fn rejects_motion_stride_overflow_before_dereferencing() {
        let pointer = 1usize as *const u8;
        let output_i16 = 1usize as *mut i16;
        let output_u32 = 1usize as *mut u32;
        let status = unsafe {
            rsfe_estimate_motion_u8(
                pointer, pointer, 8, 2, usize::MAX, 4, 1,
                output_i16, output_i16, output_u32
            )
        };
        assert_eq!(status, -2);
    }

    #[test]
    fn finds_one_pixel_horizontal_translation() {
        let width = 8usize;
        let height = 4usize;
        let mut previous = [0u8; 32];
        let mut current = [0u8; 32];
        for y in 0..height {
            for x in 0..width {
                previous[y * width + x] = (x * 17 + y * 3) as u8;
                current[y * width + x] = if x == 0 { 0 } else { previous[y * width + x - 1] };
            }
        }
        let mut dx = [0i16; 2];
        let mut dy = [0i16; 2];
        let mut sad = [0u32; 2];
        let status = unsafe {
            rsfe_estimate_motion_u8(
                previous.as_ptr(), current.as_ptr(), width, height, width, 4, 1,
                dx.as_mut_ptr(), dy.as_mut_ptr(), sad.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(dx[0], 1);
        assert_eq!(dy[0], 0);
        assert_eq!(sad[0], 0);
    }
}
