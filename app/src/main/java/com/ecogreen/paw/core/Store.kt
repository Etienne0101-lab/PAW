package com.ecogreen.paw.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object PawLog {
    private val lines = ArrayDeque<String>()
    @Synchronized fun add(msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        lines.addLast("[$t] $msg"); while (lines.size > 400) lines.removeFirst()
        runCatching { android.util.Log.i("PAW", msg) } // no-op in JVM unit tests
    }
    @Synchronized fun all(): List<String> = lines.toList()
    @Synchronized fun clear() = lines.clear()
}

/** AES-256-GCM secrets in Android Keystore. API keys/tokens never touch disk in plaintext or logs. */
object Vault {
    private const val ALIAS = "paw_vault_key"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }
    fun decrypt(stored: String): String {
        if (stored.isEmpty() || !stored.contains(":")) return ""
        return runCatching {
            val (ivB64, ctB64) = stored.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrDefault("")
    }
}

class Store(context: Context) {
    val root: File = context.filesDir
    val modelsDir = File(root, "models").apply { mkdirs() }
    val docsDir = File(root, "knowledge").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("paw", Context.MODE_PRIVATE)

    var config: GenConfig
        get() = runCatching { GenConfig.fromJson(JSONObject(prefs.getString("config", "{}")!!)) }
            .getOrDefault(GenConfig()).also {
                it.apiToken = Vault.decrypt(prefs.getString("apiTokenEnc", "") ?: "")
            }
        set(v) {
            prefs.edit().putString("config", v.toJson().toString())
                .putString("apiTokenEnc", Vault.encrypt(v.apiToken)).apply()
        }

    var cloudApiKey: String
        get() = Vault.decrypt(prefs.getString("cloudKeyEnc", "") ?: "")
        set(v) { prefs.edit().putString("cloudKeyEnc", Vault.encrypt(v)).apply() }

    /** Per-provider keys, Keystore-encrypted. "custom" reuses the legacy cloud key slot. */
    fun providerKey(id: String): String =
        if (id == "custom") cloudApiKey
        else Vault.decrypt(prefs.getString("provKey:$id", "") ?: "")
    fun setProviderKey(id: String, v: String) {
        if (id == "custom") cloudApiKey = v
        else prefs.edit().putString("provKey:$id", Vault.encrypt(v)).apply()
    }

    /** Local daily usage ledger (attempts per provider). Resets at local midnight;
     *  provider reset times differ, so this is a routing hint, not a quota oracle. */
    fun usageToday(): Map<String, Int> {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val o = runCatching { JSONObject(prefs.getString("usageLedger", "{}")!!) }.getOrDefault(JSONObject())
        if (o.optString("date") != today) return emptyMap()
        val counts = o.optJSONObject("counts") ?: return emptyMap()
        val out = mutableMapOf<String, Int>()
        counts.keys().forEach { k -> out[k] = counts.optInt(k) }
        return out
    }
    @Synchronized fun recordUsage(id: String) {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val counts = JSONObject(usageToday() as Map<*, *>)
        counts.put(id, counts.optInt(id) + 1)
        prefs.edit().putString("usageLedger",
            JSONObject().put("date", today).put("counts", counts).toString()).apply()
    }

    /** Distillation dedupe ledger: content hashes already in the KB. */
    fun distillHashes(): MutableSet<String> =
        (prefs.getString("distillHashes", "") ?: "").split(",")
            .filter { it.isNotBlank() }.toMutableSet()
    fun addDistillHash(hash: String) {
        val set = distillHashes(); set.add(hash)
        prefs.edit().putString("distillHashes", set.toList().takeLast(5000).joinToString(",")).apply()
    }
    /** Questions the KB could not answer — the recursive loop's work queue. */
    fun kbGaps(): MutableList<String> =
        runCatching {
            val arr = JSONArray(prefs.getString("kbGaps", "[]")!!)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.toMutableList()
        }.getOrDefault(mutableListOf())
    fun addKbGap(question: String) {
        val gaps = kbGaps()
        if (question !in gaps) { gaps.add(question); saveKbGaps(gaps) }
    }
    fun saveKbGaps(gaps: List<String>) {
        prefs.edit().putString("kbGaps", JSONArray(gaps.takeLast(100)).toString()).apply()
    }

    var activeModelPath: String
        get() = prefs.getString("activeModel", "") ?: ""
        set(v) { prefs.edit().putString("activeModel", v).apply() }

    /** AEI auto-improve state ledger (cycle index, mastery, pending
     *  candidate, baseline valLoss). Persisted as one JSON object. */
    var aeiAutoState: JSONObject
        get() = runCatching { JSONObject(prefs.getString("aeiAutoState", "{}")!!) }
            .getOrDefault(JSONObject())
        set(v) { prefs.edit().putString("aeiAutoState", v.toString()).apply() }

