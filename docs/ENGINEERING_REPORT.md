# PAW Engineering Report — v1.0.0

Date: 21 Dec 2026 · Target: Samsung Galaxy S24 FE (SM-S721U class, Exynos 2400e, 8 GB)

## Hardware validation approach

PAW does not trust the spec sheet. On first launch it discovers: device/model/SoC
(`Build` + `/proc/cpuinfo`), Android/API, kernel, ABIs, per-core max/current
frequency from sysfs (tiers assigned by measured frequency, never by CPU index),
ARM HWCAP features via native `getauxval` (NEON, dotprod, i8mm, bf16, SVE…),
total/free RAM, storage, battery level/temperature/charging, PowerManager
thermal status + headroom, and process PSS. The Command Center and
`/v1/system/status` show these measured values.

Reference profile (to be confirmed on-device by the probe): Exynos 2400e,
1× Cortex-X4 + 2× Cortex-A720 + 3× Cortex-A720 + 4× Cortex-A520, Xclipse 940
(unused — CPU-first), 8 GB RAM.

## Architectural decisions

1. **llama.cpp pinned (b5740), FetchContent, CPU-only.** Reproducible native
   build; `n_gpu_layers=0` always; ggml runtime feature dispatch instead of
   forced `-march` flags, so no crash on missing instructions.
2. **KleidiAI opt-in, off by default.** Heterogeneous X4/A720/A520 scheduling
   means per-core kernel validation on real silicon comes before enabling.
   Flip `-DPAW_KLEIDIAI=ON` in CMake to experiment.
3. **One resident model, sequential everything.** Chat, agents, API and
   benchmarks share one engine. On 8 GB this is the difference between stable
   and OOM-killed. Fresh KV context per request keeps agent/RAG context
   assembly explicit and auditable (cost: context re-creation per turn).
4. **Peak-RAM gate before load.** Weights + KV estimate + scratch + overhead
   vs measured free RAM; PAW refuses loads that would exceed it and says why.
   RAM Plus is treated as swap, never as RAM.
5. **Adaptive guardrails, shown not silent.** Thermal (WARM/HOT/CRITICAL),
   battery floor and low-memory states cap threads/context; the cap note is
   displayed. Samsung thermal protection is never touched.
6. **No shell tool for agents.** Tools are calculator (safe parser), local
   knowledge search, diagnostics, benchmark, model info, and confirmation-gated
   HTTPS GET. Tool protocol is explicit `[TOOL:name arg]`, permission-checked.
7. **Secrets in Keystore.** Cloud key + API token AES-256-GCM; never logged,
   never in JSON stores. Local API binds 127.0.0.1 only.
8. **Measured or labelled.** Every generation reports tok/s, TTFT, prompt
   tokens; memory figures are labelled estimates; RAG is labelled lexical.

## Completed (v1.0.0)

- Native inference: inspect/load/unload/cancel/stream, model chat templates,
  ChatML fallback, greedy + top-k/top-p/min-p/temp sampling, stats JSON.
- Model manager: curated catalog (SmolLM2/Qwen2.5/Llama 3.2/Phi-3.5,
  Q4_K_M/Q8_0), licenses pre-install, resumable Range downloads, GGUF magic +
  SHA-256 verification, SAF import, delete, HF live search + repo file listing.
- Chat: streaming, agents, conversations/search/export, TTS + speech input.
- Agents: 9 presets + custom, tool permissions, planner→sequential subtasks→
  synthesis orchestration, run counts.
- Knowledge: txt/md/docx/csv/code ingestion, chunking, hashing-vector RAG with
  citations, approved memories (long-term/project/preference), persistence.
- Hardware: probe, topology, profiles (Battery/Balanced/Performance/Max
  Sustainable/Custom), sliders, memory budget, benchmark history.
- Optimizer: benchmarks 2/3/4/6 threads on-device, recommends, restores
  original config until user applies (rollback), stops on HOT thermal.
