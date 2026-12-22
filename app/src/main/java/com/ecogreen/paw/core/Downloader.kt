package com.ecogreen.paw.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

data class DownloadProgress(val doneBytes: Long, val totalBytes: Long, val bytesPerSec: Double) {
    val fraction get() = if (totalBytes > 0) doneBytes.toFloat() / totalBytes else 0f
}

object Downloader {
    /** Resumable HTTPS download to <name>.part, Range-resumed, GGUF-magic verified,
     *  SHA-256 computed, then atomically renamed. Only .gguf payloads are accepted. */
    suspend fun download(url: String, dest: File, cancel: AtomicBoolean,
                         onProgress: (DownloadProgress) -> Unit): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(url.startsWith("https://")) { "Only HTTPS model downloads are allowed." }
            require(dest.name.endsWith(".gguf")) { "Only .gguf model files are accepted." }
            val part = File(dest.parentFile, dest.name + ".part")
            var existing = if (part.exists()) part.length() else 0L
            var conn = open(url, existing)
            if (existing > 0 && conn.responseCode == 200) { part.delete(); existing = 0; conn.disconnect(); conn = open(url, 0) }
            check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode} from model host" }
            val total = existing + conn.contentLengthLong.coerceAtLeast(0)
            PawLog.add("Downloading ${dest.name} (${fmtBytes(total)}${if (existing > 0) ", resuming at ${fmtBytes(existing)}" else ""})")
            var done = existing
            var windowStart = System.currentTimeMillis(); var windowBytes = 0L; var bps = 0.0
            RandomAccessFile(part, "rw").use { raf ->
                raf.seek(existing)
                conn.inputStream.use { input ->
                    val buf = ByteArray(1 shl 18)
                    while (true) {
                        if (cancel.get()) throw InterruptedException("Download cancelled — partial file kept for resume.")
                        val n = input.read(buf); if (n < 0) break
                        raf.write(buf, 0, n); done += n; windowBytes += n
                        val now = System.currentTimeMillis()
                        if (now - windowStart >= 500) {
                            bps = windowBytes * 1000.0 / (now - windowStart)
                            windowStart = now; windowBytes = 0
                            onProgress(DownloadProgress(done, total, bps))
                        }
                    }
                }
            }
            onProgress(DownloadProgress(done, total, bps))
            check(Store.isGguf(part)) { "Downloaded file is not GGUF (bad magic) — refusing to install." }
            if (dest.exists()) dest.delete()
            check(part.renameTo(dest)) { "Could not finalize model file." }
            PawLog.add("Installed ${dest.name} · SHA-256 ${Store.sha256(dest).take(16)}…")
            dest
        }
    }

    private fun open(url: String, offset: Long): HttpURLConnection {
        var current = url; var hops = 0
        while (true) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000; readTimeout = 60_000
                setRequestProperty("User-Agent", "PAW/1.0 (Android; on-device AI)")
                if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
            }
            if (conn.responseCode in 301..308) {
                val loc = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                require(current.startsWith("https://")) { "Refusing non-HTTPS redirect." }
                check(++hops <= 8) { "Too many redirects." }
            } else return conn
        }
    }

    data class HfModel(val id: String, val downloads: Long, val likes: Long, val license: String)

    /** Live Hugging Face discovery (GGUF, text-generation). Results are shown with
     *  license before any download; PAW never auto-downloads from search. */
    suspend fun searchHuggingFace(query: String): Result<List<HfModel>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = URLEncoder.encode(query.ifBlank { "GGUF instruct" }, "UTF-8")
            val url = "https://huggingface.co/api/models?search=$q&filter=gguf&sort=downloads&direction=-1&limit=25&full=true"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 30_000
                setRequestProperty("User-Agent", "PAW/1.0 (Android; on-device AI)")
            }
            check(conn.responseCode in 200..299) { "Hugging Face HTTP ${conn.responseCode}" }
            val arr = JSONArray(conn.inputStream.bufferedReader().readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val card = o.optJSONObject("cardData")
                HfModel(o.optString("id"), o.optLong("downloads"), o.optLong("likes"),
                    card?.optString("license")?.ifBlank { "see model card" } ?: "see model card")
            }
        }
    }

    /** List .gguf files in an HF repo with sizes, for one-tap install. */
    suspend fun listRepoGgufs(repoId: String): Result<List<Pair<String, Long>>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://huggingface.co/api/models/$repoId/tree/main?recursive=true"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 30_000
                setRequestProperty("User-Agent", "PAW/1.0 (Android; on-device AI)")
            }
            check(conn.responseCode in 200..299) { "Hugging Face HTTP ${conn.responseCode}" }
            val arr = JSONArray(conn.inputStream.bufferedReader().readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val path = o.optString("path")
                if (path.endsWith(".gguf", true) && !path.contains("-of-"))
                    path to o.optLong("size") else null
            }.sortedBy { it.second }
        }
    }
}
