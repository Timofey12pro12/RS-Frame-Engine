# RS Frame Engine

Advanced Android Minecraft performance and frame-generation engine.

> **Status: early development (0.1.0-dev).** The HUD, guided Benchmark assistant, conservative Minecraft/Sodium optimizer, and opt-in GPU texture-readback prototype are present in source. PureScale 1.4.0 analysis led to a first GPU-only color-interpolation path: two GPU history targets, a fullscreen RenderPipeline, and cancellable `GameRenderer.renderLevel` slots. Two generated draws are scheduled between real world renders (intended x3 cadence); the main Minecraft render path continues through post-processing and GUI composition. This is source-only and has not been built or tested on MobileGlues. It is color blending, not optical flow, and does not guarantee 60 FPS. See `docs/FRAME_GENERATION.md`.

### GPU timer-query capability

The renderer probe checks for timestamp-query support, and a four-slot asynchronous query ring measures the GPU duration between Fabric's main-world-pass start/end events. The HUD labels this value `GPU MAIN` in milliseconds and shows the latest completed value plus a rolling average. If all four query slots are still pending, the render thread never waits: that interval is dropped and counted in the Benchmark CSV. It is not full-frame GPU time, display-present latency, or GPU utilization. On MobileGlues, timer-query exposure depends on backend support and the `enableExtTimerQuery` setting. RS Frame Engine does not display fabricated GPU percentages. This source implementation is not yet compiled or device-validated.

## Mobile frame-generation profiles and winter UI

The settings screen and in-game Benchmark assistant now use a winter holiday palette. F9 includes an AUTO / MediaTek-Mali / Snapdragon-Adreno tuning selector, adaptive smoothing enable/strength controls, and the GPU generation toggle. AUTO makes a best-effort classification from the active GL renderer/vendor strings and falls back to the other successfully compiled shader if identification or the preferred variant fails. Manual profiles remain strict. The profiles select separate Mali-oriented and Adreno-oriented GLSL variants on the same Minecraft GPU backend; they are not vendor-native renderer APIs.

The shader now rejects pixels with large color disagreement in favor of the current frame and blends lower-disagreement pixels. This is a lightweight artifact-reduction heuristic, not optical flow or neural AI. Helio AI and Snapdragon AI are not active: there is no trained model, model package, or validated NPU/DSP adapter in this repository. The settings UI states this rather than reporting fake AI acceleration. The first neural model candidate is RIFE 4.25 Lite (FP32 LiteRT, 23.75 MB, fixed 512×256 input); a reusable-buffer RGBA8↔NCHW codec now preserves source aspect ratio with a matching inverse transform, and a runtime-neutral inference-backend interface and bounded single-flight worker now define the inference boundary and two-timestep processing flow. No concrete LiteRT backend is supplied, so model loading/inference are not active; GPU upload/presentation and vendor NPU adapters are still not implemented. See [AI_FRAME_GENERATION.md](docs/AI_FRAME_GENERATION.md) for the model contract, runtime direction, integration blockers, and validation requirements; see [FRAME_GENERATION.md](docs/FRAME_GENERATION.md) for the current connected shader path.

## Initial target

- Minecraft Java 1.21.11
- Fabric Loader 0.20.1 (Gradle target; metadata accepts 0.20.1 or newer)
- Fabric API 0.141.7+1.21.11
- Java 21
- First validation device: MediaTek Helio G99 / Mali-G57
- First renderer integration target: MobileGlues

## Current implementation

