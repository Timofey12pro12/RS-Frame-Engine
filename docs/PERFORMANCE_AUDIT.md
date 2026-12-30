# RS Frame Engine — Performance Audit and Optimization Plan

## Current live rendering path

The active GPU frame path is implemented in `FrameGenerationController`:

1. Completed Minecraft color targets are copied into two persistent RGBA8 GPU history targets.
2. The controller schedules intermediate slots between the latest source pair.
3. A GPU render pass samples the two history textures and writes the generated image to the main target.
4. The live path does not read full-resolution pixels back to Java or Rust.

The Mali/Helio and Adreno fragment shaders currently use a five-point local image-space correspondence search, uniqueness confidence, a conditional reverse search, and symmetric temporal warping. This is a lightweight heuristic, not dense optical flow, depth-aware reprojection, or a neural inference backend.

## Rust boundary

The Rust/JNI code is not currently on the live presentation path.

- `FrameAnalysisWorker` is an opt-in CPU analysis path fed by GPU readback.
- It copies completed frame pairs into worker-owned direct buffers and runs native preprocessing/motion analysis away from the render callback.
- Its reconstructed midpoint is diagnostic output; the active renderer does not present it.
- Building or tuning this Rust path cannot accelerate the live GPU shader until a renderer-supported integration replaces the readback/CPU-copy route and can submit its output without stalling the GPU.

Therefore, keep Rust out of the full-resolution pixel hot path for now. Consider it for bounded CPU scheduling, diagnostics, metadata, or future native algorithms only when measurements show a CPU bottleneck.

## Identified live shader cost

For pixels with confident non-zero displacement, the current shader may perform:

- the initial five-point previous-frame search;
- a reverse five-point current-frame search;
- temporal reconstruction samples;
- optional spatial smoothing samples.

The reverse search previously fetched the winning previous-frame texel again and fetched the current center texel again, even though both values were already available. The first optimization reuses those two values. It preserves the search decisions and output equations while removing two redundant texture lookups from the reverse-search branch. The next shader pass reuses the already-fetched center colors whenever the accepted motion offset is zero, avoiding two additional texture reads on static or rejected-motion pixels. The optional smoothing path also replaces a vector length with a max-absolute-component operation; this is equivalent because the current search offsets are strictly cardinal (or zero).

## Profiling facts and limitations

- `FrameTelemetry` measures completed render-loop callback intervals; it is not physical display-present FPS.
- `GpuTimerQueryRing` maintains separate asynchronous timestamp rings for the main Minecraft world pass and the RS interpolation render pass. It reads results only after `GL_QUERY_RESULT_AVAILABLE`; it never waits for a pending query. The RS measurement surrounds the command encoder/render-pass submission and reports the GPU timestamp interval, not CPU submission time, display latency, or GPU utilization. It is available only on supported OpenGL timestamp-query contexts. Mali-Gxx is guarded by the driver-version floor documented by Filament (v1.r46+); unknown Mali driver strings disable this optional profiler.
- The current Fabric build checks Java compilation and JAR packaging. It does not prove that the shader compiles on the target renderer or establish runtime performance on the Redmi device.

Before a larger rewrite, collect comparable moving-scene measurements on the target renderer. Separate CPU callback time, GPU main-pass time, and RS interpolation cost where the renderer exposes a safe asynchronous timing mechanism. Never synchronously read a pending GPU timer result.

## Optimization order

1. Remove redundant texture fetches and arithmetic without changing motion decisions. The static/rejected-motion path now reuses the center samples and avoids two texture fetches; the cardinal-offset smoothing distance avoids an unnecessary square root.
2. Validate the new asynchronous RS interpolation timer on each target renderer; keep it disabled where timestamp queries are unsupported or the driver version is unconfirmed.
3. Measure static, walking, sprinting, and camera-turn scenes separately; record average and tail frame times, dropped synthetic slots, and temperature/throttling observations.
4. If texture bandwidth dominates, investigate reduced-resolution/coarse motion estimation and reuse of motion data. Validate edge quality and disocclusion handling before enabling it by default.
5. If CPU scheduling dominates, move only measured CPU work to Rust or a bounded worker. Keep frame pixels resident on the GPU.
6. Only consider a deeper Rust/Vulkan backend after confirming the host renderer API, resource ownership, synchronization, and packaging requirements.

## Acceptance criteria

An optimization is not considered successful merely because the JAR builds. It must preserve shader compilation on the target renderer, reduce measured interpolation cost or improve sustained frame pacing, avoid additional render-thread waits, and not regress moving-object quality.


## Added FPS counters and submission timing

The in-game HUD now separates:
- original Minecraft render callbacks per second;
- successful synthetic-slot callbacks per second;
- combined completed GameRenderer callbacks per second.

These are render-loop measurements, not a physical display-present counter. Rounded real/generated values can differ from the rounded total by one.

The diagnostics page and expanded HUD also expose RS CPU submission time (last, rolling average, and rolling maximum over up to 120 samples). The measured interval covers the CPU-side RIFE/fallback call and GPU command construction/submission, including the small CPU overhead of optional timer-query markers when enabled. It does **not** measure GPU execution duration. The timer-query rings separately measure the main Minecraft world pass and the RS interpolation pass when the active OpenGL context and driver pass the safety checks.

The FPS overlay has persistent independent toggles for the full HUD, real FPS, generated FPS, and total FPS. Existing scale, opacity, placement, and compact-mode settings remain available.


## Separate RS interpolation GPU timing

`GpuTimerQueryRing` now owns independent four-slot query rings for the Minecraft main pass and the RS interpolation pass. The generated-pass timer starts immediately before the RS command encoder is created and ends after the interpolation `RenderPass` closes. Query results are polled from a later main-pass callback and are ignored until both timestamps report `GL_QUERY_RESULT_AVAILABLE`.

The profiler is deliberately conservative on Mali-Gxx: timestamp queries are disabled unless the GL version string exposes a driver release at or beyond v1.r46. A launcher compatibility layer that hides the native driver release therefore reports the timer as unconfirmed instead of risking an unstable driver path. On such devices, RS CPU submission time remains available, but GPU interpolation duration is shown as unavailable.
