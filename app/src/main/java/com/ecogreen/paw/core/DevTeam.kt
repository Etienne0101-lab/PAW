package com.ecogreen.paw.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Full-stack dev team: sequential specialist roles, each emitting Forge
 *  change-set files into one project. Output is a deployment-ready ZIP. */
object DevTeam {
    data class Role(val name: String, val brief: String)
    val roles = listOf(
        Role("Architect", "System design: README.md with architecture, stack choices, " +
            "data model, API contract, and file layout. No code yet except schemas."),
        Role("Backend", "Server/API implementation per the architecture: routes, " +
            "validation, auth hooks, error handling, config via environment variables."),
        Role("Frontend", "Client UI per the architecture: pages/components, state, " +
            "API integration, accessible responsive layout."),
        Role("Database", "Schema/migrations/seed data and data-access layer."),
        Role("DevOps", "Deployment: Dockerfile/compose or platform config, CI workflow, " +
            ".env.example, health checks, deployment README section."),
        Role("QA", "Tests for critical paths plus a TESTING.md with how to run them " +
            "and known limitations. Fix obvious inconsistencies you find.")
    )

    fun rolePrompt(role: Role, spec: String, existingFiles: List<String>): String =
        "You are the ${role.name} on a full-stack development team building this application:\n" +
        "$spec\n\nYour brief: ${role.brief}\n" +
        "Files already created by earlier roles: ${existingFiles.joinToString(", ").ifBlank { "none" }}\n" +
        "Output ONLY complete files in this exact format, no prose outside blocks:\n" +
        "<<<FILE relative/path>>>\n<full file content>\n<<<END>>>\n" +
        "Write production-quality, runnable code. No placeholders, no TODO stubs " +
        "for core functionality. Keep each file focused."

    fun zipProject(project: File): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            Forge.listFiles(project).forEach { file ->
                val rel = file.relativeTo(project).path
                zip.putNextEntry(ZipEntry(rel))
                zip.write(file.readBytes())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