- Fabric client entrypoint and HUD overlay registered through Fabric's current HudElementRegistry API.
- A client Mixin schedules GPU-generated slots at `GameRenderer.renderLevel` HEAD and copies real world frames at RETURN. A separate `GameRenderer.render` RETURN hook measures completed render-loop slots after GUI composition; this includes generated slots but is still before outer presentation and is not physical display-present FPS.
- Read-only diagnostics track the observed Minecraft main RenderTarget object, dimensions and target-generation changes at that boundary. An opt-in readback prototype now uses Minecraft's CommandEncoder.copyTextureToBuffer API with three GPU buffer slots and Minecraft-managed completion polling; capture is OFF by default, normally capped at 15 submissions/second, with automatic CPU-copy-cost throttling to 7.5 or 5 submissions/second at 4 ms and 8 ms average CPU map/copy cost over the latest eight completed readbacks; frame size is capped at 12 MiB and total reserved GPU+CPU buffer capacity at 48 MiB. It uses Minecraft's backend-neutral GPU-device API rather than requiring OpenGL PBO/sync extensions, and is not yet device-validated.
- Separate low-cost MediaTek/Mali and Adreno GLSL interpolation variants are selected by AUTO renderer probing or manually in F9. The Adreno variant adds a luminance/chroma disagreement estimate; the Mali variant uses a cheaper RGB-difference estimate.
- Configurable adaptive smoothing adjusts temporal blend strength and rejects high-disagreement pixels in favor of the current frame to reduce trails. It is a heuristic, not motion-vector reconstruction or neural AI.
- Informational OpenGL renderer probe; MobileGlues extension detection when exposed. The probe reports OpenGL pixel-pack-buffer and sync-object capabilities for diagnostics only; the opt-in readback prototype uses Minecraft's GPU-device copy API and does not gate capture on those GL flags.
- F9 opens RS Frame Engine settings; F8 toggles the opt-in GPU texture readback, F7 starts/stops Benchmark, and F6 toggles GPU frame generation. The F9 settings screen also exposes frame generation beside GPU Readback. Readback and frame generation cannot be toggled during an active Benchmark, keeping its workload consistent.
- The optimizer enables RS Frame Engine's compact HUD profile after the movement test; this reduces the number of HUD rows drawn.
- One **Benchmark** button starts a single guided flow; no separate scenario picker.
- An on-screen assistant guides the player through baseline and verification runs. It measures player travel, jump/vertical movement and camera rotation, and only accepts a movement stage when its activity threshold is met.
- If activity is not detected, the assistant requests up to two additional 10-second attempts. An unverified baseline aborts before optimization; an unverified verification stage triggers rollback.
- Baseline and verification movement amounts are compared: travel and camera-turn measurements must remain within a broad 0.5×–2× range. Otherwise the FPS comparison is rejected and the previous settings are restored.
- FPS verification requires at least 10 completed-render intervals in each of the three action stages, separately in both baseline and verification passes; samples cannot be concentrated in just one action to satisfy the minimum.
- The assistant remains visible during the flow and briefly shows completion.
- F7 starts the same flow or safely stops it early.
- After all movement stages, the optimizer applies conservative vanilla settings: render distance up to 5 chunks, simulation distance up to 5 chunks, and entity distance scaling up to 75%, only reducing values that are currently higher.
- Sodium adapter first attempts the loaded Sodium runtime options API (without a compile-time Sodium dependency), saves recognized settings and requests a renderer refresh; if that API is unavailable, it uses a guarded JSON fallback and reports that a restart may be required. Unknown formats and unknown mod configs are left untouched.
- Before edits, original `options.txt`, Sodium configuration and RS Frame Engine settings are copied into `config/rs-frame-engine/backups/` when present.
- Benchmark CSV reports are saved under `config/rs-frame-engine/benchmarks/`, including even incomplete/aborted runs. They contain separate baseline, verification, retry and interrupted frame intervals; explicit optimization-commit and pending-rollback state; average FPS and approximate 1% low for each pass; per-action movement metrics and retry counts; OS/architecture/Java version; JVM heap and renderer identity; plus verification jitter, p95/p99, hitch count and the optimization report. They also record GPU readback enabled state, submitted/completed/dropped/failed frame deltas, reserved buffer memory and adaptive capture-rate limits, plus CPU map/copy time during the Benchmark, so capture overhead is visible rather than silently mixed into FPS results. They also record frame-generation enabled state, real-world frame captures, GPU draw submissions, failed passes and skipped generated slots.
- Render-pass FPS is sampled by a client Mixin at the return of Minecraft 1.21.11 `GameRenderer.render`, after world and GUI composition. It is not physical display-present FPS and does not include MobileGlues' later FSR/presentation work. Intervals over 1 second are treated as suspension/debugger gaps: telemetry resets its rolling window and Benchmark excludes those intervals instead of reporting them as rendered frames.
- Rolling average frametime, approximate 1% low, jitter and long-frame count.
- Asynchronous OpenGL timestamp-query ring for GPU main-world-pass duration; unfinished results are never synchronously waited on. This is a scoped pass-time measurement, not GPU utilization. Benchmark CSV now stores baseline and verification GPU-main-pass samples separately, using the phase captured when each query starts; these values are diagnostic only and do not drive automatic settings changes.
- Opt-in asynchronous Minecraft RGBA8 texture readback prototype with three GPU slots and two reusable CPU frame buffers. Completed real frames carry monotonic submission sequence/timestamps; late callbacks cannot roll the pair backwards, and a preallocated-buffer copy API exposes the latest pair without per-call allocation. Generated slots are excluded from this CPU readback path; driver behavior and performance are not device-validated.
- PureScale 1.4.0 research is documented in `docs/PURESCALE_RESEARCH.md`. The important mobile path is GPU-to-GPU color snapshots and a fullscreen pass inside Minecraft's main RenderTarget; it does not route generated frames through CPU readback/JNI or require an EGL swap hook. RS now has a two-sampler fullscreen pipeline, GPU target lifecycle, `renderLevel` hooks, a low-cost two-sample blend shader, F6 control, and Benchmark accounting for real captures, generated draws, failed passes and skipped slots. Actual output and performance remain unverified on the target device.
- Rust native core ABI v4 adds stride-aware RGBA8-to-luma conversion, box-filter luma downsampling, global scene-change metrics, a bounded coarse-to-fine motion estimator, forward/backward vector-consistency validation, and an in-place confidence-mask adapter that routes rejected blocks to the reconstruction fallback, alongside the exhaustive reference search. A checked JNI bridge and explicit ABI-4 Java facade expose them through direct ByteBuffers. A source-only `FrameAnalysisWorker` is connected to an explicit settings toggle and the readback sequence. Enabling it attempts the ABI-checked JNI load; if the host launcher does not expose the native libraries, the worker remains inert and reports JNI unavailable. When JNI is available, a single-flight worker performs luma conversion, scene-change metrics, 2× downsampling, forward/backward approximate motion search, bidirectional confidence validation, confidence masking, and full-resolution midpoint reconstruction into a third worker-owned RGBA buffer. Motion vectors are scaled from the half-resolution search grid before reconstruction; the mean per-pixel motion SAD threshold is bounded to 48/255. The worker drops submissions while busy, caps its workspace at 32 MiB, and releases it when disabled. The midpoint is diagnostic output only: it is not presented by MobileGlues, is not counted as generated FPS, and CPU reconstruction performance is unmeasured. Native libraries are still not built or packaged, and launcher class-loader visibility is unverified; Gradle does not invoke Cargo or package Android native libraries.
- Black/red RS performance panel; size, opacity and position can be configured and persisted.

