package com.ecogreen.paw

import com.ecogreen.paw.core.Calculator
import com.ecogreen.paw.core.Catalog
import com.ecogreen.paw.core.Knowledge
import com.ecogreen.paw.core.OpenRouter
import com.ecogreen.paw.core.RemoteModel
import com.ecogreen.paw.core.GenConfig
import com.ecogreen.paw.core.Sovereign
import com.ecogreen.paw.core.ChangeKind
import com.ecogreen.paw.core.ChangeSets
import com.ecogreen.paw.core.Forge
import com.ecogreen.paw.core.Distill
import com.ecogreen.paw.core.SkillBuilder
import com.ecogreen.paw.core.OpenUiParser
import com.ecogreen.paw.core.A2UiAdapter
import com.ecogreen.paw.core.Workspace
import com.ecogreen.paw.core.Grammar
import com.ecogreen.paw.core.Mesh
import com.ecogreen.paw.core.SelfConsistency
import com.ecogreen.paw.core.TrainLab
import com.ecogreen.paw.core.Aei
import com.ecogreen.paw.core.AeiAutoImprove
import com.ecogreen.paw.core.AeiCurriculum
import com.ecogreen.paw.core.Agent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test fun calculatorPrecedence() {
        assertEquals(14.0, Calculator.eval("2+3*4").getOrThrow(), 1e-9)
        assertEquals(20.0, Calculator.eval("(2+3)*4").getOrThrow(), 1e-9)
        assertEquals(8.0, Calculator.eval("2^3").getOrThrow(), 1e-9)
        assertEquals(3.0, Calculator.eval("sqrt(9)").getOrThrow(), 1e-9)
        assertTrue(Calculator.eval("2+; rm -rf").isFailure)
        assertTrue(Calculator.eval("__import__('os')").isFailure)
    }

    @Test fun memoryEstimateGrowsWithContext() {
        val small = Catalog.estimatePeakBytes(1_000_000_000, 2048)
        val large = Catalog.estimatePeakBytes(1_000_000_000, 8192)
        assertTrue(large > small)
        assertTrue(small > 1_000_000_000)
    }

    @Test fun ragRetrievalFindsRelevantChunk() {
        Knowledge.clear()
        Knowledge.ingest("hemp.md", "Hempcrete is made from hemp hurd and lime binder. It insulates walls.")
        Knowledge.ingest("solar.md", "Photovoltaic leaves convert sunlight to electricity with MPPT controllers.")
        val hits = Knowledge.search("lime binder hemp walls", 2)
        assertTrue(hits.isNotEmpty())
        assertEquals("hemp.md", hits.first().chunk.doc)
        Knowledge.clear()
    }

    @Test fun chunkingOverlaps() {
        val chunks = Knowledge.chunkText("word ".repeat(600), size = 900, overlap = 150)
        assertTrue(chunks.size >= 3)
    }

    @Test fun openRouterCatalogAndQuotaParse() {
        val models = OpenRouter.parseCatalog(
            """{"data":[{"id":"a/b:free","name":"B","context_length":131072,"pricing":{"prompt":"0","completion":"0"}},
                        {"id":"c/d","name":"D","context_length":200000,"pricing":{"prompt":"0.000003","completion":"0.000015"}}]}""")
        assertEquals(2, models.size)
        assertTrue(models[0].isFree)
        assertTrue(!models[1].isFree)
        assertEquals(3.0, models[1].promptPricePerM, 0.001)
        val q = OpenRouter.parseKeyInfo(
            """{"data":{"is_free_tier":true,"free_model_daily_requests":{"limit":50,"used":12}}}""")
        assertEquals(38, q?.dailyRemaining)
        assertEquals(true, q?.isFreeTier)
    }

    @Test fun gatewayFallbackDiscipline() {
        val catalog = listOf(
            RemoteModel("x/one:free", "One", 32768, 0.0, 0.0),
            RemoteModel("y/two:free", "Two", 32768, 0.0, 0.0),
            RemoteModel("z/paid", "Paid", 200000, 3.0, 15.0))
        // auto falls across the free pool only
        val auto = OpenRouter.candidates("auto", catalog, autoFree = true)
        assertTrue(auto.isNotEmpty() && auto.all { it.endsWith(":free") })
        // a named paid model is never silently swapped
        assertEquals(listOf("z/paid"), OpenRouter.candidates("z/paid", catalog, autoFree = true))
        // :free with fallback off stays single
        assertEquals(listOf("x/one:free"), OpenRouter.candidates("x/one:free", catalog, autoFree = false))
    }

    @Test fun sovereignRouterExcludesOpenRouterByDefault() {
        Sovereign.clearCooldowns()
        val cfg = GenConfig()
        assertTrue("openrouter" !in cfg.providerEnabled)
        val keys = mapOf("nvidia" to "k1", "gemini" to "k2", "openrouter" to "k3", "groq" to "k4")
        val legs = Sovereign.legs(cfg, { keys[it] ?: "" }, emptyMap())
        assertEquals(listOf("nvidia", "gemini", "groq"), legs.map { it.preset.id })
    }

    @Test fun sovereignRouterSkipsSpentAndKeylessLegs() {
        Sovereign.clearCooldowns()
        val cfg = GenConfig()
        val keys = mapOf("gemini" to "k2", "groq" to "k4")
        // Groq allowance spent today; NVIDIA keyless -> only Gemini remains.
        val legs = Sovereign.legs(cfg, { keys[it] ?: "" }, mapOf("groq" to 100))
        assertEquals(listOf("gemini"), legs.map { it.preset.id })
        // Companion is key-optional and first when URL is set.
        cfg.companionUrl = "http://192.168.1.20:8080/v1"
        val withCompanion = Sovereign.legs(cfg, { keys[it] ?: "" }, mapOf("groq" to 100))
        assertEquals("companion", withCompanion.first().preset.id)
        assertTrue(Sovereign.headroomNote(withCompanion, emptyMap()).contains("uncapped"))
    }

    @Test fun changeSetParseAndApply() {
        val reply = """
            Here is the fix.
            <<<PATCH src/Main.kt>>>
            <<<OLD>>>
            val x = 1
            <<<NEW>>>
            val x = 2
            <<<END>>>
            <<<FILE src/New.kt>>>
            fun hello() = "hi"
            <<<END>>>
            <<<DELETE src/Old.kt>>>
        """.trimIndent()
        val changes = ChangeSets.parse(reply)
        assertEquals(3, changes.size)
        assertEquals(ChangeKind.PATCH, changes[0].kind)
        assertEquals("src/Main.kt", changes[0].path)
        val dir = java.nio.file.Files.createTempDirectory("forge-test").toFile()
        Forge.writeText(dir, "src/Main.kt", "val x = 1\n")
        Forge.writeText(dir, "src/Old.kt", "old\n")
        changes.forEach { assertTrue(ChangeSets.apply(dir, it).isSuccess) }
        assertEquals("val x = 2\n", Forge.readText(dir, "src/Main.kt"))
        assertTrue(Forge.readText(dir, "src/New.kt").contains("hello"))
        assertEquals("", Forge.readText(dir, "src/Old.kt"))
        // Traversal is refused.
        assertTrue(!Forge.writeText(dir, "../escape.txt", "x"))
        dir.deleteRecursively()
    }

    @Test fun distillParseGateAndWhitelist() {
        val reply = """
            <<<KB Hempcrete curing>>>
            ${"Lime binder carbonates over weeks; keep walls damp and ventilated. ".repeat(4)}
            <<<END>>>
        """.trimIndent()
        val items = Distill.parseKb(reply, "Teacher")
        assertEquals(1, items.size)
        assertEquals("Hempcrete curing", items[0].title)
        assertTrue(items[0].docName().startsWith("teacher/hempcrete-curing-"))
        assertTrue(Distill.rejection("short", emptySet()) != null)
        assertTrue(Distill.rejection(items[0].body, setOf(Distill.hash(items[0].body))) != null)
        assertEquals(null, Distill.rejection(items[0].body, emptySet()))
        val proposals = Distill.parseProposals("""
            <<<PROPOSAL More threads>>>
            Benchmarks show headroom.
            SET threads=6
            SET ctx=99999
            SET shell=1
            <<<END>>>
        """.trimIndent())
        assertEquals(1, proposals.size)
        assertEquals(mapOf("threads" to "6"), proposals[0].settings)
        val cfg = GenConfig()
        assertEquals(listOf("threads"), Distill.applySettings(cfg, proposals[0].settings))
        assertEquals(6, cfg.threads)
    }

    @Test fun skillCurriculumQuizAndScoreParse() {
        val (title, modules) = SkillBuilder.parseCurriculum("""
            <<<SKILL Rust for Embedded>>>
            <<<MODULE Ownership | Explain move/borrow/lifetimes>>>
            <<<MODULE no_std | Build without the standard library>>>
        """.trimIndent())
        assertEquals("Rust for Embedded", title)
        assertEquals(2, modules.size)
        assertEquals("Ownership", modules[0].title)
        val quiz = SkillBuilder.parseQuiz("<<<Q What is a borrow?>>>\n<<<A A reference with a lifetime>>>")
        assertEquals(1, quiz.size)
        assertEquals(0.8, SkillBuilder.parseScore("SCORE 0.8 missing lifetimes"), 0.001)
        assertEquals(0.0, SkillBuilder.parseScore("no score here"), 0.001)
    }

    @Test fun knowledgeCorpusFilterByDocs() {
        Knowledge.clear()
        Knowledge.ingest("teacher/rust-20261222.md", "ownership borrow lifetimes ".repeat(20))
        Knowledge.ingest("teacher/other-20261222.md", "unrelated content here ".repeat(20))
        val skillOnly = Knowledge.textForDocs(listOf("teacher/rust-20261222.md"))
        assertTrue(skillOnly.contains("ownership"))
        assertTrue(!skillOnly.contains("unrelated"))
        Knowledge.clear()
    }

    @Test fun openUiParseValidateAndStreamingPrefix() {
        val src = """
            root = Stack([h, chart, btn])
            h = Heading("Curing")
            chart = BarChart("Strength", ["7", "28"], [2.1, 5.0])
            btn = Button("Teach", "teach_skill:Master curing")
        """.trimIndent()
        val program = OpenUiParser.parse(src)
        assertTrue(program.root != null)
        assertTrue(program.errors.isEmpty())
        // Streaming prefix: incomplete last line ignored, root still renders
        val partial = OpenUiParser.parse("root = Stack([h])\nh = Heading(\"Hi")
        assertTrue(partial.root != null)
        // Allowlist: unregistered component flagged
        val bad = OpenUiParser.parse("root = Evil([x])\nx = Heading(\"x\")")
        assertTrue(bad.errors.any { it.contains("Unregistered") })
        // A2UI export shape
        val a2ui = A2UiAdapter.export(Workspace(title = "T", source = src))
        assertTrue(a2ui.contains("createSurface"))
        assertTrue(a2ui.contains("\"root\""))
    }

    @Test fun grammarAndMeshAndConsistency() {
        val g = Grammar.openUi()
        assertTrue(g.contains("root ::="))
        assertTrue(g.contains("\"BarChart\""))
        assertTrue(Grammar.json().contains("object"))
        assertTrue(Grammar.toolCall(listOf("calculator")).contains("calculator"))
        val bundle = Mesh.exportBundle("test", emptyList(),
            listOf(Workspace(title = "W", source = "root = Stack([h])\nh = Heading(\"x\")")))
        assertTrue(bundle.contains("paw-mesh-bundle"))
        val ws = mutableListOf<Workspace>()
        val stats = Mesh.importBundle(bundle, mutableListOf(), ws)
        assertTrue(stats.workspacesAdded == 1)
        val (pick, agreement) = SelfConsistency.pickMajority(
            listOf("moisture is 12 percent", "moisture about 12 percent", "unrelated answer"))
        assertTrue(pick.contains("moisture"))
        assertTrue(agreement > 0.0)
    }

    @Test fun grammarRootFirstAndMeshTamperRejected() {
        assertTrue(Grammar.openUi().contains("root ::= \"root = \" call"))
        val bundle = Mesh.exportBundle("test", emptyList(),
            listOf(Workspace(title = "W", source = "root = Stack([h])")))
        val tampered = bundle.replace("\"W\"", "\"X\"")
        var rejected = false
        try { Mesh.importBundle(tampered, mutableListOf(), mutableListOf()) }
        catch (e: IllegalArgumentException) { rejected = true }
        assertTrue(rejected)
        // Untampered bundle imports cleanly (canonical hash verifies)
        val stats = Mesh.importBundle(bundle, mutableListOf(), mutableListOf())
        assertTrue(stats.workspacesAdded == 1)
    }

    @Test fun trainLabDatasetAndQa() {
        val (text, ds) = TrainLab.prepare(
            "hemp hurd is building grade\nhemp hurd is building grade\nlime binder cures slowly")
        assertTrue(ds.duplicatesRemoved == 1)
        assertTrue(text.contains("lime binder"))
        val pairs = TrainLab.parseQa("Q: What is hurd?\nA: The woody core of hemp stalk, used in hempcrete.")
        assertTrue(pairs.size == 1)
        assertTrue(TrainLab.sftFormat(pairs).contains("<|im_start|>assistant"))
    }

    @Test fun aeiSpecialistsAndCatalog() {
        assertEquals(11, Aei.agents().size)
        assertTrue(Aei.agents().all { it.id.startsWith("aei-") })
        assertTrue(Agent.presets().any { it.id == "aei-purple-team" })
        val primary = Catalog.models.first { it.id == Aei.PRIMARY_MODEL_ID }
        assertTrue(primary.license.contains("non-commercial"))
        assertTrue(primary.url.contains("Qwen2.5-Coder-3B"))
        assertTrue(Catalog.models.any { it.id == Aei.FAST_MODEL_ID })
        // No catalog entry may claim Apache-2.0 for a Qwen 3B checkpoint.
        assertTrue(Catalog.models.filter { it.name.contains("Qwen") && it.params == "3B" }
            .none { it.license == "Apache-2.0" })
    }

    @Test fun aeiPurpleScanAndDataset() {
        val bad = "const apiKey = 'abcdefghijklmnop1234';\n" +
            "res.setHeader('Access-Control-Allow-Origin','*');"
        val findings = Aei.scanText(bad)
        assertTrue(findings.any { it.rule == "hardcoded-secret" && it.cls == "confirmed" })
        assertTrue(findings.any { it.rule == "cors-wildcard" })
        assertTrue(Aei.scanText("const x = 1 + 2;").isEmpty())
        assertTrue(Aei.scanReport("x.js", "const x = 1;").contains("PASS"))
        assertTrue(Aei.SEED_PAIRS.size >= 16)
        assertTrue(Aei.trainingCorpus().length >= 2000)
        assertTrue(Aei.trainingCorpus().contains("<|im_start|>assistant"))
        assertTrue(Aei.dockerfile().contains("USER node"))
        assertTrue(Aei.compose().contains("cap_drop"))
        assertEquals(11, Aei.LOOP.size)
    }

    @Test fun aeiAutoImproveGates() {
        fun gate(armed: Boolean = true, charging: Boolean = true, battery: Int = 80,
                 thermal: String = "NORMAL", pending: Boolean = false,
                 cycles: Int = 0, loaded: Boolean = false) =
            AeiAutoImprove.evaluate(AeiAutoImprove.GateInput(
                userArmed = armed, requireCharging = true, charging = charging,
                batteryPct = battery, minBatteryPct = 40, thermal = thermal,
                lowMemory = false, availRamBytes = 3_000_000_000,
                storageFreeBytes = 20_000_000_000, modelPresent = true,
                modelLoadedInApp = loaded, candidatePending = pending,
                cyclesToday = cycles))
        assertTrue(gate().run)
        assertTrue(!gate(armed = false).run)          // user must arm it
        assertTrue(!gate(charging = false).run)       // charging gate
        assertTrue(!gate(battery = 20).run)           // battery floor
        assertTrue(!gate(thermal = "HOT (severe)").run)
        assertTrue(!gate(pending = true).run)         // one candidate at a time
        assertTrue(!gate(cycles = AeiAutoImprove.MAX_CYCLES_PER_DAY).run)
        assertTrue(!gate(loaded = true).run)          // never interrupt active use
        assertEquals(15L, AeiAutoImprove.INTERVAL_MINUTES)
    }

    @Test fun aeiAutoImprovePromotionIsUserGated() {
        // No baseline: always holds for approval, even if pre-approved.
        assertEquals(AeiAutoImprove.Verdict.HOLD_FOR_APPROVAL,
            AeiAutoImprove.promotionVerdict(null, 1.20, true).first)
        // Regression: rejected outright.
        assertEquals(AeiAutoImprove.Verdict.REJECT,
            AeiAutoImprove.promotionVerdict(1.20, 1.25, true).first)
        // Small improvement: holds.
        assertEquals(AeiAutoImprove.Verdict.HOLD_FOR_APPROVAL,
            AeiAutoImprove.promotionVerdict(1.20, 1.19, true).first)
        // Big improvement without pre-approval: still holds for the user.
        assertEquals(AeiAutoImprove.Verdict.HOLD_FOR_APPROVAL,
            AeiAutoImprove.promotionVerdict(1.20, 1.10, false).first)
        // Big improvement with bounded pre-approval: promotes.
        assertEquals(AeiAutoImprove.Verdict.PROMOTE,
            AeiAutoImprove.promotionVerdict(1.20, 1.10, true).first)
        // Missing validation: rejected.
        assertEquals(AeiAutoImprove.Verdict.REJECT,
            AeiAutoImprove.promotionVerdict(1.20, null, true).first)
    }

    @Test fun aeiAutoImproveCorpusRotation() {
        val corpus = (1..50).joinToString("") { "block-%02d ".format(it).repeat(200) }
        val a = AeiAutoImprove.corpusSlice(corpus, 1)
        val b = AeiAutoImprove.corpusSlice(corpus, 2)
        assertTrue(a != b)
        assertEquals(a, AeiAutoImprove.corpusSlice(corpus, 1)) // deterministic
        assertTrue(AeiAutoImprove.heldOut(corpus).isNotEmpty())
        assertTrue(!a.contains(AeiAutoImprove.heldOut(corpus).take(40)) ||
            corpus.length <= AeiAutoImprove.SLICE_CHARS)
    }

    @Test fun aeiCurriculumDomainsAndMastery() {
        assertEquals(12, AeiCurriculum.DOMAINS.size)
        assertTrue(AeiCurriculum.DOMAINS.any { it.id == "environments" })
        assertTrue(AeiCurriculum.DOMAINS.all { it.rubric.isNotEmpty() && it.topics.isNotEmpty() })
        val m = AeiCurriculum.DOMAINS.associate { it.id to 0.9 }.toMutableMap()
        m["security"] = 0.1
        assertEquals("security", AeiCurriculum.weakestDomain(m).id)
        AeiCurriculum.updateMastery(m, "security", 1.0)
        assertTrue((m["security"] ?: 0.0) > 0.1)
        assertEquals("foundation", AeiCurriculum.difficulty(0.1))
        assertEquals("advanced", AeiCurriculum.difficulty(0.9))
        val plan = AeiCurriculum.planCycle(3, m)
        assertTrue(plan.focusedCorpus.contains("<|im_start|>assistant"))
    }

    @Test fun aeiDynamicEnvironmentGeneration() {
        val domain = AeiCurriculum.DOMAINS.first { it.id == "environments" }
        val env = AeiCurriculum.generateEnvironment(domain, 7, 0.2)
        assertTrue(env.name.contains("aei-lab-environments"))
        assertTrue(AeiCurriculum.validateEnvironment(env).isEmpty())
        assertTrue(env.files.keys.any { it.startsWith("src/") })
        assertTrue(env.files.keys.any { it.startsWith("tests/") })
        assertTrue(env.files.getValue("environment.yml").contains("secrets: none"))
        val good = "reproducible pinned test rubric ```code```"
        assertTrue(AeiCurriculum.scoreResponse(domain, good) >
            AeiCurriculum.scoreResponse(domain, "no idea"))
        assertEquals(0.0, AeiCurriculum.scoreResponse(domain, ""), 1e-9)
    }

    @Test fun aeiRigorousBypassCriteria() {
        fun evidence(type: String = "norms-curriculum-candidate",
                     base: Double? = 1.20, cand: Double? = 1.10,
                     scores: List<Double> = listOf(0.9, 0.8, 0.85),
                     critical: Int = 0, cycles: Int = 5) =
            AeiAutoImprove.evaluateRigorousBypass(AeiAutoImprove.RigorousEvidence(
                improvementType = type, baselineValLoss = base, candidateValLoss = cand,
                appliedScores = scores, corpusCriticalFindings = critical,
                candidateIsGguf = true, candidateSizeRatio = 1.0,
                completedCycles = cycles, rollbackAvailable = true,
                environmentValid = true))
        assertTrue(evidence().bypass)                              // all criteria pass
        assertTrue(!evidence(cand = 1.16).bypass)                  // <5% learned gain
        assertTrue(!evidence(scores = listOf(0.9, 0.4, 0.9)).bypass) // applied floor
        assertTrue(!evidence(scores = listOf(0.9, 0.9)).bypass)    // too few tasks
        assertTrue(!evidence(critical = 1).bypass)                 // corpus safety
        assertTrue(!evidence(cycles = 2).bypass)                   // evidence history
        assertTrue(!evidence(base = null).bypass)                  // no baseline
        assertTrue(!evidence(type = "base-model-swap").bypass)     // never eligible
        assertTrue(!evidence(type = "code-change").bypass)
        assertTrue(evidence().checklist.all { it.startsWith("PASS") })
    }
}
