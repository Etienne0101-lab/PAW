package com.ecogreen.paw.core

import java.security.MessageDigest

/**
 * LLM Training Lab (v1.9.0): native capacity to train LLMs on-device.
 *
 * Pipeline: dataset builder (dedupe/shuffle/stats) -> recipe formatting
 * (continued pretraining / SFT chat / distillation / preference) ->
 * native ggml AdamW training (cosine LR, per-epoch checkpoints,
 * perplexity) -> GGUF artifact loadable as a normal PAW model.
 *
 * Honest scale: on S24 FE class hardware this trains 360M-class F32
 * models (norms on any GGUF; wider scopes need F32) at ctx 256 in
 * minutes-to-tens-of-minutes per epoch. It is real gradient training,
 * not frontier-scale pretraining; dataset quality dominates outcomes.
 */
object TrainLab {
    data class DatasetStats(val chars: Int, val estTokens: Int, val lines: Int,
                            val uniqueLines: Int, val duplicatesRemoved: Int)

    /** Clean + dedupe + deterministic shuffle a raw corpus. */
    fun prepare(raw: String, seed: Long = 42): Pair<String, DatasetStats> {
        val lines = raw.lines().map { it.trim() }.filter { it.length >= 8 }
        val seen = HashSet<String>(); val unique = mutableListOf<String>()
        var dup = 0
        for (line in lines) {
            val h = MessageDigest.getInstance("SHA-256")
                .digest(line.lowercase().toByteArray())
                .joinToString("") { "%02x".format(it) }
            if (seen.add(h)) unique += line else dup++
        }
        val shuffled = unique.shuffled(java.util.Random(seed))
        val text = shuffled.joinToString("\n")
        return text to DatasetStats(text.length, text.length / 4,
            lines.size, unique.size, dup)
    }

    /** SFT formatting: instruction/response pairs in ChatML. */
    fun sftFormat(pairs: List<Pair<String, String>>): String =
        pairs.joinToString("\n") { (q, a) ->
            "<|im_start|>user\n$q<|im_end|>\n<|im_start|>assistant\n$a<|im_end|>"
        }

    /** Parse teacher-generated Q/A blocks: Q: ... A: ... */
    fun parseQa(text: String): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        val blocks = text.split(Regex("(?m)^Q:\\s*")).filter { it.isNotBlank() }
        for (block in blocks) {
            val parts = block.split(Regex("(?m)^A:\\s*"), limit = 2)
            if (parts.size == 2) {
                val q = parts[0].trim(); val a = parts[1].trim()
                if (q.length >= 8 && a.length >= 16) pairs += q to a
            }
        }
        return pairs
    }

    fun syntheticPrompt(topic: String, count: Int = 8): List<ChatMessage> = listOf(
        ChatMessage("system", "You generate training data. Output exactly $count blocks, " +
            "each formatted:\nQ: <question>\nA: <accurate, self-contained answer>\nNo preamble."),
        ChatMessage("user", "Topic: $topic")
    )

    enum class Recipe(val label: String, val lr: Float, val scope: Int, val epochs: Int) {
        NORMS("Norms tune (any model, fast)", 1e-3f, 0, 2),
        SFT_LAST4("SFT last-4 layers (F32)", 5e-5f, 2, 3),
        DISTILL_FULL("Distillation full (F32, slow)", 1e-5f, 4, 2),
        PRETRAIN_CONT("Continued pretraining last-8 (F32)", 2e-5f, 3, 4)
    }
}