## Planned features

- Version-specific adapters for more mods (Iris, FerriteCore and particle optimizers).
- RS engine performance profile controls and adaptive sampling.
- The guided flow compares matching before/after movement scenarios. It attempts automatic rollback on a material FPS regression, an invalid comparison, manual stop during verification, or world exit during verification.
- More detailed device-aware profiles for Mali, Adreno and other GPUs.
- Motion-compensated interpolation, depth-aware reprojection, separate hand/UI handling, robust frame pacing, and confirmed display-present timing.
- Frametime graph, adaptive pacing analysis and motion-stability controller.

## Important engineering notes

The HUD reports the count of successful GPU interpolation draws, not confirmed physical presentations. Generated FPS must be measured from frames actually submitted for presentation. The overlay must never invent a generated-FPS value. The current x3 color-blend schedule is only a target cadence: at 20 real world FPS it could theoretically approach 60 render-loop slots if the outer loop presents both generated slots, but this has not been measured and is not a 60 FPS guarantee. Frame generation cannot replace missing game simulation updates, so extremely low real FPS still has input-latency and prediction limits.

The Benchmark samples intervals between `GameRenderer.render` return callbacks, after world and GUI composition but before outer presentation; gaps over one second are excluded as likely app suspension/debugger pauses and reset the rolling render-pass window; the overlay labels this `RENDER FPS`, and it is a diagnostic aid, not a calibrated hardware benchmark. Its CSV also captures Java/runtime information, detected renderer, coarse movement-validation statistics and separate baseline/verification intervals. The current optimizer is intentionally conservative and does not blindly edit arbitrary mod configs. Before changing any setting, it writes a durable transaction journal to `config/rs-frame-engine/pending-rollback.properties` and preserves backups. Sodium recovery can retain that journal for an extra launch if the live runtime options cannot be restored immediately; the next launch then loads the restored config before clearing the journal. The journal includes original and optimizer-applied vanilla values, compact-HUD state, Sodium config backup reference, and grouped original values for recognized live Sodium booleans. Rollback uses compare-and-restore: if a vanilla or Sodium option has since been changed away from the value written by RS, it preserves the newer value instead of blindly overwriting it. The JSON fallback restores only the known keys it changed and preserves unrelated Sodium edits. The guided flow repeats the same three movement scenarios; if average FPS drops by more than 5%, 1% low drops by more than 15%, the movement workloads do not match, comparison data is insufficient, the user stops during verification, or the world is closed during verification, it attempts to restore the captured values. A successful verification commits the transaction and deletes the journal. If Minecraft crashes or is force-stopped before commit, the next client launch attempts recovery before another Benchmark can start. This is a source-level recovery path and still requires compilation and device validation. Movement validation is also heuristic: it uses coarse position, ground-state and rotation changes, not semantic understanding of player intent. The 5% average-FPS and 15% 1%-low thresholds are heuristics, not guarantees against thermal drift or unrelated background load. HUD settings and Benchmark CSV files are written via temporary files and atomic rename where the filesystem supports it. No performance claims are made until compiled and tested on the target device.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/RENDERER_INTEGRATION.md](docs/RENDERER_INTEGRATION.md).

