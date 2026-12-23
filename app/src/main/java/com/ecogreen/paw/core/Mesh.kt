package com.ecogreen.paw.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * PAW Mesh (v1.8.0): multi-access training & collaboration architecture.
 *
 * Nodes: this phone (edge), companion hardware (LAN OpenAI-compatible),
 * Sovereign frontier legs. Access is multi-directional:
 *  - Frontier/companion -> edge: teacher distillation into KB, skill builds
 *  - Edge -> companion/frontier: localhost /v1 API, exported bundles
 *  - Edge <-> edge: bundle exchange (KB entries, skills, workspaces)
 *    with content-hash dedupe and provenance, so two PAWs converge
 *    knowledge without a central server (federated, gossip-style).
 *  - Training rounds: export corpus delta -> fine-tune on any node ->
 *    import improved KB/skills; weights stay node-local, knowledge moves.
 *
 * Amplification stack for the local model (frontier-approach, honest):
 *  GBNF grammar decoding + RAG citations + teacher distillation +
 *  self-consistency voting + reflection config tuning + on-device
 *  fine-tuning. Each is measured (mastery, tok/s, loss), none is magic:
 *  a 360M-3B edge model does not become a frontier model; the system
 *  around it closes much of the practical gap for grounded tasks.
 */
object Mesh {
    data class BundleStats(val kbAdded: Int, val kbSkipped: Int,
                           val skillsAdded: Int, val workspacesAdded: Int)

    fun exportBundle(nodeName: String, skills: List<SkillRecord>,
                     workspaces: List<Workspace>): String {
        val kb = JSONArray()
        Knowledge.documents.forEach { doc ->
            val text = Knowledge.textForDocs(listOf(doc))
            if (text.isNotBlank()) kb.put(JSONObject()
                .put("doc", doc).put("text", text)
                .put("sha256", sha256(text)))
        }
        val body = JSONObject()
            .put("format", "paw-mesh-bundle").put("version", 1)
            .put("node", nodeName).put("exportedAt", System.currentTimeMillis())
            .put("kb", kb)
            .put("skills", JSONArray().apply { skills.forEach { put(it.toJson()) } })
            .put("workspaces", JSONArray().apply { workspaces.forEach { put(it.toJson()) } })
        body.put("bundleSha256", sha256(body.toString()))
        return body.toString(2)
    }

    /** Import with dedupe: KB docs already present (by content hash in
     *  text) are skipped; skills/workspaces merge by id/title. */
    fun importBundle(json: String, existingSkills: MutableList<SkillRecord>,
                     existingWorkspaces: MutableList<Workspace>): BundleStats {
        val root = JSONObject(json)
        require(root.optString("format") == "paw-mesh-bundle") { "Not a PAW mesh bundle" }
        var kbAdded = 0; var kbSkipped = 0
        val existingHashes = Knowledge.documents
            .map { sha256(Knowledge.textForDocs(listOf(it))) }.toSet()
        val kb = root.optJSONArray("kb") ?: JSONArray()
        for (i in 0 until kb.length()) {
            val item = kb.getJSONObject(i)
            val text = item.optString("text")
            if (text.isBlank() || sha256(text) in existingHashes) { kbSkipped++; continue }
            val doc = item.optString("doc", "mesh/imported-$i.md")
            Knowledge.ingest(if (doc in Knowledge.documents) "mesh/$doc" else doc, text)
            kbAdded++
        }
        var skillsAdded = 0
        val skills = root.optJSONArray("skills") ?: JSONArray()
        for (i in 0 until skills.length()) {
            val rec = SkillRecord.fromJson(skills.getJSONObject(i))
            if (existingSkills.none { it.id == rec.id }) {
                existingSkills.add(0, rec); skillsAdded++
            }
        }
        var wsAdded = 0
        val wss = root.optJSONArray("workspaces") ?: JSONArray()
        for (i in 0 until wss.length()) {
            val ws = Workspace.fromJson(wss.getJSONObject(i))
            if (existingWorkspaces.none { it.id == ws.id }) {
                existingWorkspaces.add(0, ws); wsAdded++
            }
        }
        return BundleStats(kbAdded, kbSkipped, skillsAdded, wsAdded)
    }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

/** Self-consistency: sample N answers, return the majority cluster's
 *  representative. Cheap frontier-approach technique for grounded QA. */
object SelfConsistency {
    fun pickMajority(answers: List<String>): Pair<String, Double> {
        if (answers.isEmpty()) return "" to 0.0
        fun tokens(s: String) = s.lowercase().split(Regex("[^a-z0-9]+"))
            .filter { it.length > 2 }.toSet()
        val sets = answers.map { tokens(it) }
        var bestIdx = 0; var bestScore = -1.0
        answers.indices.forEach { i ->
            val score = answers.indices.sumOf { j ->
                if (i == j) 0.0 else {
                    val inter = sets[i].intersect(sets[j]).size.toDouble()
                    val union = sets[i].union(sets[j]).size.coerceAtLeast(1)
                    inter / union
                }
            }
            if (score > bestScore) { bestScore = score; bestIdx = i }
        }
        val agreement = if (answers.size > 1)
            bestScore / (answers.size - 1) else 1.0
        return answers[bestIdx] to agreement
    }
}
