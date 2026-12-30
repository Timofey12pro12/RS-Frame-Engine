//! RS Frame Core: portable CPU reference primitives.
//! This crate does not capture Minecraft frames or access EGL/Vulkan.

use core::slice;

#[no_mangle]
pub extern "C" fn rsfe_core_abi_version() -> u32 { 5 }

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



/// Convert RGBA8 pixels to an 8-bit luma plane using integer BT.601-like weights.
/// Independent byte strides are supported; output padding is left untouched.
#[no_mangle]
pub unsafe extern "C" fn rsfe_rgba8_to_luma_u8(
    rgba: *const u8, width: usize, height: usize, rgba_stride: usize,
    luma: *mut u8, luma_stride: usize,
) -> i32 {
    if rgba.is_null() || luma.is_null() { return -1; }
    if width == 0 || height == 0 || width > isize::MAX as usize || height > isize::MAX as usize { return -2; }
    let Some(rgba_row_bytes) = width.checked_mul(4) else { return -2; };
    if rgba_stride < rgba_row_bytes || luma_stride < width
        || rgba_stride > isize::MAX as usize || luma_stride > isize::MAX as usize { return -2; }
    let Some(input_len) = rgba_stride.checked_mul(height) else { return -2; };
    let Some(output_len) = luma_stride.checked_mul(height) else { return -2; };
    if input_len > isize::MAX as usize || output_len > isize::MAX as usize { return -2; }
    let input = slice::from_raw_parts(rgba, input_len);
    let output = slice::from_raw_parts_mut(luma, output_len);
    for y in 0..height {
        for x in 0..width {
            let offset = y * rgba_stride + x * 4;
            let red = input[offset] as u32;
            let green = input[offset + 1] as u32;
            let blue = input[offset + 2] as u32;
            output[y * luma_stride + x] = ((54 * red + 183 * green + 19 * blue) >> 8) as u8;
        }
    }
    0
}

/// Downsample a grayscale plane with a box average. Edge blocks use only
/// source pixels that exist, so odd dimensions are supported.
/// Output dimensions are ceil(width/factor) by ceil(height/factor).
/// factor is restricted to 2..=4; output row padding is preserved.
/// Input and output allocations must not overlap.
#[no_mangle]
pub unsafe extern "C" fn rsfe_downsample_luma_box_u8(
    input: *const u8,
    width: usize,
    height: usize,
    input_stride: usize,
    factor: usize,
    output: *mut u8,
    output_stride: usize,
) -> i32 {
    if input.is_null() || output.is_null() { return -1; }
    if width == 0 || height == 0 || width > isize::MAX as usize
        || height > isize::MAX as usize || !(2..=4).contains(&factor)
        || input_stride < width || input_stride > isize::MAX as usize {
        return -2;
    }
    let output_width = width.div_ceil(factor);
    let output_height = height.div_ceil(factor);
    if output_stride < output_width || output_stride > isize::MAX as usize {
        return -2;
    }
    let Some(input_len) = input_stride.checked_mul(height) else { return -2; };
    let Some(output_len) = output_stride.checked_mul(output_height) else { return -2; };
    if input_len > isize::MAX as usize || output_len > isize::MAX as usize {
        return -2;
    }

    let source = slice::from_raw_parts(input, input_len);
    let destination = slice::from_raw_parts_mut(output, output_len);
    for out_y in 0..output_height {
        let start_y = out_y * factor;
        let end_y = (start_y + factor).min(height);
        for out_x in 0..output_width {
            let start_x = out_x * factor;
            let end_x = (start_x + factor).min(width);
            let mut sum = 0u32;
            let mut count = 0u32;
            for y in start_y..end_y {
                for x in start_x..end_x {
                    sum += source[y * input_stride + x] as u32;
                    count += 1;
                }
            }
            destination[out_y * output_stride + out_x] =
                ((sum + count / 2) / count) as u8;
        }
    }
    0
}

