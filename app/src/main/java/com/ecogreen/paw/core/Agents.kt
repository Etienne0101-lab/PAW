package com.ecogreen.paw.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object Tools {
    val catalog = listOf(
        "calculator" to "Calculator — safe arithmetic evaluator",
        "knowledge_search" to "Knowledge search — local RAG over imported documents",
        "diagnostics" to "Diagnostics — measured hardware report",
        "benchmark" to "Benchmark — run measured inference benchmark",
        "model_info" to "Model info — installed models + memory verdicts",
        "http_get" to "HTTP GET — fetch a public URL (requires confirmation, disabled offline)"
    )

    suspend fun run(name: String, arg: String, ctx: PawRuntime): String = when (name) {
        "calculator" -> Calculator.eval(arg).fold(
            { "calculator($arg) = $it" }, { "calculator error: ${it.message}" })
        "knowledge_search" -> {
            val hits = Knowledge.search(arg, 4)
            if (hits.isEmpty()) "knowledge_search: no local hits for \"$arg\""
            else hits.joinToString("\n") { "[${it.chunk.doc} #${it.chunk.index} · ${"%.2f".format(it.score)}] ${it.chunk.text.take(400)}" }
        }
        "diagnostics" -> Hardware.probe(ctx.appContext).summary()
        "model_info" -> {
            val hw = Hardware.probe(ctx.appContext)
            val models = ctx.store.installedModels()
            if (models.isEmpty()) "No models installed."
            else models.joinToString("\n") {
                "${it.name} · ${fmtBytes(it.bytes)} · est. peak ${fmtBytes(Catalog.estimatePeakBytes(it.bytes, ctx.config.ctx))} · " +
                    Catalog.verdict(it.bytes, ctx.config.ctx, hw.availRam)
            }
        }
        "benchmark" -> ctx.runBenchmark().let {
            "benchmark: ${"%.1f".format(it.tokensPerSec)} tok/s, TTFT ${"%.0f".format(it.ttftMs)} ms, " +
                "${it.generated} tokens, ${it.threads} threads, ctx ${it.ctx}, thermal ${it.thermal}"
        }
        "http_get" -> httpGet(arg, ctx)
        else -> "Unknown tool: $name"
    }

    private suspend fun httpGet(url: String, ctx: PawRuntime): String = withContext(Dispatchers.IO) {
        if (ctx.config.offlineMode) return@withContext "http_get blocked: offline mode is on."
        if (!url.startsWith("https://")) return@withContext "http_get blocked: HTTPS only."
        runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000; readTimeout = 20_000
                setRequestProperty("User-Agent", "PAW/1.0 (Android; on-device AI)")
            }
            check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode}" }
            val text = conn.inputStream.bufferedReader().readText()
            text.replace(Regex("<script[\\s\\S]*?</script>"), " ")
                .replace(Regex("<style[\\s\\S]*?</style>"), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ").trim().take(6000)
        }.getOrElse { "http_get error: ${it.message}" }
    }
}

/** Shared runtime handed to tools/orchestrator; implemented by the ViewModel. */
interface PawRuntime {
    val appContext: Context
    val store: Store
    val config: GenConfig
    suspend fun runBenchmark(): BenchResult
    suspend fun generate(messages: List<ChatMessage>, cfg: GenConfig,
                         grammar: String = "", onPiece: (String) -> Unit): Pair<String, GenStats>
}

data class AgentStep(val agent: String, val task: String, var output: String = "", var stats: String = "")

/** Multi-agent orchestration with sequential scheduling: one resident model,
 *  subtasks run one at a time, each with its agent's system prompt + tools.
 *  Tool calls use an explicit [TOOL:name arg] protocol the model is instructed
 *  to emit; PAW executes only tools the agent is permitted, max 3 per subtask,
 *  and http_get additionally requires the user's standing confirmation toggle. */
