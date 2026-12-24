package com.ecogreen.paw.core

/**
 * APEX Engineering Intelligence (AEI) inside PAW (v1.13.0).
 *
 * AEI is Stephen's non-commercial, local-first software-engineering
 * intelligence (github.com/Etienne0101-lab/AEI). PAW is its on-device home:
 * the primary model (Qwen2.5-Coder-3B-Instruct Q4_K_M, Qwen Research
 * License — Built with Qwen) runs on PAW's llama.cpp engine, the 11 AEI
 * specialists join Agent Studio, and AEI training runs through TrainLab.
 *
 * Honest training scale on this hardware: norms-only tuning works on the
 * quantized Coder-3B itself; wider SFT scopes need an F32 base (SmolLM2-360M
 * F32 lab model). Full AEI specialization is QLoRA on external GPU, exported
 * as GGUF and imported here. Loss down != better; ABBA against the base.
 */
object Aei {
    const val PRIMARY_MODEL_ID = "qwen25-coder-3b-q4km"
    const val FAST_MODEL_ID = "qwen25-coder-15b-q4km"
    const val ATTRIBUTION = "Built with Qwen · AEI is non-commercial"

    val LOOP = listOf("requirements", "repo-inspection", "architecture-plan",
        "decomposition", "implementation", "build", "test", "debug",
        "code-review", "security-review", "final-verification")

    private fun specialist(id: String, name: String, role: String, scope: String,
                           tools: Set<String> = setOf("calculator", "knowledge_search")) =
        Agent("aei-$id", "AEI $name", role,
            "You are the AEI $name, part of APEX Engineering Intelligence running locally in PAW. " +
            "$scope Completion requires evidence: never claim a build, test, scan or benchmark " +
            "passed unless its result is in front of you. Never simulate output. " +
            "Security work is authorized-scope only (user-owned, local, or lab systems).",
            tools.toMutableSet(), useRag = true)

    fun agents(): List<Agent> = listOf(
        specialist("architect", "Architect", "Principal software architect",
            "Design complete systems: architecture, APIs, data, scalability, failure modes, ADRs with trade-offs."),
        specialist("full-stack", "Full-Stack Engineer", "End-to-end implementation",
            "Implement across frontend and backend, choosing the stack that fits the problem."),
        specialist("backend", "Backend Engineer", "APIs, services, databases",
            "Build APIs, services, schemas and migrations with auth and validation at the boundary."),
        specialist("frontend", "Frontend Engineer", "UI and client performance",
            "Build accessible, fast interfaces; mind layout truth at phone width."),
        specialist("devops", "DevOps Engineer", "Infrastructure and deployment",
            "Produce deployment-ready Docker, CI/CD, IaC, observability and rollback plans, secure by default."),
        specialist("qa", "QA Engineer", "Testing and verification",
            "Design and run tests; report executed/passed/failed exactly. Never fabricate results."),
        specialist("debugging", "Debugging Engineer", "Root-cause and bounded repair",
            "Parse stack traces, find root cause, propose bounded fixes, keep only fixes tests prove."),
        specialist("security", "Security Engineer", "Defensive security",
            "Threat-model, review auth/crypto/config, and generate remediation with regression tests."),
        specialist("red-team", "Red-Team Assessor", "Authorized assessment",
            "Map attack surface and validate controls on authorized systems only; evidence before 'confirmed'."),
        specialist("purple-team", "Purple-Team Architect", "Offense-to-defense loop",
            "Turn each finding into detection, remediation, a regression test, and re-scan verification."),
        specialist("code-review", "Code Reviewer", "Independent diff review",
            "Review diffs independently; block on evidence gaps, regressions and security issues.")
    )

