# RS Frame Engine — GPU Frame Generation

Status: source implementation present; branch CI compiles and packages the mod on pushes; **device behavior and physical-display FPS remain unvalidated**.

## What is connected now

The uploaded reference mod, PureScale Normal 1.4.0 for Minecraft 1.21.11, confirmed a viable mobile strategy: keep two color frames in GPU render targets, interpolate them in a fullscreen GPU pass, write the result into Minecraft's main render target, and let the normal outer renderer present it. Its MobileGL compatibility path deliberately uses color-only interpolation instead of depth reprojection.

RS Frame Engine now has a first implementation of that route:

1. At `GameRenderer.renderLevel(DeltaTracker)` RETURN, it copies the completed RGBA8 world color texture into one of two GPU-owned `TextureTarget` history buffers using `CommandEncoder.copyTextureToTexture`.
2. At `GameRenderer.renderLevel(DeltaTracker)` HEAD, a cancellable hook can draw a generated image into the main target and skip only that world-render invocation. Minecraft continues through post-processing and GUI composition.
3. Three GPU-generated images are scheduled between real frames at alpha 1/4, 1/2 and 3/4 for the fresh-install 4x output target. Other configured factors use fractional slot carry to distribute generated slots over time.
4. The shader uses two texture samples and one color blend. It does not read pixels back to the CPU, call JNI, or depend on a private MobileGlues EGL function.
5. F6 or the GPU Frame Generation x3 button in the F9 settings screen toggles frame generation. The control is locked while Benchmark is active. It is enabled by default and the setting is saved in `config/rs-frame-engine.properties` as `framegen.enabled`.
6. Benchmark CSV records whether frame generation was enabled and the deltas of real-frame captures, GPU interpolation draw submissions, failed passes, and skipped generated slots. The settings diagnostics also show the estimated live allocation for the two RGBA8 history targets (width × height × 8 bytes), against the 24 MiB safety ceiling.
7. F9 exposes three selectable tuning profiles: AUTO, MediaTek/Helio Mali, and Snapdragon/Adreno. AUTO uses a best-effort GL renderer/vendor string classification and falls back to whichever shader variant compiled successfully if the renderer is unknown or its preferred variant failed. Explicit manual profiles remain strict and do not silently switch. These select separate Mali-oriented and Adreno-oriented GLSL variants inside the same Minecraft GPU pipeline, not vendor-native renderer APIs.
8. Adaptive smoothing is configurable. Both active mobile shaders now perform a two-stage, eight-probe coarse-to-fine correspondence search on changed pixels. The coarse search radius adapts to measured player displacement and camera rotation (4–32 screen pixels); a local cross search refines the best coarse match. The previous reverse-search pass was removed and its texture-fetch budget is spent on the wider motion range. This is still color-only image-space matching, not dense optical flow or depth-aware reprojection. When correspondence confidence is low, generated slots fall back to temporal blending of the two source frames instead of repeating one source frame. Fast motion and disocclusion can still ghost, but the generator no longer rejects the whole frame pair solely because the player moved quickly.
9. The UI and in-game assistant use a winter holiday palette with red, gold, evergreen and snowflake accents.
10. GPU capture/interpolation exceptions and allocation failures now disable frame generation rather than repeatedly retrying a failing pass; out-of-memory conditions are reported distinctly. Resource release is deferred to a subsequent render callback, outside the failure catch, and independently guards target/buffer/sampler cleanup. The sampler is explicitly closed on normal disable, deferred failure cleanup, and best-effort stale-device cleanup. History targets are now replaced as a complete pair: both new targets must allocate before either is published, and failed second-target allocation releases the first temporary target. This avoids exposing a half-resized pair when the render size changes. This is a fail-safe path, not proof that every driver failure mode is recoverable.

## Important quality and performance limits

This is a lightweight local-search warp, **not dense optical flow or neural motion-compensated frame generation**. It estimates only a small four-direction displacement independently per pixel. Large motion, repeated textures, thin geometry, particles, the crosshair, text, GUI elements, and occlusion boundaries can still ghost, switch abruptly, or appear doubled. The MediaTek/Mali and Snapdragon/Adreno choices use separate GLSL fragment variants with different low-cost color-disagreement estimates; they are not separate vendor-native renderers. Shader packs and MobileGlues post-processing compatibility have not been verified. A draw submission is counted after the render pass closes; failed passes and discarded slots are tracked separately. No GPU completion fence is awaited, and these counters do not prove that the outer renderer swapped/presented the image or that the physical display showed it.

