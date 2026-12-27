# RS Frame Engine

Advanced Android Minecraft frame-generation and performance engine.

> **Status: early development (0.1.0-dev).** The first real-FPS HUD milestone is implemented. Frame generation, generated-frame counters, AutoBenchmark and renderer integration are not implemented yet.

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
- Real FPS measurement from the client HUD render loop.
- Black/red RS performance panel.
- Generated/output FPS are deliberately shown as unavailable until a real backend submits generated frames.

## Planned features

- Movable, scalable and configurable FPS overlay.
- Real / generated / presented-output FPS counters.
- Frame pacing and motion-stability controller.
- Guided AutoBenchmark: running+jumping, fast camera turns, and slow walking.
- Device-aware profiles for Mali, Adreno, and other GPU families.
- Optional adapters for Sodium, Iris, FerriteCore, and particle optimizers.
- Config backups, explicit permission before changing other mods, and one-step rollback.

## Important engineering notes

Generated FPS must be measured from frames actually submitted for presentation. The overlay must never invent a generated-FPS value. Frame generation cannot replace missing game simulation updates, so extremely low real FPS will still have input-latency and prediction limits.

The current HUD is an initial implementation, not yet a movable settings screen. No performance claims are made until tested on actual devices.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for module boundaries and milestones.

## Build requirements

- JDK 21
- Gradle wrapper or a compatible Gradle installation supported by Fabric Loom 1.14.10

Run `gradle build` from the repository root when ready to compile. No automatic Actions workflow is enabled, to avoid unnecessary runs and artifact storage usage.

## Development stages

1. **Foundation** — project structure, metadata, telemetry and configuration model.
2. **HUD (in progress)** — real FPS measurement and initial overlay rendering.
3. **HUD controls** — F9/settings screen, drag positioning, scaling, style and persistence.
4. **Benchmark** — guided movement scenarios and frame-time analysis.
5. **Renderer integration** — identify a supported capture/presentation path for MobileGlues.
6. **Reconstruction prototype** — motion estimation, frame synthesis and pacing.
7. **Device tuning** — validate on Mali-G57 and expand GPU profiles.

No APK/JAR build has been run for these changes yet.