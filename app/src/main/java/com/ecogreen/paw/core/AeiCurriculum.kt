package com.ecogreen.paw.core

import org.json.JSONObject
import java.io.File

/**
 * AEI autonomous self-improvement curriculum (PAW v1.15.0 candidate).
 *
 * Fully autonomous *within* the user-armed, user-gated loop: each gated
 * cycle picks the weakest knowledge domain from the mastery ledger,
 * generates a dynamic coding environment for it into Forge, focuses the
 * training slice on that domain, and updates mastery from measured
 * validation outcome. Promotion of any candidate model still follows
 * AeiAutoImprove gating — autonomy here is curriculum, environment
 * generation and candidate production, never silent self-replacement.
 *
 * Honest limits: PAW does not execute generated code (Forge rule: no shell
 * execution, ever). Environments are generated, structurally validated and
 * exportable; running their tests happens off-phone or in a future sandbox.
 * Mastery is a measured proxy (validation-loss movement + rubric scores),
 * not a claim of general intelligence.
 */
object AeiCurriculum {
    data class Domain(val id: String, val name: String, val specialist: String,
                      val topics: List<String>, val language: String,
                      val task: String, val rubric: List<String>,
                      val seedQ: String, val seedA: String)

    val DOMAINS: List<Domain> = listOf(
        Domain("algorithms", "Algorithms & Data Structures", "aei-full-stack",
            listOf("complexity", "hashing", "graphs", "dynamic programming", "sorting"), "kotlin",
            "Implement an LRU cache with O(1) get/put and prove the complexity.",
            listOf("hashmap", "linked list", "o(1)", "evict"),
            "When is a hash map the wrong choice despite O(1) average lookup?",
            "When ordering, range queries, worst-case guarantees or memory layout matter: sorted structures give ordered iteration and range scans, arrays win on cache locality for dense keys, and hash maps degrade under adversarial collisions. Choose by access pattern, not average-case slogans."),
        Domain("debugging", "Debugging & Repair", "aei-debugging",
            listOf("stack traces", "root cause", "regression", "bisect", "minimal repro"), "kotlin",
            "Given a failing test and stack trace, produce a minimal repro, root cause and bounded fix.",
            listOf("repro", "root cause", "regression test", "revert"),
            "What is the bounded-repair rule for generated fixes?",
            "Reproduce first with a failing test, apply the smallest patch, keep it only if the repro goes green and the surrounding suite shows no regression; otherwise revert. Generated code alone is never completion evidence."),
        Domain("testing", "Testing & QA", "aei-qa",
            listOf("unit tests", "property tests", "integration", "coverage", "flakiness"), "kotlin",
            "Design a test suite for a payment retry function, including failure injection.",
            listOf("edge case", "idempotent", "mock", "assert"),
            "Why can 100% line coverage still miss the bug?",
            "Coverage measures execution, not assertion strength. Lines can run without checking outputs, error paths or invariants. Mutation testing and property-based tests probe whether tests would actually fail when behavior breaks."),
        Domain("backend", "Backend & APIs", "aei-backend",
            listOf("REST", "auth", "validation", "pagination", "idempotency", "queues"), "kotlin",
            "Design an idempotent order-creation API with validation and cursor pagination.",
            listOf("idempotency key", "validation", "cursor", "status code"),
            "Where does input validation belong in an API?",
            "At the trust boundary, before business logic: shape, types, ranges, authorization and idempotency are checked once on entry so downstream code can trust its inputs. Never validate only in the client."),
        Domain("databases", "Databases & Data Modeling", "aei-backend",
            listOf("schema design", "indexes", "transactions", "migrations", "tenancy"), "sql",
            "Model multi-tenant invoices with integrity constraints and a migration plan.",
            listOf("foreign key", "unique", "index", "transaction"),
            "Money in a database: float, decimal or integer cents?",
            "Integer minor units (cents) for exact arithmetic, or DECIMAL where fractional minor units are real. Never binary float: rounding errors compound in ledgers."),
        Domain("frontend", "Frontend & UI Engineering", "aei-frontend",
            listOf("layout", "accessibility", "state", "performance", "responsive"), "typescript",
            "Build an accessible data table that stays usable at 390px phone width.",
            listOf("aria", "responsive", "keyboard", "contrast"),
            "What breaks first in dense dashboards on phones?",
            "Fixed-width tables and squeezed type. Audit real layout geometry at phone width, let tables scroll or reflow deliberately, and keep type readable rather than shrinking it to fit."),
        Domain("android", "Android & Kotlin", "aei-full-stack",
            listOf("Compose", "lifecycle", "NDK/JNI", "WorkManager", "memory", "thermals"), "kotlin",
            "Schedule deferrable background work with charging and battery constraints.",
            listOf("workmanager", "constraints", "periodic", "15"),
            "What is WorkManager's minimum periodic interval and timing guarantee?",
            "15 minutes minimum, inexact: the OS batches and defers work to satisfy constraints and battery policy. Use it for deferrable guaranteed work, never precise timing."),
        Domain("devops", "DevOps & Deployment", "aei-devops",
            listOf("Docker", "CI/CD", "IaC", "observability", "rollback", "secrets"), "yaml",
            "Produce a secure container deploy with health checks and a rollback plan.",
            listOf("non-root", "healthcheck", "rollback", "secret"),
            "What belongs in a rollback plan?",
            "Last known-good artifact recorded at deploy time, exact restore command, paired data migration reversal, a verification window with health and error-rate checks, and an incident note. Rehearse before you need it."),
        Domain("security", "Security & Purple Team", "aei-purple-team",
            listOf("threat modeling", "auth", "crypto", "CORS", "injection", "detection"), "kotlin",
            "Threat-model a localhost API and produce finding, detection, fix and regression test.",
            listOf("threat", "detection", "remediation", "regression"),
            "Why is localhost not a trust boundary?",
            "Other apps and browser DNS-rebinding can reach loopback services. Bind 127.0.0.1, require a bearer token from secure storage, avoid wildcard CORS, and audit-log access."),
        Domain("architecture", "Architecture & Systems", "aei-architect",
            listOf("distributed systems", "caching", "queues", "failure modes", "ADRs"), "markdown",
            "Design a read-heavy redirect service and name the main trade-off.",
            listOf("cache", "trade-off", "failure", "scale"),
            "Monolith or microservices for a new product?",
            "Modular monolith by default. Split when team size, independent scaling or deploy cadence forces it, along seams that already hurt — microservices buy independence at the cost of network failure modes and distributed transactions."),
        Domain("environments", "Dynamic Coding Environments", "aei-devops",
            listOf("scaffolding", "sandboxes", "toolchains", "reproducibility", "templates", "devcontainers"), "yaml",
            "Generate a reproducible coding environment: starter code, tests, rubric, run instructions.",
            listOf("reproducible", "pinned", "test", "rubric"),
            "What makes a generated coding environment trustworthy?",
            "Pinned toolchain versions, starter code that compiles as-is, tests that fail before the task and pass after a correct solution, a rubric tied to observable checks, and no network or secret requirements."),
        Domain("codegen", "Code Generation & Refactoring", "aei-code-review",
            listOf("generation", "refactoring", "review", "static analysis", "diffs"), "kotlin",
            "Refactor a tangled function into testable units without changing behavior.",
            listOf("behavior", "test", "diff", "review"),
            "How do you refactor safely without a test suite?",
            "Characterization tests first: pin current behavior, including bugs you are not fixing, then refactor in small steps keeping them green. Behavior change and restructuring never ride in the same diff.")
    )

