# On-device fine-tuning (v1.5.0)

Real gradient training on the phone via llama.cpp's training API
(`llama_opt_init` / `llama_opt_epoch`, ggml AdamW, cross-entropy loss),
not a simulation. The fine-tuned model is saved as a new GGUF in Models.

## What can train
Upstream only marks F32 tensors trainable.
- **Norms only** — norm tensors are F32 even in quantized GGUFs, so this
  works on any installed model. Small parameter count, fast, modest effect
  (style/domain adaptation).
- **Last 2/4/8 layers, Full model** — requires an F32 base. Catalog entry:
  SmolLM2-360M-Instruct F32 (1.45 GB, Apache-2.0). PAW refuses wider scopes
  on non-F32 files rather than silently training nothing.

## Corpus
Knowledge base (everything distilled/imported), chat history, or pasted
text. Minimum 2,000 chars; more is better. Tokenized with the base model's
vocab, ctx 256, stride 128, 95/5 train/val split, per-epoch train loss,
accuracy and validation loss reported from ggml's result API.

## Guardrails
- Inference model is unloaded first to bound RAM; training loads its own
  instance with mmap off (weights are written).
- F32 KV cache (OUT_PROD backward requirement).
- Cancel takes effect between epochs.
- Every run is logged into the KB with its loss curve.
- Judge the result ABBA-style: same prompts on base vs fine-tuned.
  Loss going down on the training corpus is necessary, not sufficient —
  small corpora overfit and can damage general ability. Keep the base.

## Expectations (honest)
CPU training of a 360M F32 model at ctx 256 is minutes-to-tens-of-minutes
per epoch depending on corpus size and thermals; sustained performance
matters more than peak. Norms-only on a Q4 model is far cheaper. This is
parameter-efficient adaptation on-device, not frontier-scale training.
