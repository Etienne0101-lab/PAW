package com.ecogreen.paw.core

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase 1 of the PAW x OpenForge blend: the provider layer.
 *
 * Ported behavior from OpenForge Workbench (agent/gateway.mjs,
 * agent/model-router.mjs, agent/quota.mjs, src/lib/openrouter.ts):
 * OpenRouter's free tier is quota-thresholded (20 req/min; 50 free
 * requests/day, 1,000/day after $10+ lifetime credits), so OpenForge
 * built a custom gateway around it — health-ordered free-model pool,
 * cross-model fallback for `auto`/`:free`, per-model cooldowns on 429,
 * quota calibration via GET /key, and the discipline that an explicitly
 * named paid model is never silently swapped. PAW adopts that discipline
 * natively: keys in the Keystore vault, local model stays the default,
 * cloud is opt-in and offline mode blocks it entirely.
 */

data class RemoteModel(
    val id: String, val name: String, val contextLength: Int,
    val promptPricePerM: Double, val completionPricePerM: Double
) {
    val isFree get() = id.endsWith(":free") || (promptPricePerM == 0.0 && completionPricePerM == 0.0)
    fun meta(): String = buildString {
        if (contextLength > 0) append("${contextLength / 1024}K ctx")
        if (isFree) append(if (isEmpty()) "free" else " · free")
        else append(" · \$%.2f/\$%.2f per M".format(promptPricePerM, completionPricePerM))
    }
}

data class KeyQuota(
    val isFreeTier: Boolean?, val dailyLimit: Int?, val dailyUsed: Int?,
    val dailyRemaining: Int?, val limitRemaining: Double?
) {
    fun line(): String = buildString {
        append(if (isFreeTier == true) "Free tier" else if (isFreeTier == false) "Paid tier" else "Tier unknown")
        if (dailyRemaining != null) append(" · $dailyRemaining free requests left today")
        if (dailyLimit != null) append(" (ceiling $dailyLimit/day)")
        if (limitRemaining != null) append(" · credit headroom \$%.2f".format(limitRemaining))
    }
}

object OpenRouter {
    const val BASE = "https://openrouter.ai/api/v1"
    const val AUTO = "auto"

    // Priority hints from OpenForge's model-router pool; only used when the
    // live catalog actually contains them, so stale ids degrade gracefully.
    val PRIORITY_FREE = listOf(
        "deepseek/deepseek-chat-v3-0324:free", "qwen/qwen3-coder:free",
        "meta-llama/llama-3.3-70b-instruct:free", "google/gemini-2.0-flash-exp:free",
        "deepseek/deepseek-r1:free", "qwen/qwen-2.5-coder-32b-instruct:free"
    )

    private data class Health(var ok: Int = 0, var limited: Int = 0, var cooldownUntil: Long = 0)
    private val health = ConcurrentHashMap<String, Health>()

    fun recordOutcome(model: String, ok: Boolean, rateLimited: Boolean = false) {
        val h = health.getOrPut(model) { Health() }
        synchronized(h) {
            if (ok) h.ok++
            if (rateLimited) { h.limited++; h.cooldownUntil = System.currentTimeMillis() + 60_000 }
        }
    }
    fun inCooldown(model: String): Boolean =
        (health[model]?.cooldownUntil ?: 0) > System.currentTimeMillis()
    fun pressure(model: String): Double {
        val h = health[model] ?: return 0.0
        val total = h.ok + h.limited
        return if (total == 0) 0.0 else h.limited.toDouble() / total
    }
    /** Health order: not cooling down first, then lowest rate-limit pressure. */
    fun orderByHealth(ids: List<String>): List<String> =
        ids.sortedWith(compareBy({ inCooldown(it) }, { pressure(it) }))

    fun parseCatalog(json: String): List<RemoteModel> = runCatching {
        val data = JSONObject(json).optJSONArray("data") ?: return emptyList()
        (0 until data.length()).mapNotNull { i ->
            val m = data.optJSONObject(i) ?: return@mapNotNull null
            val pricing = m.optJSONObject("pricing")
            fun price(k: String) = (pricing?.optString(k)?.toDoubleOrNull() ?: 0.0) * 1_000_000
            RemoteModel(
                id = m.optString("id"), name = m.optString("name", m.optString("id")),
                contextLength = m.optInt("context_length", 0),
                promptPricePerM = price("prompt"), completionPricePerM = price("completion")
            ).takeIf { it.id.isNotBlank() }
        }
    }.getOrDefault(emptyList())