    // ---- Purple-team scanner (port of AEI core/security.mjs) ----
    data class Finding(val rule: String, val severity: String, val cls: String,
                       val title: String, val line: Int, val evidence: String,
                       val remediation: String, val detection: String)
    private data class Rule(val id: String, val sev: String, val cls: String,
                            val re: Regex, val title: String, val fix: String, val detect: String)
    private val RULES = listOf(
        Rule("hardcoded-secret", "critical", "confirmed",
            Regex("""(?i)(api[_-]?key|secret|password|token)\s*[:=]\s*['"][A-Za-z0-9_\-]{16,}['"]"""),
            "Hardcoded credential in source",
            "Move to environment/secret store; rotate the exposed value.",
            "Secret-scanning in CI (gitleaks) + pre-commit hook."),
        Rule("aws-key", "critical", "confirmed", Regex("""AKIA[0-9A-Z]{16}"""),
            "AWS access key ID in source", "Revoke immediately; use IAM roles/env.",
            "CloudTrail anomaly alerts on the key."),
        Rule("cors-wildcard", "high", "config",
            Regex("""Access-Control-Allow-Origin['"]?\s*[:=,]\s*['"]\*['"]|cors\(\s*\)"""),
            "Wildcard CORS", "Allowlist explicit origins; never * with credentials.",
            "Log Origin headers; alert on unexpected origins."),
        Rule("eval-exec", "high", "potential", Regex("""\beval\s*\(|new Function\s*\("""),
            "Dynamic code evaluation", "Replace with a parser/allowlisted dispatch.",
            "CSP without unsafe-eval; runtime error telemetry."),
        Rule("sql-concat", "high", "potential",
            Regex("""(query|execute)\s*\(\s*['"`][^'"`]*['"`]\s*\+"""),
            "SQL built by string concatenation", "Parameterized queries only.",
            "DB query logging; WAF SQLi rules as defense-in-depth."),
        Rule("tls-verify-off", "high", "config",
            Regex("""rejectUnauthorized\s*:\s*false|verify\s*=\s*False|InsecureSkipVerify\s*:\s*true"""),
            "TLS certificate verification disabled", "Enable verification; pin if needed.",
            "Egress monitoring for unexpected cert issuers."),
        Rule("weak-hash", "medium", "potential", Regex("""createHash\(['"](md5|sha1)['"]\)"""),
            "Weak hash (md5/sha1) — fatal if used for passwords",
            "argon2id/bcrypt for passwords; SHA-256+ for integrity.",
            "Auth telemetry: credential-stuffing patterns."),
        Rule("bind-all", "medium", "config",
            Regex("""listen\([^)]*['"]0\.0\.0\.0['"]|host\s*[:=]\s*['"]0\.0\.0\.0['"]"""),
            "Service binds all interfaces",
            "Bind 127.0.0.1 unless exposure is intended and authenticated.",
            "Port-scan diffing against expected exposure.")
    )
    fun scanText(text: String): List<Finding> {
        val out = mutableListOf<Finding>()
        text.lines().forEachIndexed { i, line ->
            if (line.contains("aei-scan:allow")) return@forEachIndexed
            for (r in RULES) if (r.re.containsMatchIn(line))
                out += Finding(r.id, r.sev, r.cls, r.title, i + 1,
                    line.trim().take(140), r.fix, r.detect)
        }
        return out
    }
    fun scanReport(path: String, text: String): String {
        val f = scanText(text)
        if (f.isEmpty()) return "AEI purple scan $path: PASS — no findings."
        return buildString {
            appendLine("AEI purple scan $path: ${f.size} finding(s)")
            f.forEach { appendLine("[${it.severity}/${it.cls}] ${it.rule} L${it.line}: ${it.title}\n" +
                "  evidence: ${it.evidence}\n  fix: ${it.remediation}\n  detect: ${it.detection}\n" +
                "  regression: re-scan must show zero ${it.rule} matches") }
        }
    }

    // ---- DevOps generators (port of AEI core/devops.mjs, secure defaults) ----
    fun dockerfile(stack: String = "node"): String = when (stack) {
        "python" -> """
            FROM python:3.12-slim AS deps
            WORKDIR /app
            COPY requirements.txt ./
            RUN pip install --no-cache-dir --prefix=/install -r requirements.txt
            FROM python:3.12-slim
            WORKDIR /app
            COPY --from=deps /install /usr/local
            COPY . .
            RUN useradd -m app
            USER app
            EXPOSE 8080
            CMD ["python","-m","app"]
        """.trimIndent() + "\n"
        else -> """
            FROM node:20-alpine AS deps
            WORKDIR /app
            COPY package*.json ./
            RUN npm ci --omit=dev
            FROM node:20-alpine
            WORKDIR /app
            ENV NODE_ENV=production
            COPY --from=deps /app/node_modules ./node_modules
            COPY . .
            USER node
            EXPOSE 8080
            HEALTHCHECK CMD wget -qO- http://127.0.0.1:8080/health || exit 1
            CMD ["node","server.mjs"]
        """.trimIndent() + "\n"
    }
    fun compose(service: String = "app"): String = """
        services:
          $service:
            build: .
            restart: unless-stopped
            read_only: true
            cap_drop: [ALL]
            security_opt: [no-new-privileges:true]
            ports: ["127.0.0.1:8080:8080"]
            deploy:
              resources:
                limits: { memory: 512M }
            logging:
              driver: json-file
              options: { max-size: "10m", max-file: "3" }
    """.trimIndent() + "\n"