    // ---- Mastery ledger (persisted in Store.aeiAutoState["mastery"]) ----
    fun mastery(state: JSONObject): MutableMap<String, Double> {
        val o = state.optJSONObject("mastery") ?: JSONObject()
        return DOMAINS.associate { it.id to o.optDouble(it.id, 0.0) }.toMutableMap()
    }
    fun saveMastery(state: JSONObject, m: Map<String, Double>) {
        state.put("mastery", JSONObject(m as Map<*, *>))
    }
    /** Weakest domain first; deterministic tie-break by domain order. */
    fun weakestDomain(m: Map<String, Double>): Domain =
        DOMAINS.minWithOrNull(compareBy<Domain> { m[it.id] ?: 0.0 }
            .thenBy { DOMAINS.indexOf(it) }) ?: DOMAINS.first()
    /** EMA update from a measured 0..1 outcome. */
    fun updateMastery(m: MutableMap<String, Double>, domainId: String, outcome: Double) {
        val cur = m[domainId] ?: 0.0
        m[domainId] = (cur * 0.7 + outcome.coerceIn(0.0, 1.0) * 0.3).coerceIn(0.0, 1.0)
    }
    fun difficulty(mastery: Double): String = when {
        mastery < 0.33 -> "foundation"; mastery < 0.66 -> "intermediate"; else -> "advanced"
    }
    fun summary(m: Map<String, Double>): String = DOMAINS.joinToString("\n") {
        "${it.name}: ${"%.0f".format((m[it.id] ?: 0.0) * 100)}% (${difficulty(m[it.id] ?: 0.0)})"
    }

    // ---- Deterministic rubric scoring (labelled proxy, not execution) ----
    fun scoreResponse(domain: Domain, response: String): Double {
        if (response.isBlank()) return 0.0
        val lower = response.lowercase()
        val hits = domain.rubric.count { lower.contains(it) }
        var score = hits.toDouble() / domain.rubric.size
        if (response.contains("```")) score += 0.1
        if (lower.contains("test")) score += 0.1
        return score.coerceIn(0.0, 1.0)
    }

