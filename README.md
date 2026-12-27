# RS Frame Engine

Advanced Android Minecraft frame-generation and performance engine.

> **Status: early development scaffold (0.1.0-dev).** This repository does not yet contain a working frame-generation backend. The current code establishes the Fabric client entrypoint, initial configuration model, and telemetry foundation.

## Initial target

- Minecraft Java 1.21.11
- Fabric Loader 0.18.1
- Fabric API 0.141.7
- Java 21
- First device for validation: MediaTek Helio G99 / Mali-G57
- First renderer integration target: MobileGlues

## Planned features

- Real / generated / submitted-output FPS overlay with free positioning, scaling, and styling.
- Frame pacing and motion-stability controller.
- Guided AutoBenchmark: running+jumping, fast camera turns, and slow walking.
- Device-aware profiles for Mali, Adreno, and other GPU families.
- Optional adapters for Sodium, Iris, FerriteCore, and particle optimizers.
- Config backups, explicit permission before changing other mods, and one-step rollback.

## Important

Generated FPS must be measured from frames actually submitted for presentation. The overlay must never invent a generated-FPS value. Frame generation cannot replace missing game simulation updates, so extremely low real FPS will still have input-latency and prediction limits.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for module boundaries and milestones.

## Build requirements

- JDK 21
- Gradle 9.2 or newer compatible with Fabric Loom 1.14.10

Run `gradle build` from the repository root when ready to compile. No automatic Actions workflow is enabled yet, to avoid unnecessary runs and artifact storage usage.

## Development stages

1. **Foundation** — project structure, metadata, telemetry and configuration model.
2. **HUD** — real FPS measurement and configurable overlay.
3. **Benchmark** — guided movement scenarios and frame-time analysis.
4. **Renderer integration** — identify a supported capture/presentation path for MobileGlues.
5. **Reconstruction prototype** — motion estimation, frame synthesis and pacing.
6. **Device tuning** — validate on Mali-G57 and expand GPU profiles.

No performance claims are made until tested on actual devices.