/// Calculate global mean absolute luma difference and the changed-pixel ratio.
/// out_changed_permille is in 0..=1000; pixel_threshold must be 1..=255.
#[no_mangle]
pub unsafe extern "C" fn rsfe_measure_scene_change_u8(
    previous: *const u8, current: *const u8,
    width: usize, height: usize, stride: usize, pixel_threshold: u8,
    out_mean_sad: *mut u32, out_changed_permille: *mut u32,
) -> i32 {
    if previous.is_null() || current.is_null() || out_mean_sad.is_null() || out_changed_permille.is_null() { return -1; }
    if width == 0 || height == 0 || stride < width || pixel_threshold == 0
        || width > isize::MAX as usize || height > isize::MAX as usize
        || stride > isize::MAX as usize { return -2; }
    let Some(required_len) = stride.checked_mul(height) else { return -2; };
    let Some(pixel_count) = width.checked_mul(height) else { return -2; };
    if required_len > isize::MAX as usize || pixel_count == 0 { return -2; }
    let a = slice::from_raw_parts(previous, required_len);
    let b = slice::from_raw_parts(current, required_len);
    let mut difference_sum = 0u128;
    let mut changed_pixels = 0u64;
    for y in 0..height {
        for x in 0..width {
            let difference = a[y * stride + x].abs_diff(b[y * stride + x]) as u64;
            difference_sum += difference as u128;
            if difference >= pixel_threshold as u64 { changed_pixels += 1; }
        }
    }
    *out_mean_sad = (difference_sum / pixel_count as u128).min(u32::MAX as u128) as u32;
    *out_changed_permille = ((changed_pixels as u128 * 1000) / pixel_count as u128) as u32;
    0
}

/// Estimate integer block motion from previous to current grayscale frames.
///
/// Both images are tightly packed rows with the supplied stride (stride >= width).
/// The output arrays must hold ceil(width/block_size) * ceil(height/block_size)
/// entries and must not overlap each other or either input image. dx/dy are
/// pixel offsets; sad is the mean absolute difference.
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
                    // Use checked signed offsets instead of casting large
                    // coordinates to isize and adding the search delta. This
                    // keeps the edge arithmetic defined even near address limits.
                    let Some(sx) = x0.checked_add_signed(dx) else { continue; };
                    let Some(sy) = y0.checked_add_signed(dy) else { continue; };
                    if sx > width - bw || sy > height - bh {
                        continue;
                    }
                    let mut sad = 0u64;
                    // SAD is non-negative. Once a candidate cannot beat the
                    // current best, stop scanning its remaining pixels.
                    'rows: for row in 0..bh {
                        let a_start = (y0 + row) * stride + x0;
                        let b_start = (sy + row) * stride + sx;
                        for col in 0..bw {
                            sad += prev[a_start + col].abs_diff(curr[b_start + col]) as u64;
                            if sad >= best_sad {
                                break 'rows;
                            }
                        }
                    }
                    if sad < best_sad {
                        best_sad = sad;
                        best_dx = dx as i16;
                        best_dy = dy as i16;
                    }
                }
            }
            // The estimator's convention is destination minus source:
            // positive values mean the matched content moved right/down.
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




/// Fast bounded block-motion estimate using a coarse-to-fine 8-neighbour search.
///
/// This is an approximate alternative to the exhaustive reference estimator.
/// It evaluates at most eight candidates per search scale and never searches
/// outside search_radius. It can miss motion in repetitive textures or local
/// minima; callers should use SAD and scene-change metrics to reject weak fields.
#[no_mangle]
pub unsafe extern "C" fn rsfe_estimate_motion_fast_u8(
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
    let Some(vector_bytes) = block_count.checked_mul(core::mem::size_of::<i16>()) else { return -2; };
    let Some(sad_bytes) = block_count.checked_mul(core::mem::size_of::<u32>()) else { return -2; };
    if vector_bytes > isize::MAX as usize || sad_bytes > isize::MAX as usize { return -2; }
    let dx_out = slice::from_raw_parts_mut(out_dx, block_count);
    let dy_out = slice::from_raw_parts_mut(out_dy, block_count);
    let sad_out = slice::from_raw_parts_mut(out_sad, block_count);

    let mut step = 1usize;
    while step.saturating_mul(2) <= search_radius { step *= 2; }
    let directions: [(isize, isize); 8] = [
        (-1, -1), (0, -1), (1, -1), (-1, 0),
        (1, 0), (-1, 1), (0, 1), (1, 1),
    ];

    let mut index = 0usize;
    for by in 0..blocks_y {
        for bx in 0..blocks_x {
            let x0 = bx * block_size;
            let y0 = by * block_size;
            let bw = block_size.min(width - x0);
            let bh = block_size.min(height - y0);
            let mut best_dx = 0isize;
            let mut best_dy = 0isize;
            let mut best_sad = block_sad(prev, curr, stride, x0, y0, x0, y0, bw, bh, u64::MAX);

            let mut scale = step;
            while scale > 0 {
                for (offset_x, offset_y) in directions {
                    let candidate_dx = best_dx + offset_x * scale as isize;
                    let candidate_dy = best_dy + offset_y * scale as isize;
                    if candidate_dx.abs() > search_radius as isize
                        || candidate_dy.abs() > search_radius as isize { continue; }
                    let Some(sx) = x0.checked_add_signed(candidate_dx) else { continue; };
                    let Some(sy) = y0.checked_add_signed(candidate_dy) else { continue; };
                    if sx > width - bw || sy > height - bh { continue; }
                    let candidate_sad = block_sad(
                        prev, curr, stride, x0, y0, sx, sy, bw, bh, best_sad
                    );
                    if candidate_sad < best_sad {
                        best_sad = candidate_sad;
                        best_dx = candidate_dx;
                        best_dy = candidate_dy;
                    }
                }
                scale /= 2;
            }

            dx_out[index] = best_dx as i16;
            dy_out[index] = best_dy as i16;
            sad_out[index] = (best_sad / (bw * bh) as u64).min(u32::MAX as u64) as u32;
            index += 1;
        }
    }
    0
}

