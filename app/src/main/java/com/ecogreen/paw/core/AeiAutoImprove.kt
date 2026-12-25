package com.ecogreen.paw.core

import org.json.JSONObject

/**
 * AEI autonomous edge improvement (PAW v1.14.0 candidate).
 *
 * A WorkManager check every 15 minutes (Android's minimum periodic
 * interval; timing is inexact and constraint-gated by the OS). A check is
 * NOT a training run: a cycle only trains when every user-approved gate
 * passes, produces a *candidate* GGUF beside the current model, and never
 * overwrites it. Promotion requires Stephen's approval unless he has
 * pre-approved bounded auto-promotion AND the candidate beats the current
 * model on held-out validation loss by the configured margin.
 *
 * Honest limits: norms-only tuning on the quantized Coder-3B, one small
 * rotating corpus slice per cycle, a full-size candidate file (~2.1 GB)
 * per pending candidate. This is incremental adaptation with an audit
 * trail, not continuous pretraining and not self-modifying code.
 */
object AeiAutoImprove {
    const val INTERVAL_MINUTES = 15L          // WorkManager floor
    const val MAX_CYCLES_PER_DAY = 8          // checks are cheap; training is capped
    const val SLICE_CHARS = 12_000            // rotating corpus slice per cycle
    const val MIN_STORAGE_FREE = 6_000_000_000L // candidate + rollback headroom
    const val LEARNING_RATE = 5e-4f           // gentler than manual norms (1e-3)
    const val PROMOTION_MARGIN = 0.02         // valLoss must improve by >=2%

    data class GateInput(
        val userArmed: Boolean, val requireCharging: Boolean,
        val charging: Boolean, val batteryPct: Int, val minBatteryPct: Int,
        val thermal: String, val lowMemory: Boolean, val availRamBytes: Long,
        val storageFreeBytes: Long, val modelPresent: Boolean,
        val modelLoadedInApp: Boolean, val candidatePending: Boolean,
        val cyclesToday: Int, val maxCyclesPerDay: Int = MAX_CYCLES_PER_DAY
    )
    data class Decision(val run: Boolean, val reasons: List<String>) {
        fun line() = if (run) "gates PASS" else "skipped: " + reasons.joinToString("; ")
    }

    /** Every gate must pass. Reasons are shown to the user, never silent. */
    fun evaluate(g: GateInput): Decision {
        val r = mutableListOf<String>()
        if (!g.userArmed) r += "auto-improve not armed by user"
        if (!g.modelPresent) r += "AEI primary model not installed"
        if (g.candidatePending) r += "a candidate is already awaiting approval"
        if (g.cyclesToday >= g.maxCyclesPerDay)
            r += "daily training cap reached (${g.cyclesToday}/${g.maxCyclesPerDay})"
        if (g.requireCharging && !g.charging) r += "not charging (user gate)"
        if (g.batteryPct in 0 until g.minBatteryPct)
            r += "battery ${g.batteryPct}% below user floor ${g.minBatteryPct}%"
        if (g.thermal.startsWith("HOT") || g.thermal.startsWith("CRITICAL") ||
            g.thermal.startsWith("EMERGENCY") || g.thermal.startsWith("SHUTDOWN"))
            r += "thermal ${g.thermal}"
        if (g.lowMemory || g.availRamBytes < 1_500_000_000L)
            r += "low free RAM (${fmtBytes(g.availRamBytes)})"
        if (g.storageFreeBytes < MIN_STORAGE_FREE)
            r += "storage free ${fmtBytes(g.storageFreeBytes)} below ${fmtBytes(MIN_STORAGE_FREE)} candidate headroom"
        if (g.modelLoadedInApp) r += "model loaded in app (never interrupt active use)"
        return Decision(r.isEmpty(), r)
    }

    /** Deterministic rotating slice: cycle N trains on block N, wrapping.
     *  The last block is held out as validation and never trained on. */
    fun corpusSlice(corpus: String, cycleIndex: Int, sliceChars: Int = SLICE_CHARS): String {
        if (corpus.length <= sliceChars) return corpus
        val blocks = corpus.chunked(sliceChars)
        val trainable = if (blocks.size > 1) blocks.dropLast(1) else blocks
        return trainable[((cycleIndex % trainable.size) + trainable.size) % trainable.size]
    }
    fun heldOut(corpus: String, sliceChars: Int = SLICE_CHARS): String =
        if (corpus.length <= sliceChars) "" else corpus.chunked(sliceChars).last()

    enum class Verdict { PROMOTE, HOLD_FOR_APPROVAL, REJECT }
    /**
     * Promotion is user-gated. Auto-promotion happens only when the user
     * pre-approved that policy AND held-out valLoss improved by the margin.
     * Any regression, or no baseline to beat, holds for explicit approval.
     */
    fun promotionVerdict(baselineValLoss: Double?, candidateValLoss: Double?,
                         userPreApprovedAutoPromote: Boolean): Pair<Verdict, String> {
        if (candidateValLoss == null || candidateValLoss.isNaN())
            return Verdict.REJECT to "no validation loss reported; candidate not trustworthy"
        if (baselineValLoss == null)
            return Verdict.HOLD_FOR_APPROVAL to
                "first candidate (valLoss ${"%.3f".format(candidateValLoss)}); no baseline yet, approval required"
        val improvement = (baselineValLoss - candidateValLoss) / baselineValLoss
        return when {
            improvement < 0 -> Verdict.REJECT to
                "valLoss regressed ${"%.1f".format(-improvement * 100)}% vs current model"
            improvement < PROMOTION_MARGIN -> Verdict.HOLD_FOR_APPROVAL to
                "valLoss improved only ${"%.1f".format(improvement * 100)}% (< ${PROMOTION_MARGIN * 100}% margin)"
            userPreApprovedAutoPromote -> Verdict.PROMOTE to
                "valLoss improved ${"%.1f".format(improvement * 100)}% and bounded auto-promotion was pre-approved"
            else -> Verdict.HOLD_FOR_APPROVAL to
                "valLoss improved ${"%.1f".format(improvement * 100)}%; awaiting user approval to promote"
        }
    }

    fun candidateName(baseName: String, cycleIndex: Int, stamp: String) =
        "$baseName-aei-auto-c$cycleIndex-$stamp.gguf"

    /** One audit line per check/cycle; appended to aei-auto-audit.log. */
    fun auditLine(tsMs: Long, event: String, detail: String): String =
        JSONObject().put("ts", tsMs).put("event", event).put("detail", detail).toString()

    fun guidance(): String =
        "Checks every 15 min (Android minimum, inexact). Training runs only when " +
        "your gates pass: armed by you, charging, battery/thermal/RAM/storage OK, " +
        "model not in use, no candidate already waiting, max $MAX_CYCLES_PER_DAY " +
        "training cycles/day. Each cycle norms-tunes one rotating corpus slice " +
        "into a candidate file; the current model is never overwritten. " +
        "Promotion needs your approval unless you pre-approve bounded " +
        "auto-promotion (held-out valLoss must improve >=2%). Rollback always available."
}
