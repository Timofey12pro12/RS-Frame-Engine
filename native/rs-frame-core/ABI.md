# RS Frame Core C ABI contract

ABI version: `5` (`RSFE_CORE_ABI_VERSION`, `rsfe_core_abi_version()`).

This document describes the native reference library only. It is not a promise that the functions are connected to Minecraft or that they are fast enough for real-time use.

## Return codes

| Code | Constant | Meaning |
|---:|---|---|
| 0 | `RSFE_STATUS_OK` | Operation completed |
| -1 | `RSFE_STATUS_NULL_POINTER` | A required pointer is null |
| -2 | `RSFE_STATUS_INVALID_ARGUMENT` | Invalid dimensions, stride, block size, count, or checked-size overflow |

## Functions

### `rsfe_rgba8_to_luma_u8`

Converts RGBA8 pixels into an 8-bit luma plane using integer weights `(54R + 183G + 19B) >> 8`. Input and output use independent byte strides; only visible output pixels are written and row padding is preserved. Alpha is ignored. This prepares a compact grayscale input for motion estimation, but the conversion is not yet connected to the Minecraft capture path.

### rsfe_downsample_luma_box_u8

Box-averages a grayscale plane by an integer factor from 2 through 4. Output dimensions are ceil(width / factor) by ceil(height / factor). Partial edge blocks on odd image dimensions average only the source pixels that exist. Input and output have independent byte strides; only visible output pixels are written and output row padding is preserved. Input and output allocations must not overlap. This reduces the spatial workload for later motion analysis, but also removes detail and requires motion vectors to be scaled back to source-frame coordinates by the caller.

### `rsfe_measure_scene_change_u8`

Computes global mean absolute difference and the fraction of pixels whose luma difference meets a caller-supplied threshold. The changed-pixel ratio is returned in permille (0–1000). This is a low-cost signal for detecting abrupt visual changes; it is not semantic scene recognition and should be combined with temporal stability checks before rejecting a motion field.

### `rsfe_blend_rgba8`

Cross-dissolves two tightly packed RGBA8 images. `pixel_count` counts pixels, not bytes. The blend weight is clamped to [0, 1]; a non-finite weight defaults to 0.5. This function does not compensate for motion and can create double images.

### `rsfe_estimate_motion_u8`

Runs exhaustive integer block matching on two grayscale images. Rows use the supplied byte stride. Block size is restricted to 4–32 pixels and search radius to 0–32 pixels. Output arrays contain one dx, dy, and mean absolute difference value per block, in row-major order.

The vector convention is source-to-destination: positive dx/dy means the content moved right/down from the previous image to the current image. Candidate coordinates use checked signed offsets to avoid integer overflow at image boundaries. For each candidate, SAD accumulation stops once it cannot improve the current best match. The routine is still a correctness-oriented exhaustive CPU reference, not a real-time optical-flow implementation.

### `rsfe_interpolate_midpoint_rgba8`

Consumes two RGBA8 frames and the motion field, bilinearly interpolates vectors between block centres, warps both images toward the temporal midpoint, and averages the warped samples. If the motion field is invalid, the interpolated error exceeds `max_sad`, or either warped sample leaves the image, that pixel falls back to same-coordinate cross-dissolve.

All image rows use the same byte stride, which must be at least `width * 4`. Only the visible `width * 4` bytes of each output row are written; row padding is left unchanged. `motion_count` must exactly equal `ceil(width / block_size) * ceil(height / block_size)`.

This method is not occlusion-aware. Disocclusions, motion boundaries, inaccurate block vectors, camera motion, transparency, and scene cuts can produce ghosting or tearing. It is an experimental CPU reference and must not be run synchronously at full resolution on the mobile render thread.

## Android JNI adapter

The source adapter is in `android/jni_bridge.c`, with the Java facade in
`com.rs.frameengine.NativeFrameCore`. It exposes the ABI through direct
`ByteBuffer` arguments and checks capacities, dimensions, strides, alignment,
and output/input overlap before forwarding calls. The Java facade loads
`rs_frame_jni` only when its explicit `load()` method is called and accepts
only ABI version 4. The CMake target expects a separately built
`android/prebuilt/<ANDROID_ABI>/librs_frame_core.so`; both shared libraries
must be packaged by the host Android application.

This is source scaffolding only. No native build, JNI invocation, Android
packaging, or launcher class-loader validation has been performed. The Java
facade is not connected to the GPU readback or render loop.

## Memory and threading contract

- Every non-null pointer must reference a readable or writable allocation of the required length for the full duration of the call.
- Typed motion pointers must satisfy their Rust/C alignment requirements.
- Input buffers must not overlap output buffers. The three motion output arrays must not overlap each other or either input. Motion input arrays must not overlap the reconstruction output.
- The caller is responsible for allocation capacity; the ABI can validate arithmetic and declared counts, but cannot discover the actual allocation size behind a raw pointer.
- Functions are synchronous and have no internal worker pool, cancellation, GPU interop, or global mutable state. The Java `FrameAnalysisWorker` is a separate caller-side scaffold: it owns its direct buffers, permits one active job, drops submissions while busy instead of queueing stale frames, and caps its workspace at 32 MiB, and uses the ABI's forward/backward validation and confidence-mask functions after the two motion searches. It then scales the half-resolution vectors and invokes the midpoint reconstruction routine into a third worker-owned RGBA buffer. The settings toggle attempts the explicit Java load; the client tick submits each new readback pair once. It does not change the native ABI or retain pointers after a call returns. The reconstructed output is diagnostic only and is not presented.
- Callers may run independent invocations concurrently only when their buffers do not alias and the platform's memory limits are respected.
- The functions do not own or retain pointers after returning.

## Validation status

Source tests cover blend behavior, RGBA-to-luma conversion and padding, odd-dimension box downsampling and output padding, invalid downsample factors, scene-change metrics, bidirectional motion validation, confidence-mask application, fast-estimator translation and zero-radius cases, null/overflow checks, static midpoint reconstruction, exhaustive one-pixel horizontal translation, invalid-motion fallback, padded row strides, wrong motion-field size, and zero-dimension rejection. Tests have **not** been run. No Rust build, Android cross-build, JNI integration, or on-device performance measurement has been performed.


### `rsfe_estimate_motion_fast_u8`

Uses a coarse-to-fine eight-neighbour search at descending power-of-two scales. It evaluates a bounded subset of the full search window and uses early SAD termination. It is intended as a mobile-oriented approximation and may settle in local minima or miss motion in repetitive textures. The exhaustive `rsfe_estimate_motion_u8` remains the correctness reference. Both return vectors in source-to-destination pixel offsets and per-block mean absolute difference.


### `rsfe_validate_bidirectional_motion_u8`

Consumes forward and backward block-motion fields plus image width, height, and block size. For each source block, it advances the block centre by the forward vector and samples the backward vector from the destination block containing that point. It then checks both directional SAD values and the L1 round-trip error. Out-of-frame destinations and unreliable reverse matches are rejected. This corrects the former same-index comparison, which could compare vectors from different image locations when content crossed block boundaries. It remains a block-level heuristic, not depth-aware visibility or complete disocclusion reconstruction.


### `rsfe_apply_motion_validity_mask_u8`

Applies the byte validity mask in place to a motion SAD array. Rejected blocks are assigned `u32::MAX`, the existing midpoint reconstruction's sentinel for an unreliable motion block. This allows a caller to feed the bidirectionally filtered confidence result into the current reconstruction API without changing that API's signature. The SAD array must be writable and the validity array must be readable for `block_count` entries.