fn block_sad(
    previous: &[u8],
    current: &[u8],
    stride: usize,
    previous_x: usize,
    previous_y: usize,
    current_x: usize,
    current_y: usize,
    block_width: usize,
    block_height: usize,
    cutoff: u64,
) -> u64 {
    let mut sad = 0u64;
    'rows: for row in 0..block_height {
        let previous_start = (previous_y + row) * stride + previous_x;
        let current_start = (current_y + row) * stride + current_x;
        for column in 0..block_width {
            sad += previous[previous_start + column].abs_diff(current[current_start + column]) as u64;
            if sad >= cutoff { break 'rows; }
        }
    }
    sad
}


/// Validate forward/backward block vectors with destination-aware round-trip consistency.
///
/// The backward vector is sampled from the block containing the forward vector's
/// destination point, not from the source block's original index. This matters
/// at moving-object boundaries: forward and backward fields live on different
/// image grids after motion. Out-of-frame destinations and unreliable reverse
/// matches are rejected. This remains a conservative block-level visibility
/// heuristic, not a complete depth-aware occlusion model.
#[no_mangle]
pub unsafe extern "C" fn rsfe_validate_bidirectional_motion_u8(
    forward_dx: *const i16,
    forward_dy: *const i16,
    forward_sad: *const u32,
    backward_dx: *const i16,
    backward_dy: *const i16,
    backward_sad: *const u32,
    width: usize,
    height: usize,
    block_size: usize,
    max_sad: u32,
    max_roundtrip_error: u16,
    out_valid: *mut u8,
) -> i32 {
    if forward_dx.is_null() || forward_dy.is_null() || forward_sad.is_null()
        || backward_dx.is_null() || backward_dy.is_null() || backward_sad.is_null()
        || out_valid.is_null() { return -1; }
    if width == 0 || height == 0 || width > isize::MAX as usize
        || height > isize::MAX as usize || !(4..=32).contains(&block_size) {
        return -2;
    }
    let blocks_x = width.div_ceil(block_size);
    let blocks_y = height.div_ceil(block_size);
    let Some(block_count) = blocks_x.checked_mul(blocks_y) else { return -2; };
    let Some(vector_bytes) = block_count.checked_mul(core::mem::size_of::<i16>()) else { return -2; };
    let Some(sad_bytes) = block_count.checked_mul(core::mem::size_of::<u32>()) else { return -2; };
    if vector_bytes > isize::MAX as usize || sad_bytes > isize::MAX as usize {
        return -2;
    }

    let fdx = slice::from_raw_parts(forward_dx, block_count);
    let fdy = slice::from_raw_parts(forward_dy, block_count);
    let fsad = slice::from_raw_parts(forward_sad, block_count);
    let bdx = slice::from_raw_parts(backward_dx, block_count);
    let bdy = slice::from_raw_parts(backward_dy, block_count);
    let bsad = slice::from_raw_parts(backward_sad, block_count);
    let valid = slice::from_raw_parts_mut(out_valid, block_count);

    for by in 0..blocks_y {
        for bx in 0..blocks_x {
            let index = by * blocks_x + bx;
            if fsad[index] == u32::MAX || fsad[index] > max_sad {
                valid[index] = 0;
                continue;
            }

            let block_start_x = bx * block_size;
            let block_start_y = by * block_size;
            let block_width = block_size.min(width - block_start_x);
            let block_height = block_size.min(height - block_start_y);
            let source_x = block_start_x + (block_width - 1) / 2;
            let source_y = block_start_y + (block_height - 1) / 2;
            let destination_x = source_x as i64 + fdx[index] as i64;
            let destination_y = source_y as i64 + fdy[index] as i64;
            if destination_x < 0 || destination_y < 0
                || destination_x >= width as i64 || destination_y >= height as i64 {
                valid[index] = 0;
                continue;
            }

            let destination_bx = destination_x as usize / block_size;
            let destination_by = destination_y as usize / block_size;
            let backward_index = destination_by * blocks_x + destination_bx;
            if bsad[backward_index] == u32::MAX || bsad[backward_index] > max_sad {
                valid[index] = 0;
                continue;
            }

            let error_x = (fdx[index] as i32 + bdx[backward_index] as i32).abs();
            let error_y = (fdy[index] as i32 + bdy[backward_index] as i32).abs();
            valid[index] = if error_x + error_y <= max_roundtrip_error as i32 { 1 } else { 0 };
        }
    }
    0
}


