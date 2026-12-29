# RS Frame Engine — Neural Frame Generation

Status: **model selected; runtime integration and rendering path are not implemented or validated yet.** The existing GPU color blend remains the only connected frame-generation path.

## Android backend decision — 2026-12-30

The LiteRT implementation is **disabled in the in-game UI**. The current launcher/mod integration does not provide a working LiteRT runtime on the target Android setup, so a classpath probe or a visible toggle must not be presented as a working AI generator. The old Java adapter and TFLite model contract remain in the repository as research/prototype code only; they are not the active backend.

The replacement candidate is **ncnn + Vulkan + an ncnn-converted RIFE model**:

- ncnn is a native C++ inference runtime with Android/ARM64 support and a Vulkan compute backend: https://github.com/Tencent/ncnn
- Upstream RIFE ncnn Vulkan implementation and model conversion references: https://github.com/nihui/rife-ncnn-vulkan
- Android port reference (build/CLI reference, not a ready Fabric JNI backend): https://github.com/zyhector/rife-ncnn-android
- Target ABI: Android `arm64-v8a`; target GPU: Mali-G57 MC2. Vulkan availability and performance must be probed on the actual device.
- The existing `.tflite` artifact is **not** an ncnn model. It cannot be loaded by ncnn by renaming it. The Android backend needs compatible ncnn `.param` + `.bin` weights, with model provenance and license recorded.

### Integration stages still required

1. Build ncnn for Android ARM64 with Vulkan enabled using the Android NDK.
2. Implement a small `librs_rife_ncnn.so` JNI bridge and an ABI/version handshake, following the existing optional native-library loading pattern.
3. Add a verified ncnn RIFE model package and validate its exact tensor/input contract.
4. Run inference on a dedicated single-flight worker with bounded memory and no render-thread waits.
5. Connect generated output to the existing GPU presentation path only after inference is proven to complete.
6. Measure frame transfer and inference cost on the phone. The current readback path is GPU→CPU; feeding ncnn Vulkan may require CPU staging and a second upload. That transfer can erase GPU inference gains. Direct OpenGL/Vulkan texture sharing is not assumed.
7. Apply a strict render-budget gate: if the real Minecraft frame time is already above the 16.7 ms target for 60 FPS, pause or lower neural work rather than starving shaders and camera input.

**Current state:** ncnn is a selected replacement direction, not yet integrated. No ncnn JNI library or ncnn model is currently packaged, and no RIFE inference or 60 FPS result is claimed. Until these stages are completed, the existing GPU color-blend path remains the only connected generator.

## Selected neural model

The earlier prototype candidate was **RIFE 4.25 Lite**, using the published FP32 LiteRT export. This TFLite export is retained only as historical prototype context; it is not the selected ncnn model:

- Model card: https://huggingface.co/litert-community/RIFE-4.25-Lite
- Model artifact: `RIFE-4.25-Lite-fp32.tflite`
- Published size: 23.75 MB
- Published license: MIT (verify and preserve the model-card license/provenance when packaging or redistributing).
- Fixed tensor contract:
  - `frame0`: float32 NCHW [1, 3, 256, 512], RGB in [0, 1]
  - `frame1`: float32 NCHW [1, 3, 256, 512], RGB in [0, 1]
  - `timestep`: float32 [1, 1, 1, 1]
  - `interpolated_frame`: float32 NCHW [1, 3, 256, 512]
- The model card documents a fixed 512×256 input and one interpolated output for an arbitrary timestep. The model is a real learned frame-interpolation network, unlike the existing color-blend shader.

This is a candidate model for the first implementation, not a claim that it already runs in RS Frame Engine or is fast enough on the target phone.

## Runtime direction

The current direction is capability-driven LiteRT CompiledModel, but there are two materially different Android distributions:

