# RS Frame Engine — architecture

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
| Fabric client entrypoint | Mod lifecycle | Implemented |
| Frame telemetry | FPS, rolling average frametime, approximate 1% low, jitter and long-frame count | Initial implementation, uncompiled |
| RS FPS Overlay | Display real FPS and future generated/output counters | Initial implementation |
| F9 settings screen | Toggle HUD, adjust scale/opacity, nudge position and select presets | Implemented, uncompiled |
| Config persistence | Store HUD preferences in config directory | Implemented, uncompiled |
| Drag positioning | Direct pointer drag in settings preview | Implemented, uncompiled; touch behavior unverified |
| Frame pacing analysis | Rolling frame-interval jitter and count of intervals ≥50 ms | Initial passive diagnostics, uncompiled |
| Renderer probe | Read active GL renderer and exposed MobileGlues extension without changing state | Initial implementation, uncompiled |
| Frame scheduler | Presentation timing and pacing | Planned |
| Reconstruction backend | Motion estimation and intermediate frames | Research required |
| AutoBenchmark | 20-second movement scenarios, frame interval capture, CSV metrics | Initial implementation, uncompiled |
| Mobile Optimizer | Device-aware profiles and safe config adapters | Planned |
| Sodium adapter | Supported API integration | Research required |
| Iris adapter | Optional shader integration | Research required |

## Engineering constraints

1. Never fabricate generated FPS. Count a generated frame only after the backend submits it for presentation.
2. Frame generation cannot create missing game simulation updates. At very low real FPS, input latency and prediction errors remain fundamental constraints.
3. Never edit third-party mod configuration blindly. Each adapter must detect a supported version, back up settings, request consent, and support rollback.
4. AutoBenchmark measures frametime distributions and motion-specific stability, not just CPU/GPU model names.
5. Start with telemetry and a stable HUD. Add reconstruction only after identifying a safe frame capture/injection point in the target renderer.
6. Generation defaults to OFF until a real backend exists and is validated.

## Current HUD behavior

The mod registers a Fabric HudElement using HudElementRegistry. It estimates real FPS from frames reaching the Minecraft HUD render callback, even when the overlay is hidden. A rolling 120-frame window provides average frametime, an approximate 1% low based on the slowest samples, standard-deviation jitter, and a count of intervals at least 50 ms long. The F9 key opens a settings screen with HUD enable/disable, panel scale (75–150%), background opacity (30–100%), directional position nudges (5% per press), center positioning, seven preset positions and direct dragging of the preview panel. Preferences are stored in `config/rs-frame-engine.properties`.

The panel position is represented as normalized X/Y percentages of the available screen travel, so it remains within the visible screen bounds when the GUI dimensions change. Scale currently changes panel geometry and spacing, not font glyph dimensions. Telemetry calculations have not been validated on the target phone. Jitter and hitch values are passive diagnostics only; they do not alter Minecraft's frame cap, sleep timing, or renderer scheduling.

Generated and output FPS remain marked unavailable because no generation backend exists yet. Direct pointer dragging is implemented in the settings screen but has not been compiled or device-tested. Android touch-to-mouse behavior remains unverified.

## Initial benchmark scenarios

- Running with jumps.
- Fast repeated camera turns for 20 seconds.
- Slow walking.

Each scenario runs for 20 seconds and is started/stopped with F7 or from the F9 settings screen. The HUD displays the active movement prompt and remaining time. CSV reports are written to `config/rs-frame-engine/benchmarks/` and include each captured frame interval, average FPS, approximate 1% low, frametime jitter, p95/p99 frametime, min/max and hitch count (intervals ≥50 ms).

The recorder samples intervals between Minecraft HUD render callbacks, not actual display-present timestamps. It does not yet measure 0.1% low, missed presentation deadlines, thermal state or GPU utilization. For comparisons, keep the world, view distance, shader settings, camera path and thermal conditions as similar as possible.

## Build

Use JDK 21 and the Gradle version supported by the selected Fabric Loom release.

```bash
gradle build
```

No automatic GitHub Actions workflow is enabled at this stage. Builds are intentionally deferred until a coherent milestone is ready.