/// Apply a bidirectional validity mask to a motion SAD array in place.
///
/// Invalid blocks receive u32::MAX, which the midpoint reconstruction already
/// treats as an unreliable block and replaces with cross-dissolve fallback.
#[no_mangle]
pub unsafe extern "C" fn rsfe_apply_motion_validity_mask_u8(
    motion_sad: *mut u32,
    motion_valid: *const u8,
    block_count: usize,
) -> i32 {
    if motion_sad.is_null() || motion_valid.is_null() { return -1; }
    if block_count == 0 || block_count > isize::MAX as usize { return -2; }
    let Some(required_bytes) = block_count.checked_mul(core::mem::size_of::<u32>()) else { return -2; };
    if required_bytes > isize::MAX as usize { return -2; }
    let sad = slice::from_raw_parts_mut(motion_sad, block_count);
    let valid = slice::from_raw_parts(motion_valid, block_count);
    for i in 0..block_count {
        if valid[i] == 0 { sad[i] = u32::MAX; }
    }
    0
}

/// Reconstruct an RGBA8 midpoint using a block motion field.
///
/// Motion vectors use the same convention as rsfe_estimate_motion_u8:
/// positive dx/dy means content moved right/down from frame_a to frame_b.
/// The motion field is bilinearly interpolated between block centres.
/// Blocks whose interpolated mean SAD exceeds max_sad fall back to a
/// same-pixel cross-dissolve. If either warped sample leaves the image,
/// that pixel also falls back to cross-dissolve.
///
/// All image buffers use the same byte stride (stride >= width * 4).
/// motion_count must equal ceil(width/block_size) * ceil(height/block_size).
/// Input/output and motion/output buffers must be valid and non-overlapping.
/// This is an experimental CPU reference; it is not occlusion-aware and is
/// not suitable for synchronous full-resolution mobile rendering.
///
/// Returns 0 on success, -1 for null pointers, -2 for invalid dimensions/limits.
#[no_mangle]
pub unsafe extern "C" fn rsfe_interpolate_midpoint_rgba8(
    frame_a: *const u8,
    frame_b: *const u8,
    width: usize,
    height: usize,
    stride: usize,
    block_size: usize,
    motion_dx: *const i16,
    motion_dy: *const i16,
    motion_sad: *const u32,
    motion_count: usize,
    max_sad: u32,
    output: *mut u8,
) -> i32 {
    if frame_a.is_null() || frame_b.is_null() || motion_dx.is_null()
        || motion_dy.is_null() || motion_sad.is_null() || output.is_null() {
        return -1;
    }
    if width == 0 || height == 0 || width > isize::MAX as usize
        || height > isize::MAX as usize || !(4..=32).contains(&block_size) {
        return -2;
    }
    let Some(row_bytes) = width.checked_mul(4) else { return -2; };
    if stride < row_bytes || stride > isize::MAX as usize { return -2; }
    let Some(image_len) = stride.checked_mul(height) else { return -2; };
    if image_len > isize::MAX as usize { return -2; }

    let blocks_x = width.div_ceil(block_size);
    let blocks_y = height.div_ceil(block_size);
    let Some(expected_motion_count) = blocks_x.checked_mul(blocks_y) else { return -2; };
    let Some(dx_bytes) = expected_motion_count.checked_mul(core::mem::size_of::<i16>()) else { return -2; };
    let Some(sad_bytes) = expected_motion_count.checked_mul(core::mem::size_of::<u32>()) else { return -2; };
    if motion_count != expected_motion_count || dx_bytes > isize::MAX as usize
        || sad_bytes > isize::MAX as usize {
        return -2;
    }

    let a = slice::from_raw_parts(frame_a, image_len);
    let b = slice::from_raw_parts(frame_b, image_len);
    let dx = slice::from_raw_parts(motion_dx, expected_motion_count);
    let dy = slice::from_raw_parts(motion_dy, expected_motion_count);
    let sad = slice::from_raw_parts(motion_sad, expected_motion_count);
    let out = slice::from_raw_parts_mut(output, image_len);

    for y in 0..height {
        for x in 0..width {
            let grid_x = ((x as f64 + 0.5) / block_size as f64 - 0.5)
                .clamp(0.0, blocks_x.saturating_sub(1) as f64);
            let grid_y = ((y as f64 + 0.5) / block_size as f64 - 0.5)
                .clamp(0.0, blocks_y.saturating_sub(1) as f64);
            let x0 = grid_x.floor() as usize;
            let y0 = grid_y.floor() as usize;
            let x1 = (x0 + 1).min(blocks_x - 1);
            let y1 = (y0 + 1).min(blocks_y - 1);
            let tx = grid_x - x0 as f64;
            let ty = grid_y - y0 as f64;

            let i00 = y0 * blocks_x + x0;
            let i10 = y0 * blocks_x + x1;
            let i01 = y1 * blocks_x + x0;
            let i11 = y1 * blocks_x + x1;
            let weights = [
                (1.0 - tx) * (1.0 - ty),
                tx * (1.0 - ty),
                (1.0 - tx) * ty,
                tx * ty,
            ];
            let indices = [i00, i10, i01, i11];
            let mut vector_x = 0.0f64;
            let mut vector_y = 0.0f64;
            let mut block_error = 0.0f64;
            let mut valid_weight = 0.0f64;
            for k in 0..4 {
                let index = indices[k];
                // u32::MAX marks blocks for which the motion estimator found no valid candidate.
                if sad[index] == u32::MAX || weights[k] <= 0.0 {
                    continue;
                }
                vector_x += dx[index] as f64 * weights[k];
                vector_y += dy[index] as f64 * weights[k];
                block_error += sad[index] as f64 * weights[k];
                valid_weight += weights[k];
            }
            let motion_valid = valid_weight > 0.0;
            if motion_valid {
                vector_x /= valid_weight;
                vector_y /= valid_weight;
                block_error /= valid_weight;
            }

            let sample_a = if motion_valid && block_error <= max_sad as f64 {
                sample_rgba_bilinear(
                    a, width, height, stride,
                    x as f64 - vector_x * 0.5,
                    y as f64 - vector_y * 0.5,
                )
            } else {
                None
            };
            let sample_b = if motion_valid && block_error <= max_sad as f64 {
                sample_rgba_bilinear(
                    b, width, height, stride,
                    x as f64 + vector_x * 0.5,
                    y as f64 + vector_y * 0.5,
                )
            } else {
                None
            };

            let offset = y * stride + x * 4;
            for channel in 0..4 {
                let value = match (sample_a, sample_b) {
                    (Some(left), Some(right)) => (left[channel] + right[channel]) * 0.5,
                    _ => (a[offset + channel] as f64 + b[offset + channel] as f64) * 0.5,
                };
                out[offset + channel] = value.round().clamp(0.0, 255.0) as u8;
            }
        }
    }
    0
}