- **LiteRT in Google Play services** uses the CompiledModel API with CPU/GPU and GPU→CPU fallback. Initialization requires an Android Context through `LiteRt.initialize(context)`. This route is not an NPU implementation.
- **Standalone LiteRT** is bundled with the host application/runtime. Current Android documentation describes CPU/GPU/NPU support and file-path model loading. NPU execution still requires the correct vendor runtime package, a compatible driver, and a model accepted by that delegate. A generic `NPU` symbol is not proof that the MediaTek or Qualcomm delegate is available.

An explicit launcher bridge now defines the supported hand-off: the launcher implements `RifeAndroidContextProvider` and registers it through `RifeAndroidContextBridge.register(...)` before the Fabric client entrypoint initializes. The provider returns a Context without requiring the mod to call hidden Android APIs. The bridge validates the returned object against the visible Android `Context` class and normalizes it through `getApplicationContext()`. The Context is resolved only when a future runtime backend requests it, on a background initialization path. Registration alone does not initialize LiteRT or prove that its runtime is packaged.

A Fabric mod does not own the Android application lifecycle and cannot assume it can obtain an Android Context or add native runtime libraries to the launcher's process. Therefore the Play services route cannot be selected blindly. The new `RifeRuntimeProbe` only checks whether LiteRT API classes are visible to the game class loader and lists accelerator symbols exposed by the API; it does not initialize LiteRT, detect a working device delegate, load RIFE, or prove inference works. The explicit launcher-side Context bridge is now defined in source, but no launcher currently registers it in this repository. The remaining integration step is a real launcher adapter plus a verified standalone runtime packaging path or a Play services dependency supplied by the host. Until then, AI must remain unavailable and the existing shader fallback must stay intact.

References:
- LiteRT CompiledModel Java / Play services API: https://developers.google.com/edge/litert/android/compiled_model_java
- LiteRT Android runtime and accelerator choices: https://developers.google.com/edge/litert/android
- LiteRT migration and standalone NPU guidance: https://developers.google.com/edge/litert/migration


Runtime selection must happen only after the launcher integration path is confirmed:

- **MediaTek Helio G99 / Mali-G57:** first verify standalone LiteRT packaging and the GPU delegate. Treat MediaTek NPU as a separate capability that requires a supported vendor runtime and successful model initialization.
- **Snapdragon / Adreno:** first verify the same generic GPU path. Qualcomm NPU requires its own compatible runtime and model support.
- **Google Play services LiteRT:** use only when the launcher can provide a valid Android Context and the runtime is present; this is a CPU/GPU route, not the NPU route.
- Never map a Mali/Adreno renderer string to an NPU accelerator. The runtime's selected delegate and a successful inference are the only acceptable evidence.

References:
- LiteRT CompiledModel Java / Play services API: https://developers.google.com/edge/litert/android/compiled_model_java
- LiteRT Android standalone runtime and accelerator choices: https://developers.google.com/edge/litert/android
- LiteRT current Android setup and NPU runtime packages: https://developers.google.com/edge/litert/overview

## Source groundwork now present

`RifeFrameCodec` implements the model's host-side tensor conversion:

The Minecraft readback buffers are bottom-row first. The encoder now reverses the source row mapping while converting into the model's top-left-origin tensor coordinates; without this correction, the neural model would receive vertically inverted gameplay. The decoded model output remains top-left-origin, so a future GPU upload/presentation path must preserve or explicitly invert that orientation rather than assuming readback and upload row order are identical.
- Bilinear resampling from RGBA8 source frames to the fixed 512×256 model canvas.
- Aspect-preserving fit: the full source view is retained, and unused canvas margins extend the nearest edge pixels instead of stretching or cropping the image.
- Matching inverse transform when decoding model output back to the original source dimensions.
- RGB channel ordering and NCHW float32 layout in [0,1].
- Conversion of NCHW RGB float output back to tightly packed RGBA8 with opaque alpha.
- Caller-owned reusable arrays/buffers; the codec itself does not allocate per frame.
- Input dimensions, stride, buffer positions, and remaining capacities are validated.

