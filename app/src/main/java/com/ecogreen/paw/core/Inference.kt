package com.ecogreen.paw.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

fun interface TokenSink { fun onToken(piece: String) }

object NativeBridge {
    @Volatile var available: Boolean = false; private set
    @Volatile var loadError: String = ""; private set
    init {
        try { System.loadLibrary("paw_native"); available = true }
        catch (e: Throwable) { loadError = e.message ?: e.toString() }
    }
    external fun nativeInit(): String
    external fun nativeCpuFeatures(): String
    external fun nativeInspect(path: String): String
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nBatch: Int): String
    external fun nativeUnload()
    external fun nativeCancel()
    external fun nativeIsLoaded(): Boolean
    external fun nativeApplyChatTemplate(roles: Array<String>, contents: Array<String>): String
    external fun nativeGenerate(prompt: String, maxTokens: Int, temperature: Float,
                                topP: Float, topK: Int, seed: Long, grammar: String,
                                sink: TokenSink): String
    external fun nativeTrain(modelPath: String, text: String, outPath: String,
                             nCtx: Int, epochs: Int, lr: Float, scope: Int, nThreads: Int, maskMode: Int): String
    external fun nativeTrainCancel()
    external fun nativeTrainProgress(): String
    external fun nativeVision(modelPath: String, mmprojPath: String, image: ByteArray,
                              prompt: String, maxTokens: Int, nThreads: Int,
                              sink: TokenSink): String

    fun initInfo(): String = if (!available) "Native library unavailable: $loadError"
        else try { nativeInit() } catch (e: Throwable) { "native error: ${e.message}" }
    fun cpuFeatures(): String = if (!available) "unknown"
        else try { nativeCpuFeatures() } catch (e: Throwable) { "unknown" }
    fun inspect(path: String): JSONObject =
        if (available) runCatching { JSONObject(nativeInspect(path)) }
            .getOrElse { JSONObject().put("ok", false).put("error", it.message) }
        else JSONObject().put("ok", false).put("error", "Native library unavailable: $loadError")
}

data class GenStats(val ok: Boolean, val error: String = "", val cancelled: Boolean = false,
                    val promptTokens: Int = 0, val generatedTokens: Int = 0,
                    val ttftMs: Double = 0.0, val totalMs: Double = 0.0,
                    val tokensPerSec: Double = 0.0, val promptTps: Double = 0.0) {
    fun line(): String = if (!ok) "error: $error" else
        "%.1f tok/s · TTFT %.0f ms · %d prompt + %d generated tokens · prefill %.0f tok/s%s"
            .format(tokensPerSec, ttftMs, promptTokens, generatedTokens, promptTps, if (cancelled) " · cancelled" else "")
    companion object {
        fun fromJson(s: String): GenStats = runCatching {
            val o = JSONObject(s)
            GenStats(o.optBoolean("ok"), o.optString("error"), o.optBoolean("cancelled"),
                o.optInt("promptTokens"), o.optInt("generatedTokens"), o.optDouble("ttftMs"),
                o.optDouble("totalMs"), o.optDouble("tokensPerSec"), o.optDouble("promptTokensPerSec"))
        }.getOrElse { GenStats(false, "unparseable native result: $s") }
    }
}

sealed interface GenEvent {
    data class Piece(val text: String) : GenEvent
    data class Done(val stats: GenStats, val fullText: String) : GenEvent
}

/** Single-model, sequential inference. This is deliberate on 8 GB: one resident
 *  model, explicit context assembly, measured stats on every generation. */
class InferenceEngine {
    @Volatile var loadedPath: String = ""; private set
    @Volatile var loadedThreads: Int = 0; private set
    @Volatile var loadedCtx: Int = 0; private set
    private val busy = AtomicBoolean(false)
    val isBusy get() = busy.get()
    // Lock-free by design: UI polls this during streaming generation.
    val isLoaded get() = NativeBridge.available && loadedPath.isNotEmpty()

    fun load(file: File, cfg: GenConfig, threads: Int, ctx: Int): String {
        if (!NativeBridge.available) return "Native library unavailable: ${NativeBridge.loadError}"
        if (!file.exists()) return "Model file missing: ${file.name}"
        if (!Store.isGguf(file)) return "Not a GGUF file (bad magic): ${file.name}"
        loadedPath = ""  // nativeLoad frees any previous model first
        val err = runCatching { NativeBridge.nativeLoad(file.absolutePath, ctx, threads, cfg.batch) }
            .getOrElse { it.message ?: "native load failed" }
        if (err.isEmpty()) {
            loadedPath = file.absolutePath; loadedThreads = threads; loadedCtx = ctx
            PawLog.add("Loaded ${file.name} · ctx $ctx · $threads threads · CPU-only")
        } else PawLog.add("Load failed for ${file.name}: $err")
        return err
    }

