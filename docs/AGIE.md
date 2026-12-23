# PAW Adaptive Generative Interface Engine (AGIE) — v1.7.0

## Repository audit (basis for integration)
- Architecture: single-module Kotlin/Compose app, `PawViewModel` orchestrates
  core packages (`core/`), screens in `ui/`, native llama.cpp b5740 via JNI
  (`paw_jni.cpp`, mutex-guarded, single resident model).
- Inference: `generate()` routes Sovereign-first with on-device fallback;
  `generateLocal()` forces on-device. AGIE reuses both; no new model resident.
- Persistence: JSON files in app-private storage via `Store`
  (config/memories/skills/workspaces), Keystore vault for secrets.
- Actions/permissions: agent tools are allowlisted with confirmation gates;
  AGIE mirrors that model for UI actions.
- Tests/CI: JVM unit tests + GitHub Actions (unit, debug/release APK, AAB,
  SBOM, checksums, gemini-smoke).

## Protocol choice
- **Primary: OpenUI Lang** (thesysdev/openui, MIT): line-based assignments,
  `root` entry point, forward references, positional args, streaming-first,
  token-efficient vs JSON UI formats. PAW implements its own parser,
  validator and native Compose renderer — no browser/React runtime.
- **Secondary: A2UI** (Google, Apache-2.0, v1.0 Nov 2026): declarative JSON,
  flat component list with IDs, catalog trust boundary, createSurface /
  updateComponents messages. Assessment: A2UI's catalog model matches AGIE's
  registry; its JSON is heavier for small local models, so it is an
  export/import adapter (`A2UiAdapter`), not the generation format. Android
  renderer in the official SDK was still on 0.9.1 at assessment time;
  PAW's native renderer avoids that dependency.

## Subsystem
- `core/GenUi.kt`: value model, tolerant streaming parser (valid prefix
  renders while generating; incomplete lines ignored), component registry
  with machine-readable signatures, validator (allowlist, arg counts,
  node/string limits), prompt builder, workspace model, A2UI adapter.
- `ui/GenUiScreen.kt` (Studio tab): recursive native renderer for 22
  registered components (layout, cards, metric, table, bar chart, forms,
  toggle/slider/input/progress, status, live Hardware/Knowledge/Model
  cards), local interactive state, source editor, workspace switcher,
  A2UI export, action confirmation UI.
- Workspaces persist as OpenUI Lang definitions (data, not code) in
  `workspaces.json`; they render offline with no model loaded.
- Action dispatcher allowlist: `toast:`, `open_tab:` immediate;
  `ask_agent:`, `teach_skill:` require explicit user confirmation.
  Generated UI never authorizes operations and cannot execute code.

## Resource/security posture
Single-resident-model compatible, bounded contexts (registry prompt +
instruction), node cap 200, depth cap 12, string cap 2000, unknown
components degrade to labelled placeholders. Cancellation inherits the
existing generation path. Rendering needs no model.

## Honest limits (v1.7.0)
- Grammar-guided decoding not yet wired (llama.cpp GBNF exists upstream;
  validation+repair is prompt/parse-level for now).
- Resize/rearrange is via source edit or natural-language modify, not
  drag-and-drop. A2UI import is export-complete, import-basic.
- Small edge models will produce simpler/invalid programs more often;
  validator errors are surfaced, and Sovereign/frontier legs generate
  richer workspaces. Mastery of generation quality is measured by the
  validation notes, not claimed.