This is preprocessing/postprocessing only. It does not load the model, execute inference, allocate a GPU texture, or present a generated frame. It must run on a worker thread because its resampling loops are CPU work.

The previous direct-resize approach was replaced: the codec now fits the full source image into the 2:1 model canvas without geometric stretching, extends edge pixels into unused margins, and applies the inverse mapping when decoding to the original aspect ratio. This is source-level groundwork only; visual edge behavior still needs validation with Minecraft scenes. The chosen model also needs two timestep evaluations (1/3 and 2/3) for two generated slots; no batched two-timestep execution has been demonstrated, so both inference calls and all transfers must meet the real-frame deadline independently.

## Runtime adapter contract now present

`RifeInferenceBackend` defines the boundary between the frame engine and a future inference runtime. It requires a one-time `load`, one-timestep `infer`, an explicit selected-accelerator report, a runtime diagnostic name, and `close`. Its contract requires adapters to validate the actual model signature and to use caller-owned reusable tensors without retaining their arrays. It also distinguishes CPU, GPU, MediaTek NPU, and Qualcomm NPU as separate runtime-reported capabilities.

A reflection-only standalone LiteRT CPU adapter now implements this interface in source. It verifies the local model SHA-256, creates the standalone CPU runtime, checks the live tensor metadata against the exact RIFE contract, reuses the model and TensorBuffers, and enforces single-thread ownership. It is composed with `NeuralFrameWorker` by `RifeNeuralSession`, but the session is not instantiated by the client entrypoint or connected to Minecraft capture/rendering. It does not provide GPU/NPU acceleration and has not been run against a packaged LiteRT runtime or the actual model on-device.

## LiteRT classpath preflight now present

`RifeRuntimeProbe` performs a non-invasive classpath inspection for the CompiledModel API, Accelerator API, and Play services entry point. It reports only a runtime *candidate* and the accelerator symbols visible to the class loader. It deliberately does not initialize native libraries, create a model, request GPU/NPU access, or claim that a device delegate is operational. A successful preflight is only permission to attempt a later runtime initialization; model signature validation and an actual inference are still required.

## Launcher bridge and LiteRT API preflight

The launcher hand-off is now explicit. A compatible Android launcher can implement `RifeAndroidContextProvider` and register it with `RifeAndroidContextBridge.register(...)` before Fabric client initialization. The bridge validates the returned object against the Android `Context` class and resolves its application Context only when requested from a background runtime initialization path. No hidden `ActivityThread` lookup is used. This repository does not include a launcher-side provider, so the bridge currently reports as unregistered unless the host integrates it.

`RifeRuntimeProbe` now checks more than class names: it looks for the documented file-path model factory signature, model tensor-type query methods, tensor layout dimensions, input/output buffer factory methods, list-based execution, float read/write methods, close methods, and the standalone CPU bootstrap surface. This is still a classpath/API-shape preflight only. It does not instantiate the runtime, inspect a real model's tensor metadata, prove that the selected GPU/NPU delegate works, or execute inference.

