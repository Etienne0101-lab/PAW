package com.ecogreen.paw.core

import android.content.Context
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * MCA-X cognitive-architecture client (PAW x MCA-X integration).
 *
 * MCA-X is the cognitive layer around PAW training/generation: epistemic +
 * provenance-gated memory, domain-gated retrieval, unsupported-conclusion
 * guard. It does not train weights and does not change PAW's promotion
 * gates; candidate-only training and user-approved promotion are untouched.
 *
 * Peak preservation: [enabled] defaults OFF and [augmentedContextBlock]
 * returns the exact local [Knowledge.contextBlock] result when disabled,
 * unconfigured, or on any network/server failure (fail-open to local RAG).
 *
 * Settings: base URL + toggle in SharedPreferences "paw_mcax"; the API key
 * reuses PAW's existing Keystore-backed per-provider secret slot
 * (Store.providerKey("mcax") / setProviderKey) -- never hardcoded, never
 * logged. Plain HTTP is refused except localhost/private-LAN hosts.
 * Gemma model ids are refused by policy (Stephen's directive).
 */
object McaX {
    private const val PREFS = "paw_mcax"
    private const val KEY_PROVIDER_ID = "mcax"
    private const val TIMEOUT_MS = 3_000

    @Volatile private var appContext: Context? = null
    @Volatile private var store: Store? = null

    /** Call once from PawViewModel init. Safe to call repeatedly. */
    fun init(context: Context, store: Store) {
        appContext = context.applicationContext
        this.store = store
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Master toggle. Default OFF: existing PAW behaviour is unchanged. */
    var enabled: Boolean
        get() = prefs()?.getBoolean("enabled", false) ?: false
        set(v) { prefs()?.edit()?.putBoolean("enabled", v)?.apply() }

    /** Deployed MCA-X base URL, e.g. https://mca.example.com (no path). */
    var baseUrl: String
        get() = prefs()?.getString("baseUrl", "") ?: ""
        set(v) { prefs()?.edit()?.putString("baseUrl", v.trim().trimEnd('/'))?.apply() }

    /** API key via PAW's Keystore Vault slot; write-only from settings UI. */
    fun setApiKey(key: String) { store?.setProviderKey(KEY_PROVIDER_ID, key) }
    fun clearApiKey() { store?.setProviderKey(KEY_PROVIDER_ID, "") }
    private fun apiKey(): String = store?.providerKey(KEY_PROVIDER_ID) ?: ""

    /** Whether a key is stored. The key itself is never exposed to the UI. */
    val hasApiKey: Boolean get() = apiKey().isNotEmpty()

    val configured: Boolean get() = enabled && baseUrl.isNotBlank()

    /**
     * Settings-UI validation for a candidate base URL. Returns null when
     * acceptable, else a user-facing error. https anywhere; http only for
     * localhost/private-LAN hosts (same rule the client enforces per call).
     */
    fun validateBaseUrl(candidate: String): String? {
        val url = candidate.trim().trimEnd('/')
        if (url.isBlank()) return "Enter the MCA-X base URL (e.g. https://mca.example.com)."
        val u = runCatching { URL(url) }.getOrNull()
            ?: return "That is not a valid URL."
        if (u.host.isNullOrBlank()) return "URL needs a host (e.g. https://mca.example.com)."
        if (u.protocol == "https") return null
        val host = u.host.lowercase()
        val local = host == "localhost" || host == "127.0.0.1" || host == "::1" ||
            host.startsWith("192.168.") || host.startsWith("10.") ||
            Regex("""172\.(1[6-9]|2\d|3[01])\..*""").matches(host)
        return if (u.protocol == "http" && local) null
            else "MCA-X base URL must be https (http allowed only for localhost/private LAN)."
    }

    private fun requireAllowedUrl(url: String) {
        validateBaseUrl(url)?.let { throw IllegalArgumentException(it) }
    }

    /**
     * Connection test for settings UI: liveness (/api/v1/health, public)
     * plus, when a key is stored, an authenticated reader probe
     * (/api/v1/metrics) so a wrong key is caught here, not at chat time.
     * Returns a user-facing result line; never throws. Blocking network
     * call with 3s timeouts -- call off the main thread.
     */
    fun testConnection(): String {
        validateBaseUrl(baseUrl)?.let { return it }
        val health = runCatching { get("/api/v1/health") }
            .getOrElse { return "Unreachable: ${it.message}. PAW keeps using local RAG only (fail-open)." }
        val version = health.optString("version", "?")
        if (!hasApiKey)
            return "Reachable · MCA-X v$version · no API key saved (server may reject queries)."
        return runCatching { get("/api/v1/metrics") }.fold(
            onSuccess = { "Reachable · MCA-X v$version · API key accepted." },
            onFailure = { "Reachable · MCA-X v$version · API key rejected (${it.message}). " +
                "Check the key; PAW stays on local RAG until it works." })
    }


    /**
     * Network must never run on the main thread. Call sites dispatch to IO,
     * but TrainLab corpus fetch originates from a click handler; if invoked
     * on main, run on a worker thread and wait (bounded by socket timeouts).
     */
    private fun <T> offMain(block: () -> T): T {
        if (Looper.myLooper() != Looper.getMainLooper()) return block()
        var result: Result<T>? = null
        val t = Thread { result = runCatching(block) }
        t.start(); t.join(TIMEOUT_MS * 4L)
        return result?.getOrThrow()
            ?: throw IllegalStateException("MCA-X call timed out off main thread")
    }

    private fun post(path: String, body: JSONObject): JSONObject = offMain { postBlocking(path, body) }

    private fun postBlocking(path: String, body: JSONObject): JSONObject {
        val url = baseUrl + path
        requireAllowedUrl(url)
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = TIMEOUT_MS; conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Content-Type", "application/json")
            val key = apiKey()
            if (key.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $key")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText() ?: ""
            require(code in 200..299) { "MCA-X $path HTTP $code" }
            return JSONObject(text)
        } finally { conn.disconnect() }
    }

    private fun get(path: String): JSONObject = offMain { getBlocking(path) }

    private fun getBlocking(path: String): JSONObject {
        val url = baseUrl + path
        requireAllowedUrl(url)
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = TIMEOUT_MS; conn.readTimeout = TIMEOUT_MS
            val key = apiKey()
            if (key.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $key")
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText() ?: ""
            require(code in 200..299) { "MCA-X $path HTTP $code" }
            return JSONObject(text)
        } finally { conn.disconnect() }
    }

    /**
     * Guarded evidence query. Returns MCA-X reasoning response:
     * text / claims[] / flagged[] / abstained / unsupported_rate.
     * Blocking network call -- call off the main thread.
     */
    fun reasoningQuery(question: String, topK: Int = 8, modelId: String? = null): JSONObject {
        require(modelId == null || !modelId.lowercase().contains("gemma")) {
            "Gemma models are excluded by policy"
        }
        val body = JSONObject()
            .put("query", question).put("tenant", "paw").put("top_k", topK)
        if (modelId != null) body.put("model_id", modelId)
        return post("/api/v1/reasoning/query", body)
    }

    /** Curriculum/KB record -> MCA-X memory with epistemic metadata. */
    fun ingest(content: String, domainId: String, status: String, sourceId: String): JSONObject =
        post("/api/v1/memory/records", JSONObject()
            .put("tenant", "paw").put("domain_id", domainId)
            .put("content", content).put("epistemic_status", status)
            .put("provenance", JSONObject()
                .put("source_id", sourceId).put("source_type", "paw_curriculum")))

    /**
     * MCA-X evidence block formatted for prompt injection, or "" when the
     * guard abstains / no assertable claims. Flagged records are counted,
     * never asserted. Blocking -- call off the main thread.
     */
    fun evidenceBlock(query: String, topK: Int = 8): String {
        val r = reasoningQuery(query, topK)
        if (r.optBoolean("abstained", true)) return ""
        val claims = r.optJSONArray("claims") ?: return ""
        if (claims.length() == 0) return ""
        return buildString {
            appendLine("MCA-X guarded evidence (cite record ids; epistemic status shown; " +
                "do not assert beyond these claims):")
            for (i in 0 until claims.length()) {
                val c = claims.optJSONObject(i) ?: continue
                if (!c.optBoolean("supported", false)) continue
                appendLine("[${c.optString("record_id")} | src:${c.optString("source_id")} | " +
                    "${c.optString("epistemic_status")}] ${c.optString("text")}")
            }
            val flagged = r.optJSONArray("flagged")?.length() ?: 0
            if (flagged > 0) appendLine("($flagged retrieved record(s) flagged " +
                "hypothetical/contradicted/expired/unsourced and not asserted.)")
        }
    }

    /**
     * Drop-in replacement for Knowledge.contextBlock at agent/chat context
     * assembly sites. Disabled/unconfigured/failure -> exact local block.
     * Enabled -> local block + MCA-X guarded evidence appended.
     * Blocking when enabled -- existing call sites run in coroutines;
     * 3s timeouts bound the cost and failure is fail-open.
     */
    fun augmentedContextBlock(query: String, topK: Int = 4): String {
        val local = Knowledge.contextBlock(query, topK)
        if (!configured) return local
        val evidence = runCatching { evidenceBlock(query) }
            .onFailure { PawLog.add("MCA-X evidence unavailable, local RAG only: ${it.message}") }
            .getOrDefault("")
        if (evidence.isBlank()) return local
        return if (local.isBlank()) evidence else local + "\n" + evidence
    }

    /**
     * Training-corpus gate: export MCA-X memory and keep only
     * VERIFIED/OBSERVED records with source provenance (the same gate as
     * server-side PawAdapter.export_training_corpus). Excluded records are
     * counted in the log, never silently dropped. Returns corpus text for
     * TrainLab, or "" when disabled/unconfigured/failing (caller falls
     * back to its existing corpus source). Blocking -- off main thread.
     */
    fun gatedTrainingCorpus(limitChars: Int = 400_000): String {
        if (!configured) return ""
        return runCatching {
            val r = get("/api/v1/memory/export?tenant=paw")
            val records = r.optJSONArray("records") ?: return@runCatching ""
            var kept = 0; var excluded = 0
            val sb = StringBuilder()
            for (i in 0 until records.length()) {
                val rec = records.optJSONObject(i) ?: continue
                val status = rec.optString("epistemic_status")
                val src = rec.optJSONObject("provenance")?.optString("source_id") ?: ""
                val content = rec.optString("content")
                if ((status == "VERIFIED" || status == "OBSERVED") &&
                    !rec.optBoolean("archived", false) &&
                    src.isNotBlank() && content.isNotBlank()) {
                    if (sb.length + content.length + 2 > limitChars) break
                    if (sb.isNotEmpty()) sb.append("\n\n")
                    sb.append(content); kept++
                } else excluded++
            }
            PawLog.add("MCA-X gated corpus: kept $kept, excluded $excluded " +
                "(hypothetical/contradicted/unknown/expired/unsourced)")
            sb.toString()
        }.onFailure {
            PawLog.add("MCA-X gated corpus unavailable: ${it.message}")
        }.getOrDefault("")
    }
}
