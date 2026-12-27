# RS Frame Engine — architecture

The Rust reference core now includes a midpoint reconstruction routine that consumes the block-motion vectors, interpolates them across block centres, warps both RGBA frames toward the midpoint, and falls back to cross-dissolve when motion error is high or a warped sample leaves the image. This remains a CPU correctness reference: it is not occlusion-aware, can ghost at motion boundaries, is not connected to a renderer, and must not run synchronously at full resolution on the mobile render thread. The native block matcher now uses checked signed candidate offsets and exits a candidate's SAD scan early once it cannot beat the best match. A dedicated padded-grayscale-row test was added. These changes reduce wasted CPU work and harden boundary arithmetic, but exhaustive block matching remains unsuitable for a mobile render thread. The native test suite has source-level cases for uniform one-pixel translation, static imagery, invalid motion fallback, padded RGBA and grayscale row strides, odd-dimension box downsampling and padding, invalid downsample factors, non-finite blend weights, ABI version reporting, and invalid dimensions; these tests have not been executed.

## Target platform

- Minecraft Java 1.21.11
- Fabric Loader 0.20.1
- Fabric API 0.141.7+1.21.11
- Java 21
- First validation device: MediaTek Helio G99 + Mali-G57
- First renderer integration target: MobileGlues

## Modules and status

| Module | Responsibility | Status |
|---|---|---|
| Fabric client entrypoint | Mod lifecycle and tick integration | Initial implementation |
| Frame telemetry | completed GameRenderer render-pass FPS (not display-present FPS), frametime, approximate 1% low, jitter and hitches | Initial implementation, uncompiled |
| RS performance HUD | Performance panel and guided assistant card | Initial implementation, uncompiled |
| F9 settings screen | HUD enable/disable, scale, opacity and position | Initial implementation, uncompiled |
| Config persistence | Store HUD preferences | Implemented in source |
| Renderer probe | Read active GL renderer, timer-query support, pixel-pack-buffer and sync-object prerequisites | Initial implementation; capability flags only, not capture support |
| Completed-target diagnostics | Observe main render-target dimensions after `GameRenderer.render` returns and report target lifecycle | Read-only observer; OpenGL capability flags are diagnostic only |
| GPU timer ring | Four-slot asynchronous timestamp queries around START_MAIN / END_MAIN; reports GPU main-pass milliseconds only | Implemented in source; uncompiled, unverified on target renderer |
| GPU readback ring | Three Minecraft GPU buffers, backend-managed completion callbacks, two reusable CPU frames, context-generation invalidation | Opt-in source prototype; 15 Hz base ceiling with 7.5/5 Hz backoff based on the latest eight CPU map/copy samples, 12 MiB/frame and 48 MiB total capacity limits; uncompiled, unverified |
| Native analysis worker | Single-flight worker for RGBA-to-luma, scene-change metrics, 2× downsampling, forward/backward motion search, confidence masking, and full-resolution midpoint reconstruction | Wired in source to explicit UI opt-in and readback sequence; ABI-checked JNI load, 32 MiB workspace cap, drops while busy, releases buffers on disable; reconstructed frame is not presented; JNI packaging and device validation remain |
| Benchmark flow | One button; intro, three movement prompts, sample collection, optimization and completion | Initial implementation, uncompiled |
| Vanilla optimizer | Conservative render distance, simulation distance and entity-distance adjustment | Initial implementation, uncompiled |
| Sodium adapter | Recognized JSON boolean settings, config backup and guarded writes | Initial implementation, uncompiled |
| Other mod adapters | Iris, FerriteCore and particle optimizer integrations | Planned |
| Before/after analyzer | Baseline and verification average completed-render-FPS comparison | Initial implementation, uncompiled |
| Restore manager | Durable transaction journal, rollback, and next-launch recovery | Implemented in source, uncompiled |
| Frame scheduler | Presentation timing and pacing | Planned |
| Reconstruction backend | Motion estimation and intermediate frames | CPU midpoint reconstruction now runs in the opt-in worker and is retained for diagnostics; no presentation hook, generated-FPS counter, native packaging, or device validation |

