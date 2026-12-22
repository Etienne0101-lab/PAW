package com.ecogreen.paw.core

import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Forge (Phase 2 of the PAW x OpenForge blend): a coding workspace on the
 * phone. Behavior ported from OpenForge Workbench (project intelligence /
 * repo map, reviewable change sets with per-file accept/reject, expert
 * modes), reimplemented natively: projects live in app-private storage,
 * imports are ZIPs via SAF, every AI-proposed change is reviewed before it
 * touches disk, and generation runs through the Sovereign Router or the
 * on-device model. No shell execution, ever.
 */
object Forge {
    const val MAX_FILES = 2000
    const val MAX_FILE_BYTES = 512_000L
    const val MAX_TOTAL_BYTES = 64_000_000L
    val TEXT_EXT = setOf("kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "json", "md",
        "txt", "xml", "html", "css", "yml", "yaml", "toml", "gradle", "properties", "sh",
        "c", "h", "cpp", "hpp", "rs", "go", "swift", "sql", "csv", "gitignore", "cfg", "ini")

    fun projectsDir(root: File) = File(root, "forge").apply { mkdirs() }
    fun listProjects(root: File): List<File> =
        (projectsDir(root).listFiles { f -> f.isDirectory } ?: emptyArray()).sortedBy { it.name }

    private fun safeTarget(base: File, entryName: String): File? {
        val clean = entryName.replace('\\', '/').trimStart('/')
        if (clean.isBlank() || clean.contains("..")) return null
        val target = File(base, clean)
        val basePath = base.canonicalPath
        return if (target.canonicalPath.startsWith(basePath)) target else null
    }