    // ---- Dynamic coding environment generation ----
    data class EnvPackage(val name: String, val domain: Domain, val difficulty: String,
                          val files: Map<String, String>)
    fun generateEnvironment(domain: Domain, cycleIndex: Int, mastery: Double): EnvPackage {
        val diff = difficulty(mastery)
        val name = "aei-lab-${domain.id}-c$cycleIndex"
        val ext = when (domain.language) {
            "kotlin" -> "kt"; "typescript" -> "ts"; "sql" -> "sql"; "yaml" -> "yml"; else -> "md"
        }
        val files = linkedMapOf(
            "README.md" to "# AEI Lab: ${domain.name} ($diff)\n\n" +
                "Generated autonomously by AEI curriculum cycle $cycleIndex. " +
                "Built with Qwen; AEI is non-commercial.\n\n" +
                "Topics: ${domain.topics.joinToString(", ")}.\n" +
                "Specialist: ${domain.specialist}. PAW does not execute code; " +
                "export this project (Forge → Export ZIP) to run its tests off-phone.\n",
            "TASK.md" to "# Task\n\n${domain.task}\n\nDifficulty: $diff. " +
                "Work in src/. Keep the change bounded; prove it with the tests in tests/.\n",
            "src/starter.$ext" to "// AEI Lab starter — ${domain.name}\n" +
                "// Task: ${domain.task}\n// TODO: implement, then check against RUBRIC.md\n",
            "tests/README.md" to "# Tests\n\nTests must fail on the starter and pass on a correct " +
                "solution. Cover edge cases for: ${domain.topics.joinToString(", ")}.\n",
            "RUBRIC.md" to "# Rubric\n\n" + domain.rubric.joinToString("\n") { "- [ ] Addresses: $it" } +
                "\n- [ ] Tests included and meaningful\n- [ ] No secrets, no wildcard CORS, no eval\n",
            "environment.yml" to "# Reproducible environment spec (pinned, no network secrets)\n" +
                "name: $name\ndomain: ${domain.id}\ndifficulty: $diff\n" +
                "language: ${domain.language}\nnetwork: not-required\nsecrets: none\n"
        )
        return EnvPackage(name, domain, diff, files)
    }
    /** Structural validation: required files, rubric, no dangerous content. */
    fun validateEnvironment(env: EnvPackage): List<String> {
        val problems = mutableListOf<String>()
        for (required in listOf("README.md", "TASK.md", "RUBRIC.md", "environment.yml"))
            if (required !in env.files) problems += "missing $required"
        if (env.files.keys.none { it.startsWith("src/") }) problems += "missing src starter"
        if (env.files.keys.none { it.startsWith("tests/") }) problems += "missing tests"
        val all = env.files.values.joinToString("\n")
        if (Aei.scanText(all).any { it.severity == "critical" })
            problems += "critical security finding in generated environment"
        return problems
    }
    /** Write the environment as a Forge project; returns the project dir. */
    fun writeEnvironment(root: File, env: EnvPackage): File {
        val project = File(Forge.projectsDir(root), env.name)
        project.mkdirs()
        env.files.forEach { (rel, content) -> Forge.writeText(project, rel, content) }
        return project
    }

    /** Focused training corpus for a domain: seed pair + task/rubric SFT. */
    fun focusedCorpus(domain: Domain): String = TrainLab.sftFormat(listOf(
        domain.seedQ to domain.seedA,
        "AEI ${domain.name} task: ${domain.task}" to
            "Approach it as the ${domain.specialist} specialist. Cover: " +
            domain.rubric.joinToString(", ") +
            ". Prove completion with tests or measured evidence; never simulate results. " +
            "Topics in scope: " + domain.topics.joinToString(", ") + "."
    ))

    data class CyclePlan(val domain: Domain, val difficulty: String,
                         val env: EnvPackage, val focusedCorpus: String)
    fun planCycle(cycleIndex: Int, mastery: Map<String, Double>): CyclePlan {
        val domain = weakestDomain(mastery)
        val m = mastery[domain.id] ?: 0.0
        return CyclePlan(domain, difficulty(m),
            generateEnvironment(domain, cycleIndex, m), focusedCorpus(domain))
    }
    fun guidance(): String =
        "Autonomous curriculum across ${DOMAINS.size} knowledge domains: each gated " +
        "cycle targets the weakest domain, generates a dynamic coding environment " +
        "into Forge (starter, tests, rubric — exportable, PAW never executes code), " +
        "and focuses training there. Mastery is a measured proxy from validation " +
        "outcomes. Model promotion stays user-gated."
}