## Build requirements

- JDK 21
- Gradle version supported by Fabric Loom 1.14.10

Run `gradle build` from the repository root when ready to compile. No automatic Actions workflow is enabled, to avoid unnecessary runs and artifact storage usage.

## Development stages

1. **Foundation and HUD** — implemented in source; not device-validated.
2. **Guided Benchmark** — one-button assistant flow and movement telemetry implemented in source.
3. **First optimizer pass** — conservative Minecraft vanilla and Sodium settings with backups; not compiled or device-tested.
4. **More mod adapters** — version detection and safe config handling.
5. **Before/after analysis, rollback and crash recovery journal** — implemented in source; not compiled or device-validated.
6. **Minecraft texture readback** — backend-neutral CommandEncoder ring and bounded memory/rate controls exist in source; validate on the exact MobileGlues build and measure overhead.
7. **Native bridge scaffold** — ABI-4 Java facade, checked JNI adapter, load-time ABI guard and Android CMake target exist in source; still needs ARM64 builds, packaging and launcher class-loader validation.
8. **Worker-thread analysis pipeline** — explicit settings toggle, ABI-checked load attempt, readback sequence handoff, single-flight worker, forward/backward motion validation and confidence mask are wired in source. JNI packaging and device validation remain.
9. **Initial GPU frame-generation path** — two history textures, fullscreen interpolation pass and cancellable `renderLevel` slots are implemented in source; first compile and MobileGlues validation must confirm that the outer renderer presents the generated slots as expected. Physical display-present timing and robust pacing remain future work.
10. **Device tuning** — validate on Mali-G57, measure generated-pass cost and expand GPU profiles.

No APK/JAR build has been run for these changes.

## Rust native prototype

A separate Rust crate now exists at `native/rs-frame-core`. ABI v4 exposes RGBA-to-luma conversion, box downsampling, scene-change metrics, exhaustive and approximate block-motion estimation, bidirectional confidence validation, confidence-mask application, and experimental CPU midpoint reconstruction. A checked JNI bridge and Java facade expose these operations in source. The opt-in worker now passes readback frame pairs into the facade when JNI is available, but neither native library is built or packaged and the host launcher integration remains unverified. The CPU reconstruction is not a real-time mobile renderer and no intermediate frame is presented. No Rust, CMake, or Java build has been run.