## One-button Benchmark flow

The F9 settings screen exposes one Benchmark button. Pressing it in a world starts the same guided process:

1. Assistant introduction.
2. Running and jumping.
3. Fast camera turns.
4. Normal walking.
5. Automatic analysis and optimization.
6. Automatic optimization.
7. A second timed movement pass for post-optimization verification.
8. Completion card, before/after average callback-FPS comparison, and CSV report.

Each movement section is timed. A movement phase that does not meet its activity threshold is retried up to two times for 10 seconds each. If a baseline phase still fails, Benchmark aborts before optimization. If a verification phase fails after optimization, the optimizer attempts rollback. Each of the three movement stages must contain at least 10 completed-render intervals in both passes; baseline and verification travel distance and camera rotation must also be within a broad 0.5×–2× range for a comparable FPS decision; mismatched movement workloads cause rollback rather than accepting an unreliable comparison. F7 can stop the flow early; stopping during verification also attempts rollback. Closing the world during verification triggers rollback. The assistant is rendered as part of the Minecraft HUD, not as a separate screen or mode. Activity validation is heuristic and uses coarse player coordinates, ground-state transitions and camera rotation; it does not infer intent.

## Automatic optimization

The first pass is deliberately conservative:

- Vanilla render distance is reduced to at most 5 chunks.
- Simulation distance is reduced to at most 5 chunks.
- Entity render-distance scaling is reduced to at most 75%.
- RS Frame Engine switches to compact HUD mode, drawing fewer performance rows.
- Sodium's loaded options object is updated through a version-checked reflective adapter when its public runtime API is available; recognized existing booleans are enabled and saved. A guarded JSON fallback is used only when the runtime API is unavailable, and may require a restart.
- Unknown JSON formats, missing keys and arbitrary third-party mod configurations are not modified.

Before applying settings, the optimizer copies the current `options.txt`, RS Frame Engine properties and Sodium configuration (when present) into `config/rs-frame-engine/backups/`. It then atomically writes `config/rs-frame-engine/pending-rollback.properties` before changing live values. The journal records original and optimizer-applied Minecraft render distance, simulation distance, entity distance scaling and compact-HUD state, Sodium-config existence/backup name, and grouped original values for recognized live Sodium booleans modified. Rollback only restores a setting if it still has the value RS applied; later user changes are preserved. The JSON fallback selectively restores the known Sodium keys RS changed rather than replacing unrelated settings. Benchmark CSV reports are written atomically to `config/rs-frame-engine/benchmarks/`. They preserve baseline, verification and failed/interrupted frame intervals separately, including frame intervals from unsuccessful retry attempts; they also include per-action movement telemetry and retry counts, optimizer commit state and pending-rollback state, detected renderer identity, OS/architecture/Java version and JVM heap figures. Incomplete and aborted tests also produce a diagnostic report. HUD settings are also saved using a temporary file and atomic rename where supported. Transaction acceptance compares both average FPS (5% regression threshold) and 1% low (15% regression threshold).

The flow records a baseline average completed-render FPS, applies optimization, then records a second pass repeating all three movement scenarios and reports the percentage difference. If the second pass average FPS is over 5% slower or 1% low is over 15% slower, the comparison has insufficient data, the player manually stops during verification, or the world closes during verification, the engine attempts to restore the captured values. If optimizer application reports an error or the pending transaction is missing, the verification pass is aborted and the engine does not commit it. When verification passes, the transaction is committed and the journal is removed. If Minecraft crashes, is force-stopped or the device reboots before commit, the client checks the pending journal on its next launch and attempts recovery before another Benchmark is allowed. A failed recovery leaves the journal in place and blocks new Benchmark runs. This is a simple heuristic comparison, not a controlled scientific test: world activity, camera direction, chunk loading, thermal state and unrelated background load can vary. Additional mod adapters must be version-aware and preserve backups. No arbitrary config file should be edited by guessing its schema.