fn sample_rgba_bilinear(
    image: &[u8],
    width: usize,
    height: usize,
    stride: usize,
    x: f64,
    y: f64,
) -> Option<[f64; 4]> {
    if !x.is_finite() || !y.is_finite()
        || x < 0.0 || y < 0.0
        || x > (width - 1) as f64 || y > (height - 1) as f64 {
        return None;
    }
    let x0 = x.floor() as usize;
    let y0 = y.floor() as usize;
    let x1 = (x0 + 1).min(width - 1);
    let y1 = (y0 + 1).min(height - 1);
    let tx = x - x0 as f64;
    let ty = y - y0 as f64;
    let mut result = [0.0f64; 4];
    for channel in 0..4 {
        let p00 = image[y0 * stride + x0 * 4 + channel] as f64;
        let p10 = image[y0 * stride + x1 * 4 + channel] as f64;
        let p01 = image[y1 * stride + x0 * 4 + channel] as f64;
        let p11 = image[y1 * stride + x1 * 4 + channel] as f64;
        let top = p00 + (p10 - p00) * tx;
        let bottom = p01 + (p11 - p01) * tx;
        result[channel] = top + (bottom - top) * ty;
    }
    Some(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn converts_rgba_to_luma_and_preserves_padding() {
        let rgba = [255u8,0,0,255, 0,255,0,255, 99,99,99,99,
                    0,0,255,255, 255,255,255,255, 88,88,88,88];
        let mut luma = [77u8; 6];
        let status = unsafe { rsfe_rgba8_to_luma_u8(rgba.as_ptr(), 2, 2, 12, luma.as_mut_ptr(), 3) };
        assert_eq!(status, 0);
        assert_eq!(luma, [53,182,77,18,255,77]);
    }

    #[test]
    fn box_downsample_handles_odd_dimensions_and_padding() {
        let input = [
            10u8, 20, 30, 40, 91,
            50, 60, 70, 80, 92,
            90, 100, 110, 120, 93,
        ];
        let mut output = [0xEEu8; 6];
        let status = unsafe {
            rsfe_downsample_luma_box_u8(
                input.as_ptr(), 4, 3, 5, 2, output.as_mut_ptr(), 3
            )
        };
        assert_eq!(status, 0);
        assert_eq!(output, [35, 55, 0xEE, 95, 115, 0xEE]);
    }

    #[test]
    fn box_downsample_rejects_invalid_factor() {
        let input = [1u8; 4];
        let mut output = [0u8; 1];
        let status = unsafe {
            rsfe_downsample_luma_box_u8(
                input.as_ptr(), 2, 2, 2, 1, output.as_mut_ptr(), 1
            )
        };
        assert_eq!(status, -2);
    }

    #[test]
    fn scene_change_reports_mean_and_changed_pixel_ratio() {
        let previous = [10u8,10,10,10,200,200];
        let current = [10u8,20,40,10,200,0];
        let mut mean = 0u32;
        let mut changed = 0u32;
        let status = unsafe { rsfe_measure_scene_change_u8(previous.as_ptr(), current.as_ptr(), 3, 2, 3, 10, &mut mean, &mut changed) };
        assert_eq!(status, 0);
        assert_eq!(mean, 40);
        assert_eq!(changed, 333);
    }

    #[test]
    fn rejects_invalid_luma_stride_before_dereferencing() {
        let input = 1usize as *const u8;
        let output = 1usize as *mut u8;
        let status = unsafe { rsfe_rgba8_to_luma_u8(input, 4, 2, 15, output, 4) };
        assert_eq!(status, -2);
    }

    #[test]
    fn rejects_zero_scene_change_threshold() {
        let input = [0u8; 4];
        let mut mean = 0u32;
        let mut changed = 0u32;
        let status = unsafe { rsfe_measure_scene_change_u8(input.as_ptr(), input.as_ptr(), 2, 2, 2, 0, &mut mean, &mut changed) };
        assert_eq!(status, -2);
    }


    #[test]
    fn reports_current_abi_version() {
        assert_eq!(rsfe_core_abi_version(), 5);
    }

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
    fn midpoint_reconstruction_preserves_static_image() {
        let frame = [10u8, 20, 30, 255, 40, 50, 60, 255,
                     70, 80, 90, 255, 100, 110, 120, 255];
        let dx = [0i16];
        let dy = [0i16];
        let sad = [0u32];
        let mut output = [0u8; 16];
        let status = unsafe {
            rsfe_interpolate_midpoint_rgba8(
                frame.as_ptr(), frame.as_ptr(), 2, 2, 8, 4,
                dx.as_ptr(), dy.as_ptr(), sad.as_ptr(), 1, 0,
                output.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(output, frame);
    }

    #[test]
    fn invalid_motion_blocks_fall_back_to_cross_dissolve() {
        let frame_a = [0u8, 0, 0, 255];
        let frame_b = [100u8, 100, 100, 255];
        let dx = [0i16];
        let dy = [0i16];
        let sad = [u32::MAX];
        let mut output = [0u8; 4];
        let status = unsafe {
            rsfe_interpolate_midpoint_rgba8(
                frame_a.as_ptr(), frame_b.as_ptr(), 1, 1, 4, 4,
                dx.as_ptr(), dy.as_ptr(), sad.as_ptr(), 1, u32::MAX,
                output.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(output, [50, 50, 50, 255]);
    }

    #[test]
    fn rejects_wrong_motion_field_size() {
        let frame = [0u8; 8 * 4 * 4];
        let dx = [0i16];
        let dy = [0i16];
        let sad = [0u32];
        let mut output = [0u8; 8 * 4 * 4];
        let status = unsafe {
            rsfe_interpolate_midpoint_rgba8(
                frame.as_ptr(), frame.as_ptr(), 8, 4, 32, 4,
                dx.as_ptr(), dy.as_ptr(), sad.as_ptr(), 1, 8,
                output.as_mut_ptr()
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
    #[test]
    fn validity_mask_marks_rejected_blocks_for_reconstruction_fallback() {
        let mut sad = [3u32, 4, 5];
        let valid = [1u8, 0, 1];
        let status = unsafe { rsfe_apply_motion_validity_mask_u8(sad.as_mut_ptr(), valid.as_ptr(), 3) };
        assert_eq!(status, 0);
        assert_eq!(sad, [3, u32::MAX, 5]);
    }

    #[test]
    fn validity_mask_rejects_zero_block_count() {
        let mut sad = [0u32];
        let valid = [1u8];
        let status = unsafe { rsfe_apply_motion_validity_mask_u8(sad.as_mut_ptr(), valid.as_ptr(), 0) };
        assert_eq!(status, -2);
    }

    #[test]
    fn bidirectional_validation_samples_backward_vector_at_forward_destination() {
        // Three source blocks move right by one block. Their reverse vectors
        // are stored in the destination blocks, not at the original indices.
        let forward_dx = [4i16, 4, 4, 4];
        let forward_dy = [0i16; 4];
        let forward_sad = [2u32; 4];
        let backward_dx = [0i16, -4, -4, -4];
        let backward_dy = [0i16; 4];
        let backward_sad = [2u32; 4];
        let mut valid = [9u8; 4];
        let status = unsafe {
            rsfe_validate_bidirectional_motion_u8(
                forward_dx.as_ptr(), forward_dy.as_ptr(), forward_sad.as_ptr(),
                backward_dx.as_ptr(), backward_dy.as_ptr(), backward_sad.as_ptr(),
                16, 4, 4, 8, 0, valid.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(valid, [1, 1, 1, 0]);
    }

    #[test]
    fn bidirectional_validation_rejects_invalid_dimensions() {
        let value_i16 = [0i16];
        let value_u32 = [0u32];
        let mut valid = [0u8];
        let status = unsafe {
            rsfe_validate_bidirectional_motion_u8(
                value_i16.as_ptr(), value_i16.as_ptr(), value_u32.as_ptr(),
                value_i16.as_ptr(), value_i16.as_ptr(), value_u32.as_ptr(),
                0, 4, 4, 8, 1, valid.as_mut_ptr()
            )
        };
        assert_eq!(status, -2);
    }

    #[test]
    fn fast_motion_search_finds_small_horizontal_translation() {
        let width = 8usize;
        let height = 4usize;
        let mut previous = [0u8; 32];
        let mut current = [0u8; 32];
        for y in 0..height {
            for x in 0..width {
                previous[y * width + x] = ((x * 31 + y * 17 + x * y * 3) % 251) as u8;
                current[y * width + x] = if x == 0 { 0 } else { previous[y * width + x - 1] };
            }
        }
        let mut dx = [0i16; 2];
        let mut dy = [0i16; 2];
        let mut sad = [u32::MAX; 2];
        let status = unsafe {
            rsfe_estimate_motion_fast_u8(
                previous.as_ptr(), current.as_ptr(), width, height, width, 4, 2,
                dx.as_mut_ptr(), dy.as_mut_ptr(), sad.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(dx[0], 1);
        assert_eq!(dy[0], 0);
        assert_eq!(sad[0], 0);
    }

    #[test]
    fn fast_motion_search_zero_radius_returns_zero_vectors() {
        let frame = [42u8; 64];
        let mut dx = [7i16; 4];
        let mut dy = [7i16; 4];
        let mut sad = [u32::MAX; 4];
        let status = unsafe {
            rsfe_estimate_motion_fast_u8(
                frame.as_ptr(), frame.as_ptr(), 8, 8, 8, 4, 0,
                dx.as_mut_ptr(), dy.as_mut_ptr(), sad.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(dx, [0; 4]);
        assert_eq!(dy, [0; 4]);
        assert_eq!(sad, [0; 4]);
    }

    #[test]
    fn motion_estimator_respects_padded_grayscale_rows() {
        let width = 4usize;
        let height = 2usize;
        let stride = 6usize;
        let previous = [
            10u8, 20, 30, 40, 201, 202,
            50, 60, 70, 80, 203, 204,
        ];
        let current = previous;
        let mut dx = [99i16];
        let mut dy = [99i16];
        let mut sad = [u32::MAX];
        let status = unsafe {
            rsfe_estimate_motion_u8(
                previous.as_ptr(), current.as_ptr(), width, height, stride, 4, 0,
                dx.as_mut_ptr(), dy.as_mut_ptr(), sad.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(dx, [0]);
        assert_eq!(dy, [0]);
        assert_eq!(sad, [0]);
    }

    #[test]
    fn non_finite_blend_weight_defaults_to_midpoint() {
        let a = [0u8, 10, 20, 255];
        let b = [100u8, 110, 120, 255];
        let mut output = [0u8; 4];
        let status = unsafe {
            rsfe_blend_rgba8(a.as_ptr(), b.as_ptr(), output.as_mut_ptr(), 1, f32::NAN)
        };
        assert_eq!(status, 0);
        assert_eq!(output, [50, 60, 70, 255]);
    }

    #[test]
    fn midpoint_reconstruction_tracks_uniform_horizontal_motion() {
        let width = 8usize;
        let height = 4usize;
        let stride = width * 4;
        let mut frame_a = vec![0u8; stride * height];
        let mut frame_b = vec![0u8; stride * height];
        for y in 0..height {
            for x in 0..width {
                let value_a = (x * 20) as u8;
                let value_b = (x.saturating_sub(1) * 20) as u8;
                let offset = y * stride + x * 4;
                frame_a[offset..offset + 4].copy_from_slice(&[value_a, value_a, value_a, 255]);
                frame_b[offset..offset + 4].copy_from_slice(&[value_b, value_b, value_b, 255]);
            }
        }
        // Two 4x4 blocks; the content moved one pixel to the right.
        let dx = [1i16, 1i16];
        let dy = [0i16, 0i16];
        let sad = [0u32, 0u32];
        let mut output = vec![0u8; stride * height];
        let status = unsafe {
            rsfe_interpolate_midpoint_rgba8(
                frame_a.as_ptr(), frame_b.as_ptr(), width, height, stride, 4,
                dx.as_ptr(), dy.as_ptr(), sad.as_ptr(), 2, 0, output.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        // At x=3, midpoint warping samples x=2.5 in A and x=3.5 in B.
        // Both represent the same moving-scene intensity (50).
        assert_eq!(&output[3 * 4..3 * 4 + 3], &[50, 50, 50]);
    }

    #[test]
    fn midpoint_reconstruction_preserves_row_padding() {
        let frame_a = [10u8, 20, 30, 255, 91, 92, 93, 94,
                       40, 50, 60, 255, 81, 82, 83, 84];
        let frame_b = frame_a;
        let dx = [0i16];
        let dy = [0i16];
        let sad = [0u32];
        let mut output = [0xEEu8; 16];
        let status = unsafe {
            rsfe_interpolate_midpoint_rgba8(
                frame_a.as_ptr(), frame_b.as_ptr(), 1, 2, 8, 4,
                dx.as_ptr(), dy.as_ptr(), sad.as_ptr(), 1, 0,
                output.as_mut_ptr()
            )
        };
        assert_eq!(status, 0);
        assert_eq!(&output[0..4], &[10, 20, 30, 255]);
        assert_eq!(&output[8..12], &[40, 50, 60, 255]);
        assert_eq!(&output[4..8], &[0xEE; 4]);
        assert_eq!(&output[12..16], &[0xEE; 4]);
    }

    #[test]
    fn rejects_zero_dimensions_before_dereferencing() {
        let pointer = 1usize as *const u8;
        let motion = 1usize as *const i16;
        let sad = 1usize as *const u32;
        let output = 1usize as *mut u8;
        let status = unsafe {
            rsfe_interpolate_midpoint_rgba8(
                pointer, pointer, 0, 1, 4, 4,
                motion, motion, sad, 1, 8, output
            )
        };
        assert_eq!(status, -2);
    }

}
