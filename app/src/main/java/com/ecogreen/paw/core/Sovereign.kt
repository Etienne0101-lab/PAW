package com.ecogreen.paw.core

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Sovereign Router (v1.2.0): OpenRouter is no longer required, default, or
 * first. Its free tier (50 requests/day) is one of the most restrictive
 * allowances available, so PAW pools every legitimate free tier the user
 * holds a key for, health-ordered with cooldowns, and falls back to the
 * on-device model — the one leg that can never return 429.
 *
 * Honest limits (checked Dec 2026, providers change these without notice):
 * the only truly unlimited legs are ones the user owns (on-device PAW and a
 * self-hosted companion). NVIDIA NIM publishes no daily cap (~40 RPM,
 * evaluation terms, prompts may be recorded). Gemini Flash-Lite ~500/day,
 * Gemma ~14,400/day short prompts. Cloudflare 10,000 Neurons/day. Groq was
 * cut to 100/day/model. SambaNova 20/day/model. Pooling is across distinct
 * providers with the user's own keys — never multi-account quota evasion.
 */
data class ProviderPreset(
    val id: String, val name: String, val baseUrl: String, val defaultModel: String,
    val allowance: String, val dailyApprox: Int?, // null = no published daily cap
    val signupUrl: String, val note: String, val keyOptional: Boolean = false
)

object Providers {
    val presets = listOf(
        ProviderPreset("companion", "Companion (your hardware)", "", "local",
            "Unlimited — your own llama-server / Ollama on LAN or Tailscale", null,
            "", "Set the companion URL below (e.g. http://192.168.1.20:8080/v1). Truly unlimited.",
            keyOptional = true),
        ProviderPreset("nvidia", "NVIDIA NIM", "https://integrate.api.nvidia.com/v1",
            "nvidia/nemotron-3.5-lightning-30b-a3b",
            "~40 req/min, no published daily cap", null,
            "https://build.nvidia.com", "Free prototyping tier; evaluation terms, prompts may be recorded."),
        ProviderPreset("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai",
            "gemini-3.5-flash-lite",
            "Flash-Lite ~500/day · Gemma ~14,400/day (short prompts)", 500,
            "https://aistudio.google.com/app/apikey", "Free-tier prompts may improve Google products. Paste your PAW_AI key here once — CI smoke-tests it, the app stores it in Keystore."),
        ProviderPreset("cloudflare", "Cloudflare Workers AI",
            "https://api.cloudflare.com/client/v4/accounts/{account}/ai/v1",
            "@cf/openai/gpt-oss-20b",
            "10,000 Neurons/day (~600 short questions), resets 00:00 UTC", 600,
            "https://dash.cloudflare.com", "Needs your Cloudflare account ID (below) plus an API token."),
        ProviderPreset("groq", "Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-20b",
            "100 req/day/model, 200K tokens/day (cut Dec 2026)", 100,
            "https://console.groq.com/keys", "Very fast; daily cap is now tight."),
        ProviderPreset("sambanova", "SambaNova", "https://api.sambanova.ai/v1", "gpt-oss-120b",
            "20 req/day/model, 200K tokens/day", 20,
            "https://cloud.sambanova.ai", "Free while no payment method is linked."),
        ProviderPreset("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "gpt-oss-120b",
            "Trial credits only (no permanent free tier)", null,
            "https://cloud.cerebras.ai", "Useful if you already hold credits."),
        ProviderPreset("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-small-latest",
            "Free mode caps unpublished; check your Limits page", null,
            "https://console.mistral.ai", "Free-mode API access varies by account."),
        ProviderPreset("custom", "Custom endpoint", "", "",
            "Whatever your endpoint allows", null,
            "", "Uses the single-provider base URL/model/key below.", keyOptional = true),
        ProviderPreset("openrouter", "OpenRouter (optional, last)", OpenRouter.BASE, OpenRouter.AUTO,
            "50 free req/day (1,000 after $10+ credits)", 50,
            "https://openrouter.ai/keys", "Demoted: never required, only used if you add a key and enable it.")
    )
    fun byId(id: String) = presets.firstOrNull { it.id == id }

    fun resolveBaseUrl(p: ProviderPreset, cfg: GenConfig): String = when (p.id) {
        "companion" -> cfg.companionUrl.trim()
        "custom" -> cfg.cloudBaseUrl.trim()
        "cloudflare" -> if (cfg.cloudflareAccountId.isBlank()) ""
            else p.baseUrl.replace("{account}", cfg.cloudflareAccountId.trim())
        else -> p.baseUrl
    }
    fun resolveModel(p: ProviderPreset, cfg: GenConfig): String =
        cfg.providerModels[p.id]?.takeIf { it.isNotBlank() }
            ?: if (p.id == "custom") cfg.cloudModel else p.defaultModel
}