object Orchestrator {
    suspend fun run(objective: String, agents: List<Agent>, lead: Agent, rt: PawRuntime,
                    httpConfirmed: Boolean, onStep: (AgentStep) -> Unit): String {
        val cfg = rt.config
        // 1) Plan: ask the lead model for subtasks; fall back to deterministic split.
        val roster = agents.joinToString(", ") { it.name }
        val planPrompt = listOf(
            ChatMessage("system", "You are a planner. Break the objective into at most 4 concrete subtasks. " +
                "Reply with one subtask per line as: AgentName :: task. Available agents: $roster. No preamble."),
            ChatMessage("user", objective)
        )
        val (planText, _) = rt.generate(planPrompt, cfg.copy(maxTokens = 320)) {}
        var subtasks = planText.lines().mapNotNull { line ->
            val parts = line.trim().trimStart('-', '*', ' ').split("::", limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank()) parts[0].trim() to parts[1].trim() else null
        }.take(4)
        if (subtasks.isEmpty()) {
            subtasks = listOf(lead.name to objective)
            PawLog.add("Orchestrator: planner output unparseable, single-task fallback")
        }
        PawLog.add("Orchestrator: ${subtasks.size} subtask(s) for \"${objective.take(60)}\"")

        // 2) Execute sequentially (memory-safe), with tool loop.
        val results = mutableListOf<AgentStep>()
        for ((agentName, task) in subtasks) {
            val agent = agents.firstOrNull { it.name.equals(agentName, true) } ?: lead
            val step = AgentStep(agent.name, task); onStep(step)
            val context = withContext(Dispatchers.IO) { buildString {
                if (agent.useRag) append(McaX.augmentedContextBlock(task))
                if (results.isNotEmpty()) {
                    appendLine("Prior subtask results:")
                    results.forEach { appendLine("- [${it.agent}] ${it.task}: ${it.output.take(600)}") }
                }
            } }
            val toolHint = if (agent.tools.isEmpty()) "" else
                "\nTools available: ${agent.tools.joinToString(", ")}. To use one, reply with exactly [TOOL:name argument] and nothing else."
            var messages = listOf(
                ChatMessage("system", agent.systemPrompt + toolHint +
                    if (context.isNotBlank()) "\n\n$context" else ""),
                ChatMessage("user", "Objective: $objective\nYour subtask: $task")
            )
            var output = ""; var statsLine = ""
            repeat(4) { round ->
                var (text, stats) = rt.generate(messages, cfg) {}
                // Grammar repair: unregistered tool name on-device -> retry
                // with GBNF so only permitted tool names are samplable.
                val firstMatch = Regex("\\[TOOL:(\\w+)\\s+([^\\]]+)\\]").find(text.trim())
                if (firstMatch != null && firstMatch.groupValues[1] !in agent.tools &&
                    agent.tools.isNotEmpty() && round < 3) {
                    PawLog.add("Agent ${agent.name}: unregistered tool " +
                        "${firstMatch.groupValues[1]}; grammar-constrained retry")
                    val retry = rt.generate(messages + ChatMessage("user",
                        "Reply with exactly one tool call using a permitted tool."),
                        cfg, Grammar.toolCall(agent.tools.toList())) {}
                    if (retry.second.ok && retry.first.isNotBlank()) { text = retry.first; stats = retry.second }
                }
                statsLine = stats.line()
                val toolMatch = Regex("\\[TOOL:(\\w+)\\s+([^\\]]+)\\]").find(text.trim())
                if (toolMatch != null && round < 3) {
                    val (tool, arg) = toolMatch.destructured
                    val result = when {
                        tool !in agent.tools -> "Tool $tool not permitted for ${agent.name}."
                        tool == "http_get" && !httpConfirmed -> "http_get requires user confirmation (toggle in Agent Studio)."
                        else -> Tools.run(tool, arg.trim(), rt)
                    }
                    PawLog.add("Agent ${agent.name} tool $tool → ${result.take(80)}")
                    messages = messages + ChatMessage("assistant", text) +
                        ChatMessage("user", "Tool result:\n$result\nNow complete the subtask.")
                } else { output = text.trim(); return@repeat }
            }
            step.output = output.ifBlank { "(no output)" }; step.stats = statsLine
            agent.runs++; results += step; onStep(step)
        }

        // 3) Synthesise with the lead agent.
        val synth = listOf(
            ChatMessage("system", lead.systemPrompt + "\nSynthesise the subtask results into one final answer. " +
                "Flag gaps or contradictions explicitly; do not invent facts beyond the results."),
            ChatMessage("user", "Objective: $objective\n\n" + results.joinToString("\n\n") {
                "[${it.agent}] ${it.task}\n${it.output}" })
        )
        val (finalText, finalStats) = rt.generate(synth, cfg) {}
        val step = AgentStep(lead.name + " (synthesis)", objective, finalText.trim(), finalStats.line())
        onStep(step)
        return finalText.trim()
    }
}