The current standalone Android quickstart documents `CompiledModel.create(filePath, options)`, `createInputBuffers()`, `createOutputBuffers()`, and `run(inputs, outputs)`. Other documented API variants expose an explicit Environment and signature-keyed overloads. The reflection adapter now supports both factory/buffer/run variants and both one-argument or signature-aware tensor metadata queries. It always requests CPU and prefers the standalone two-argument factory when available. `TensorType` reports its element type and layout; the adapter rejects metadata that does not match the fixed RIFE tensor contract. See the [official standalone Android guide](https://developers.google.com/edge/litert/android) and [Java / Play services guide](https://developers.google.com/edge/litert/android/compiled_model_java).

## Single-flight worker groundwork now present

`NeuralFrameWorker` now provides a runtime-neutral worker implementation. Its allocation-free `validateSourceDimensions(...)` preflight checks source dimensions and the complete 32 MiB workspace budget before buffers are allocated. It loads the supplied backend on a daemon worker thread, accepts only packed RGBA8 pairs matching its fixed output dimensions, copies submissions into preallocated buffers, drops submissions while loading or busy, and performs two sequential RIFE evaluations at timesteps 1/3 and 2/3. It measures preprocessing, inference, and output conversion separately, decodes generated images to compact 512×256 RGBA8 model-canvas buffers, publishes both generated images together, and exposes a non-waiting copy method for a future render-thread consumer. Its staging workspace is bounded to 32 MiB: two source-resolution input buffers, four 512×256 RGBA output buffers, and three reusable model tensors. Generated outputs remain at model resolution; the future renderer must crop the aspect-fit padding with matching UV coordinates instead of upscaling the padded canvas.

`RifeFramePipeline` now connects the opt-in world-pass readback pair to `RifeNeuralSession`. Its `start(modelDirectory, verifiedModelSha256)` entry point validates source dimensions, allocates only two compact model-output slots, and opens the session on a daemon setup thread. `tick(client)` is called from the client tick: it passes read-only views of the two reusable readback frames to the single-flight worker, which copies them into its own preallocated staging pair, then polls newly published neural output without waiting for inference. The bridge uploads each new pair into two reusable 512×256 RGBA8 GPU textures through Minecraft's `CommandEncoder.writeToTexture` API and exposes their `GpuTextureView`s, source-pair sequence, and aspect-fit UV bounds. A dedicated fullscreen RIFE pipeline samples the correct output texture for each generated slot and draws it into the main render target. It maps the model's aspect-fit content rectangle and accounts for the top-left model output orientation. Before presentation, the bridge requires the output sequence to match the newest completed readback pair, the capture interval to be within 25% of the measured real-world render interval, and the newest source frame to remain fresh; otherwise `FrameGenerationController` falls back to the existing non-AI GPU blend. While a RIFE session is active, readback capture is allowed up to 20 Hz, but the existing adaptive 7.5/5 Hz backoff remains; a backoff interval that no longer aligns with gameplay prevents stale neural frames from being shown. The HUD now reports the runtime accelerator and inference time. `copyLatestGeneratedPair(...)` remains available for diagnostics or another consumer. The bridge has no UI start control and is not started automatically; a caller must provide the exact independently verified TFLite SHA-256 and model directory. Resolution changes invalidate the session and require an explicit restart. This is source-level presentation integration, not proof of successful LiteRT inference or device performance.

## Intended frame path

1. Capture two completed real world color frames. Do not include GUI/HUD layers in the model input.
2. Submit the pair to a single-flight worker. Never wait for inference on Minecraft's render thread and never build an unbounded queue.
3. Convert/resample RGB to the model's 512×256 NCHW float input. Reuse all tensor and staging buffers.
4. Run RIFE at the required timestep(s). For two synthetic slots at 1/3 and 2/3, the initial design requires two inferences per real-frame pair unless the model/runtime provides a verified batched path.
5. Keep the generated result at 512×256 RGBA8, upload it to a GPU texture, and crop the aspect-fit padding with a source-aspect UV rectangle. Publish it only if it still belongs to the newest valid frame pair.
6. The render hook consumes a ready result without blocking. If inference is late, failed, or stale, skip that AI slot and use the explicitly selected non-AI fallback; never display an old generated frame as if it were current.
7. Reset pending work on world changes, render-target resize, device/context replacement, scene cuts, model unload, or generation disable.

The worker's output memory is now independent of the Minecraft source resolution: two full-resolution inputs are retained, while working and published generated images are fixed at 512×256. This avoids allocating four additional full-resolution output frames; the 32 MiB cap still rejects oversized capture resolutions. The model-canvas output includes edge-extended padding. `NeuralFrameWorker` exposes normalized left/top/right/bottom content UV bounds (top-left-origin image coordinates), so a future GPU presentation pass can crop the padding without stretching the image; the renderer must account for its texture-v coordinate convention.\n\nThe current GPU history path and the neural path are separate implementations. The current Minecraft GPU API does not automatically make LiteRT tensors zero-copy. The first implementation may require GPU readback, CPU preprocessing, inference, and GPU upload; every transfer must be timed because it can erase the benefit of interpolation.

## Performance and memory policy

- Keep inference asynchronous and single-flight; drop new work when busy rather than accumulating latency.
- Reuse model, tensors, CPU staging buffers, and upload buffers. Never compile/recreate the model per frame.
- Start with the model's fixed 512×256 input. Do not upscale input to the full Minecraft render resolution without evidence that the device can sustain it.
- Track model-load time, inference time, preprocessing time, upload time, dropped/stale results, selected accelerator, and thermal/performance state separately.
- A generated slot is valid only when its matching inference output is ready before the render deadline.
- If inference misses its deadline or sustained cost worsens real rendering, automatically disable AI generation and fall back safely.
- Keep the existing 5-chunk optimizer ceiling unchanged. Neural generation must not increase render distance or simulation distance.
- Do not claim 60 output FPS from the intended x3 schedule. It requires two timely neural outputs per real-frame pair, successful outer presentation, and adequate real render cadence.

## Integration blockers before calling AI generation implemented

1. Supply a compatible standalone LiteRT Java/native runtime through the Android launcher process and confirm its classes and native libraries are visible to the game class loader. A reflection-based CPU adapter is present, but the repository still has no LiteRT dependency, runtime packaging, launcher runtime provider, or successful model-load/inference validation.
2. Confirm the RIFE TFLite model loads and all four tensor shapes match the model signature.
3. Validate GPU execution on the actual Mali-G57 driver. Measure CPU fallback separately. Do not label renderer-string detection as proof of NPU availability.
4. Validate the connected capture → preprocessing → inference → upload → render path on the exact Minecraft/MobileGlues build.
5. Validate model output visually against Minecraft scenes with fast camera movement, particles, foliage, UI, and scene cuts.
6. Measure real render FPS, inference latency, transfer costs, generated-slot deadline hit rate, memory, heat, and physical display cadence on the target device.

## Current truth

- Existing connected generator: two-frame GPU color blend with a pixel-disagreement heuristic.
- Neural model selected for integration: RIFE 4.25 Lite FP32 LiteRT export.
- Neural runtime integration: a reflection-based standalone LiteRT CPU adapter, session composition, bounded worker, and opt-in `RifeFramePipeline` capture-to-inference bridge exist in source. The bridge is polled by the client tick but is not started automatically and has no settings control.
- Neural inference: not running by default; the bridge requires an explicit start call with a trusted model checksum and model directory, and the launcher must expose the matching LiteRT runtime.
- Helio/Mali NPU adapter: not implemented or validated.
- Snapdragon/Adreno NPU adapter: not implemented or validated.
- Neural output presentation: two RIFE textures are uploaded and a dedicated fullscreen render pass draws the matching slot when sequence/timing checks pass; otherwise the non-AI GPU blend is used.
- No build, test, or device validation has been run for this plan.

## Model artifact storage groundwork now present

`RifeModelStore` defines the official Hugging Face model URL and MIT attribution, and provides a background-call-only download/cache helper. It caps the artifact at 32 MiB, enforces HTTPS after redirects, streams through a bounded buffer, checks the exact byte count when supplied, verifies a caller-provided SHA-256, writes to a temporary file, and replaces the cached model only after verification. A previously cached model is preserved if a replacement download fails. Downloads are serialized within the game process so two simultaneous session opens cannot overwrite the same temporary `.part` file.

The converted TFLite file's own SHA-256 must be supplied from its published `SHA256SUMS` manifest. The model card's separately listed checkpoint-archive hash is not interchangeable and is deliberately not hardcoded. No checksum has been assumed, no model is downloaded automatically, and this storage helper is not yet called by the mod.

## Android host preflight and strict tensor contract

RifeRuntimeEnvironmentProbe now checks whether the running VM identifies as Android and whether Android Context/Application API classes and an ActivityThread accessor are visible to the mod class loader. It only inspects class metadata; it does not invoke hidden Android APIs or obtain an application object. The explicit `RifeAndroidContextBridge` exists in source, but this probe does not call it and no launcher provider is registered by this repository. This distinction matters because a Fabric client mod is not itself an Android application component. Android classes being present is not proof that the mod can obtain a usable Context.

RifeModelContract records the exact public model signature and validates runtime-reported tensor metadata before inference: three float32 inputs (frame0, frame1, timestep) and one float32 output (interpolated_frame), with fixed NCHW shapes. A future adapter must translate the actual runtime metadata into these specs; the contract does not inspect a model file by itself.

The entrypoint logs both runtime-classpath and Android-host preflight results. These are diagnostics only. The context bridge and CPU adapter exist as source components, but no launcher provider, model session, model load, or inference is connected to the client entrypoint.

## LiteRT API surface preflight

The classpath probe now checks not only whether the CompiledModel and Accelerator classes are visible, but also whether the expected CompiledModel buffer/run/close methods and TensorBuffer float read/write/close methods are exposed. This remains a method-name preflight only: overload compatibility, runtime initialization, model metadata, delegate selection, and successful inference still require a concrete adapter and device validation.

Current official LiteRT Android guidance recommends the CompiledModel API. The bundled Android runtime is distributed as Android AAR dependencies (with a separate GPU artifact), while Google Play services uses a different initialization path. This Fabric mod is not an Android Gradle application, so adding those AAR coordinates to the current Loom build would not by itself package or initialize the Android runtime correctly. The integration must first establish how the target launcher exposes a compatible runtime and, if needed, a supported Context bridge. No LiteRT dependency has been added to the mod build.


## Standalone LiteRT CPU adapter groundwork

`RifeLiteRtCpuBackend` is now a concrete reflection-based implementation of `RifeInferenceBackend`. `RifeNeuralSession` composes the checksum-verified model store, this CPU backend, and the bounded worker behind one explicit background-setup entry point. It intentionally has no compile-time Android or LiteRT dependency, so the Fabric mod can still compile independently of an Android SDK. At runtime it requires the launcher to expose the standalone LiteRT Java classes and their matching native libraries in the game process.

The adapter:
- Supports standalone `CompiledModel.create(filePath, options)` and the optional-Environment overload where that is the only available factory; it supports no-argument and signature-aware input/output buffer factories and matching list-based run overloads.
- Requires a caller-supplied SHA-256 and rejects a missing, oversized, or mismatched model file before loading.
- Requests `Accelerator.CPU` only; it does not pretend that Mali/Adreno renderer detection means GPU or NPU inference.
- Supports the documented single-accelerator and varargs `CompiledModel.Options` constructor shapes.
- Creates one `CompiledModel` on the worker thread, using the standalone two-argument factory where available or an explicit `Environment` when required.
- Reads the actual named tensor metadata and rejects any mismatch in names, float32 element type, or fixed shapes.
- Allocates input/output TensorBuffers once and reuses them for each inference.
- Enforces that load, inference, and teardown stay on the same thread, and releases partially initialized native resources on failure.

One remaining allocation is imposed by the public `TensorBuffer.readFloat()` API used here: it returns a fresh output float array for each inference, which is copied into the worker-owned destination. That means two temporary output arrays per generated pair at the current two-timestep schedule. This is a known memory/GC optimization target, not a claim of allocation-free inference.

`RifeNeuralSession.open(...)` now performs the explicit model-store → backend → worker composition when a trusted artifact checksum and model directory are supplied. It must be called from a background setup task because model verification/download is synchronous. Source dimensions and the 32 MiB workspace cap are validated before any network request, so invalid capture sizes do not trigger a model download. The session is still not created by `RSFrameEngineClient`, is not wired to Minecraft frame capture, and does not upload or display generated frames. It has not been compiled, loaded against a real LiteRT distribution, run with the RIFE artifact, or measured on the Helio G99. A successful classpath probe is not runtime validation.