    fun unload() {
        if (NativeBridge.available) runCatching { NativeBridge.nativeUnload() }
        loadedPath = ""; PawLog.add("Model unloaded")
    }
    fun cancel() { if (NativeBridge.available) runCatching { NativeBridge.nativeCancel() } }

    /** Build the prompt with the model's own GGUF chat template when present. */
    fun buildPrompt(messages: List<ChatMessage>): String {
        if (isLoaded) {
            val templated = runCatching {
                NativeBridge.nativeApplyChatTemplate(
                    messages.map { it.role }.toTypedArray(),
                    messages.map { it.content }.toTypedArray())
            }.getOrDefault("")
            if (templated.isNotBlank()) return templated
        }
        // ChatML fallback — understood by Qwen/SmolLM-family fine-tunes.
        return buildString {
            messages.forEach { append("<|im_start|>${it.role}\n${it.content}<|im_end|>\n") }
            append("<|im_start|>assistant\n")
        }
    }

    fun generate(messages: List<ChatMessage>, cfg: GenConfig, grammar: String = ""): Flow<GenEvent> = flow {
        if (!busy.compareAndSet(false, true)) {
            emit(GenEvent.Done(GenStats(false, "Inference already running — PAW schedules sequentially on 8 GB."), ""))
            return@flow
        }
        try {
            if (!isLoaded) {
                emit(GenEvent.Done(GenStats(false, "No model loaded. Download one in Model Manager, then Load."), ""))
                return@flow
            }
            val prompt = buildPrompt(messages)
            val sb = StringBuilder()
            val queue = java.util.concurrent.LinkedBlockingQueue<String>()
            var statsJson = ""
            val worker = Thread {
                statsJson = runCatching {
                    NativeBridge.nativeGenerate(prompt, cfg.maxTokens, cfg.temperature, cfg.topP,
                        cfg.topK, System.nanoTime(), grammar, TokenSink { piece -> queue.put(piece) })
                }.getOrElse { JSONObject().put("ok", false).put("error", it.message).toString() }
                queue.put("\u0000DONE")
            }
            worker.isDaemon = true; worker.start()
            while (true) {
                val piece = queue.take()
                if (piece == "\u0000DONE") break
                sb.append(piece); emit(GenEvent.Piece(piece))
            }
            worker.join(5_000)
            val stats = GenStats.fromJson(statsJson)
            PawLog.add("Generation: ${stats.line()}")
            emit(GenEvent.Done(stats, sb.toString()))
        } finally { busy.set(false) }
    }.flowOn(Dispatchers.IO)

    /** Blocking generation for agents / API server / benchmarks. */
    suspend fun generateBlocking(messages: List<ChatMessage>, cfg: GenConfig,
                                 grammar: String = "",
                                 onPiece: (String) -> Unit = {}): Pair<String, GenStats> {
        var full = ""; var stats = GenStats(false, "no result")
        generate(messages, cfg, grammar).collect { ev ->
            when (ev) {
                is GenEvent.Piece -> onPiece(ev.text)
                is GenEvent.Done -> { full = ev.fullText; stats = ev.stats }
            }
        }
        return full to stats
    }
}

/** Optional OpenAI-compatible cloud provider. Off by default; key in Keystore vault. */
object CloudClient {
    fun chat(baseUrl: String, apiKey: String, model: String, messages: List<ChatMessage>,
             cfg: GenConfig, onPiece: (String) -> Unit): Pair<String, GenStats> {
        val t0 = System.currentTimeMillis()
        val url = URL(baseUrl.trimEnd('/') + "/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 20_000; readTimeout = 180_000
            setRequestProperty("Content-Type", "application/json")
            if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
        }
        val body = JSONObject().apply {
            put("model", model); put("stream", true); put("temperature", cfg.temperature.toDouble())
            put("max_tokens", cfg.maxTokens)
            put("messages", org.json.JSONArray().apply {
                messages.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) }
            })
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        if (conn.responseCode !in 200..299) {
            val err = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull() ?: ""
            return "" to GenStats(false, "Cloud HTTP ${conn.responseCode}: ${err.take(300)}")
        }
        val sb = StringBuilder(); var firstAt = 0L; var chunks = 0
        conn.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val delta = runCatching {
                    JSONObject(data).getJSONArray("choices").getJSONObject(0)
                        .optJSONObject("delta")?.optString("content") ?: ""
                }.getOrDefault("")
                if (delta.isNotEmpty()) {
                    if (firstAt == 0L) firstAt = System.currentTimeMillis()
                    sb.append(delta); chunks++; onPiece(delta)
                }
            }
        }
        val total = (System.currentTimeMillis() - t0).toDouble()
        val genMs = if (firstAt > 0) (System.currentTimeMillis() - firstAt).toDouble() else total
        return sb.toString() to GenStats(true, generatedTokens = chunks,
            ttftMs = if (firstAt > 0) (firstAt - t0).toDouble() else total, totalMs = total,
            tokensPerSec = if (genMs > 0) chunks * 1000.0 / genMs else 0.0)
    }
}