Sodium rollback uses a durable journal and compare-and-restore semantics: vanilla options changed by the player during Benchmark are preserved, and only known Sodium booleans changed by RS are reverted. If the live Sodium runtime API cannot restore its in-memory values, the mod restores the on-disk config, marks `sodium.reloadRequired`, and keeps the journal. On the next process launch Sodium loads that restored config before the journal is cleared. This avoids claiming that a config-file write instantly changes already-loaded runtime options.

## Telemetry and engineering constraints

1. Never fabricate generated FPS. Count a generated frame only after the backend submits it for presentation.
2. Frame generation cannot create missing game simulation updates. At very low real FPS, input latency and prediction errors remain fundamental constraints.
3. Benchmark intervals come from a client Mixin at `GameRenderer.render` return, after world and GUI composition but before outer presentation; the display label is `RENDER FPS`, never physical display FPS. Intervals longer than one second are excluded as likely app suspension/debugger pauses; the HUD rolling window is reset so resume gaps do not masquerade as rendered frames.
4. Do not infer GPU utilization or thermal state from FPS alone. The asynchronous timer ring measures only the GPU main-world-pass interval between Fabric START_MAIN and END_MAIN; it does not measure whole-frame GPU load, presentation latency, or utilization. Each timestamp slot captures the Benchmark phase when its start query is issued, so asynchronously completed results are attributed to baseline or verification correctly. The CSV records per-sample GPU main-pass milliseconds and phase averages; GPU timings are diagnostic and do not decide whether optimization settings are committed.
5. Start with telemetry and a stable HUD. Add reconstruction only after identifying a safe frame capture/injection point in the target renderer.
6. Generation defaults to OFF until a real backend exists and is validated.

## HUD behavior

The performance panel displays completed render-pass FPS, average frametime, approximate 1% low, jitter and hitch count. Its size, opacity and position are configurable. Generated and output FPS remain unavailable because no frame-generation backend exists yet. Touch behavior for preview dragging remains unverified on Android.

## Build

Use JDK 21 and the Gradle version supported by Fabric Loom.

```bash
gradle build
```

No automatic GitHub Actions workflow is enabled. Builds are intentionally deferred until a coherent milestone is ready.

## Rust native core

`native/rs-frame-core` is a standalone Rust library scaffold targeting Android ARM64. It exports RGBA8 cross-dissolve and grayscale block-matching C ABI primitives, plus small unit tests. Cross-dissolve is only a reference blend and causes ghosting on motion; it is not motion-compensated frame generation. A Java facade, C JNI adapter, and Android CMake target have now been added as source, but they have not been compiled or packaged. A renderer-supported frame capture and presentation bridge remains a prerequisite for real in-game frame generation.


## Frame preprocessing and scene-change gate

The native ABI v4 adds three CPU reference preprocessing operations ahead of optical-flow estimation:

1. `rsfe_rgba8_to_luma_u8` converts captured RGBA8 frames into a stride-aware luma plane. This reduces the data volume consumed by block matching from four channels to one and keeps row-padding semantics explicit.
2. `rsfe_downsample_luma_box_u8` box-averages the luma plane by a factor of 2–4, including partial edge blocks for odd dimensions. This can reduce later motion-search work substantially, at the cost of fine detail; callers must scale estimated vectors back to source-frame coordinates.
3. `rsfe_measure_scene_change_u8` computes mean luma difference and the percentage of pixels crossing a configurable difference threshold. It provides a simple cut/flash/discontinuity signal so a future frame pipeline can reject unsafe interpolation across abrupt changes.

These operations remain source-only native primitives. The new JNI facade exposes them using checked direct ByteBuffers, but no capture buffers are passed into it and no operation is called from the render loop. The exhaustive block matcher and midpoint reconstruction remain CPU reference implementations, not a mobile real-time optical-flow backend.


## Bounded worker-thread analysis