    /** Defensive parse of GET /key (ported from quota.mjs; shapes vary). */
    fun parseKeyInfo(json: String): KeyQuota? = runCatching {
        val data = JSONObject(json).optJSONObject("data") ?: return null
        val freeDaily = data.optJSONObject("free_model_daily_requests")
        fun num(o: JSONObject?, vararg keys: String): Int? =
            keys.firstNotNullOfOrNull { k -> o?.takeIf { it.has(k) && !it.isNull(k) }?.optInt(k) }
        var limit = num(freeDaily, "limit", "ceiling", "max", "total")
        var used = num(freeDaily, "used", "count", "requests", "usage", "value")
        var remaining = num(freeDaily, "remaining", "remaining_requests")
        if (remaining == null && data.has("free_model_daily_requests") &&
            data.opt("free_model_daily_requests") is Number)
            remaining = data.optInt("free_model_daily_requests")
        if (limit != null && used != null && remaining == null) remaining = maxOf(0, limit - used)
        if (remaining != null && limit != null && used == null) used = maxOf(0, limit - remaining)
        KeyQuota(
            isFreeTier = if (data.has("is_free_tier")) data.optBoolean("is_free_tier") else null,
            dailyLimit = limit, dailyUsed = used, dailyRemaining = remaining,
            limitRemaining = if (data.has("limit_remaining") && !data.isNull("limit_remaining"))
                data.optDouble("limit_remaining") else null
        )
    }.getOrNull()

    private fun get(path: String, apiKey: String): String? = runCatching {
        val conn = (URL("$BASE$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("HTTP-Referer", "https://github.com/Etienne0101-lab/PAW")
            setRequestProperty("X-Title", "PAW Pocket AI Workstation")
        }
        if (conn.responseCode !in 200..299) null
        else conn.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()

    fun fetchCatalog(apiKey: String): List<RemoteModel> =
        get("/models", apiKey)?.let { parseCatalog(it) } ?: emptyList()
    fun fetchQuota(apiKey: String): KeyQuota? =
        if (apiKey.isBlank()) null else get("/key", apiKey)?.let { parseKeyInfo(it) }

    /**
     * Candidate chain for a request, gateway discipline:
     * `auto` and `:free` models may fall across the free pool (health-ordered,
     * priority hints first); an explicitly named paid model is never swapped.
     */
    fun candidates(requested: String, catalog: List<RemoteModel>, autoFree: Boolean): List<String> {
        val freeIds = catalog.filter { it.isFree }.map { it.id }
        val pool = orderByHealth(
            (PRIORITY_FREE.filter { it in freeIds } + freeIds).distinct()
        )
        return when {
            requested == AUTO -> pool.take(6).ifEmpty { listOf("openrouter/free") }
            requested.endsWith(":free") && autoFree ->
                (listOf(requested) + pool.filter { it != requested }).take(6)
            else -> listOf(requested)
        }
    }
}

object ProviderRouter {
    data class Result(val text: String, val stats: GenStats, val modelUsed: String, val attempts: Int)

    /**
     * Chat with OpenForge fallback discipline. Retries only when nothing has
     * streamed yet (a half-streamed reply is never duplicated), only across
     * the candidate chain, and records health/cooldown per model.
     */
    fun chat(baseUrl: String, apiKey: String, requestedModel: String,
             messages: List<ChatMessage>, cfg: GenConfig,
             catalog: List<RemoteModel>, onPiece: (String) -> Unit): Result {
        val isOpenRouter = baseUrl.contains("openrouter.ai")
        val chain = if (isOpenRouter)
            OpenRouter.candidates(requestedModel, catalog, cfg.cloudAutoFree)
        else listOf(requestedModel)
        var lastStats = GenStats(false, "no attempt made")
        for ((index, model) in chain.withIndex()) {
            if (index > 0 && OpenRouter.inCooldown(model)) continue
            var emitted = 0
            val (full, stats) = CloudClient.chat(baseUrl, apiKey, model, messages, cfg) { piece ->
                emitted++; onPiece(piece)
            }
            val rateLimited = stats.error.contains("429")
            val empty = stats.ok && full.isBlank()
            OpenRouter.recordOutcome(model, ok = stats.ok && !empty, rateLimited = rateLimited)
            lastStats = stats
            if (stats.ok && !empty) return Result(full, stats, model, index + 1)
            if (emitted > 0) return Result(full, stats, model, index + 1) // never duplicate a stream
            PawLog.add("Provider attempt ${index + 1} ($model) failed: ${stats.error.take(120)}")
            if (!rateLimited && !empty && !stats.error.contains("HTTP 5")) break
        }
        return Result("", lastStats, chain.lastOrNull() ?: requestedModel, chain.size)
    }
}
