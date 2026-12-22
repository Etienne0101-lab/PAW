# Sovereign Router (v1.2.0)

OpenRouter is no longer required, default, or first in PAW. Its free tier
(50 requests/day, 1,000/day after $10+ lifetime credits) is one of the most
restrictive allowances available, so the router pools every legitimate free
tier the user holds a key for and falls back to the on-device model.

## Route order

1. **Companion** — your own llama-server/Ollama (LAN/Tailscale). Unlimited.
2. **NVIDIA NIM** — ~40 req/min, no published daily cap (evaluation terms;
   prompts may be recorded).
3. **Google Gemini** — Flash-Lite ~500/day; Gemma ~14,400/day short prompts
   (free-tier prompts may improve Google products).
4. **Cloudflare Workers AI** — 10,000 Neurons/day, resets 00:00 UTC.
5. **Groq** — 100 req/day/model since the Dec 2026 cut.
6. **SambaNova** — 20 req/day/model while no payment method is linked.
7. **Cerebras / Mistral** — trial/unpublished caps; useful with existing keys.
8. **Custom endpoint** — any OpenAI-compatible base URL.
9. **OpenRouter (optional, last)** — only if explicitly enabled with a key.
10. **On-device model** — final fallback; cannot rate-limit.

Limits checked Dec 2026; providers change them without notice. The only
truly unlimited legs are hardware you own. Pooling is across distinct
providers with your own keys — PAW does not do multi-account quota evasion.

## Behavior

- 429 → that provider cools down (10 min) and the next leg answers.
- Auth/model/network errors skip to the next leg.
- Retries only when nothing has streamed; a half-streamed reply is never
  duplicated.
- A local daily usage ledger (attempts per provider, resets local midnight)
  skips legs whose known allowance is spent. Provider reset times differ,
  so the ledger is a routing hint, not a quota oracle.
- Keys are per-provider, AES-256-GCM in Android Keystore, never logged.
- Route modes: Sovereign (default; local if no legs configured), Local
  only, Single (legacy one-provider cloud).
- Offline mode blocks all hosted legs; on-device inference keeps working.
