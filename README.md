# RS Frame Engine

Advanced Android Minecraft frame-generation and performance engine.

> **Status: early development (0.1.0-dev).** The configurable HUD and initial guided AutoBenchmark milestones are implemented in source. Frame generation and generated-frame counters are not implemented; renderer integration remains research-stage.

## Initial target

- Minecraft Java 1.21.11
- Fabric Loader 0.20.1 (Gradle target; metadata accepts 0.20.1 or newer)
- Fabric API 0.141.7+1.21.11
- Java 21
- First device for validation: MediaTek Helio G99 / Mali-G57
- First renderer integration target: MobileGlues

## Current implementation

- Fabric client entrypoint.
- HUD overlay registered through Fabric's current HudElementRegistry API.
- Informational OpenGL renderer probe, with MobileGlues extension detection when the extension is exposed; no renderer state is changed.
- Guided 20-second AutoBenchmark scenarios (running+jumping, camera turns, slow walking), started/stopped with F7 or from F9 settings.
- Per-frame benchmark CSV reports saved under `config/rs-frame-engine/benchmarks/`, including average FPS, approximate 1% low, frametime jitter, p95/p99 frametime, min/max and hitch count.
- Real FPS estimate measured from the client HUD render loop, including while the overlay is hidden.
- Rolling average frametime and an approximate 1% low based on the slowest samples in a 120-frame window.
- Frame-pacing telemetry: standard-deviation jitter and count of long frames (50 ms or more) in the same rolling window.
- Black/red RS performance panel.
- F9 keybinding opens the RS settings screen.
- Overlay can be enabled/disabled.
- Panel size can be changed in 25% steps (75–150%).
- Background opacity can be changed in 10% steps (30–100%).
- Position can be dragged directly in the settings preview, nudged horizontally/vertically in 5% steps, centered, or moved to one of seven presets.
- HUD settings persist in `config/rs-frame-engine.properties`.
- Generated/output FPS are deliberately shown as unavailable until a real backend submits generated frames.

## Planned features

- Finer scaling controls, true font scaling and additional HUD themes.
- Real / generated / presented-output FPS counters.
- Frametime graph, adaptive pacing analysis and motion-stability controller.
- AutoBenchmark comparison across multiple runs, warm-up control and thermal-state correlation.
- Device-aware profiles for Mali, Adreno, and other GPU families.
- Optional adapters for Sodium, Iris, FerriteCore, and particle optimizers.
- Config backups, explicit permission before changing other mods, and one-step rollback.

## Important engineering notes

Generated FPS must be measured from frames actually submitted for presentation. The overlay must never invent a generated-FPS value. Frame generation cannot replace missing game simulation updates, so extremely low real FPS will still have input-latency and prediction limits.

The current HUD settings screen is an early implementation. Its scale control changes panel geometry and spacing; font glyphs are not yet transformed. Frametime statistics use a rolling 120-frame sample window and are not yet device-validated. AutoBenchmark samples intervals from Minecraft's HUD render callback, not physical display presentation timestamps; it is a repeatable diagnostic aid, not a calibrated hardware benchmark. Run each scenario under comparable world, view-distance, shader, and thermal conditions. Jitter is the standard deviation of sampled frame intervals; a hitch is counted at 50 ms or longer. These are diagnostic indicators, not an automatic frame limiter or a claim of display-present timing. No performance claims are made until tested on actual devices.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for module boundaries and milestones, and [docs/RENDERER_INTEGRATION.md](docs/RENDERER_INTEGRATION.md) for MobileGlues integration findings.

## Build requirements

- JDK 21
- Gradle wrapper or a compatible Gradle installation supported by Fabric Loom 1.14.10

Run `gradle build` from the repository root when ready to compile. No automatic Actions workflow is enabled, to avoid unnecessary runs and artifact storage usage.

## Development stages

1. **Foundation** — project structure, metadata, telemetry and configuration model.
2. **HUD controls** — F9 screen, enable/disable, 2D position controls, draggable preview, preset positions, scaling, opacity and persistence.
3. **Frame pacing telemetry** — rolling jitter and long-frame counters; passive diagnostics only.
4. **HUD refinement** — precise scale, font scaling, style and display metrics.
5. **Benchmark** — initial 20-second guided scenarios and CSV reports; comparison and thermal analysis remain.
6. **Renderer integration** — identify a supported capture/presentation path for MobileGlues.
7. **Reconstruction prototype** — motion estimation, frame synthesis and pacing.
8. **Device tuning** — validate on Mali-G57 and expand GPU profiles.

No APK/JAR build has been run for these changes yet.
