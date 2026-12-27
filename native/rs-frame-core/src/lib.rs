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
}