    /** Append one line to aei-auto-audit.log (docs/AEI-AUTO-IMPROVE.md);
     *  trimmed to the last ~512 KB so checks every 15 min cannot grow it
     *  without bound. */
    @Synchronized fun appendAeiAudit(line: String) {
        runCatching {
            val f = File(root, "aei-auto-audit.log")
            f.appendText(line + "\n")
            if (f.length() > 512 * 1024) {
                val tail = f.readText().takeLast(256 * 1024)
                f.writeText(tail.substringAfter('\n', tail))
            }
        }
    }

    private fun readList(name: String): JSONArray =
        runCatching { JSONArray(File(root, name).readText()) }.getOrDefault(JSONArray())
    private fun writeList(name: String, arr: JSONArray) {
        val tmp = File(root, "$name.tmp"); tmp.writeText(arr.toString())
        tmp.renameTo(File(root, name))
    }

    fun loadConversations(): MutableList<Conversation> {
        val arr = readList("conversations.json"); val out = mutableListOf<Conversation>()
        for (i in 0 until arr.length()) out += Conversation.fromJson(arr.getJSONObject(i))
        return out.sortedByDescending { it.updated }.toMutableList()
    }
    fun saveConversations(list: List<Conversation>) =
        writeList("conversations.json", JSONArray().apply { list.forEach { put(it.toJson()) } })

    fun loadAgents(): MutableList<Agent> {
        val arr = readList("agents.json")
        if (arr.length() == 0) return Agent.presets().toMutableList()
        val out = mutableListOf<Agent>()
        for (i in 0 until arr.length()) out += Agent.fromJson(arr.getJSONObject(i))
        return out
    }
    fun saveAgents(list: List<Agent>) =
        writeList("agents.json", JSONArray().apply { list.forEach { put(it.toJson()) } })

    fun loadMemories(): MutableList<MemoryNote> {
        val arr = readList("memories.json"); val out = mutableListOf<MemoryNote>()
        for (i in 0 until arr.length()) { val o = arr.getJSONObject(i)
            out += MemoryNote(o.optString("id", newId()), o.optString("text"), o.optString("kind", "long-term"), o.optLong("ts")) }
        return out
    }
    fun saveMemories(list: List<MemoryNote>) = writeList("memories.json", JSONArray().apply {
        list.forEach { put(JSONObject().apply { put("id", it.id); put("text", it.text); put("kind", it.kind); put("ts", it.ts) }) }
    })

    fun loadSkills(): MutableList<SkillRecord> {
        val arr = readList("skills.json"); val out = mutableListOf<SkillRecord>()
        for (i in 0 until arr.length()) runCatching { out += SkillRecord.fromJson(arr.getJSONObject(i)) }
        return out
    }
    fun saveSkills(list: List<SkillRecord>) = writeList("skills.json", JSONArray().apply {
        list.forEach { put(it.toJson()) }
    })

    fun loadWorkspaces(): MutableList<Workspace> {
        val arr = readList("workspaces.json"); val out = mutableListOf<Workspace>()
        for (i in 0 until arr.length()) runCatching { out += Workspace.fromJson(arr.getJSONObject(i)) }
        return out
    }
    fun saveWorkspaces(list: List<Workspace>) = writeList("workspaces.json", JSONArray().apply {
        list.forEach { put(it.toJson()) }
    })

    fun loadBenchmarks(): MutableList<BenchResult> {
        val arr = readList("benchmarks.json"); val out = mutableListOf<BenchResult>()
        for (i in 0 until arr.length()) out += BenchResult.fromJson(arr.getJSONObject(i))
        return out
    }
    fun saveBenchmarks(list: List<BenchResult>) =
        writeList("benchmarks.json", JSONArray().apply { list.forEach { put(it.toJson()) } })

    fun modelMeta(file: File): InstalledModel {
        val o = runCatching { JSONObject(prefs.getString("meta:${file.name}", "{}")!!) }.getOrDefault(JSONObject())
        return InstalledModel(file, o.optString("sha256"), o.optString("desc"), o.optString("arch"),
            o.optLong("nParams"), o.optInt("nCtxTrain"))
    }
    fun saveModelMeta(m: InstalledModel) {
        prefs.edit().putString("meta:${m.file.name}", JSONObject().apply {
            put("sha256", m.sha256); put("desc", m.desc); put("arch", m.arch)
            put("nParams", m.nParams); put("nCtxTrain", m.nCtxTrain)
        }.toString()).apply()
    }
    fun installedModels(): List<InstalledModel> =
        (modelsDir.listFiles { f -> f.name.endsWith(".gguf") } ?: emptyArray())
            .sortedBy { it.name }.map { modelMeta(it) }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        fun isGguf(file: File): Boolean = runCatching {
            file.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b) == "GGUF" }
        }.getOrDefault(false)
    }
}