Player displacement and camera rotation no longer cancel interpolation pairs or scheduled generated slots. This is intentional: the previous 4-block / 45-degree guards suppressed generation during fast movement, including high-speed flight. Large motion can still reduce image reconstruction quality because the current shader has only a small local correspondence search; the correct response is to improve motion estimation, not silently drop every generated slot. The legacy rejection counters remain visible for diagnostics and should stay at zero for motion-based rejection.

The fresh-install default is x4 (three generated slots per real frame), chosen as a 60 FPS-oriented cadence when the real world renderer runs near 15 FPS. This is a target cadence, not a measured FPS result. The outer renderer must still complete and present each generated slot within the display interval. GPU cost, frame pacing, vsync, shader-pack load, thermal throttling, and renderer behavior can all reduce the result. Existing user configuration is preserved, so an already-saved output factor is not overwritten by this default.

The optional CPU readback path has a separate 15 FPS base capture limit when RIFE inference is unavailable; this does not throttle the main GPU history path, which copies each completed real world frame directly between GPU textures. The current implementation does not guarantee 60 FPS with shaders. It must be compiled and tested on the exact Redmi Note 14 4G / Android 16 / MobileGlues configuration, with the user's shader pack and actual resolution. No FPS result should be claimed until that test is completed.

## AI frame-generation status

The requested Helio AI and Snapdragon AI neural engines are **not implemented**. The repository does not contain a trained interpolation model, model weights, a neural runtime, or a validated Android NPU/DSP bridge. Calling the current shader "AI" would be misleading. A real AI path needs a small motion/interpolation model, supported acceleration (for example a device-validated NNAPI/vendor delegate or a GPU compute backend), memory and thermal budgets, and a safe way to hand its output back to Minecraft's render target. Helio and Snapdragon would need separate capability-tested adapters; the current profile selector does not activate either AI path. The settings screen explicitly reports this limitation rather than silently pretending AI is active.

## Current feature inventory

- GPU-only two-frame color interpolation prototype with adaptive coarse-to-fine motion search and x4 fresh-install scheduling.
- AUTO / MediaTek-Mali / Snapdragon-Adreno tuning profiles.
- Configurable pixel-disagreement rejection and temporal blend strength.
- Festive settings screen, HUD and guided Benchmark assistant.
- Render telemetry, scoped GPU timer-query telemetry, GPU readback diagnostics and CSV Benchmark reports.
- Conservative Minecraft/Sodium optimization with backup and rollback journaling.

Not yet present: neural AI interpolation, motion vectors, depth reprojection, separate hand/UI layers, vendor-native NPU execution, confirmed physical-display FPS, or verified shader-pack compatibility.

## Safety and fallback behavior

- Frame history is reset when leaving gameplay or when the target size/device changes. A frame pair older than 250 ms is discarded before a generated slot. On size changes, both replacement history targets are allocated before swapping them in; a partial allocation is cleaned up and never becomes the active pair.
- Unsupported main-target formats or missing copy-source usage stop frame generation rather than attempting a CPU fallback. Before allocating history targets, the controller checks dimensions with overflow-safe `long` arithmetic and limits each RGBA8 frame to 12 MiB / the two-texture history to 24 MiB; larger targets are rejected instead of allocating unbounded GPU history.
- A runtime GPU failure disables further generation attempts until F6 is toggled to retry.
- Turning generation off with F6 releases the two history targets and uniform buffer. GPU failures schedule the same release for a subsequent render callback; cleanup failures are logged separately so one failed release does not prevent attempts to release the other resources. On GPU-device replacement, stale resources are detached before best-effort close; a lost old context may still reject destruction.
- Frame capture/readback and the experimental CPU analysis worker are not part of the generated-frame hot path.
- Generated frames are not counted as real world renders or simulation ticks. The outer `GameRenderer.render` RETURN telemetry still counts completed render-loop slots, including generated ones; this is render-loop output cadence, not a physical display-present measurement.

## Next technical work

1. Build once the user explicitly authorizes it; fix compile/API mismatches before any device test.
2. Validate that the HEAD render cancellation actually yields an outer presentation on the installed Minecraft renderer.
3. Verify history texture copies and shader compilation on MobileGlues with shaders enabled.
4. Measure real render FPS, generated GPU draw time, total output cadence, frame pacing, memory use, and visual artifacts separately.
5. Only after the color-only backend is stable, consider motion vectors, depth-aware reprojection, separate UI/hand handling, and better frame pacing.

No Gradle, Cargo, test, APK, or CI job has been run for this source update.