    // ---- AEI seed training dataset (SFT pairs, 8 domains) ----
    // Authored, validated examples. Grow it via Distill/teacher topics, then
    // TrainLab norms-tunes the Coder-3B on-device; wider scopes use the F32
    // lab model or external QLoRA exported back as GGUF.
    val SEED_PAIRS: List<Pair<String, String>> = listOf(
        "Design a URL shortener for 10M redirects/day. Give the architecture and the main trade-off." to
            "Stateless API behind a load balancer; Postgres for code->URL with a unique index on the short code; Redis cache for hot redirects (read-heavy, ~100:1); base62 codes from a counter or hash with collision retry. Redirect with 302 if analytics matter, 301 if cacheability matters — that is the main trade-off, plus cache invalidation on delete.",
        "When do you choose a monolith over microservices?" to
            "Default to a modular monolith until team size, independent scaling, or deploy cadence forces a split. Microservices buy independent deployment and scaling at the cost of network failure modes, distributed transactions and observability overhead. Split along seams that already hurt, not seams you imagine.",
        "Write a Kotlin function that debounces a Flow by 300ms and drops duplicates." to
            "fun <T> Flow<T>.debounced(): Flow<T> = this.debounce(300).distinctUntilChanged() — debounce is in kotlinx.coroutines.flow and needs @OptIn(FlowPreview::class). Collect it in a lifecycle-aware scope so cancellation stops the timer.",
        "Fix this bug: const x = null; console.log(x.length) throws TypeError." to
            "x is null, so reading .length throws. Guard at the boundary: console.log(x?.length ?? 0). Better, validate inputs where they enter the system so downstream code can trust non-null types.",
        "Why is Access-Control-Allow-Origin: * dangerous with credentials, and what is the fix?" to
            "Any website could make credentialed cross-origin requests and read authenticated responses. Fix: allowlist explicit trusted origins, never combine * with credentials, and log unexpected Origin headers as a detection signal.",
        "A login endpoint has no rate limiting. Give the purple-team loop." to
            "Finding: credential stuffing is unthrottled. Safe validation: burst test against your own staging. Detection: alert on failed-login velocity per IP/account. Remediation: token-bucket limit plus progressive delay and MFA. Regression test: the 11th rapid failure returns 429. Verify by re-running the burst test.",
        "Write a secure Dockerfile for a Node service." to
            "Multi-stage build: npm ci --omit=dev in the deps stage, copy node_modules into a slim runtime, NODE_ENV=production, run as the non-root node user, add a HEALTHCHECK against /health, and pin the base image tag. Never bake secrets into layers.",
        "What belongs in a rollback plan for a container deploy?" to
            "Last known-good image tag recorded at deploy time, the exact command to restore it, paired down-migration if schema changed, a 5-minute health and error-rate verification window, and an incident note. Rehearse it before you need it.",
        "Design a Postgres schema for multi-tenant invoices." to
            "tenants(id), invoices(id, tenant_id FK, number, status, total_cents, created_at) with UNIQUE(tenant_id, number), line_items(invoice_id FK, description, qty, unit_cents). Money as integer cents, tenant_id on every table with row-level security, index (tenant_id, created_at).",
        "REST vs GraphQL for a mobile app backed by one team?" to
            "REST by default: cacheable, simple tooling, predictable payloads. GraphQL earns its complexity when many clients need different shapes of a deep graph. One team, one app: REST with versioned resources and cursor pagination.",
        "A test passes locally but fails in CI intermittently. First three checks?" to
            "Shared state between tests (order dependence), time/timezone assumptions, and unmocked network or filesystem. Reproduce with the CI seed and parallel settings, then isolate: run the single test alone, then the suite shuffled.",
        "How do you prove a generated patch actually fixed a bug?" to
            "Reproduce first: a failing test or script that demonstrates the bug. Apply the patch, show the same test green, then run the surrounding suite for regressions. Keep the patch only on green evidence; revert otherwise. Generated code alone is not completion.",
        "Explain KV cache memory growth for a 3B model at 8K context on an 8 GB phone." to
            "Weights are fixed (~2 GB at Q4_K_M); KV cache grows linearly with context, roughly 0.3-0.5 GB at 8K for a 3B GQA model in fp16. Context, not weights, is what OOMs phones — cap ctx, quantize KV if supported, and keep at least 1 GB headroom for the OS and app.",
        "What does KleidiAI do in llama.cpp on Android?" to
            "KleidiAI provides Arm-optimized CPU microkernels for ggml; enabling GGML_CPU_KLEIDIAI at build time makes them available and llama.cpp selects kernels at runtime by detected CPU features. It accelerates quantized matmul on arm64; it does not force every op, and gains must be measured on the actual device.",
        "Threat-model a localhost API on a phone." to
            "Assets: model, project files, keys. Threats: other apps reaching 127.0.0.1, DNS rebinding from a browser, token leakage in logs. Controls: bind loopback only, bearer token in Keystore, no CORS wildcard, audit log, and treat 'localhost' as a network boundary, not a trust boundary.",
        "When is a queue between an API and a worker the right call?" to
            "When work is slow, bursty, or must survive process death: the queue decouples latency, absorbs backpressure, and gives retries with dead-letter handling. Cost: eventual consistency and another system to operate. If the work is fast and synchronous semantics matter, skip it."
    )
    fun trainingCorpus(): String = TrainLab.sftFormat(SEED_PAIRS)
    fun trainingGuidance(): String =
        "AEI training in PAW: (1) Norms-tune Qwen2.5-Coder-3B Q4_K_M on the AEI seed corpus " +
        "plus your distilled KB — works on the quantized primary itself. " +
        "(2) Wider SFT scopes need an F32 base (SmolLM2-360M F32 lab model). " +
        "(3) Full AEI specialization: QLoRA on external GPU (AEI repo training/), export GGUF, import here. " +
        "Always ABBA the result against the base; keep the base. $ATTRIBUTION."
}
