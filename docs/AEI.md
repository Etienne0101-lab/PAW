# APEX Engineering Intelligence in PAW (v1.13.0)

AEI (github.com/Etienne0101-lab/AEI) is Stephen's non-commercial, local-first
software-engineering intelligence. PAW is where it runs and trains on-device.

**Built with Qwen.** AEI's primary model, Qwen2.5-Coder-3B-Instruct, is under
the Qwen Research License (non-commercial). PAW itself stays MIT; models keep
their own licenses, shown in the catalog before download.

## Use AEI in PAW

1. **Models** → download **Qwen2.5-Coder-3B Instruct (AEI primary)** Q4_K_M
   (~2.1 GB). Fast/thermal lane: Qwen2.5-Coder-1.5B (Apache-2.0).
2. **Load** it, then **Agents** → the 11 AEI specialists (Architect,
   Full-Stack, Backend, Frontend, DevOps, QA, Debugging, Security, Red-Team,
   Purple-Team, Code Review). Existing installs get them merged in on update;
   your own agents are untouched.
3. **Forge** → APEX card: purple-scan the open file (evidence, fix, detection,
   regression check), or run Forge/dev-team tasks with an AEI specialist.
4. The engineering loop applies: requirements → repo inspection → plan →
   implement → build → test → debug → review → security review → verify.
   Completion requires evidence; agents are instructed never to simulate.

## Train AEI in PAW

- **On-device, primary model:** Forge → "Train AEI (norms)", or Developer →
  Training with corpus **AEI seed + KB**. Norms-only tuning works on the
  quantized Coder-3B itself (norm tensors are F32). Result is a new GGUF in
  Models; ABBA it against the base and keep the base.
- **On-device, wider scopes:** last-layers/full SFT needs an F32 base —
  SmolLM2-360M F32 is the lab model. A 3B F32 base (~12 GB) does not fit
  this phone; PAW refuses rather than pretending.
- **Full specialization:** QLoRA on external GPU from the AEI repo
  (`training/train_qlora.py`, dataset gates in `training/validate-dataset.mjs`),
  merge → GGUF Q4_K_M → import into PAW Models. Adopt only if it beats the
  base on held-out tasks.
- Grow the dataset with Distill/teacher topics and your KB; the seed corpus
  (16 SFT pairs, 8 domains) is a starting point, not a finished curriculum.

## Honest limits

Norms tuning is modest adaptation, not a new model. On-device numbers
(tokens/sec, loss curves) come from PAW's measured stats on your S24 FE —
nothing here claims a figure the phone hasn't produced.

## Autonomous improvement

See [AEI-AUTO-IMPROVE.md](AEI-AUTO-IMPROVE.md): user-armed 15-minute gated
checks, candidate-only training, user-approved promotion, rollback.
