package com.ecogreen.paw.core

import java.security.MessageDigest

/**
 * Recursive self-improvement / distillation (v1.4.0).
 *
 * Frontier or cloud models (via the Sovereign Router) and the on-device
 * edge model act as teachers: their generative output is imported into
 * PAW's native knowledge base with provenance, so later local inference is
 * informed by what stronger models taught it. The loop is recursive:
 *  1. Chat/Forge output -> KB (one tap, or auto-distill when enabled).
 *  2. Questions the KB cannot answer are logged as gaps.
 *  3. Teacher runs fill gaps and expand topics into KB entries.
 *  4. Reflection runs critique usage/benchmarks and propose config or
 *     agent-prompt improvements — reviewable, whitelisted, rollback-able.
 * Quality gates: minimum length, refusal filtering, content-hash dedupe.
 * Nothing is auto-applied to config without review; KB auto-ingest is
 * opt-in and every entry carries its source model and date.
 */
data class KbProposal(val title: String, val body: String, val source: String) {
    fun docName(): String {
        val slug = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(48)
            .ifBlank { "entry" }
        val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        return "teacher/$slug-$day.md"
    }
    fun entryText(): String =
        "# $title\nSource: $source · distilled ${java.util.Date()}\n\n$body"
}

data class ImprovementProposal(val title: String, val rationale: String,
                               val settings: Map<String, String>) {
    fun describe(): String =
        title + if (settings.isEmpty()) "" else " — " +
            settings.entries.joinToString(", ") { "${it.key}=${it.value}" }
}

object Distill {
    const val MIN_CHARS = 240
    private val refusals = listOf("i cannot", "i can't", "as an ai", "i'm unable",
        "i do not have access", "i don't have access")

    fun hash(text: String): String {
        val norm = text.lowercase().replace(Regex("\\s+"), " ").trim()
        return MessageDigest.getInstance("SHA-256").digest(norm.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    /** Quality gate for auto-ingest. Returns rejection reason or null if accepted. */
    fun rejection(text: String, seenHashes: Set<String>): String? {
        val t = text.trim()
        if (t.length < MIN_CHARS) return "too short (${t.length} chars)"
        if (hash(t) in seenHashes) return "duplicate of an existing KB entry"
        val lower = t.lowercase()
        if (refusals.any { lower.startsWith(it) }) return "refusal, not knowledge"
        return null
    }

    fun slugTitle(prompt: String): String =
        prompt.replace(Regex("\\s+"), " ").trim().take(64).ifBlank { "Chat distillation" }

    val KB_PROTOCOL = """
        Emit knowledge-base entries ONLY in this format, 1 to 4 entries:
        <<<KB Short descriptive title>>>
        Self-contained factual entry: definitions, key facts, procedures,
        pitfalls. Written so a smaller local model can answer from it alone.
        No references to this conversation. Mark uncertain claims as uncertain.
        <<<END>>>
    """.trimIndent()

    fun teacherPrompt(topic: String, existingContext: String): List<ChatMessage> = listOf(
        ChatMessage("system", "You are a frontier-model teacher training a smaller " +
            "on-device AI's knowledge base. Be accurate, dense and self-contained.\n\n" + KB_PROTOCOL),
        ChatMessage("user", buildString {
            appendLine("Teach this topic: $topic")
            if (existingContext.isNotBlank()) {
                appendLine("\nThe knowledge base already contains (do not repeat; fill gaps and go deeper):")
                appendLine(existingContext.take(4000))
            }
        })
    )

    fun gapPrompt(question: String): List<ChatMessage> = listOf(
        ChatMessage("system", "You are a frontier-model teacher training a smaller " +
            "on-device AI's knowledge base. Answer the question as durable knowledge, " +
            "not as chat.\n\n" + KB_PROTOCOL),
        ChatMessage("user", "The local knowledge base could not answer: $question\n" +
            "Write the entry that would let it answer next time.")
    )

    fun parseKb(reply: String, source: String): List<KbProposal> {
        val re = Regex("""<<<KB\s+([^>\n]+)>>>(.*?)<<<END>>>""", RegexOption.DOT_MATCHES_ALL)
        return re.findAll(reply).map {
            KbProposal(it.groupValues[1].trim(), it.groupValues[2].trim(), source)
        }.filter { it.body.length >= 120 }.toList()
    }

    val REFLECT_PROTOCOL = """
        Emit improvement proposals ONLY in this format, 1 to 3 proposals:
        <<<PROPOSAL Short title>>>
        Rationale in 2-3 sentences, grounded in the data shown.
        SET key=value
        <<<END>>>
        Allowed SET keys (whitelist, nothing else): threads (2-8), ctx (2048-8192),
        maxTokens (128-2048), temperature (0.0-1.5), topP (0.1-1.0).
        A proposal may have zero SET lines (advice only).
    """.trimIndent()

    fun reflectPrompt(report: String): List<ChatMessage> = listOf(
        ChatMessage("system", "You improve a local AI workstation's configuration " +
            "from measured data only. Never invent numbers.\n\n" + REFLECT_PROTOCOL),
        ChatMessage("user", "Measured platform report:\n$report\nPropose improvements.")
    )

    private val whitelist = mapOf(
        "threads" to (2.0..8.0), "ctx" to (2048.0..8192.0),
        "maxTokens" to (128.0..2048.0), "temperature" to (0.0..1.5), "topP" to (0.1..1.0))

    fun parseProposals(reply: String): List<ImprovementProposal> {
        val re = Regex("""<<<PROPOSAL\s+([^>\n]+)>>>(.*?)<<<END>>>""", RegexOption.DOT_MATCHES_ALL)
        return re.findAll(reply).map { m ->
            val body = m.groupValues[2].trim()
            val settings = mutableMapOf<String, String>()
            Regex("""(?m)^SET\s+([A-Za-z]+)=([0-9.]+)\s*$""").findAll(body).forEach { s ->
                val key = s.groupValues[1]; val value = s.groupValues[2]
                val range = whitelist[key]
                val num = value.toDoubleOrNull()
                if (range != null && num != null && num in range) settings[key] = value
            }
            ImprovementProposal(m.groupValues[1].trim(),
                body.lines().filter { !it.startsWith("SET ") }.joinToString("\n").trim(),
                settings)
        }.toList()
    }

    /** Apply whitelisted settings to a config copy. Returns applied keys. */
    fun applySettings(cfg: GenConfig, settings: Map<String, String>): List<String> {
        val applied = mutableListOf<String>()
        settings.forEach { (key, value) ->
            val num = value.toDoubleOrNull() ?: return@forEach
            when (key) {
                "threads" -> cfg.threads = num.toInt()
                "ctx" -> cfg.ctx = num.toInt()
                "maxTokens" -> cfg.maxTokens = num.toInt()
                "temperature" -> cfg.temperature = num.toFloat()
                "topP" -> cfg.topP = num.toFloat()
                else -> return@forEach
            }
            applied += key
        }
        if (applied.isNotEmpty()) cfg.profile = Profile.CUSTOM
        return applied
    }
}
