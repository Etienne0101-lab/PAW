package com.ecogreen.paw.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString().take(12)
fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
    b >= 1_000_000 -> "%.0f MB".format(b / 1e6)
    b >= 1_000 -> "%.0f KB".format(b / 1e3)
    else -> "$b B"
}

enum class Profile(val label: String, val threads: Int, val ctx: Int, val batch: Int) {
    BATTERY("Battery Saver", 2, 2048, 256),
    BALANCED("Balanced", 4, 4096, 512),
    PERFORMANCE("Performance", 6, 4096, 512),
    MAX_SUSTAINED("Max Sustainable", 6, 6144, 1024),
    CUSTOM("Custom", 4, 4096, 512)
}

data class GenConfig(
    var profile: Profile = Profile.BALANCED,
    var threads: Int = 4, var ctx: Int = 4096, var batch: Int = 512,
    var maxTokens: Int = 512, var temperature: Float = 0.7f,
    var topP: Float = 0.9f, var topK: Int = 40,
    var offlineMode: Boolean = false,
    var cloudEnabled: Boolean = false,
    var cloudBaseUrl: String = "https://api.openai.com/v1",
    var cloudModel: String = "",
    var cloudAutoFree: Boolean = true,  // OpenForge discipline: auto/:free may fall across free pool
    // Sovereign Router (v1.2.0): pooled free tiers + on-device fallback.
    // OpenRouter is opt-in only and excluded from the default enabled set.
    var routeMode: String = "sovereign", // sovereign | local | single
    var localFallback: Boolean = true,
    var providerEnabled: MutableSet<String> = mutableSetOf(
        "companion", "nvidia", "gemini", "cloudflare", "groq", "sambanova", "cerebras", "mistral", "custom"),
    var providerModels: MutableMap<String, String> = mutableMapOf(),
    var companionUrl: String = "",
    var cloudflareAccountId: String = "",
    var autoDistill: Boolean = false,   // auto-save strong chat output to KB
    var teacherAutoAccept: Boolean = false, // teacher entries skip review
    var teacherTopics: String = "",
    var apiPort: Int = 8080,
    var apiToken: String = "",
    var batteryFloorPct: Int = 15,
    // AEI autonomous edge improvement (v1.14.0): off until user arms it.
    var aeiAutoEnabled: Boolean = false,
    var aeiAutoRequireCharging: Boolean = true,
    var aeiAutoMinBattery: Int = 40,
    var aeiAutoPreApprovedPromote: Boolean = false,
    var aeiAutoRigorousBypass: Boolean = true // Stephen 2026-12-25: rigorous-criteria bypass
) {
    fun toJson() = JSONObject().apply {
        put("profile", profile.name); put("threads", threads); put("ctx", ctx); put("batch", batch)
        put("maxTokens", maxTokens); put("temperature", temperature.toDouble()); put("topP", topP.toDouble())
        put("topK", topK); put("offlineMode", offlineMode); put("cloudEnabled", cloudEnabled)
        put("cloudBaseUrl", cloudBaseUrl); put("cloudModel", cloudModel); put("cloudAutoFree", cloudAutoFree); put("apiPort", apiPort)
        put("batteryFloorPct", batteryFloorPct) // apiToken + provider keys live in Keystore vault, never here
        put("routeMode", routeMode); put("localFallback", localFallback)
        put("providerEnabled", JSONArray(providerEnabled.toList()))
        put("providerModels", JSONObject(providerModels as Map<*, *>))
        put("companionUrl", companionUrl); put("cloudflareAccountId", cloudflareAccountId)
        put("autoDistill", autoDistill); put("teacherAutoAccept", teacherAutoAccept)
        put("teacherTopics", teacherTopics)
        put("aeiAutoEnabled", aeiAutoEnabled); put("aeiAutoRequireCharging", aeiAutoRequireCharging)
        put("aeiAutoMinBattery", aeiAutoMinBattery); put("aeiAutoPreApprovedPromote", aeiAutoPreApprovedPromote)
        put("aeiAutoRigorousBypass", aeiAutoRigorousBypass)
    }
    companion object {
        fun fromJson(o: JSONObject) = GenConfig(
            profile = runCatching { Profile.valueOf(o.optString("profile", "BALANCED")) }.getOrDefault(Profile.BALANCED),
            threads = o.optInt("threads", 4), ctx = o.optInt("ctx", 4096), batch = o.optInt("batch", 512),
            maxTokens = o.optInt("maxTokens", 512), temperature = o.optDouble("temperature", 0.7).toFloat(),
            topP = o.optDouble("topP", 0.9).toFloat(), topK = o.optInt("topK", 40),
            offlineMode = o.optBoolean("offlineMode", false), cloudEnabled = o.optBoolean("cloudEnabled", false),
            cloudBaseUrl = o.optString("cloudBaseUrl", "https://api.openai.com/v1"),
            cloudModel = o.optString("cloudModel", ""), cloudAutoFree = o.optBoolean("cloudAutoFree", true),
            apiPort = o.optInt("apiPort", 8080),
            batteryFloorPct = o.optInt("batteryFloorPct", 15),
            routeMode = o.optString("routeMode", "sovereign"),
            localFallback = o.optBoolean("localFallback", true),
            providerEnabled = run {
                val arr = o.optJSONArray("providerEnabled")
                if (arr == null) mutableSetOf("companion", "nvidia", "gemini", "cloudflare",
                    "groq", "sambanova", "cerebras", "mistral", "custom")
                else (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.toMutableSet()
            },
            providerModels = run {
                val m = mutableMapOf<String, String>()
                o.optJSONObject("providerModels")?.let { pm ->
                    pm.keys().forEach { k -> m[k] = pm.optString(k) }
                }
                m
            },
            companionUrl = o.optString("companionUrl", ""),
            cloudflareAccountId = o.optString("cloudflareAccountId", ""),
            autoDistill = o.optBoolean("autoDistill", false),
            teacherAutoAccept = o.optBoolean("teacherAutoAccept", false),
            teacherTopics = o.optString("teacherTopics", ""),
            aeiAutoEnabled = o.optBoolean("aeiAutoEnabled", false),
            aeiAutoRequireCharging = o.optBoolean("aeiAutoRequireCharging", true),
            aeiAutoMinBattery = o.optInt("aeiAutoMinBattery", 40),
            aeiAutoPreApprovedPromote = o.optBoolean("aeiAutoPreApprovedPromote", false),
            aeiAutoRigorousBypass = o.optBoolean("aeiAutoRigorousBypass", true)
        )
    }
}

data class CatalogModel(
    val id: String, val name: String, val family: String, val params: String,
    val quant: String, val approxBytes: Long, val url: String, val fileName: String,
    val license: String, val note: String, val minRamGb: Double
)

object Catalog {
    // Curated, ungated GGUFs sized for an 8 GB phone. Sizes are the publishers'
    // listed file sizes (approximate); PAW verifies GGUF magic + SHA-256 after download.
    val models = listOf(
        CatalogModel("smollm2-360m-q4km", "SmolLM2 360M Instruct", "SmolLM", "360M", "Q4_K_M",
            258_000_000, "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/main/SmolLM2-360M-Instruct-Q4_K_M.gguf",
            "SmolLM2-360M-Instruct-Q4_K_M.gguf", "Apache-2.0", "Fastest first run. Great smoke-test model.", 1.0),
        CatalogModel("smollm2-360m-q8", "SmolLM2 360M Instruct", "SmolLM", "360M", "Q8_0",
            369_000_000, "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/main/SmolLM2-360M-Instruct-Q8_0.gguf",
            "SmolLM2-360M-Instruct-Q8_0.gguf", "Apache-2.0", "Near-lossless quant of the 360M.", 1.2),
        CatalogModel("smollm2-360m-f32", "SmolLM2 360M Instruct (F32, trainable)", "SmolLM", "360M", "F32",
            1_450_000_000, "https://huggingface.co/prithivMLmods/SmolLM2-360M-F32-GGUF/resolve/main/SmolLM2-360M-Instruct.F32.gguf",
            "SmolLM2-360M-Instruct.F32.gguf", "Apache-2.0",
            "Full-precision base for on-device fine-tuning (last-layers/full scope). Slow for chat; train, then use the saved GGUF.", 3.5),
        CatalogModel("qwen25-05b-q4km", "Qwen2.5 0.5B Instruct", "Qwen", "0.5B", "Q4_K_M",
            398_000_000, "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            "qwen2.5-0.5b-instruct-q4_k_m.gguf", "Apache-2.0", "Strong small model, 32K train context.", 1.4),
        CatalogModel("llama32-1b-q4km", "Llama 3.2 1B Instruct", "Llama", "1B", "Q4_K_M",
            808_000_000, "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            "Llama-3.2-1B-Instruct-Q4_K_M.gguf", "Llama 3.2 Community License", "Meta's 1B; review license before commercial use.", 2.2),
        CatalogModel("qwen25-15b-q4km", "Qwen2.5 1.5B Instruct", "Qwen", "1.5B", "Q4_K_M",
            1_120_000_000, "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            "qwen2.5-1.5b-instruct-q4_k_m.gguf", "Apache-2.0", "Sweet spot for the S24 FE at 4K context.", 2.8),
        CatalogModel("smollm2-17b-q4km", "SmolLM2 1.7B Instruct", "SmolLM", "1.7B", "Q4_K_M",
            1_060_000_000, "https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            "SmolLM2-1.7B-Instruct-Q4_K_M.gguf", "Apache-2.0", "Capable generalist, Apache-2.0.", 2.8),
        CatalogModel("llama32-3b-q4km", "Llama 3.2 3B Instruct", "Llama", "3B", "Q4_K_M",
            2_020_000_000, "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            "Llama-3.2-3B-Instruct-Q4_K_M.gguf", "Llama 3.2 Community License", "Upper practical tier; keep context ≤4K.", 4.2),
        CatalogModel("qwen25-3b-q4km", "Qwen2.5 3B Instruct", "Qwen", "3B", "Q4_K_M",
            1_930_000_000, "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
            "qwen2.5-3b-instruct-q4_k_m.gguf", "Qwen Research (non-commercial)", "Strong reasoning for size; sustained thermals matter. Built with Qwen.", 4.2),
        CatalogModel("smolvlm2-500m-q8", "SmolVLM2 500M Vision", "SmolVLM", "500M", "Q8_0",
            437_000_000, "https://huggingface.co/ggml-org/SmolVLM2-500M-Video-Instruct-GGUF/resolve/main/SmolVLM2-500M-Video-Instruct-Q8_0.gguf",
            "SmolVLM2-500M-Video-Instruct-Q8_0.gguf", "Apache-2.0",
            "VISION text model — also download its mmproj below. Image attachments in Chat route here.", 1.6),
        CatalogModel("smolvlm2-500m-mmproj", "SmolVLM2 500M mmproj (vision encoder)", "SmolVLM", "—", "F16",
            199_000_000, "https://huggingface.co/ggml-org/SmolVLM2-500M-Video-Instruct-GGUF/resolve/main/mmproj-SmolVLM2-500M-Video-Instruct-f16.gguf",
            "mmproj-SmolVLM2-500M-Video-Instruct-f16.gguf", "Apache-2.0",
            "VISION projector — pair with SmolVLM2 500M Vision above. Not a chat model alone.", 0.6),
        CatalogModel("smolvlm-256m-q8", "SmolVLM 256M Vision (lightest)", "SmolVLM", "256M", "Q8_0",
            175_000_000, "https://huggingface.co/ggml-org/SmolVLM-256M-Instruct-GGUF/resolve/main/SmolVLM-256M-Instruct-Q8_0.gguf",
            "SmolVLM-256M-Instruct-Q8_0.gguf", "Apache-2.0",
            "VISION lightest tier — also download its mmproj below.", 1.0),
        CatalogModel("smolvlm-256m-mmproj", "SmolVLM 256M mmproj (vision encoder)", "SmolVLM", "—", "F16",
            104_000_000, "https://huggingface.co/ggml-org/SmolVLM-256M-Instruct-GGUF/resolve/main/mmproj-SmolVLM-256M-Instruct-f16.gguf",
            "mmproj-SmolVLM-256M-Instruct-f16.gguf", "Apache-2.0",
            "VISION projector — pair with SmolVLM 256M Vision above.", 0.4),
        CatalogModel("qwen25-coder-3b-q4km", "Qwen2.5-Coder-3B Instruct (AEI primary)", "Qwen Coder", "3B", "Q4_K_M",
            2_100_000_000, "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf",
            "qwen2.5-coder-3b-instruct-q4_k_m.gguf", "Qwen Research (non-commercial)",
            "AEI primary engineering model. Non-commercial; Built with Qwen. Norms-tunable in TrainLab.", 4.2),
        CatalogModel("qwen25-coder-15b-q4km", "Qwen2.5-Coder-1.5B Instruct (AEI fast lane)", "Qwen Coder", "1.5B", "Q4_K_M",
            1_120_000_000, "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
            "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf", "Apache-2.0",
            "AEI battery/thermal coding lane, FIM completion.", 2.8),
        CatalogModel("phi35-q4km", "Phi-3.5 Mini Instruct", "Phi", "3.8B", "Q4_K_M",
            2_390_000_000, "https://huggingface.co/bartowski/Phi-3.5-mini-instruct-GGUF/resolve/main/Phi-3.5-mini-instruct-Q4_K_M.gguf",
            "Phi-3.5-mini-instruct-Q4_K_M.gguf", "MIT", "Heaviest recommended tier on 8 GB. Context ≤4K.", 4.8)
    )

    /** Peak runtime estimate: weights + KV cache + scratch + app overhead.
     *  KV ≈ 2 (K+V) × layers × kvHeads×headDim × ctx × 2 bytes; without GGUF
     *  metadata pre-download we use a per-GB-of-weights heuristic and label it. */
    fun estimatePeakBytes(fileBytes: Long, ctx: Int): Long {
        val kv = (ctx.toLong() * 96_000L) // ~0.39 GB @4K for a 1–3B GQA model, labelled estimate
        val scratch = 180_000_000L
        val overhead = 350_000_000L
        return fileBytes + kv + scratch + overhead
    }
    fun verdict(fileBytes: Long, ctx: Int, availBytes: Long): String {
        val peak = estimatePeakBytes(fileBytes, ctx)
        return when {
            peak < availBytes * 0.55 -> "Comfortable"
            peak < availBytes * 0.85 -> "Workable — close other apps"
            peak < availBytes -> "Tight — reduce context"
            else -> "Too large for current free RAM"
        }
    }
}

data class InstalledModel(val file: File, val sha256: String = "", val desc: String = "",
                          val arch: String = "", val nParams: Long = 0, val nCtxTrain: Int = 0) {
    val name get() = file.name.removeSuffix(".gguf")
    val bytes get() = if (file.exists()) file.length() else 0L
}

data class ChatMessage(val role: String, var content: String, val ts: Long = System.currentTimeMillis(),
                       val stats: String = "")
data class Conversation(val id: String = newId(), var title: String = "New conversation",
                        val messages: MutableList<ChatMessage> = mutableListOf(),
                        var agentId: String = "general", var updated: Long = System.currentTimeMillis()) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("title", title); put("agentId", agentId); put("updated", updated)
        put("messages", JSONArray().apply { messages.forEach { m ->
            put(JSONObject().apply { put("role", m.role); put("content", m.content); put("ts", m.ts); put("stats", m.stats) })
        } })
    }
    companion object {
        fun fromJson(o: JSONObject): Conversation {
            val c = Conversation(o.optString("id", newId()), o.optString("title", "Conversation"),
                agentId = o.optString("agentId", "general"), updated = o.optLong("updated"))
            val arr = o.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until arr.length()) { val m = arr.getJSONObject(i)
                c.messages += ChatMessage(m.optString("role"), m.optString("content"), m.optLong("ts"), m.optString("stats")) }
            return c
        }
    }
}

data class Agent(var id: String, var name: String, var role: String, var systemPrompt: String,
                 var tools: MutableSet<String> = mutableSetOf("calculator", "diagnostics"),
                 var useRag: Boolean = false, var useMemory: Boolean = true, var runs: Int = 0) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("role", role); put("systemPrompt", systemPrompt)
        put("tools", JSONArray(tools.toList())); put("useRag", useRag); put("useMemory", useMemory); put("runs", runs)
    }
    companion object {
        fun fromJson(o: JSONObject): Agent {
            val tools = mutableSetOf<String>(); val arr = o.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) tools += arr.optString(i)
            return Agent(o.optString("id"), o.optString("name"), o.optString("role"),
                o.optString("systemPrompt"), tools, o.optBoolean("useRag"), o.optBoolean("useMemory", true), o.optInt("runs"))
        }
        fun presets() = listOf(
            Agent("general", "General Assistant", "Everyday help", "You are PAW, a capable local AI assistant running entirely on the user's phone. Be direct, accurate and concise. Say when you are unsure."),
            Agent("research", "Research Agent", "Analysis & synthesis", "You are a research analyst. Structure findings, separate evidence from inference, cite retrieved sources as [S1], [S2] when provided.", mutableSetOf("knowledge_search", "http_get", "calculator"), useRag = true),
            Agent("coding", "Coding Agent", "Software engineering", "You are a senior software engineer. Give correct, minimal, tested-minded code. Explain trade-offs briefly.", mutableSetOf("calculator", "knowledge_search"), useRag = true),
            Agent("reasoning", "Reasoning Agent", "Step-by-step logic", "You reason carefully step by step, check your arithmetic with the calculator tool when available, and state assumptions.", mutableSetOf("calculator")),
            Agent("data", "Data Analysis Agent", "Numbers & tables", "You analyse data quantitatively. Show calculations, units and uncertainty. Prefer tables.", mutableSetOf("calculator", "knowledge_search"), useRag = true),
            Agent("writing", "Writing Agent", "Drafting & editing", "You are an expert editor. Match the requested tone, tighten prose, preserve meaning."),
            Agent("android", "Android Development Agent", "Kotlin / NDK / Compose", "You are a principal Android engineer specialising in Kotlin, Compose, NDK and on-device ML. Mind memory, thermals and lifecycle.", mutableSetOf("diagnostics", "benchmark", "calculator")),
            Agent("optimizer", "System Optimization Agent", "Hardware & performance", "You optimise on-device inference. Use measured diagnostics and benchmarks only; never invent numbers.", mutableSetOf("diagnostics", "benchmark", "model_info")),
            Agent("knowledge", "Personal Knowledge Agent", "Memory & documents", "You answer from the user's local knowledge base and memories first, citing sources. Flag anything not in retrieved material.", mutableSetOf("knowledge_search"), useRag = true)
        ) + Aei.agents()
    }
}

data class MemoryNote(val id: String = newId(), var text: String, var kind: String = "long-term",
                      val ts: Long = System.currentTimeMillis())
data class DocChunk(val doc: String, val index: Int, val text: String, val vector: FloatArray)
data class BenchResult(val ts: Long, val model: String, val threads: Int, val ctx: Int,
                       val ttftMs: Double, val tokensPerSec: Double, val promptTps: Double,
                       val generated: Int, val thermal: String, val batteryPct: Int) {
    fun toJson() = JSONObject().apply {
        put("ts", ts); put("model", model); put("threads", threads); put("ctx", ctx)
        put("ttftMs", ttftMs); put("tps", tokensPerSec); put("ppTps", promptTps)
        put("generated", generated); put("thermal", thermal); put("battery", batteryPct)
    }
    companion object { fun fromJson(o: JSONObject) = BenchResult(o.optLong("ts"), o.optString("model"),
        o.optInt("threads"), o.optInt("ctx"), o.optDouble("ttftMs"), o.optDouble("tps"),
        o.optDouble("ppTps"), o.optInt("generated"), o.optString("thermal"), o.optInt("battery")) }
}
