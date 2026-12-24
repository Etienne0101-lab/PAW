# PAW — Pocket AI Workstation

A native Android, CPU-first, on-device AI workstation. Built for the Samsung
Galaxy S24 FE (Exynos 2400e, 8 GB) class of hardware, with runtime hardware
discovery instead of hardcoded assumptions. No root, no bootloader changes,
no GPU requirement, no Termux requirement, no paid cloud required.

**Engine:** llama.cpp (pinned `b5740`) embedded via NDK/CMake/JNI, GGUF models,
streaming generation, measured tokens/sec + TTFT on every response.

## Quick start (on the phone)

1. Install the APK from CI artifacts (`paw-build` → `app-debug.apk`), or build below.
2. Open **Models** → download **SmolLM2 360M Instruct Q4_K_M** (~258 MB, Apache-2.0).
3. Tap **Load**, then **Chat**. Everything runs on-device; airplane mode works.
4. Try **Command → Optimize threads** to benchmark 2/3/4/6 threads on your silicon,
   and **Agents** for a multi-agent workflow.

## What's inside

| Screen | What it does |
|---|---|
| Command Center | Live measured RAM / battery / thermal / CPU, active model, benchmarks, thread optimizer |
| Chat | Streaming on-device chat, 9 agents, multi-conversation, search, export, voice in/out |
| Model Manager | Curated 0.36B–3.8B GGUF catalog with licenses, resumable verified downloads, import, live Hugging Face discovery, peak-RAM verdicts |
| Agent Studio | Create/edit agents, tool permissions, sequential multi-agent orchestration with synthesis |
| Hardware | Measured CPU topology (tiers by frequency), profiles, threads/context/batch, memory budget |
| Knowledge | Local RAG (chunk + hashing-vector retrieval), document import, approved memories |
| Developer | OpenAI-compatible localhost API, optional cloud provider, offline mode, Termux bridge, logs |
| AEI (in Forge/Agents/Models) | APEX Engineering Intelligence: Qwen2.5-Coder-3B primary (Built with Qwen, non-commercial), 11 engineering specialists, purple-team scan, AEI seed-corpus training via TrainLab — see docs/AEI.md |

## Architecture

- **Kotlin + Jetpack Compose + Material 3**, single module, package-modular core.
- **Native:** `app/src/main/cpp/paw_jni.cpp` — llama.cpp behind a mutex-guarded JNI
  surface (inspect / load / unload / cancel / chat-template / streaming generate).
  CPU-only (`n_gpu_layers = 0`), ggml runtime CPU-feature dispatch; KleidiAI is a
  build-time opt-in (`-DPAW_KLEIDIAI=ON`) pending per-core on-device validation.
- **Sequential scheduling by design:** one resident model on 8 GB. Agents run
  subtasks one at a time; the API shares the same engine.
- **Persistence:** JSON stores in app-private storage; secrets AES-256-GCM in
  Android Keystore. No telemetry, backups disabled for app data.
- **Local API:** `127.0.0.1` only, optional bearer token, SSE streaming,
  `/v1/chat/completions`, `/v1/completions`, `/v1/models`, `/health`, `/v1/system/status`.
- **Adaptive guardrails:** thermal status, battery floor and low-memory state cap
  threads/context — always shown to the user, never silent, never overriding
  Samsung thermal protection.

## Build

Requirements: JDK 17, Android SDK 35, NDK 27, CMake 3.22, Gradle 8.9.

```bash
gradle :app:testDebugUnitTest
gradle :app:assembleDebug          # debug APK (arm64-v8a)
gradle :app:assembleRelease        # release APK (signed if PAW_KEYSTORE* env set)
gradle :app:bundleRelease          # AAB
```

First native build downloads the pinned llama.cpp tarball via CMake FetchContent.
CI (`.github/workflows/android.yml`) runs tests, builds debug+release+AAB, and
publishes SHA-256 checksums plus a dependency SBOM as the `paw-build` artifact.

Release signing: set `PAW_KEYSTORE` (path), `PAW_KEYSTORE_PASSWORD`,
`PAW_KEY_ALIAS`, `PAW_KEY_PASSWORD` in the environment / CI secrets. Without
them the release APK is unsigned and must be signed before distribution.

## Honest limits

See [docs/LIMITATIONS.md](docs/LIMITATIONS.md) and the
[engineering report](docs/ENGINEERING_REPORT.md). Headlines: BitNet/ternary
needs a second engine (bitnet.cpp) — interface ready, not shipped in v1; RAG
embeddings are lexical hashing vectors, not a neural embedder; PDF text
extraction and multimodal/vision are not in v1; on-device S24 FE numbers must
come from the in-app benchmark, not from this README.

## License

MIT (see LICENSE). Models retain their own licenses, shown before install.
