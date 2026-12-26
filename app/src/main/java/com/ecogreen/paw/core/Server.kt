package com.ecogreen.paw.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** OpenAI-compatible localhost API. Binds 127.0.0.1 only — never LAN — with
 *  optional bearer token. Endpoints: GET /health, GET /v1/models,
 *  GET /v1/system/status, POST /v1/chat/completions (stream + non-stream),
 *  POST /v1/completions. */
class LocalApiServer(private val rt: PawRuntime, private val engine: InferenceEngine) {
    @Volatile var running = false; private set
    @Volatile var port = 0; private set
    private var socket: ServerSocket? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(requestedPort: Int): String {
        if (running) return "Already running on 127.0.0.1:$port"
        return runCatching {
            socket = ServerSocket(requestedPort, 16, InetAddress.getByName("127.0.0.1"))
            port = socket!!.localPort; running = true
            scope.launch {
                while (running) {
                    val client = runCatching { socket?.accept() }.getOrNull() ?: break
                    launch { runCatching { handle(client) }; runCatching { client.close() } }
                }
            }
            PawLog.add("Local API listening on http://127.0.0.1:$port (localhost only)")
            "Listening on http://127.0.0.1:$port"
        }.getOrElse { "Failed to start API: ${it.message}" }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }; socket = null
        PawLog.add("Local API stopped")
    }

    private suspend fun handle(client: Socket) {
        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
        val requestLine = reader.readLine() ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return
        val method = parts[0]; val path = parts[1].substringBefore("?")
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val out = client.getOutputStream()
        val token = rt.config.apiToken
        if (token.isNotBlank() && path != "/health") {
            val auth = headers["authorization"] ?: ""
            if (auth != "Bearer $token") return json(out, 401, err("invalid_api_key", "Bearer token required"))
        }
        val body = if (method == "POST") {
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val buf = CharArray(len); var read = 0
            while (read < len) { val n = reader.read(buf, read, len - read); if (n < 0) break; read += n }
            String(buf, 0, read)
        } else ""

        when {
            method == "GET" && path == "/health" ->
                json(out, 200, JSONObject().put("status", "ok").put("engine", NativeBridge.initInfo())
                    .put("modelLoaded", engine.isLoaded))
            method == "GET" && path == "/v1/models" -> {
                val data = JSONArray()
                rt.store.installedModels().filter { !it.file.name.startsWith("mmproj-", true) }.forEach { m ->
                    data.put(JSONObject().put("id", m.name).put("object", "model").put("owned_by", "paw-local"))
                }
                json(out, 200, JSONObject().put("object", "list").put("data", data))
            }
            method == "GET" && path == "/v1/system/status" -> {
                val hw = Hardware.probe(rt.appContext)
                json(out, 200, JSONObject()
                    .put("device", "${hw.manufacturer} ${hw.model}").put("soc", hw.soc)
                    .put("cores", hw.cores.size).put("availRamBytes", hw.availRam)
                    .put("totalRamBytes", hw.totalRam).put("thermal", hw.thermal)
                    .put("batteryPct", hw.batteryPct).put("modelLoaded", engine.isLoaded)
                    .put("loadedModel", engine.loadedPath.substringAfterLast("/"))
                    .put("threads", engine.loadedThreads).put("ctx", engine.loadedCtx))
            }
            method == "POST" && (path == "/v1/chat/completions" || path == "/v1/completions") ->
                completions(out, body, chat = path.contains("chat"))
            else -> json(out, 404, err("not_found", "No route $method $path"))
        }
    }

    private suspend fun completions(out: OutputStream, body: String, chat: Boolean) {
        val req = runCatching { JSONObject(body) }.getOrElse {
            return json(out, 400, err("invalid_json", "Request body is not JSON"))
        }
        if (!engine.isLoaded) return json(out, 503, err("no_model", "No model loaded in PAW"))
        val messages = mutableListOf<ChatMessage>()
        if (chat) {
            val arr = req.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                messages += ChatMessage(m.optString("role", "user"), m.optString("content"))
            }
        } else {
            messages += ChatMessage("user", req.optString("prompt"))
        }
        if (messages.isEmpty()) return json(out, 400, err("empty", "No messages/prompt"))
        val cfg = rt.config.copy(
            maxTokens = req.optInt("max_tokens", rt.config.maxTokens).coerceIn(1, 4096),
            temperature = req.optDouble("temperature", rt.config.temperature.toDouble()).toFloat(),
            topP = req.optDouble("top_p", rt.config.topP.toDouble()).toFloat()
        )
        val modelId = engine.loadedPath.substringAfterLast("/").removeSuffix(".gguf")
        val id = "chatcmpl-${newId()}"
        if (req.optBoolean("stream", false)) {
            val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray()); out.flush()
            val (_, stats) = rt.generate(messages, cfg) { piece ->
                val chunk = JSONObject().put("id", id).put("object", "chat.completion.chunk")
                    .put("model", modelId)
                    .put("choices", JSONArray().put(JSONObject().put("index", 0)
                        .put("delta", JSONObject().put("content", piece))))
                out.write("data: $chunk\n\n".toByteArray()); out.flush()
            }
            val done = JSONObject().put("id", id).put("object", "chat.completion.chunk").put("model", modelId)
                .put("choices", JSONArray().put(JSONObject().put("index", 0)
                    .put("delta", JSONObject()).put("finish_reason", if (stats.cancelled) "cancelled" else "stop")))
            out.write("data: $done\n\ndata: [DONE]\n\n".toByteArray()); out.flush()
        } else {
            val (text, stats) = rt.generate(messages, cfg) {}
            if (!stats.ok) return json(out, 500, err("inference_error", stats.error))
            json(out, 200, JSONObject().put("id", id).put("object", "chat.completion").put("model", modelId)
                .put("choices", JSONArray().put(JSONObject().put("index", 0)
                    .put("message", JSONObject().put("role", "assistant").put("content", text))
                    .put("finish_reason", if (stats.cancelled) "cancelled" else "stop")))
                .put("usage", JSONObject().put("prompt_tokens", stats.promptTokens)
                    .put("completion_tokens", stats.generatedTokens)
                    .put("total_tokens", stats.promptTokens + stats.generatedTokens))
                .put("paw", JSONObject().put("tokens_per_sec", stats.tokensPerSec).put("ttft_ms", stats.ttftMs)))
        }
    }

    private fun err(code: String, msg: String) =
        JSONObject().put("error", JSONObject().put("code", code).put("message", msg))

    private fun json(out: OutputStream, status: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray()
        val reason = mapOf(200 to "OK", 400 to "Bad Request", 401 to "Unauthorized",
            404 to "Not Found", 500 to "Internal Server Error", 503 to "Service Unavailable")[status] ?: "OK"
        out.write("HTTP/1.1 $status $reason\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes); out.flush()
    }
}

/** Foreground service keeping inference/API alive while the user opts in. */
class InferenceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channelId = "paw_inference"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(channelId, "PAW inference", NotificationManager.IMPORTANCE_LOW))
        val notification: Notification = Notification.Builder(this, channelId)
            .setContentTitle("PAW is running")
            .setContentText("Local AI workstation active (CPU-only inference / localhost API)")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true).build()
        startForeground(1, notification)
        return START_STICKY
    }
    override fun onDestroy() { PawLog.add("Inference service stopped"); super.onDestroy() }
    companion object {
        fun start(ctx: Context) {
            val i = Intent(ctx, InferenceService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, InferenceService::class.java))
    }
}
