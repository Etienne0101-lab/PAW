package com.ecogreen.paw.core

import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.ln
import kotlin.math.sqrt

/** Local RAG: chunking + hashing-vector embeddings (384-dim, TF-weighted) +
 *  cosine retrieval. No network, no extra model download, works offline.
 *  It is lexical-semantic, not a neural embedder — labelled as such in the UI. */
object Knowledge {
    private const val DIM = 384
    private val chunks = mutableListOf<DocChunk>()
    val chunkCount get() = chunks.size
    val documents get() = chunks.map { it.doc }.distinct()

    fun embed(text: String): FloatArray {
        val v = FloatArray(DIM)
        val tokens = tokenize(text)
        if (tokens.isEmpty()) return v
        val tf = tokens.groupingBy { it }.eachCount()
        for ((tok, count) in tf) {
            val h = tok.hashCode()
            val idx = ((h % DIM) + DIM) % DIM
            val sign = if ((h shr 16) and 1 == 0) 1f else -1f
            v[idx] += sign * (1f + ln(count.toFloat()))
            // character-trigram features soften exact-match brittleness
            if (tok.length >= 4) for (i in 0..tok.length - 3) {
                val th = tok.substring(i, i + 3).hashCode()
                v[((th % DIM) + DIM) % DIM] += 0.35f
            }
        }
        var norm = 0f; for (x in v) norm += x * x
        norm = sqrt(norm); if (norm > 0) for (i in v.indices) v[i] /= norm
        return v
    }

    fun tokenize(text: String): List<String> =
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }

    fun chunkText(text: String, size: Int = 900, overlap: Int = 150): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()
        val out = mutableListOf<String>(); var i = 0
        while (i < clean.length) {
            val end = minOf(clean.length, i + size)
            out += clean.substring(i, end)
            if (end == clean.length) break
            i = end - overlap
        }
        return out
    }

    fun ingest(name: String, text: String): Int {
        remove(name)
        val parts = chunkText(text)
        parts.forEachIndexed { idx, part -> chunks += DocChunk(name, idx, part, embed(part)) }
        PawLog.add("Knowledge: ingested $name (${parts.size} chunks)")
        return parts.size
    }

    fun remove(name: String) { chunks.removeAll { it.doc == name } }
    /** Full KB text for use as a fine-tuning corpus. */
    fun allText(limitChars: Int = 400_000): String =
        chunks.joinToString("\n\n") { it.text }.take(limitChars)
    /** Corpus restricted to specific documents (per-skill fine-tuning). */
    fun textForDocs(docs: Collection<String>, limitChars: Int = 400_000): String =
        chunks.filter { it.doc in docs }.joinToString("\n\n") { it.text }.take(limitChars)
    fun clear() = chunks.clear()

    data class Hit(val chunk: DocChunk, val score: Float)
    fun search(query: String, topK: Int = 4): List<Hit> {
        if (chunks.isEmpty()) return emptyList()
        val q = embed(query)
        return chunks.map { c ->
            var dot = 0f; for (i in 0 until DIM) dot += q[i] * c.vector[i]
            Hit(c, dot)
        }.filter { it.score > 0.05f }.sortedByDescending { it.score }.take(topK)
    }

    fun contextBlock(query: String, topK: Int = 4): String {
        val hits = search(query, topK)
        if (hits.isEmpty()) return ""
        return buildString {
            appendLine("Retrieved local knowledge (cite as [S#]; distinguish these facts from your own inference):")
            hits.forEachIndexed { i, h ->
                appendLine("[S${i + 1}] (${h.chunk.doc} #${h.chunk.index}, score ${"%.2f".format(h.score)}) ${h.chunk.text}")
            }
        }
    }

    /** Extract text from txt/md/csv/json/code and docx (zip+XML). PDF binary text
     *  extraction is not faked: PDFs are stored and reported as unsupported for
     *  text extraction in v1 (see docs/LIMITATIONS.md). */
    fun extractText(file: File): String = when (file.extension.lowercase()) {
        "docx" -> runCatching {
            var xml = ""
            ZipInputStream(file.inputStream()).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (e.name == "word/document.xml") { xml = zip.readBytes().toString(Charsets.UTF_8); break }
                    e = zip.nextEntry
                }
            }
            xml.replace(Regex("<w:p[ >]"), "\n<w:p ").replace(Regex("<[^>]+>"), "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        }.getOrDefault("")
        "pdf" -> ""
        else -> runCatching { file.readText() }.getOrDefault("")
    }

    fun persist(dir: File) {
        val f = File(dir, "index.tsv")
        f.bufferedWriter().use { w ->
            chunks.forEach { c -> w.write("${c.doc}\t${c.index}\t${c.text.replace("\t", " ").replace("\n", " ")}\n") }
        }
    }
    fun restore(dir: File) {
        val f = File(dir, "index.tsv"); if (!f.exists()) return
        chunks.clear()
        f.forEachLine { line ->
            val p = line.split("\t", limit = 3)
            if (p.size == 3) chunks += DocChunk(p[0], p[1].toIntOrNull() ?: 0, p[2], embed(p[2]))
        }
        if (chunks.isNotEmpty()) PawLog.add("Knowledge: restored ${chunks.size} chunks from ${documents.size} documents")
    }
}

