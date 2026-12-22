# PAW v1.0.0 — Known Limitations (honest list)

- **BitNet / 1.58-bit ternary:** not in v1. Ternary weights need bitnet.cpp
  kernels; stock llama.cpp GGUF paths do not run them efficiently. The backend
  boundary (`NativeBridge` / `InferenceEngine`) is where a second engine plugs in.
- **ExecuTorch / LiteRT:** not shipped. llama.cpp GGUF covers the target model
  families with one well-tested CPU path; extra runtimes would bloat the APK
  and split maintenance. Revisit if a model family requires them.
- **RAG embeddings are lexical** (384-dim hashing vectors + trigrams), not a
  neural embedder. Good for keyword-heavy recall, weaker on paraphrase.
- **PDF text extraction:** PDFs can be stored but not text-extracted in v1
  (no fake extraction). Export to .txt/.md/.docx for RAG. DOCX is supported.
- **Voice:** Android speech recognizer + TTS (may use network depending on the
  device's recognizer). No bundled whisper.cpp in v1.
- **Multimodal/vision/OCR:** not in v1. Small VLMs + projector files are a
  planned, resource-gated addition.
- **Fresh KV per request:** each generation re-creates the context and sends
  the full conversation. Correct and auditable, but long chats re-pay prefill.
  Prefix/KV reuse is a future optimization.
- **CPU affinity/frequency:** Android does not grant these to unprivileged
  apps. PAW adapts thread count/context instead. No undocumented settings,
  no thermal-limit overrides, ever.
- **KleidiAI off by default** pending per-core validation on Exynos 2400e.
- **Release signing:** CI builds unsigned release artifacts unless signing
  secrets are provided. Sign before any distribution.
- **Gradle wrapper jar:** not vendored; use Gradle 8.9 (CI does) or run
  `gradle wrapper` once in Android Studio.
- **Model sizes in catalog** are publishers' approximate file sizes; PAW
  verifies GGUF magic and records SHA-256 after download. Peak-RAM figures
  are estimates (labelled in UI), refined by measured benchmarks.
- **Android version:** targetSdk 35, minSdk 26. Behaviour on future Android /
  One UI versions is discovered at runtime (thermal APIs are version-gated).