data class ProviderLeg(val preset: ProviderPreset, val baseUrl: String,
                       val model: String, val apiKey: String)

object Sovereign {
    private val cooldownUntil = ConcurrentHashMap<String, Long>()
    fun cooldown(id: String, ms: Long = 600_000) {
        cooldownUntil[id] = System.currentTimeMillis() + ms
    }
    fun inCooldown(id: String) = (cooldownUntil[id] ?: 0) > System.currentTimeMillis()
    fun clearCooldowns() = cooldownUntil.clear()

    /**
     * Ordered legs for a request: preset priority order, skipping disabled
     * providers, missing keys/URLs/models, providers in cooldown, and legs
     * whose known daily allowance is already spent (per the local ledger).
     * OpenRouter is excluded unless explicitly enabled with a key.
     */
    fun legs(cfg: GenConfig, keyFor: (String) -> String,
             usageToday: Map<String, Int>): List<ProviderLeg> =
        Providers.presets.mapNotNull { p ->
            if (p.id !in cfg.providerEnabled) return@mapNotNull null
            val base = Providers.resolveBaseUrl(p, cfg)
            val model = Providers.resolveModel(p, cfg)
            val key = keyFor(p.id)
            if (base.isBlank() || model.isBlank()) return@mapNotNull null
            if (!p.keyOptional && key.isBlank()) return@mapNotNull null
            if (inCooldown(p.id)) return@mapNotNull null
            val cap = p.dailyApprox
            if (cap != null && (usageToday[p.id] ?: 0) >= cap) return@mapNotNull null
            ProviderLeg(p, base, model, key)
        }

    /** Estimated combined daily headroom across configured legs (null-cap legs = unbounded). */
    fun headroomNote(legs: List<ProviderLeg>, usageToday: Map<String, Int>): String {
        if (legs.isEmpty()) return "No provider legs configured — add a free key below or use the on-device model."
        val unbounded = legs.any { it.preset.dailyApprox == null }
        val capped = legs.sumOf { maxOf(0, (it.preset.dailyApprox ?: 0) - (usageToday[it.preset.id] ?: 0)) }
        val names = legs.joinToString(" → ") { it.preset.name }
        return "Route: $names" + when {
            unbounded -> " · includes an uncapped leg"
            capped > 0 -> " · ~$capped capped requests left today, then on-device"
            else -> " · capped legs spent, on-device fallback"
        }
    }

    fun fetchModelIds(baseUrl: String, apiKey: String): List<String> = runCatching {
        val conn = (URL(baseUrl.trimEnd('/') + "/models").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
        }
        if (conn.responseCode !in 200..299) return emptyList()
        val data = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            .optJSONArray("data") ?: return emptyList()
        (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id") }
            .filter { it.isNotBlank() }
    }.getOrDefault(emptyList())
}

object SovereignRouter {
    data class Result(val text: String, val stats: GenStats, val providerUsed: String,
                      val modelUsed: String, val attempts: Int)

    /**
     * Walk the legs in order. Retry discipline: only when nothing has
     * streamed yet; 429 puts that provider in cooldown and moves on;
     * auth/model errors skip to the next provider; a half-streamed reply
     * is never duplicated. Usage is recorded per attempt that reached a
     * provider (failed attempts count against most free quotas too).
     */
    fun chat(legs: List<ProviderLeg>, messages: List<ChatMessage>, cfg: GenConfig,
             catalog: List<RemoteModel>, recordUsage: (String) -> Unit,
             onPiece: (String) -> Unit): Result {
        var lastStats = GenStats(false, "No provider legs configured.")
        for ((index, leg) in legs.withIndex()) {
            var emitted = 0
            val (full, stats) = runCatching {
                if (leg.preset.id == "openrouter")
                    ProviderRouter.chat(leg.baseUrl, leg.apiKey, leg.model, messages, cfg, catalog) { piece ->
                        emitted++; onPiece(piece)
                    }.let { it.text to it.stats }
                else CloudClient.chat(leg.baseUrl, leg.apiKey, leg.model, messages, cfg) { piece ->
                    emitted++; onPiece(piece)
                }
            }.getOrElse { e -> "" to GenStats(false, "Network: ${e.message?.take(160)}") }
            recordUsage(leg.preset.id)
            lastStats = stats
            val empty = stats.ok && full.isBlank()
            if (stats.ok && !empty)
                return Result(full, stats, leg.preset.name, leg.model, index + 1)
            if (emitted > 0)
                return Result(full, stats, leg.preset.name, leg.model, index + 1)
            if (stats.error.contains("429")) Sovereign.cooldown(leg.preset.id)
            PawLog.add("Sovereign leg ${leg.preset.id}/${leg.model} failed: ${stats.error.take(120)}")
        }
        return Result("", lastStats, "none", "", legs.size)
    }
}