- Local API + foreground service; optional OpenAI-compatible cloud routing;
  offline mode; Termux detection/launch (never required).
- CI: unit tests, debug APK, release APK + AAB, SHA-256 sums, dependency SBOM.

## Acceptance criteria status

| Criterion | Status |
|---|---|
| Installs without root | By construction (standard APK, no privileged APIs) — verify on device |
| ≥1 LLM fully on-device | llama.cpp embedded; SmolLM2 360M catalog download — verify on device |
| CPU-only, no GPU dependency | Enforced (`n_gpu_layers=0`, no Vulkan/OpenCL build) |
| Load/unload reliably | Implemented + peak-RAM gate — verify on device |
| Streaming into UI | Implemented (JNI callback → Flow) |
| Download/install models | Implemented (resumable, verified) |
| Measured performance | Implemented (per-generation + benchmark engine) |
| Hardware monitoring | Implemented (Android APIs + sysfs + HWCAP) |
| Adaptive settings | Implemented (thermal/battery/memory guardrails) |
| Agents execute real tasks | Implemented (tool loop, permission-gated) |
| Persistence across restarts | Implemented (JSON stores + RAG index) |
| Local API secure | Localhost-only + optional bearer token |
| Insufficient-memory handling | Peak-RAM refusal + context caps, no crash loop by design |
| Sustained stability | Thermal guardrails; long-session soak still to run on device |
| Release APK + AAB build | CI |
| Documented | README + docs/ |

Nothing above is marked "verified on S24 FE" until it is run on the phone.
CI proves compilation and unit tests; the in-app benchmark produces the real
performance envelope.

## Next

1. On-device smoke: install, download SmolLM2 360M, chat, benchmark, optimizer.
2. Sustained 30-min inference thermal soak; tune thread caps from data.
3. KleidiAI A/B on-device; enable if it wins sustained, not just peak.
4. bitnet.cpp as second backend behind the same interface (ternary models).
5. Neural embedder (small GGUF embedding model) to upgrade RAG.
6. PDF text extraction; whisper.cpp voice; multimodal when a small VLM fits.

## v1.13.0 — AEI integration (2026-12-24)
APEX Engineering Intelligence integrated on the existing foundation: catalog
adds Qwen2.5-Coder-3B-Instruct Q4_K_M (AEI primary, Qwen Research License,
Built with Qwen) and Coder-1.5B fast lane; the Qwen2.5-3B catalog license
label corrected from Apache-2.0 to Qwen Research. 11 AEI specialists join
Agent presets and merge into existing installs. core/Aei.kt ports the AEI
purple-team scanner, DevOps generators, engineering loop and a 16-pair seed
SFT dataset; TrainLab gains the "AEI seed + KB" corpus and Forge gains an
AEI card (purple-scan open file, norms-train the primary). Wider SFT still
needs an F32 base; full specialization is external QLoRA imported as GGUF.

## v1.14.0 candidate — AEI autonomous edge improvement (2026-12-25)
WorkManager 15-minute gated checks (platform minimum, inexact). Training
only when all user gates pass (armed, charging, battery/thermal/RAM/storage,
model idle, no pending candidate, 8 cycles/day cap). Rotating corpus slice,
held-out block, norms-only candidate GGUF, never overwrites current model.
Promotion user-approved by default; bounded pre-approved auto-promotion
only on >=2% held-out valLoss improvement; regressions deleted; rollback
in Forge; full audit log. Prepared locally, awaiting Stephen's push approval.

## v1.15.0 candidate — AEI autonomous curriculum (2026-12-25)
12-domain self-improvement curriculum inside the gated loop: weakest-domain
selection from a mastery ledger, dynamic coding-environment generation into
Forge with structural validation and rubric scoring, domain-focused training
slices, difficulty ladder. Promotion gating unchanged. Prepared locally,
awaiting Stephen's push approval.