    /** Import a project ZIP. Guards: path traversal, file count, per-file and total size. */
    fun importZip(root: File, projectName: String, input: InputStream): Result<File> = runCatching {
        val safeName = projectName.substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "project" }
        var dest = File(projectsDir(root), safeName)
        var n = 2
        while (dest.exists()) dest = File(projectsDir(root), "$safeName-$n").also { n++ }
        dest.mkdirs()
        var files = 0; var total = 0L
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val target = safeTarget(dest, entry.name)
                    if (target != null) {
                        files++; require(files <= MAX_FILES) { "ZIP has more than $MAX_FILES files." }
                        target.parentFile?.mkdirs()
                        target.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var written = 0L
                            while (true) {
                                val read = zip.read(buf); if (read < 0) break
                                written += read; total += read
                                require(written <= MAX_FILE_BYTES * 4) { "File too large: ${entry.name}" }
                                require(total <= MAX_TOTAL_BYTES) { "Project exceeds 64 MB uncompressed." }
                                out.write(buf, 0, read)
                            }
                        }
                    }
                }
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
        require(files > 0) { "ZIP contained no importable files." }
        // Flatten a single wrapping folder (GitHub ZIPs wrap in repo-branch/).
        val children = dest.listFiles() ?: emptyArray()
        if (children.size == 1 && children[0].isDirectory) {
            val inner = children[0]
            inner.listFiles()?.forEach { it.renameTo(File(dest, it.name)) }
            inner.delete()
        }
        PawLog.add("Forge: imported ${dest.name} ($files files, ${fmtBytes(total)})")
        dest
    }

    fun listFiles(project: File): List<File> =
        project.walkTopDown()
            .filter { it.isFile && !it.path.contains("/.git/") }
            .sortedBy { it.relativeTo(project).path }
            .take(MAX_FILES).toList()

    fun isText(file: File): Boolean =
        file.extension.lowercase() in TEXT_EXT || file.name in setOf("README", "LICENSE", "Makefile")

    fun readText(project: File, rel: String): String {
        val f = safeTarget(project, rel) ?: return ""
        if (!f.exists() || f.length() > MAX_FILE_BYTES) return ""
        return runCatching { f.readText() }.getOrDefault("")
    }

    fun writeText(project: File, rel: String, content: String): Boolean {
        val f = safeTarget(project, rel) ?: return false
        f.parentFile?.mkdirs()
        return runCatching { f.writeText(content); true }.getOrDefault(false)
    }

    fun deleteFile(project: File, rel: String): Boolean {
        val f = safeTarget(project, rel) ?: return false
        return runCatching { f.delete() }.getOrDefault(false)
    }

    /** Repo map: paths, sizes, and top-level symbols — the budgeted project
     *  intelligence OpenForge builds before asking a model anything. */
    fun repoMap(project: File, budgetChars: Int = 6000): String {
        val sb = StringBuilder("Project: ${project.name}\n")
        val symbol = Regex("""^\s*(?:public\s+|private\s+|internal\s+)?(?:fun|class|object|interface|def|function|const|val|var)\s+([A-Za-z_][A-Za-z0-9_]*)""")
        for (f in listFiles(project)) {
            val rel = f.relativeTo(project).path
            sb.append("- $rel (${fmtBytes(f.length())})")
            if (isText(f) && f.length() <= MAX_FILE_BYTES) {
                val syms = runCatching {
                    f.readLines().mapNotNull { symbol.find(it)?.groupValues?.get(1) }
                        .distinct().take(8)
                }.getOrDefault(emptyList())
                if (syms.isNotEmpty()) sb.append(" : ${syms.joinToString(", ")}")
            }
            sb.append('\n')
            if (sb.length > budgetChars) { sb.append("… (map truncated)\n"); break }
        }
        return sb.toString()
    }

    /** Keyword relevance: score files by term hits in path + content. */
    fun relevantFiles(project: File, query: String, maxFiles: Int = 5): List<Pair<String, String>> {
        val terms = query.lowercase().split(Regex("[^a-z0-9_]+")).filter { it.length > 2 }.distinct()
        if (terms.isEmpty()) return emptyList()
        return listFiles(project).filter { isText(it) && it.length() <= MAX_FILE_BYTES }
            .map { f ->
                val rel = f.relativeTo(project).path
                val text = runCatching { f.readText() }.getOrDefault("")
                val lower = text.lowercase()
                val score = terms.sumOf { t ->
                    (if (rel.lowercase().contains(t)) 5 else 0) +
                        minOf(10, lower.split(t).size - 1)
                }
                Triple(rel, text, score)
            }
            .filter { it.third > 0 }
            .sortedByDescending { it.third }
            .take(maxFiles)
            .map { it.first to it.second }
    }

    fun search(project: File, query: String, maxHits: Int = 50): List<String> {
        if (query.isBlank()) return emptyList()
        val hits = mutableListOf<String>()
        for (f in listFiles(project)) {
            if (!isText(f) || f.length() > MAX_FILE_BYTES) continue
            val rel = f.relativeTo(project).path
            runCatching { f.readLines() }.getOrDefault(emptyList()).forEachIndexed { i, line ->
                if (line.contains(query, ignoreCase = true) && hits.size < maxHits)
                    hits += "$rel:${i + 1}: ${line.trim().take(140)}"
            }
            if (hits.size >= maxHits) break
        }
        return hits
    }
}

enum class ChangeKind { WRITE, PATCH, DELETE }
data class ProposedChange(val kind: ChangeKind, val path: String,
                          val content: String = "", val oldText: String = "", val newText: String = "") {
    fun describe(): String = when (kind) {
        ChangeKind.WRITE -> "Write $path (${content.lines().size} lines)"
        ChangeKind.PATCH -> "Patch $path"
        ChangeKind.DELETE -> "Delete $path"
    }
    /** Simple line diff preview: removed lines prefixed -, added +. */
    fun diffPreview(current: String): String = when (kind) {
        ChangeKind.DELETE -> current.lines().take(40).joinToString("\n") { "- $it" }
        ChangeKind.PATCH -> oldText.lines().joinToString("\n") { "- $it" } + "\n" +
            newText.lines().joinToString("\n") { "+ $it" }
        ChangeKind.WRITE -> {
            val old = current.lines().toSet(); val new = content.lines().toSet()
            val removed = current.lines().filter { it !in new }.take(30).map { "- $it" }
            val added = content.lines().filter { it !in old }.take(30).map { "+ $it" }
            (removed + added).joinToString("\n").ifBlank { "(no line changes)" }
        }
    }
}