`FrameAnalysisWorker` adds a single-flight analysis boundary. The render thread submits only when the worker is idle, copies the latest completed pair into worker-owned direct buffers, and drops new submissions while analysis is busy. There is no FIFO backlog, so stale frames cannot accumulate latency. The worker performs RGBA-to-luma conversion, global scene-change measurement, 2× box downsampling, forward and reverse approximate block-motion searches, bidirectional consistency validation, confidence-mask application, and full-resolution midpoint reconstruction into a third RGBA buffer. Half-resolution vectors are scaled by the downsample factor and paired with a correspondingly doubled block size before reconstruction. Motion SAD is a per-pixel mean and uses a 48/255 confidence threshold. Its direct-buffer workspace is capped at 32 MiB and is recreated only when source dimensions change; it is released when disabled after any active job completes. The settings toggle explicitly attempts `NativeFrameCore.load()` and reports unavailable JNI without crashing if the host launcher does not expose the libraries. The client tick submits each newly completed pair once; a busy worker drops the pair instead of building latency. The reconstructed midpoint is retained as worker output and exposed in diagnostics, but no renderer consumes or presents it. It is not counted as generated FPS. This is a source-level integration, not a validated performance improvement.

## Bounded mobile motion search

The native core now offers two block estimators behind the same output convention:

- `rsfe_estimate_motion_u8`: exhaustive search reference, highest search coverage but potentially very expensive.
- `rsfe_estimate_motion_fast_u8`: coarse-to-fine eight-neighbour search with at most eight candidate directions per scale and early SAD termination. This sharply reduces candidate count but is approximate and can miss matches in repeated textures or local minima.

The intended mobile pipeline can use the fast estimator for a first pass, reject blocks with high SAD, and fall back to the exhaustive estimator only in small uncertain regions. That hybrid policy is not implemented yet. No native benchmark has been run, so no speedup figure is claimed.


## Bidirectional motion confidence

The native core adds a forward/backward consistency validator. It checks that a forward vector approximately cancels the backward vector at the corresponding block and that both directional SAD scores remain under a caller-supplied threshold. The output is a byte validity mask. This is a conservative rejection signal for mismatches and some disocclusions; it is not a depth-aware occlusion model. The mask can be applied to the forward SAD array through `rsfe_apply_motion_validity_mask_u8`; reconstruction then routes rejected blocks through its existing cross-dissolve fallback. The caller must explicitly perform this step.


## Native packaging boundary

The Rust crate and its C header (ABI version 4) remain a standalone native component. Source scaffolding now includes `NativeFrameCore`, an explicit ABI-checking Java loader, `android/jni_bridge.c`, and an Android CMake target that links the JNI adapter to a separately built Rust shared library. The adapter checks direct-buffer capacity, dimensions, strides, alignment, and output/input overlap before calling the C ABI; `JNI_OnLoad` rejects a Rust-core/header ABI mismatch. The Fabric Gradle build still does not invoke Cargo/NDK, package either `.so`, or configure launcher-specific native extraction. The facade is called only after the user enables Native Analysis; capture data is copied into worker-owned buffers, and native calls run on the worker thread, not the render thread. The Java capture ring therefore remains independent of native analysis. The capture path uses Minecraft's backend-neutral `CommandEncoder.copyTextureToBuffer` abstraction and does not gate itself on OpenGL PBO/sync extension flags; the separate GL probe remains informational. Remaining integration work includes reproducible arm64 builds, packaging both libraries, verifying the host launcher's class-loader visibility, packaging both libraries for ARM64 and verifying the host launcher's class-loader visibility, and validating the memory/latency budget on the target device.


The validity mask can be applied in place to the forward SAD array: rejected blocks receive the existing `u32::MAX` sentinel, which the midpoint reconstruction interprets as unreliable and sends through its cross-dissolve fallback. This creates a source-level sequence of forward/backward validation → mask application → confidence-aware reconstruction without changing the reconstruction ABI. It is still not wired into a live frame pipeline.
