package com.ecogreen.paw.core

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 15-minute AEI auto-improve check. WorkManager periodic work is inexact
 * and constraint-gated by Android; this worker re-checks every user gate
 * itself and records the decision in the audit log either way. It trains
 * a candidate only — promotion/rollback are user actions in Forge, except
 * bounded auto-promotion the user pre-approved in config.
 */
class AeiAutoImproveWorker(ctx: Context, params: WorkerParameters) :
    CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val store = Store(applicationContext)
        val cfg = store.config
        val state = store.aeiAutoState
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        if (state.optString("cycleDay") != today) {
            state.put("cycleDay", today); state.put("cyclesToday", 0)
        }
        fun audit(event: String, detail: String) {
            store.appendAeiAudit(AeiAutoImprove.auditLine(System.currentTimeMillis(), event, detail))
            PawLog.add("AEI auto: $event — $detail")
        }
        val installed = runCatching { store.installedModels() }.getOrDefault(emptyList())
        val base = installed.firstOrNull { it.file.absolutePath == store.activeModelPath }
            ?: installed.firstOrNull { it.file.name.contains("coder-3b", ignoreCase = true) }
        val hw = runCatching { Hardware.probe(applicationContext) }.getOrNull()
        val decision = AeiAutoImprove.evaluate(AeiAutoImprove.GateInput(
            userArmed = cfg.aeiAutoEnabled,
            requireCharging = cfg.aeiAutoRequireCharging,
            charging = hw?.charging ?: false,
            batteryPct = hw?.batteryPct ?: -1,
            minBatteryPct = cfg.aeiAutoMinBattery,
            thermal = hw?.thermal ?: "unknown",
            lowMemory = hw?.lowMemory ?: true,
            availRamBytes = hw?.availRam ?: 0,
            storageFreeBytes = hw?.storageFree ?: 0,
            modelPresent = base != null,
            modelLoadedInApp = NativeBridge.available &&
                runCatching { NativeBridge.nativeIsLoaded() }.getOrDefault(false),
            candidatePending = state.optString("pendingCandidate").isNotBlank(),
            cyclesToday = state.optInt("cyclesToday", 0)
        ))
        if (!decision.run || base == null) {
            state.put("lastReport", decision.line()); store.aeiAutoState = state
            audit("check", decision.line())
            return@withContext Result.success()
        }
        // Corpus: AEI seed + KB, rotating slice, held-out block excluded.
        if (Knowledge.chunkCount == 0) runCatching { Knowledge.restore(store.docsDir) }
        val corpus = Aei.trainingCorpus() + "\n" + Knowledge.allText().take(200_000)
        val cycle = state.optInt("cycleIndex", 0) + 1
        // Autonomous curriculum: weakest domain, generated environment, focused slice.
        val mastery = AeiCurriculum.mastery(state)
        val plan = AeiCurriculum.planCycle(cycle, mastery)
        val envProblems = AeiCurriculum.validateEnvironment(plan.env)
        if (envProblems.isEmpty()) {
            runCatching { AeiCurriculum.writeEnvironment(store.root, plan.env) }
            audit("environment", "generated ${plan.env.name} (${plan.domain.name}, ${plan.difficulty}) into Forge")
        } else audit("environment", "generated environment failed validation: $envProblems")
        state.put("lastDomain", plan.domain.id)
        val slice = plan.focusedCorpus + "\n" + AeiAutoImprove.corpusSlice(corpus, cycle)
        if (slice.length < 2_000) {
            state.put("lastReport", "skipped: corpus slice too small (${slice.length} chars)")
            store.aeiAutoState = state; audit("check", state.optString("lastReport"))
            return@withContext Result.success()
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
            .format(java.util.Date())
        val out = File(store.modelsDir, AeiAutoImprove.candidateName(base.name, cycle, stamp))
        audit("train-start", "cycle $cycle domain=${plan.domain.id} (${plan.difficulty}) on ${base.file.name}, slice ${slice.length} chars, norms-only")
        val result = runCatching {
            NativeBridge.nativeTrain(base.file.absolutePath, slice, out.absolutePath,
                256, 1, AeiAutoImprove.LEARNING_RATE, 0, cfg.threads, 0)
        }.getOrElse { JSONObject().put("ok", false).put("error", it.message).toString() }
        val o = runCatching { JSONObject(result) }.getOrNull()
        state.put("cycleIndex", cycle)
        state.put("cyclesToday", state.optInt("cyclesToday", 0) + 1)
        if (o?.optBoolean("ok") != true) {
            out.delete()
            state.put("lastReport", "cycle $cycle failed: ${o?.optString("error") ?: result}")
            store.aeiAutoState = state; audit("train-failed", state.optString("lastReport"))
            return@withContext Result.success()
        }
        val epochs = o.optJSONArray("epochs")
        val valLoss = if (epochs != null && epochs.length() > 0)
            epochs.optJSONObject(epochs.length() - 1)?.optDouble("valLoss") else null
        val baseline = if (state.has("baselineValLoss")) state.optDouble("baselineValLoss") else null
        // Rigorous-criteria bypass: candidate must demonstrate applied
        // knowledge by answering domain tasks, scored against rubrics.
        var rigorous: AeiAutoImprove.RigorousDecision? = null
        if (cfg.aeiAutoRigorousBypass) {
            val appliedScores = runCatching {
                val scores = mutableListOf<Double>()
                val loadErr = NativeBridge.nativeLoad(out.absolutePath, 2048, cfg.threads, 512)
                if (loadErr.isEmpty()) {
                    try {
                        val cross = AeiCurriculum.DOMAINS.first { it.id != plan.domain.id }
                        val tasks = listOf(plan.domain to plan.domain.task,
                            plan.domain to plan.domain.seedQ, cross to cross.task)
                        for ((taskDomain, task) in tasks) {
                            val prompt = "<|im_start|>system\nYou are AEI, a senior software " +
                                "engineering intelligence. Answer with working detail.<|im_end|>\n" +
                                "<|im_start|>user\n$task<|im_end|>\n<|im_start|>assistant\n"
                            val sb = StringBuilder()
                            NativeBridge.nativeGenerate(prompt, 192, 0f, 0.9f, 40, 42L, "",
                                TokenSink { piece -> sb.append(piece) })
                            scores += AeiCurriculum.scoreResponse(taskDomain, sb.toString())
                        }
                    } finally { runCatching { NativeBridge.nativeUnload() } }
                }
                scores
            }.getOrDefault(emptyList())
            rigorous = AeiAutoImprove.evaluateRigorousBypass(AeiAutoImprove.RigorousEvidence(
                improvementType = "norms-curriculum-candidate",
                baselineValLoss = baseline, candidateValLoss = valLoss,
                appliedScores = appliedScores,
                corpusCriticalFindings = Aei.scanText(slice).count { it.severity == "critical" },
                candidateIsGguf = Store.isGguf(out),
                candidateSizeRatio = if (base.file.length() > 0)
                    out.length().toDouble() / base.file.length() else 0.0,
                completedCycles = cycle - 1,
                rollbackAvailable = base.file.exists(),
                environmentValid = envProblems.isEmpty()))
            audit("rigorous-bypass", rigorous.line())
        }
        val (verdict, why) = if (rigorous?.bypass == true)
            AeiAutoImprove.Verdict.PROMOTE to rigorous.line()
        else AeiAutoImprove.promotionVerdict(
            baseline, valLoss, cfg.aeiAutoPreApprovedPromote)
        when (verdict) {
            AeiAutoImprove.Verdict.REJECT -> {
                out.delete()
                state.put("lastReport", "cycle $cycle candidate rejected and deleted: $why")
            }
            AeiAutoImprove.Verdict.PROMOTE -> {
                state.put("previousModelPath", base.file.absolutePath)
                store.activeModelPath = out.absolutePath
                if (valLoss != null) state.put("baselineValLoss", valLoss)
                state.put("lastReport", "cycle $cycle promoted ${out.name}: $why. Rollback in Forge.")
            }
            AeiAutoImprove.Verdict.HOLD_FOR_APPROVAL -> {
                state.put("pendingCandidate", out.absolutePath)
                state.put("pendingValLoss", valLoss ?: JSONObject.NULL)
                state.put("pendingBase", base.file.absolutePath)
                state.put("lastReport", "cycle $cycle candidate ${out.name} awaiting your approval: $why")
            }
        }
        val outcome = when (verdict) {
            AeiAutoImprove.Verdict.PROMOTE -> 1.0
            AeiAutoImprove.Verdict.HOLD_FOR_APPROVAL -> 0.6
            AeiAutoImprove.Verdict.REJECT -> 0.2
        }
        AeiCurriculum.updateMastery(mastery, plan.domain.id, outcome)
        AeiCurriculum.saveMastery(state, mastery)
        state.put("lastReport", state.optString("lastReport") +
            " Domain ${plan.domain.name} mastery now ${"%.0f".format((mastery[plan.domain.id] ?: 0.0) * 100)}%.")
        store.aeiAutoState = state
        audit("cycle-$cycle", state.optString("lastReport"))
        Result.success()
    }
}

object AeiAutoScheduler {
    private const val UNIQUE = "aei-auto-improve"
    fun schedule(context: Context, requireCharging: Boolean) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .setRequiresCharging(requireCharging)
            .build()
        val request = PeriodicWorkRequestBuilder<AeiAutoImproveWorker>(
            AeiAutoImprove.INTERVAL_MINUTES, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
    fun cancel(context: Context) =
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE)
    /** One immediate gated check (same gates; still may skip). */
    fun runOnce(context: Context) {
        WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<AeiAutoImproveWorker>().build())
    }
}
