# AEI autonomous edge improvement (v1.14.0 candidate)

Built with Qwen. AEI is non-commercial.

## The loop

Android WorkManager runs a **check every 15 minutes** — the platform minimum
for periodic work; timing is inexact and the OS may defer it. A check is not
a training run. A cycle trains only when **every user-approved gate** passes:

- Auto-improve is **armed by the user** in Forge (off by default)
- Charging (user toggle, on by default) and battery at/above the user floor (40%)
- Thermal not HOT/CRITICAL, free RAM ≥1.5 GB, storage free ≥6 GB
  (a candidate is a full ~2.1 GB GGUF; rollback headroom is reserved)
- AEI primary model installed, **not loaded in the app** (never interrupt use)
- No candidate already awaiting approval; max **8 training cycles/day**

Every check, skip, cycle and decision is written to `aei-auto-audit.log`
with its reason. Skips are normal and expected.

## A training cycle

1. Corpus = AEI seed SFT pairs + knowledge base. One rotating 12K-char slice
   per cycle (deterministic by cycle index); the final block is held out and
   never trained on.
2. Norms-only tuning of Qwen2.5-Coder-3B Q4_K_M, 1 epoch, lr 5e-4, ctx 256 —
   gentler than manual training because it repeats.
3. Output is a **candidate** file beside the current model. The current
   model is never overwritten.

## Promotion gating (user-approved)

- **Default:** every candidate waits in Forge for **Approve + promote** or
  **Reject + delete**, with its held-out validation loss vs the current
  model's baseline.
- **Bounded pre-approval (opt-in toggle):** auto-promote only if held-out
  valLoss improves by ≥2%. Regressions are rejected and deleted; small
  improvements still wait for the user; the first candidate always waits
  (no baseline yet).
- **Rollback** to the previous model is always one tap in Forge.

## Honest limits

- Norms tuning is modest, incremental adaptation — not a new model, not
  continuous pretraining, not self-modifying code.
- Repeated training on a small corpus overfits; rotation, held-out
  validation, the daily cap and regression rejection exist for that reason.
  Loss down on held-out data is necessary, not sufficient — ABBA candidates
  against the base on real prompts before trusting a promotion.
- Wider SFT still needs an F32 base; full specialization remains external
  QLoRA exported as GGUF (see AEI.md).
- On-device cycle time and valLoss movement are measured on the phone;
  nothing here claims a figure the S24 FE hasn't produced.
