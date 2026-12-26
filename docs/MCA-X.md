# MCA-X integration

PAW can optionally use MCA-X (Multidimensional Cognitive Architecture,
https://github.com/Etienne0101-lab/MCA-X) as a cognitive layer around
training and generation: epistemic/provenance-gated memory, domain-gated
retrieval, and an unsupported-conclusion guard. MCA-X does not train
weights; TrainLab, candidate-only training, and user-approved promotion
gates are unchanged.

## Behaviour (peak preservation)

- **Default OFF.** With the toggle off, no base URL set, or the MCA-X
  server unreachable, PAW behaves exactly as before: local
  `Knowledge.contextBlock` RAG and existing TrainLab corpus sources.
- **Enabled:** agent/chat context appends MCA-X guarded evidence (cited
  record ids, epistemic status shown, flagged hypothetical/contradicted/
  expired/unsourced records counted but never asserted). The `mcax`
  TrainLab corpus source trains only on VERIFIED/OBSERVED records with
  source provenance; excluded records are counted in the log.

## Setup

1. Deploy MCA-X (see MCA-X `docs/DEPLOYMENT.md`) or run it on a LAN host.
2. In PAW's Developer Console, "MCA-X cognitive layer" card: set the
   base URL (https; http only for localhost/private LAN) and API key,
   then Save. The key is stored in PAW's Android-Keystore Vault
   (provider slot `mcax`), never in plaintext and never shown back;
   leave the field blank to keep a saved key, or Clear key to remove it.
   The gated-corpus export endpoint requires an MCA-X admin-role key.
3. Tap **Test connection** — it checks liveness and, when a key is
   saved, that the key is accepted. Then enable the MCA-X toggle.
   The status line shows off / not configured / reachable / unreachable;
   unreachable always fails open to local RAG.

## Benchmarking

Vanilla vs MCA-X-augmented A/B protocol (same model/data/budget,
training + performance + generation planes) lives in MCA-X:
`python3 -m mca_x.benchmarks.cognitive_ab` and `docs/PAW_INTEGRATION.md`.
Feed verdicts into PAW's existing user-approved promotion gate.

No Gemma models are used anywhere in this integration.