/** Safe arithmetic evaluator for the calculator tool — recursive descent,
 *  no scripting engine, no shell. Supports + - * / % ^ parentheses, sqrt/abs/log/exp/sin/cos. */
object Calculator {
    fun eval(expr: String): Result<Double> = runCatching {
        val p = Parser(expr.replace(",", ""))
        val v = p.parseExpr()
        p.expectEnd()
        v
    }
    private class Parser(private val s: String) {
        private var pos = 0
        fun parseExpr(): Double {
            var v = parseTerm()
            while (true) { skip(); when (peek()) {
                '+' -> { pos++; v += parseTerm() }
                '-' -> { pos++; v -= parseTerm() }
                else -> return v
            } }
        }
        private fun parseTerm(): Double {
            var v = parseFactor()
            while (true) { skip(); when (peek()) {
                '*' -> { pos++; v *= parseFactor() }
                '/' -> { pos++; v /= parseFactor() }
                '%' -> { pos++; v %= parseFactor() }
                else -> return v
            } }
        }
        private fun parseFactor(): Double {
            var v = parseUnary()
            skip(); if (peek() == '^') { pos++; v = Math.pow(v, parseFactor()) }
            return v
        }
        private fun parseUnary(): Double {
            skip()
            if (peek() == '-') { pos++; return -parseUnary() }
            if (peek() == '+') { pos++; return parseUnary() }
            return parseAtom()
        }
        private fun parseAtom(): Double {
            skip()
            if (peek() == '(') { pos++; val v = parseExpr(); skip(); require(peek() == ')') { "missing )" }; pos++; return v }
            if (peek()?.isLetter() == true) {
                val start = pos; while (peek()?.isLetter() == true) pos++
                val name = s.substring(start, pos).lowercase()
                skip(); require(peek() == '(') { "expected ( after $name" }; pos++
                val arg = parseExpr(); skip(); require(peek() == ')') { "missing )" }; pos++
                return when (name) {
                    "sqrt" -> sqrt(arg); "abs" -> kotlin.math.abs(arg); "log" -> ln(arg)
                    "log10" -> kotlin.math.log10(arg); "exp" -> kotlin.math.exp(arg)
                    "sin" -> kotlin.math.sin(arg); "cos" -> kotlin.math.cos(arg); "tan" -> kotlin.math.tan(arg)
                    else -> throw IllegalArgumentException("unknown function $name")
                }
            }
            val start = pos
            while (peek()?.let { it.isDigit() || it == '.' || it == 'e' || it == 'E' } == true) pos++
            require(pos > start) { "expected number at $pos" }
            return s.substring(start, pos).toDouble()
        }
        private fun peek(): Char? = if (pos < s.length) s[pos] else null
        private fun skip() { while (peek() == ' ') pos++ }
        fun expectEnd() { skip(); require(pos >= s.length) { "trailing characters: ${s.substring(pos)}" } }
    }
}
