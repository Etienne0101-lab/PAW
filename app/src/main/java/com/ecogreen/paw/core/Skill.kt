package com.ecogreen.paw.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Skill acquisition (v1.6.0): the user directs PAW to teach itself a
 * subject (a coding language, a system architecture, a domain). PAW turns
 * the directive into a curriculum, distills each module into the KB via
 * the teacher (frontier/cloud through the Sovereign Router, or the edge
 * model), generates practice exercises, then quizzes itself and reteaches
 * the gaps. The result is a persistent skill record with a measured
 * mastery score — learned skills and knowledge, not a chat transcript.
 */
data class SkillModule(val title: String, val objective: String)
data class SkillRecord(
    val id: String = newId(),
    val directive: String,
    val title: String,
    val modules: List<String>,
    var mastery: Double = 0.0,          // 0..1, from self-quiz grading
    var iterations: Int = 0,
    var kbEntries: Int = 0,
    var pendingEntries: Int = 0,
    var answeringModel: String = "",
    val docs: MutableList<String> = mutableListOf(),
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("directive", directive); put("title", title)
        put("modules", JSONArray(modules)); put("mastery", mastery)
        put("iterations", iterations); put("kbEntries", kbEntries)
        put("pendingEntries", pendingEntries); put("answeringModel", answeringModel)
        put("docs", JSONArray(docs))
        put("createdAt", createdAt); put("updatedAt", updatedAt)
    }
    companion object {
        fun fromJson(o: JSONObject): SkillRecord {
            val mods = o.optJSONArray("modules") ?: JSONArray()
            return SkillRecord(
                o.optString("id", newId()), o.optString("directive"),
                o.optString("title"),
                (0 until mods.length()).map { mods.optString(it) },
                o.optDouble("mastery"), o.optInt("iterations"), o.optInt("kbEntries"),
                o.optInt("pendingEntries"), o.optString("answeringModel"),
                (0 until (o.optJSONArray("docs")?.length() ?: 0))
                    .map { o.optJSONArray("docs")!!.optString(it) }.toMutableList(),
                o.optLong("createdAt"), o.optLong("updatedAt"))
        }
    }
}

object SkillBuilder {
    val CURRICULUM_PROTOCOL = """
        Emit a curriculum ONLY in this format:
        <<<SKILL Short skill title>>>
        <<<MODULE Module title | One-sentence learning objective>>>
        4 to 6 MODULE lines, ordered from foundations to applied practice.
        Include at least one hands-on/build module.
    """.trimIndent()

    fun curriculumPrompt(directive: String): List<ChatMessage> = listOf(
        ChatMessage("system", "You design self-study curricula for an on-device AI " +
            "that will distill each module into its knowledge base and then be quizzed on it.\n\n" +
            CURRICULUM_PROTOCOL),
        ChatMessage("user", "Directive: $directive")
    )

    fun parseCurriculum(reply: String): Pair<String, List<SkillModule>> {
        val title = Regex("""<<<SKILL\s+([^>\n]+)>>>""").find(reply)
            ?.groupValues?.get(1)?.trim() ?: "New skill"
        val modules = Regex("""<<<MODULE\s+([^|>\n]+)\|\s*([^>\n]+)>>>""")
            .findAll(reply).map {
                SkillModule(it.groupValues[1].trim(), it.groupValues[2].trim())
            }.toList()
        return title to modules
    }

    fun modulePrompt(skill: String, module: SkillModule, existing: String): List<ChatMessage> =
        Distill.teacherPrompt(
            "$skill — module: ${module.title}. Objective: ${module.objective}. " +
            "Include concrete examples, code or architecture sketches where relevant, " +
            "common pitfalls, and a short practice exercise with its solution.",
            existing)

    val QUIZ_PROTOCOL = """
        Emit quiz questions ONLY in this format, exactly 5:
        <<<Q Question text>>>
        <<<A Correct answer, concise>>>
    """.trimIndent()

    fun quizPrompt(skill: String, modules: List<String>): List<ChatMessage> = listOf(
        ChatMessage("system", "You write self-tests for an AI that just studied a skill.\n\n" + QUIZ_PROTOCOL),
        ChatMessage("user", "Skill: $skill\nModules: ${modules.joinToString("; ")}")
    )

    fun parseQuiz(reply: String): List<Pair<String, String>> =
        Regex("""<<<Q\s+(.*?)>>>\s*<<<A\s+(.*?)>>>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(reply).map { it.groupValues[1].trim() to it.groupValues[2].trim() }
            .toList()

    fun gradePrompt(question: String, expected: String, given: String): List<ChatMessage> = listOf(
        ChatMessage("system", "Grade strictly. Reply with exactly one line: " +
            "SCORE <0.0-1.0> then one sentence naming what was missing or wrong."),
        ChatMessage("user", "Question: $question\nExpected: $expected\nGiven: $given")
    )

    fun parseScore(reply: String): Double =
        Regex("""SCORE\s+([0-9]*\.?[0-9]+)""").find(reply)
            ?.groupValues?.get(1)?.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 0.0
}
