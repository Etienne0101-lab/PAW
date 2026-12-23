# Frontier-Approach Amplification Architecture (v1.8.0)

## Grammar-guided decoding (native, shipped)
`llama_sampler_init_grammar(vocab, gbnf, "root")` wired into the JNI
sampler chain ahead of temp/top-p/dist. GBNF grammars are generated from
the component registry (`core/Grammar.kt`): OpenUI Lang (only registered
components are samplable), strict JSON, and tool calls (only registered
tool names). Studio generation in Local route uses the OpenUI grammar:
invalid syntax, unregistered components and a missing root are unsamplable on-device; argument counts/types remain parser-checked and truncation is flagged distinctly.
Frontier/Sovereign legs do not accept GBNF; they remain prompt+validate.

## Multi-access training & collaboration (PAW Mesh)
Nodes: edge phone, LAN companion (OpenAI-compatible), Sovereign frontier
legs. Flows:
- Frontier/companion → edge: teacher distillation, skill curriculum,
  gap fill, reflection (v1.4–v1.6).
- Edge → companion/frontier: localhost /v1 API, mesh bundles.
- Edge ↔ edge: `paw-mesh-bundle` export/import (KB + skills + workspaces)
  with SHA-256 content dedupe and provenance; gossip convergence, no
  central server, no account.
- Training rounds: corpus moves, weights stay node-local; any node can
  fine-tune (v1.5) and export improved knowledge back.

## Amplification stack (measured, not claimed)
GBNF constrained decoding · RAG with citations · teacher distillation ·
skill self-quiz mastery (on-device answering) · self-consistency voting (Studio Vote ×3, on-device, agreement stamped) · reflection config tuning with rollback · on-device
fine-tuning (norms→full) · Sovereign pooled frontier legs with honest caps.

## Researched, not yet integrated (bleeding edge, with reasons)
- Speculative decoding (draft model / EAGLE-3 / MTP / n-gram lookup):
  1.3–3.7x reported in 2026 llama.cpp runs, best on code/repeats. Needs
  a same-vocab draft resident alongside target (RAM cost on 8 GB) and a
  newer llama.cpp than pinned b5740 for spec APIs. Next step: bump pin,
  A/B draft pair (Qwen2.5 0.5B→1.5B/3B) with acceptance-rate logging.
- KleidiAI kernels: build-time opt-in exists; needs on-device A/B.
- LoRA adapter training/sharing: upstream finetune is full-tensor;
  adapter exchange would make mesh training rounds far cheaper.
- Neural RAG embedder, whisper.cpp, multimodal: documented roadmap.

## Honest boundary
A 360M–3B edge model does not become a frontier model. The system around
it — grammar, retrieval, distillation, voting, fine-tuning, pooled legs —
closes much of the practical gap on grounded, structured tasks, and every
claim carries a measured number (mastery %, tok/s, loss, agreement).
