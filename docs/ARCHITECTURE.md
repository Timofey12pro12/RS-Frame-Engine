# RS Frame Engine — architecture

## Target platform

- Minecraft Java 1.21.11
- Fabric Loader 0.18.1 / Fabric API 0.141.7
- Java 21
- First validation device: MediaTek Helio G99 + Mali-G57
- First renderer integration target: MobileGlues

## Modules and status

| Module | Responsibility | Status |
|---|---|---|
| Fabric client entrypoint | Mod lifecycle | Scaffold |
| Frame telemetry | Count real and submitted generated frames | Foundation only; not wired |
| Frame scheduler | Presentation timing and pacing | Planned |
| Reconstruction backend | Motion estimation and intermediate frames | Research required |
| RS FPS Overlay | Real/generated/output FPS, movable/scalable HUD | Config model only |
| AutoBenchmark | Guided movement tests and measured tuning | Specification |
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

## Initial benchmark scenarios

- Running with jumps.
- Fast repeated camera turns for 15 seconds.
- Slow walking.

Each scenario is measured separately: average frametime, 1%/0.1% lows, frame-time variance, missed presentation deadlines, and thermal state where exposed.

## Build

Use JDK 21 and Gradle 9.2+ with the selected Loom release.

```bash
gradle build
```

No automatic GitHub Actions workflow is enabled at this stage.