object ChangeSets {
    /**
     * Parse reviewable change sets from a model reply:
     *   <<<FILE path>>> ... <<<END>>>
     *   <<<PATCH path>>> <<<OLD>>> ... <<<NEW>>> ... <<<END>>>
     *   <<<DELETE path>>>
     */
    fun parse(reply: String): List<ProposedChange> {
        val out = mutableListOf<ProposedChange>()
        val fileRe = Regex("""<<<FILE\s+([^>\n]+)>>>(.*?)<<<END>>>""", RegexOption.DOT_MATCHES_ALL)
        val patchRe = Regex("""<<<PATCH\s+([^>\n]+)>>>\s*<<<OLD>>>(.*?)<<<NEW>>>(.*?)<<<END>>>""",
            RegexOption.DOT_MATCHES_ALL)
        val deleteRe = Regex("""<<<DELETE\s+([^>\n]+)>>>""")
        patchRe.findAll(reply).forEach { m ->
            out += ProposedChange(ChangeKind.PATCH, m.groupValues[1].trim(),
                oldText = m.groupValues[2].trim('\n'), newText = m.groupValues[3].trim('\n'))
        }
        fileRe.findAll(reply).forEach { m ->
            out += ProposedChange(ChangeKind.WRITE, m.groupValues[1].trim(),
                content = m.groupValues[2].trim('\n') + "\n")
        }
        deleteRe.findAll(reply).forEach { m ->
            out += ProposedChange(ChangeKind.DELETE, m.groupValues[1].trim())
        }
        return out
    }

    fun apply(project: File, change: ProposedChange): Result<String> = runCatching {
        when (change.kind) {
            ChangeKind.WRITE -> {
                check(Forge.writeText(project, change.path, change.content)) { "Write failed: ${change.path}" }
                "Wrote ${change.path}"
            }
            ChangeKind.DELETE -> {
                check(Forge.deleteFile(project, change.path)) { "Delete failed: ${change.path}" }
                "Deleted ${change.path}"
            }
            ChangeKind.PATCH -> {
                val current = Forge.readText(project, change.path)
                check(current.contains(change.oldText)) { "Patch context not found in ${change.path} — file changed since proposal." }
                check(Forge.writeText(project, change.path,
                    current.replaceFirst(change.oldText, change.newText))) { "Patch write failed." }
                "Patched ${change.path}"
            }
        }
    }

    val PROTOCOL = """
        When you propose code changes, emit them ONLY as reviewable change sets:
        <<<FILE relative/path>>>
        full new file content
        <<<END>>>
        <<<PATCH relative/path>>>
        <<<OLD>>>
        exact existing text
        <<<NEW>>>
        replacement text
        <<<END>>>
        <<<DELETE relative/path>>>
        Explain briefly outside the blocks. Never invent files that are not in the repo map unless creating new ones deliberately.
    """.trimIndent()
}

object ForgeModes {
    val modes = listOf(
        "Build" to "You are a senior engineer implementing the requested change completely and correctly.",
        "Debug" to "You are a debugging specialist. Find the root cause from the code shown; propose the minimal fix.",
        "Review" to "You are a strict code reviewer. Report bugs, risks and simplifications; propose patches only for real defects.",
        "Refactor" to "You refactor for clarity without changing behavior. Small, safe, reviewable steps.",
        "Explain" to "You explain how this codebase works, citing file paths. Propose no changes unless asked.",
        "Test" to "You write focused tests for the shown code, matching the project's existing test style."
    )
}
