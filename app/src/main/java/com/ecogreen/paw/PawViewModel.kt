package com.ecogreen.paw

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ecogreen.paw.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class PawApplication : Application()

class PawViewModel(app: Application) : AndroidViewModel(app), PawRuntime {
    override val appContext: Context = app
    override val store = Store(app)
    val engine = InferenceEngine()
    val server = LocalApiServer(this, engine)

    override var config by mutableStateOf(store.config); private set

    var hardware by mutableStateOf<HardwareReport?>(null); private set
    var uiTick by mutableIntStateOf(0); private set
    var status by mutableStateOf("Ready. Download a model to begin — SmolLM2 360M is the fastest first run.")
    var busy by mutableStateOf(false); private set
    var streaming by mutableStateOf(false); private set
    var lastStats by mutableStateOf<GenStats?>(null); private set
    var adaptNote by mutableStateOf(""); private set

    val conversations = mutableStateListOf<Conversation>().apply { addAll(runCatching { store.loadConversations() }.getOrDefault(emptyList())) }
    var activeConversation by mutableStateOf<Conversation?>(conversations.firstOrNull())
    val agents = mutableStateListOf<Agent>().apply { addAll(runCatching { store.loadAgents() }.getOrDefault(emptyList())) }
    val memories = mutableStateListOf<MemoryNote>().apply { addAll(runCatching { store.loadMemories() }.getOrDefault(emptyList())) }
    val benchmarks = mutableStateListOf<BenchResult>().apply { addAll(runCatching { store.loadBenchmarks() }.getOrDefault(emptyList())) }
    val installed = mutableStateListOf<InstalledModel>().apply { addAll(runCatching { store.installedModels() }.getOrDefault(emptyList())) }
    var activeModel by mutableStateOf<InstalledModel?>(null); private set
    var downloadProgress by mutableStateOf<DownloadProgress?>(null); private set
    var downloadingId by mutableStateOf<String?>(null); private set
    private val downloadCancel = AtomicBoolean(false)
    var apiRunning by mutableStateOf(false); private set
    var httpConfirmed by mutableStateOf(false)
    val agentSteps = mutableStateListOf<AgentStep>()
    var agentRunning by mutableStateOf(false); private set
    var optimizerReport by mutableStateOf(""); private set
    val remoteModels = mutableStateListOf<RemoteModel>()
    var quotaInfo by mutableStateOf<KeyQuota?>(null); private set
    var providerNote by mutableStateOf(""); private set
    var usageToday by mutableStateOf<Map<String, Int>>(emptyMap()); private set
    // Forge workspace (Phase 2)
    val forgeProjects = mutableStateListOf<File>()
    var forgeProject by mutableStateOf<File?>(null); private set
    val forgeFiles = mutableStateListOf<String>()
    var forgeOpenPath by mutableStateOf(""); private set
    var forgeOpenContent by mutableStateOf("")
    var forgeReply by mutableStateOf(""); private set
    val forgeChanges = mutableStateListOf<ProposedChange>()
    var forgeRunning by mutableStateOf(false); private set
    // Distillation / recursive self-improvement (v1.4.0)
    val pendingKb = mutableStateListOf<KbProposal>()
    val proposals = mutableStateListOf<ImprovementProposal>()
    var distillRunning by mutableStateOf(false); private set
    var distillNote by mutableStateOf(""); private set
    val kbGaps = mutableStateListOf<String>()
    private var configSnapshot: GenConfig? = null
    private var genJob: Job? = null

    // Declared before init: loadSkills/loadWorkspaces run in init (v1.8.3 crash fix)
    data class Attachment(val name: String, val text: String, val isImage: Boolean,
                          val bytes: ByteArray = ByteArray(0))
    val chatAttachments = mutableStateListOf<Attachment>()
    var devTeamNote by mutableStateOf("")
    var devTeamRunning by mutableStateOf(false)
    val skills = mutableStateListOf<SkillRecord>()
    var skillRunning by mutableStateOf(false); private set
    var skillNote by mutableStateOf(""); private set
    val workspaces = mutableStateListOf<Workspace>()
    var activeWorkspace by mutableStateOf<Workspace?>(null); private set
    var workspaceSource by mutableStateOf(""); private set
    var uiGenerating by mutableStateOf(false); private set
    var uiNote by mutableStateOf(""); private set
    var uiExport by mutableStateOf(""); private set
    var pendingUiAction by mutableStateOf<String?>(null); private set

    init {
        // Startup must never crash on saved state or native load: each step
        // is isolated, failures land in the log/status instead of the launcher.
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: Throwable) {
                PawLog.add("Startup step '$name' failed: ${e.message}")
                status = "Recovered from startup issue in $name — see Developer logs."
            }
        }
        step("knowledge") { Knowledge.restore(store.docsDir) }
        step("usage") { usageToday = store.usageToday() }
        step("forge") { refreshForgeProjects() }
        step("gaps") { kbGaps.addAll(store.kbGaps()) }
        step("skills") { loadSkills() }
        step("workspaces") { loadWorkspaces() }
        step("native") { PawLog.add("PAW started · ${NativeBridge.initInfo()}") }
        step("hardware") { refreshHardware() }
        val saved = store.activeModelPath
        activeModel = installed.firstOrNull { it.file.absolutePath == saved } ?: installed.firstOrNull()
        if (conversations.isEmpty()) newConversation()
        viewModelScope.launch {
            while (true) { delay(4000); refreshHardware() }
        }
    }

    // PawRuntime
    override suspend fun generate(messages: List<ChatMessage>, cfg: GenConfig,
                                  grammar: String,
                                  onPiece: (String) -> Unit): Pair<String, GenStats> {
        // Grammar constraints apply on-device; frontier legs take prompt only.
        if (grammar.isNotBlank() && modelLoaded)
            return engine.generateBlocking(messages, cfg, grammar, onPiece)
        if (!cfg.offlineMode && cfg.routeMode == "sovereign") {
            val legs = Sovereign.legs(cfg, { store.providerKey(it) }, store.usageToday())
            if (legs.isNotEmpty()) {
                val r = withContext(Dispatchers.IO) {
                    SovereignRouter.chat(legs, messages, cfg, remoteModels.toList(),
                        { id -> store.recordUsage(id) }, onPiece)
                }
                usageToday = store.usageToday()
        refreshForgeProjects()
        kbGaps.addAll(store.kbGaps())
        loadSkills()
                if (r.stats.ok && r.text.isNotBlank()) return r.text to r.stats
                if (!cfg.localFallback) return r.text to r.stats
                PawLog.add("Sovereign legs exhausted; falling back to on-device model.")
            }
        }
        if (cfg.cloudEnabled && !cfg.offlineMode && cfg.routeMode == "single" &&
            store.cloudApiKey.isNotBlank() && cfg.cloudModel.isNotBlank()) {
            return withContext(Dispatchers.IO) {
                CloudClient.chat(cfg.cloudBaseUrl, store.cloudApiKey, cfg.cloudModel, messages, cfg, onPiece)
            }
        }
        return engine.generateBlocking(messages, cfg, onPiece = onPiece)
    }

    /** On-device only generation — never routed to a frontier/cloud leg.
     *  Used for skill self-quiz answering so mastery measures the edge model. */
    suspend fun generateLocal(messages: List<ChatMessage>, cfg: GenConfig,
                              grammar: String = ""): Pair<String, GenStats> =
        engine.generateBlocking(messages, cfg, grammar)

    fun sovereignLegs() = Sovereign.legs(config, { store.providerKey(it) }, usageToday)
    fun saveProviderKey(id: String, key: String) {
        store.setProviderKey(id, key)
        providerNote = if (key.isBlank()) "Key cleared for $id."
            else "Key saved to Keystore vault for $id. " +
                Sovereign.headroomNote(sovereignLegs(), usageToday)
    }
    fun setProviderEnabled(id: String, on: Boolean) = updateConfig {
        val set = it.providerEnabled.toMutableSet()
        if (on) set.add(id) else set.remove(id)
        it.providerEnabled = set
    }
    fun setProviderModel(id: String, model: String) = updateConfig {
        val map = it.providerModels.toMutableMap(); map[id] = model; it.providerModels = map
    }
    fun testProvider(preset: ProviderPreset) {
        if (config.offlineMode) { providerNote = "Offline mode blocks provider tests."; return }
        val base = Providers.resolveBaseUrl(preset, config)
        if (base.isBlank()) {
            providerNote = "${preset.name}: set " + when (preset.id) {
                "companion" -> "the companion URL first."
                "cloudflare" -> "your Cloudflare account ID first."
                "custom" -> "the custom base URL first."
                else -> "a base URL first."
            }
            return
        }
        busy = true; providerNote = "Testing ${preset.name}…"
        viewModelScope.launch {
            val ids = withContext(Dispatchers.IO) {
                Sovereign.fetchModelIds(base, store.providerKey(preset.id))
            }
            busy = false
            val wanted = Providers.resolveModel(preset, config)
            providerNote = when {
                ids.isEmpty() -> "${preset.name}: no model list returned (key, URL, or provider /models unsupported). Chat may still work with model '$wanted'."
                wanted in ids -> "${preset.name}: OK · ${ids.size} models · '$wanted' available."
                else -> "${preset.name}: ${ids.size} models, but '$wanted' is not listed. First models: ${ids.take(6).joinToString(", ")}"
            }
            PawLog.add(providerNote)
        }
    }
    override suspend fun runBenchmark(): BenchResult = benchmarkInternal()

    fun statusHint(msg: String) { status = msg }

    // AEI autonomous edge improvement (v1.14.0): user-armed, user-gated.
    var aeiAutoReport by mutableStateOf(store.aeiAutoState.optString("lastReport")); private set
    var aeiPendingCandidate by mutableStateOf(store.aeiAutoState.optString("pendingCandidate")); private set
    fun refreshAeiAuto() {
        aeiAutoReport = store.aeiAutoState.optString("lastReport")
        aeiPendingCandidate = store.aeiAutoState.optString("pendingCandidate")
        aeiCurriculumSummary = AeiCurriculum.summary(AeiCurriculum.mastery(store.aeiAutoState))
        installed.clear(); installed.addAll(runCatching { store.installedModels() }.getOrDefault(emptyList()))
    }
    fun setAeiAutoEnabled(on: Boolean) {
        updateConfig { it.aeiAutoEnabled = on }
        if (on) {
            AeiAutoScheduler.schedule(appContext, config.aeiAutoRequireCharging)
            status = "AEI auto-improve armed: gated check every 15 min. " + AeiAutoImprove.guidance()
        } else {
            AeiAutoScheduler.cancel(appContext)
            status = "AEI auto-improve disarmed. Pending candidate (if any) still needs your decision."
        }
        store.appendAeiAudit(AeiAutoImprove.auditLine(System.currentTimeMillis(),
            if (on) "armed" else "disarmed", "by user in Forge"))
    }
    fun runAeiAutoCheckNow() {
        AeiAutoScheduler.runOnce(appContext)
        status = "AEI auto-improve check queued (same gates apply; may skip with reason in audit)."
    }
    fun approveAeiCandidate() {
        val state = store.aeiAutoState
        val pending = state.optString("pendingCandidate")
        if (pending.isBlank() || !File(pending).exists()) { status = "No pending AEI candidate."; return }
        state.put("previousModelPath", state.optString("pendingBase"))
        store.activeModelPath = pending
        if (state.has("pendingValLoss") && !state.isNull("pendingValLoss"))
            state.put("baselineValLoss", state.optDouble("pendingValLoss"))
        state.remove("pendingCandidate"); state.remove("pendingValLoss"); state.remove("pendingBase")
        state.put("lastReport", "candidate approved and promoted by user: ${File(pending).name}. Rollback available.")
        store.aeiAutoState = state
        store.appendAeiAudit(AeiAutoImprove.auditLine(System.currentTimeMillis(), "promoted", pending))
        status = state.optString("lastReport"); refreshAeiAuto()
    }
    fun rejectAeiCandidate() {
        val state = store.aeiAutoState
        val pending = state.optString("pendingCandidate")
        if (pending.isNotBlank()) File(pending).delete()
        state.remove("pendingCandidate"); state.remove("pendingValLoss"); state.remove("pendingBase")
        state.put("lastReport", "candidate rejected and deleted by user.")
        store.aeiAutoState = state
        store.appendAeiAudit(AeiAutoImprove.auditLine(System.currentTimeMillis(), "rejected", pending))
        status = state.optString("lastReport"); refreshAeiAuto()
    }
    var aeiCurriculumSummary by mutableStateOf(
        AeiCurriculum.summary(AeiCurriculum.mastery(store.aeiAutoState))); private set
    fun generateAeiEnvironment() {
        val state = store.aeiAutoState
        val mastery = AeiCurriculum.mastery(state)
        val cycle = state.optInt("cycleIndex", 0) + 1
        val plan = AeiCurriculum.planCycle(cycle, mastery)
        val problems = AeiCurriculum.validateEnvironment(plan.env)
        if (problems.isNotEmpty()) { status = "Environment validation failed: $problems"; return }
        val project = AeiCurriculum.writeEnvironment(store.root, plan.env)
        refreshForgeProjects()
        aeiCurriculumSummary = AeiCurriculum.summary(mastery)
        status = "Generated ${project.name} (${plan.domain.name}, ${plan.difficulty}) in Forge. " +
            "Export ZIP to run its tests off-phone; PAW never executes code."
        store.appendAeiAudit(AeiAutoImprove.auditLine(System.currentTimeMillis(),
            "environment-manual", project.name))
    }
    fun rollbackAeiModel() {
        val state = store.aeiAutoState
        val prev = state.optString("previousModelPath")
        if (prev.isBlank() || !File(prev).exists()) { status = "No previous AEI model to roll back to."; return }
        val current = store.activeModelPath
        store.activeModelPath = prev
        state.put("previousModelPath", current)
        state.remove("baselineValLoss")
        state.put("lastReport", "rolled back to ${File(prev).name} by user.")
        store.aeiAutoState = state
        store.appendAeiAudit(AeiAutoImprove.auditLine(System.currentTimeMillis(), "rollback", prev))
        status = state.optString("lastReport"); refreshAeiAuto()
    }
    fun refreshHardware() { hardware = Hardware.probe(appContext) }
    fun updateConfig(mut: (GenConfig) -> Unit) {
        val c = config.copy(); mut(c); config = c; store.config = c
    }
    fun applyProfile(p: Profile) = updateConfig {
        it.profile = p
        if (p != Profile.CUSTOM) { it.threads = p.threads; it.ctx = p.ctx; it.batch = p.batch }
    }

    fun newConversation(agentId: String = "general") {
        val c = Conversation(agentId = agentId)
        conversations.add(0, c); activeConversation = c; persistConversations()
    }
    fun persistConversations() = store.saveConversations(conversations)
    fun deleteConversation(c: Conversation) {
        conversations.remove(c)
        if (activeConversation == c) activeConversation = conversations.firstOrNull()
        if (conversations.isEmpty()) newConversation() else persistConversations()
    }
    fun persistAgents() = store.saveAgents(agents)
    fun persistMemories() = store.saveMemories(memories)

    fun refreshInstalled() {
        installed.clear(); installed.addAll(runCatching { store.installedModels() }.getOrDefault(emptyList()))
        if (activeModel == null) activeModel = installed.firstOrNull()
    }

    fun downloadCatalog(m: CatalogModel) {
        if (config.offlineMode) { status = "Offline mode is on — downloads disabled."; return }
        download(m.url, File(store.modelsDir, m.fileName), m.id, m.license)
    }
    fun downloadUrl(url: String, fileName: String) {
        if (config.offlineMode) { status = "Offline mode is on — downloads disabled."; return }
        download(url, File(store.modelsDir, fileName.substringAfterLast("/")), fileName, "see source")
    }
    private fun download(url: String, dest: File, id: String, license: String) {
        if (downloadingId != null) { status = "A download is already running."; return }
        downloadCancel.set(false); downloadingId = id; busy = true
        status = "Downloading ${dest.name} · license: $license"
        viewModelScope.launch {
            val result = Downloader.download(url, dest, downloadCancel) { p ->
                downloadProgress = p
                status = "Downloading ${dest.name}: ${fmtBytes(p.doneBytes)} / ${fmtBytes(p.totalBytes)} " +
                    "(${fmtBytes(p.bytesPerSec.toLong())}/s)"
            }
            downloadingId = null; downloadProgress = null; busy = false
            result.fold({ file ->
                inspectAndRegister(file)
                status = "Installed ${file.name}. Tap Load to run it on-device."
            }, { e -> status = "Download failed: ${e.message}" })
            refreshInstalled()
        }
    }
    fun cancelDownload() { downloadCancel.set(true) }

    private suspend fun inspectAndRegister(file: File) = withContext(Dispatchers.IO) {
        val info = NativeBridge.inspect(file.absolutePath)
        val meta = InstalledModel(
            file, Store.sha256(file), info.optString("desc"), info.optString("arch"),
            info.optLong("nParams"), info.optInt("nCtxTrain"))
        store.saveModelMeta(meta)
        if (!info.optBoolean("ok")) PawLog.add("Inspect warning for ${file.name}: ${info.optString("error")}")
        else PawLog.add("Inspected ${file.name}: ${meta.desc} · ${meta.nParams / 1_000_000}M params · train ctx ${meta.nCtxTrain}")
    }

    fun importModel(uri: Uri) {
        busy = true; status = "Importing model…"
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = queryName(uri) ?: "imported-model.gguf"
                    require(name.endsWith(".gguf", true)) { "Only .gguf files can be imported." }
                    val dest = File(store.modelsDir, name)
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    } ?: error("Could not open selected file")
                    check(Store.isGguf(dest)) { dest.delete(); "Selected file is not GGUF." }
                    dest
                }
            }
            busy = false
            result.fold({ file -> inspectAndRegister(file); refreshInstalled(); status = "Imported ${file.name}." },
                { status = "Import failed: ${it.message}" })
        }
    }

    fun importDocument(uri: Uri) {
        busy = true; status = "Importing document…"
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = queryName(uri) ?: "document.txt"
                    val dest = File(store.docsDir, name)
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    } ?: error("Could not open selected file")
                    val text = Knowledge.extractText(dest)
                    if (text.isBlank()) {
                        if (name.endsWith(".pdf", true))
                            "Stored $name. PDF text extraction is not in v1 — export to .txt/.md/.docx for RAG (see Limitations)."
                        else "Stored $name but no extractable text found."
                    } else {
                        val n = Knowledge.ingest(name, text)
                        Knowledge.persist(store.docsDir)
                        "Indexed $name into $n chunks for local RAG."
                    }
                }
            }
            busy = false
            status = result.getOrElse { "Document import failed: ${it.message}" }
        }
    }
    private fun queryName(uri: Uri): String? {
        appContext.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
        }
        return uri.lastPathSegment?.substringAfterLast("/")
    }

    fun deleteModel(m: InstalledModel) {
        // nativeUnload blocks on the generation mutex; never call it (or file
        // deletion of a loaded model) on the UI thread. Cancel first so any
        // in-flight generation releases the mutex at the next token.
        if (engine.loadedPath == m.file.absolutePath) engine.cancel()
        status = "Deleting ${m.name}…"
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (engine.loadedPath == m.file.absolutePath) engine.unload()
                m.file.delete(); File(store.modelsDir, m.file.name + ".part").delete()
            }
            if (activeModel == m) activeModel = null
            refreshInstalled(); status = "Deleted ${m.file.name}."
            PawLog.add("Deleted model ${m.file.name}")
        }
    }

    fun loadModel(m: InstalledModel) {
        if (streaming || agentRunning) {
            status = "Stop generation first, then load — PAW runs one model sequentially on 8 GB."
            return
        }
        val hw = hardware ?: Hardware.probe(appContext).also { hardware = it }
        val (threads, ctx, note) = Hardware.adapt(config, hw)
        adaptNote = note
        val peak = Catalog.estimatePeakBytes(m.bytes, ctx)
        if (peak > hw.availRam && !hw.lowMemory) {
            status = "Refusing to load: estimated peak ${fmtBytes(peak)} exceeds free RAM ${fmtBytes(hw.availRam)}. " +
                "Reduce context or pick a smaller quant."
            return
        }
        busy = true; status = "Loading ${m.name} (CPU-only, $threads threads, ctx $ctx)…"
        viewModelScope.launch {
            val err = withContext(Dispatchers.IO) { engine.load(m.file, config, threads, ctx) }
            busy = false
            if (err.isEmpty()) {
                activeModel = m; store.activeModelPath = m.file.absolutePath
                status = "Loaded ${m.name} · $threads threads · ctx $ctx" + if (note.isNotBlank()) " · $note" else ""
                InferenceService.start(appContext)
            } else status = "Load failed: $err"
        }
    }
    fun unloadModel() {
        // Same lock class as the v1.0.0 freeze: nativeUnload waits on the
        // mutex generation holds for the whole reply. Cancel (lock-free) and
        // unload on IO so the UI never blocks waiting for the next token.
        engine.cancel()
        status = "Unloading model…"
        viewModelScope.launch {
            withContext(Dispatchers.IO) { engine.unload() }
            status = "Model unloaded. RAM reclaimed."
            if (!apiRunning) InferenceService.stop(appContext)
        }
    }
    val modelLoaded get() = engine.isLoaded

    fun sendChat(text: String, agent: Agent) {
        if (streaming) { status = "Generation already running — Stop it or wait for it to finish."; return }
        val teachMatch = Regex("(?i)teach (?:the )?local model (?:how )?to (.+)")
            .find(text) ?: Regex("(?i)train (?:the )?local model (?:on|to) (.+)").find(text)
        if (teachMatch != null) {
            teachLocalModel(teachMatch.groupValues[1].trim().trimEnd('.', '?'))
            return
        }
        val imageAtt = chatAttachments.firstOrNull { it.isImage && it.bytes.isNotEmpty() }
        if (imageAtt != null) { sendVisionChat(text, agent, imageAtt); return }
        val conv = activeConversation ?: run { newConversation(agent.id); activeConversation!! }
        if (conv.messages.isEmpty()) conv.title = text.take(48)
        conv.agentId = agent.id
        conv.messages += ChatMessage("user", text)
        val assistant = ChatMessage("assistant", "")
        conv.messages += assistant
        conv.updated = System.currentTimeMillis()
        persistConversations()
        streaming = true
        genJob = viewModelScope.launch {
            val attachCtx = if (chatAttachments.isEmpty()) "" else
                "\n\n[Attached files]\n" + chatAttachments.joinToString("\n\n") { a ->
                    if (a.isImage) "[Image attached: ${a.name}]"
                    else "--- ${a.name} ---\n" + a.text.take(12000)
                }
            val context = buildContext(agent, text) + attachCtx
            val history = conv.messages.dropLast(1).takeLast(24)
            val messages = listOf(ChatMessage("system", agent.systemPrompt +
                if (context.isNotBlank()) "\n\n$context" else "")) +
                history.filter { it.role != "system" }
            var stats: GenStats? = null
            val legs = if (!config.offlineMode && config.routeMode == "sovereign") sovereignLegs() else emptyList()
            val useSovereign = legs.isNotEmpty()
            val useCloud = !useSovereign && config.cloudEnabled && !config.offlineMode &&
                config.routeMode == "single" &&
                store.cloudApiKey.isNotBlank() && config.cloudModel.isNotBlank()
            var cloudModelUsed = ""
            var routeLabel = "on-device"
            if (useSovereign) {
                val result = withContext(Dispatchers.IO) {
                    SovereignRouter.chat(legs, messages, config, remoteModels.toList(),
                        { id -> store.recordUsage(id) }) { piece ->
                        assistant.content += piece; bump(conv)
                    }
                }
                usageToday = store.usageToday()
        refreshForgeProjects()
        kbGaps.addAll(store.kbGaps())
        loadSkills()
                if (assistant.content.isEmpty()) assistant.content = result.text
                stats = result.stats
                routeLabel = "sovereign · ${result.providerUsed}/${result.modelUsed}"
                if ((!result.stats.ok || assistant.content.isBlank()) && config.localFallback && engine.isLoaded) {
                    assistant.content = ""
                    routeLabel = "on-device (sovereign fallback)"
                    engine.generate(messages, config).collect { ev ->
                        when (ev) {
                            is GenEvent.Piece -> { assistant.content += ev.text; bump(conv) }
                            is GenEvent.Done -> stats = ev.stats
                        }
                    }
                }
            } else if (useCloud) {
                val result = withContext(Dispatchers.IO) {
                    ProviderRouter.chat(config.cloudBaseUrl, store.cloudApiKey, config.cloudModel,
                        messages, config, remoteModels.toList()) { piece ->
                        assistant.content += piece; bump(conv)
                    }
                }
                if (assistant.content.isEmpty()) assistant.content = result.text
                cloudModelUsed = result.modelUsed
                routeLabel = "cloud · $cloudModelUsed"
                stats = result.stats
            } else {
                engine.generate(messages, config).collect { ev ->
                    when (ev) {
                        is GenEvent.Piece -> { assistant.content += ev.text; bump(conv) }
                        is GenEvent.Done -> stats = ev.stats
                    }
                }
            }
            val s = stats
            if (s != null) {
                lastStats = s
                val final = ChatMessage("assistant",
                    if (assistant.content.isBlank() && !s.ok) "⚠ ${s.error}" else assistant.content,
                    stats = "$routeLabel · " + s.line())
                conv.messages[conv.messages.lastIndex] = final
                status = final.stats
            }
            if (agent.useRag && Knowledge.search(text).isEmpty() && text.length > 12) {
                store.addKbGap(text); kbGaps.clear(); kbGaps.addAll(store.kbGaps())
            }
            if (config.autoDistill && s?.ok == true) {
                val reply = conv.messages.lastOrNull()?.content ?: ""
                val reason = Distill.rejection(reply, store.distillHashes())
                if (reason == null) {
                    saveToKb(Distill.slugTitle(text), reply, routeLabel, quiet = true)
                } else PawLog.add("Auto-distill skipped: $reason")
            }
            agent.runs++; persistAgents()
            conv.updated = System.currentTimeMillis()
            persistConversations(); streaming = false; bump(conv)
        }
    }
    private fun bump(conv: Conversation) {
        uiTick++ // streaming token arrived: force chat recomposition
        // Reassign to trigger recomposition of message list readers.
        val idx = conversations.indexOf(conv)
        if (idx >= 0) { conversations[idx] = conv }
        activeConversation = conv
    }
    fun stopGeneration() { engine.cancel(); status = "Stopping generation…" }

    private fun buildContext(agent: Agent, query: String): String = buildString {
        if (agent.useMemory && memories.isNotEmpty()) {
            appendLine("User-approved memories (local only):")
            memories.take(20).forEach { appendLine("- [${it.kind}] ${it.text}") }
        }
        if (agent.useRag) append(Knowledge.contextBlock(query))
    }

    fun runAgentWorkflow(objective: String, lead: Agent) {
        if (agentRunning) return
        agentRunning = true; agentSteps.clear()
        status = "Agent workflow running (sequential scheduling)…"
        viewModelScope.launch {
            val result = runCatching {
                Orchestrator.run(objective, agents.toList(), lead, this@PawViewModel, httpConfirmed) { step ->
                    val idx = agentSteps.indexOfFirst { it.agent == step.agent && it.task == step.task }
                    if (idx >= 0) agentSteps[idx] = step else agentSteps += step
                }
            }
            agentRunning = false; persistAgents()
            status = result.fold({ "Workflow complete — ${agentSteps.size} steps." },
                { "Workflow failed: ${it.message}" })
        }
    }

    suspend fun benchmarkInternal(): BenchResult {
        check(engine.isLoaded) { "Load a model before benchmarking." }
        val hw = Hardware.probe(appContext)
        val prompt = listOf(
            ChatMessage("system", "You are a benchmark. Answer concisely."),
            ChatMessage("user", "Explain in about 120 words why CPU inference on a phone is memory-bandwidth bound."))
        val (_, stats) = engine.generateBlocking(prompt, config.copy(maxTokens = 160, temperature = 0f)) {}
        val result = BenchResult(System.currentTimeMillis(),
            engine.loadedPath.substringAfterLast("/"), engine.loadedThreads, engine.loadedCtx,
            stats.ttftMs, stats.tokensPerSec, stats.promptTps, stats.generatedTokens,
            hw.thermal, hw.batteryPct)
        benchmarks.add(0, result); store.saveBenchmarks(benchmarks)
        PawLog.add("Benchmark: ${stats.line()} · thermal ${hw.thermal} · battery ${hw.batteryPct}%")
        return result
    }
    fun useOpenRouterPreset() {
        updateConfig { it.cloudBaseUrl = OpenRouter.BASE; if (it.cloudModel.isBlank()) it.cloudModel = OpenRouter.AUTO }
        providerNote = "OpenRouter preset set. Save your key, fetch the catalog, then enable cloud routing. Model 'auto' uses the health-ordered free pool."
    }
    fun fetchRemoteCatalog() {
        if (config.offlineMode) { providerNote = "Offline mode blocks catalog fetch."; return }
        busy = true; providerNote = "Fetching OpenRouter catalog…"
        viewModelScope.launch {
            val models = withContext(Dispatchers.IO) { OpenRouter.fetchCatalog(store.cloudApiKey) }
            busy = false
            if (models.isEmpty()) providerNote = "Catalog fetch failed (network or key). Check connection and retry."
            else {
                remoteModels.clear(); remoteModels.addAll(models)
                val free = models.count { it.isFree }
                providerNote = "Catalog: ${models.size} models · $free free. Tap a free model below to select it, or keep 'auto'."
                PawLog.add("OpenRouter catalog: ${models.size} models, $free free")
            }
        }
    }
    fun checkQuota() {
        if (config.offlineMode) { providerNote = "Offline mode blocks quota check."; return }
        viewModelScope.launch {
            val q = withContext(Dispatchers.IO) { OpenRouter.fetchQuota(store.cloudApiKey) }
            quotaInfo = q
            providerNote = q?.line() ?: "Quota check failed — save a valid OpenRouter key first."
        }
    }
    fun refreshForgeProjects() {
        forgeProjects.clear(); forgeProjects.addAll(Forge.listProjects(store.root))
        if (forgeProject == null) forgeProjects.firstOrNull()?.let { openForgeProject(it) }
    }
    fun openForgeProject(project: File) {
        forgeProject = project
        forgeFiles.clear()
        forgeFiles.addAll(Forge.listFiles(project).map { it.relativeTo(project).path })
        forgeOpenPath = ""; forgeOpenContent = ""; forgeChanges.clear(); forgeReply = ""
        status = "Forge: ${project.name} · ${forgeFiles.size} files"
    }
    fun importForgeZip(uri: Uri) {
        busy = true; status = "Importing project ZIP…"
        viewModelScope.launch {
            val name = queryName(uri) ?: "project.zip"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        Forge.importZip(store.root, name, input).getOrThrow()
                    } ?: error("Could not open selected file")
                }
            }
            busy = false
            result.fold({ project ->
                refreshForgeProjects()
        kbGaps.addAll(store.kbGaps())
        loadSkills(); openForgeProject(project)
                status = "Imported ${project.name}. Pick a file or ask Forge."
            }, { status = "Forge import failed: ${it.message}" })
        }
    }
    fun openForgeFile(path: String) {
        val project = forgeProject ?: return
        forgeOpenPath = path
        forgeOpenContent = Forge.readText(project, path)
        if (forgeOpenContent.isEmpty()) status = "$path is binary, empty, or over the 512 KB editor cap."
    }
    fun saveForgeFile() {
        val project = forgeProject ?: return
        if (forgeOpenPath.isBlank()) return
        status = if (Forge.writeText(project, forgeOpenPath, forgeOpenContent))
            "Saved $forgeOpenPath" else "Save failed: $forgeOpenPath"
    }
    fun runForge(prompt: String, mode: String) {
        val project = forgeProject
        if (project == null) { status = "Import a project ZIP first."; return }
        if (forgeRunning || streaming) { status = "Generation already running."; return }
        forgeRunning = true; forgeReply = ""; forgeChanges.clear()
        status = "Forge ($mode) thinking…"
        viewModelScope.launch {
            val context = withContext(Dispatchers.IO) {
                buildString {
                    appendLine(Forge.repoMap(project))
                    val relevant = Forge.relevantFiles(project, prompt)
                    val open = if (forgeOpenPath.isNotBlank())
                        listOf(forgeOpenPath to forgeOpenContent) else emptyList()
                    (open + relevant).distinctBy { it.first }.take(6).forEach { (path, text) ->
                        appendLine("\n--- $path ---")
                        appendLine(text.take(12000))
                    }
                }
            }
            val system = (ForgeModes.modes.firstOrNull { it.first == mode }?.second
                ?: ForgeModes.modes[0].second) + "\n\n" + ChangeSets.PROTOCOL
            val messages = listOf(
                ChatMessage("system", system),
                ChatMessage("user", "Project context:\n$context\n\nTask: $prompt"))
            val (text, stats) = generate(messages, config) { piece ->
                forgeReply += piece
            }
            if (forgeReply.isEmpty()) forgeReply = text
            forgeChanges.addAll(ChangeSets.parse(forgeReply))
            forgeRunning = false
            status = if (stats.ok)
                "Forge done · ${forgeChanges.size} proposed change(s) to review · ${stats.line()}"
            else "Forge failed: ${stats.error}"
        }
    }
    fun applyForgeChange(change: ProposedChange) {
        val project = forgeProject ?: return
        val result = ChangeSets.apply(project, change)
        status = result.fold({ it }, { "Apply failed: ${it.message}" })
        if (result.isSuccess) {
            forgeChanges.remove(change)
            forgeFiles.clear()
            forgeFiles.addAll(Forge.listFiles(project).map { it.relativeTo(project).path })
            if (forgeOpenPath == change.path) openForgeFile(change.path)
        }
    }
    fun rejectForgeChange(change: ProposedChange) { forgeChanges.remove(change) }

    /** Import generative output into the native KB with provenance + dedupe. */
    fun saveToKb(title: String, body: String, source: String, quiet: Boolean = false): Boolean {
        val reason = Distill.rejection(body, store.distillHashes())
        if (reason != null) {
            if (!quiet) status = "Not saved to KB: $reason"
            return false
        }
        val proposal = KbProposal(title, body.trim(), source)
        val chunks = Knowledge.ingest(proposal.docName(), proposal.entryText())
        Knowledge.persist(store.docsDir)
        store.addDistillHash(Distill.hash(body))
        if (!quiet) status = "Saved to knowledge base: ${proposal.docName()} ($chunks chunks, source $source)"
        else PawLog.add("Auto-distilled to KB: ${proposal.docName()} ($chunks chunks, $source)")
        return true
    }
    fun acceptKb(proposal: KbProposal) {
        if (saveToKb(proposal.title, proposal.body, proposal.source)) pendingKb.remove(proposal)
    }
    fun rejectKb(proposal: KbProposal) { pendingKb.remove(proposal) }

    private suspend fun teacherRun(messages: List<ChatMessage>, label: String) {
        val (text, stats) = generate(messages, config) {}
        if (!stats.ok || text.isBlank()) {
            distillNote = "$label failed: ${stats.error}"
            return
        }
        val items = Distill.parseKb(text, label)
        if (items.isEmpty()) {
            // Fallback: whole reply as one entry if it passes the gate.
            if (saveToKb(label, text, label, quiet = true))
                distillNote = "$label: reply imported as one KB entry."
            else distillNote = "$label: no parseable KB entries and reply failed the quality gate."
            return
        }
        var saved = 0
        items.forEach { item ->
            if (config.teacherAutoAccept) {
                if (saveToKb(item.title, item.body, item.source, quiet = true)) saved++
            } else pendingKb.add(item)
        }
        distillNote = if (config.teacherAutoAccept)
            "$label: $saved/${items.size} entries distilled into KB."
        else "$label: ${items.size} entries awaiting your review below."
        PawLog.add(distillNote)
    }

    fun runTeacher(topic: String) {
        if (distillRunning || streaming) { status = "Generation already running."; return }
        if (topic.isBlank()) { status = "Enter a topic for the teacher."; return }
        distillRunning = true; distillNote = "Teacher working on: $topic"
        viewModelScope.launch {
            val existing = Knowledge.contextBlock(topic, 4)
            teacherRun(Distill.teacherPrompt(topic, existing), "Teacher · $topic")
            distillRunning = false; status = distillNote
        }
    }
    fun runTeacherTopics() {
        val topics = config.teacherTopics.split(",").map { it.trim() }.filter { it.isNotBlank() }
        if (topics.isEmpty()) { status = "Set teacher topics first (comma-separated)."; return }
        if (distillRunning) return
        distillRunning = true
        viewModelScope.launch {
            topics.forEach { topic ->
                distillNote = "Teacher working on: $topic"
                teacherRun(Distill.teacherPrompt(topic, Knowledge.contextBlock(topic, 4)),
                    "Teacher · $topic")
            }
            distillRunning = false; status = distillNote
        }
    }
    fun runGapFill() {
        if (distillRunning) return
        val gaps = kbGaps.take(5)
        if (gaps.isEmpty()) { status = "No KB gaps logged yet — ask RAG agents questions first."; return }
        distillRunning = true
        viewModelScope.launch {
            gaps.forEach { q ->
                distillNote = "Filling gap: ${q.take(60)}"
                teacherRun(Distill.gapPrompt(q), "Gap-fill")
            }
            store.saveKbGaps(kbGaps.drop(gaps.size))
            kbGaps.clear(); kbGaps.addAll(store.kbGaps())
            distillRunning = false; status = distillNote
        }
    }
    fun runReflect() {
        if (distillRunning || streaming) { status = "Generation already running."; return }
        distillRunning = true; distillNote = "Reflecting on measured platform data…"
        viewModelScope.launch {
            val hw = hardware
            val report = buildString {
                appendLine("Config: threads=${config.threads} ctx=${config.ctx} batch=${config.batch} " +
                    "maxTokens=${config.maxTokens} temperature=${config.temperature} topP=${config.topP} route=${config.routeMode}")
                appendLine("Knowledge: ${Knowledge.documents.size} documents, ${Knowledge.chunkCount} chunks, ${kbGaps.size} open gaps")
                appendLine("Usage today: $usageToday")
                hw?.let { appendLine("Hardware: ${it.cores.size} cores · RAM free ${fmtBytes(it.availRam)}/${fmtBytes(it.totalRam)} · thermal ${it.thermal} · battery ${it.batteryPct}%") }
                benchmarks.take(5).forEach {
                    appendLine("Benchmark ${it.model}: ${"%.1f".format(it.tokensPerSec)} tok/s, TTFT ${"%.0f".format(it.ttftMs)} ms, threads=${it.threads}, ctx=${it.ctx}, thermal=${it.thermal}")
                }
                agents.forEach { appendLine("Agent ${it.name}: ${it.runs} runs") }
            }
            val (text, stats) = generate(Distill.reflectPrompt(report), config) {}
            distillRunning = false
            if (!stats.ok || text.isBlank()) { distillNote = "Reflection failed: ${stats.error}"; status = distillNote; return@launch }
            val parsed = Distill.parseProposals(text)
            proposals.clear(); proposals.addAll(parsed)
            distillNote = "Reflection: ${parsed.size} proposal(s) to review. Nothing applied yet."
            status = distillNote
        }
    }
    fun applyProposal(proposal: ImprovementProposal) {
        configSnapshot = config.copy()
        var applied: List<String> = emptyList()
        updateConfig { applied = Distill.applySettings(it, proposal.settings) }
        saveToKb("Self-improvement: ${proposal.title}",
            proposal.rationale + "\nApplied settings: ${proposal.settings}", "Reflection", quiet = true)
        proposals.remove(proposal)
        status = if (applied.isEmpty()) "Proposal noted in KB (advice only)."
            else "Applied ${applied.joinToString(", ")} — Rollback available in Knowledge."
    }
    fun rejectProposal(proposal: ImprovementProposal) { proposals.remove(proposal) }
    fun rollbackConfig() {
        val snap = configSnapshot ?: run { status = "No config snapshot to roll back to."; return }
        config = snap; store.config = snap; configSnapshot = null
        status = "Config rolled back to pre-proposal snapshot."
    }
    val hasRollback get() = configSnapshot != null

    // On-device fine-tuning (v1.5.0)
    var training by mutableStateOf(false); private set
    var trainNote by mutableStateOf(""); private set
    var trainProgress by mutableStateOf(""); private set

    fun trainCorpus(source: String, pasted: String): String = when (source) {
        "kb" -> Knowledge.allText()
        "skill" -> skills.firstOrNull()?.let { Knowledge.textForDocs(it.docs) } ?: ""
        "synthetic" -> syntheticDataset
        "aei" -> Aei.trainingCorpus() + "\n" + Knowledge.allText().take(200_000)
        "chats" -> conversations.joinToString("\n\n") { c ->
            c.messages.joinToString("\n") { m -> "${m.role}: ${m.content}" }
        }.take(400_000)
        else -> pasted
    }

    fun runFineTune(base: InstalledModel, source: String, pasted: String,
                    scope: Int, epochs: Int, lr: Float, nCtx: Int) {
        if (training || streaming) { status = "Generation/training already running."; return }
        val corpus = trainCorpus(source, pasted)
        if (corpus.length < 2000) {
            status = "Training corpus too small (${corpus.length} chars). " +
                "Distill more into the KB first, or paste more text."
            return
        }
        if (scope > 0 && !base.file.name.contains("F32", ignoreCase = true)) {
            status = "Scope beyond norms needs an F32 base (only F32 tensors train). " +
                "Download SmolLM2-360M F32 from Models, or use Norms-only on this model."
            return
        }
        training = true
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
            .format(java.util.Date())
        val out = java.io.File(store.modelsDir,
            base.name + "-ft-" + listOf("norms","last2","last4","last8","full")[scope] +
            "-" + stamp + ".gguf")
        trainNote = "Training ${base.name} on ${corpus.length} chars ($source), " +
            "scope=${listOf("norms","last2","last4","last8","full")[scope]}, ctx=$nCtx, epochs=$epochs, lr=$lr. " +
            "Inference model unloaded to free RAM."
        viewModelScope.launch {
            unloadModel()
            val progressJob = launch {
                while (training) {
                    trainProgress = runCatching {
                        val o = org.json.JSONObject(NativeBridge.nativeTrainProgress())
                        val done = o.optInt("done"); val total = o.optInt("total")
                        if (total > 0) "step $done/$total this epoch" else "starting…"
                    }.getOrDefault("")
                    kotlinx.coroutines.delay(1000)
                }
            }
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    NativeBridge.nativeTrain(base.file.absolutePath, corpus,
                        out.absolutePath, nCtx, epochs, lr, scope, config.threads, 0)
                }.getOrElse { "{\"ok\":false,\"error\":\"${it.message}\"}" }
            }
            training = false
            progressJob.cancel()
            val o = runCatching { org.json.JSONObject(result) }.getOrNull()
            if (o?.optBoolean("ok") == true) {
                installed.clear(); installed.addAll(runCatching { store.installedModels() }.getOrDefault(emptyList()))
                val epochsArr = o.optJSONArray("epochs")
                val curve = (0 until (epochsArr?.length() ?: 0)).joinToString(" · ") { i ->
                    val e = epochsArr!!.optJSONObject(i)
                    "e${e.optInt("epoch")} loss ${"%.3f".format(e.optDouble("loss"))} " +
                    "acc ${"%.1f".format(e.optDouble("acc") * 100)}% val ${"%.3f".format(e.optDouble("valLoss"))}"
                }
                trainNote = "Fine-tune saved: ${out.name} · ${o.optInt("trainableTensors")} tensors / " +
                    "${o.optLong("trainableParams") / 1_000_000}M params · ${o.optInt("tokens")} tokens · " +
                    "${o.optInt("datapoints")} datapoints · ${"%.0f".format(o.optDouble("seconds"))}s\n$curve\n" +
                    "Load it from Models and compare against the base (same prompt, ABBA)."
                saveToKb("Fine-tune run ${out.name}", trainNote, "On-device training", quiet = true)
            } else {
                trainNote = "Fine-tune failed: ${o?.optString("error") ?: result}"
            }
            status = trainNote.lineSequence().first()
            PawLog.add(trainNote)
        }
    }
    // Skill acquisition (v1.6.0): directive -> curriculum -> KB -> self-quiz -> reteach

    fun loadSkills() { skills.clear(); skills.addAll(store.loadSkills()) }
    private fun persistSkills() = store.saveSkills(skills)

    fun runSkillBuild(directive: String, reteachRounds: Int = 1) {
        if (skillRunning || streaming || training) { status = "Generation already running."; return }
        if (directive.isBlank()) { status = "Give PAW a directive, e.g. 'Teach yourself Rust for embedded systems'."; return }
        skillRunning = true
        viewModelScope.launch {
            skillNote = "Designing curriculum for: $directive"
            val (currText, currStats) = generate(SkillBuilder.curriculumPrompt(directive), config) {}
            if (!currStats.ok || currText.isBlank()) {
                skillRunning = false; skillNote = "Curriculum failed: ${currStats.error}"; status = skillNote
                return@launch
            }
            val (title, modules) = SkillBuilder.parseCurriculum(currText)
            if (modules.isEmpty()) {
                skillRunning = false
                skillNote = "Teacher did not emit a parseable curriculum. Try rephrasing the directive."
                status = skillNote; return@launch
            }
            val skill = SkillRecord(directive = directive, title = title,
                modules = modules.map { it.title })
            skills.add(0, skill); persistSkills()
            var entries = 0
            modules.forEachIndexed { i, module ->
                skillNote = "Learning module ${i + 1}/${modules.size}: ${module.title}"
                val (text, stats) = generate(
                    SkillBuilder.modulePrompt(title, module, Knowledge.contextBlock(module.title, 3)),
                    config) {}
                if (stats.ok && text.isNotBlank()) {
                    val items = Distill.parseKb(text, "Skill · $title")
                        .ifEmpty { listOf(KbProposal("$title: ${module.title}", text, "Skill · $title")) }
                    items.forEach { item ->
                        if (config.teacherAutoAccept) {
                            if (saveToKb(item.title, item.body, item.source, quiet = true)) {
                                entries++; skill.docs.add(item.docName())
                            }
                        } else { pendingKb.add(item); skill.pendingEntries++ }
                    }
                }
            }
            skill.kbEntries = entries
            // Self-quiz loop: teacher asks, PAW answers from its KB, teacher grades, gaps reteach.
            var round = 0
            var mastery = 0.0
            if (!modelLoaded) {
                skillNote = "Skill saved without mastery score: load an on-device model " +
                    "so the self-quiz measures the edge model, not the teacher."
                persistSkills(); skillRunning = false; status = skillNote
                PawLog.add(skillNote); return@launch
            }
            skill.answeringModel = activeModel?.name ?: "on-device model"
            while (round <= reteachRounds) {
                skillNote = "Self-quiz round ${round + 1}: generating questions…"
                val (quizText, quizStats) = generate(
                    SkillBuilder.quizPrompt(title, skill.modules), config) {}
                val quiz = if (quizStats.ok) SkillBuilder.parseQuiz(quizText) else emptyList()
                if (quiz.isEmpty()) { skillNote = "Quiz generation failed; skill saved without mastery score."; break }
                var total = 0.0
                val gaps = mutableListOf<String>()
                quiz.forEachIndexed { qi, (q, expected) ->
                    skillNote = "Self-quiz round ${round + 1}: answering ${qi + 1}/${quiz.size} from KB…"
                    val ctx = Knowledge.contextBlock(q, 4)
                    val (answer, aStats) = generateLocal(listOf(
                        ChatMessage("system", "Answer from the retrieved knowledge. Cite [S#].\n" + ctx),
                        ChatMessage("user", q)), config)
                    val (gradeText, _) = generate(
                        SkillBuilder.gradePrompt(q, expected, if (aStats.ok) answer else ""), config) {}
                    val score = SkillBuilder.parseScore(gradeText)
                    total += score
                    if (score < 0.7) gaps += q
                }
                mastery = total / quiz.size
                skill.mastery = mastery; skill.iterations = round + 1
                skill.updatedAt = System.currentTimeMillis(); persistSkills()
                skillNote = "Round ${round + 1} mastery ${"%.0f".format(mastery * 100)}% " +
                    "(${quiz.size} questions, ${gaps.size} gaps, answered on-device by ${skill.answeringModel})"
                if (gaps.isEmpty() || round == reteachRounds) break
                gaps.forEach { q ->
                    skillNote = "Reteaching gap: ${q.take(60)}"
                    val (text, stats) = generate(Distill.gapPrompt(q), config) {}
                    if (stats.ok) Distill.parseKb(text, "Skill · $title").forEach { item ->
                        if (config.teacherAutoAccept) {
                            if (saveToKb(item.title, item.body, item.source, quiet = true)) {
                                skill.kbEntries++; skill.docs.add(item.docName())
                            }
                        } else { pendingKb.add(item); skill.pendingEntries++ }
                    }
                }
                round++
            }
            persistSkills()
            skillRunning = false
            skillNote = "Skill learned: $title · ${modules.size} modules · ${skill.kbEntries} KB entries" +
                (if (skill.pendingEntries > 0) " (+${skill.pendingEntries} awaiting review)" else "") +
                " · mastery ${"%.0f".format(skill.mastery * 100)}% (on-device: ${skill.answeringModel}) " +
                "after ${skill.iterations} round(s). " +
                "Ask chat about it, or fine-tune on the KB to bake it into weights."
            status = skillNote
            PawLog.add(skillNote)
        }
    }
    fun deleteSkill(skill: SkillRecord) { skills.remove(skill); persistSkills() }

    // AGIE generative UI (v1.7.0)

    fun loadWorkspaces() {
        workspaces.clear(); workspaces.addAll(store.loadWorkspaces())
        activeWorkspace = workspaces.firstOrNull()
        workspaceSource = activeWorkspace?.source ?: ""
    }
    private fun persistWorkspaces() = store.saveWorkspaces(workspaces)
    fun openWorkspace(ws: Workspace) { activeWorkspace = ws; workspaceSource = ws.source }
    fun deleteWorkspace(ws: Workspace) {
        workspaces.remove(ws); persistWorkspaces()
        if (activeWorkspace?.id == ws.id) {
            activeWorkspace = workspaces.firstOrNull()
            workspaceSource = activeWorkspace?.source ?: ""
        }
    }
    fun applyWorkspaceSource(source: String) {
        val program = OpenUiParser.parse(source)
        workspaceSource = source
        val ws = activeWorkspace ?: Workspace(title = "Workspace", source = source)
            .also { workspaces.add(0, it); activeWorkspace = it }
        ws.source = source; ws.updatedAt = System.currentTimeMillis()
        persistWorkspaces()
        uiNote = if (program.errors.isEmpty()) "Workspace applied and saved."
            else "Applied with validation notes: ${program.errors.joinToString("; ")}"
    }
    fun loadExampleWorkspace() {
        val src = """
            root = Stack([h, sub, hw, kb, chart, btn])
            h = Heading("PAW Command Workspace")
            sub = Text("Generated interface, rendered natively. Live cards read real device state.")
            hw = HardwareCard()
            kb = KnowledgeCard()
            chart = BarChart("Skill mastery %", ["Rust", "Hempcrete", "Agents"], [72, 58, 81])
            btn = Button("Teach PAW a new skill", "open_tab:knowledge")
        """.trimIndent()
        val ws = Workspace(title = "Example workspace", source = src)
        workspaces.add(0, ws); activeWorkspace = ws; workspaceSource = src
        persistWorkspaces(); uiNote = "Example workspace loaded."
    }
    fun generateWorkspace(prompt: String, modify: Boolean = false) {
        if (uiGenerating || streaming) { status = "Generation already running."; return }
        uiGenerating = true; uiExport = ""
        uiNote = if (modify) "Modifying workspace…" else "Generating workspace…"
        viewModelScope.launch {
            val userText = if (modify && workspaceSource.isNotBlank())
                "Modify this OpenUI Lang workspace per instruction. Output the complete revised program only.\n" +
                "Instruction: $prompt\nCurrent:\n$workspaceSource"
            else "Create a workspace for: $prompt"
            val sb = StringBuilder()
            val msgs = listOf(
                ChatMessage("system", OpenUiParser.systemPrompt()),
                ChatMessage("user", userText))
            val useGrammar = modelLoaded && config.routeMode == "local"
            if (useGrammar) uiNote = "Generating with GBNF grammar constraint (invalid OpenUI is unsamplable)…"
            val (text, stats) = if (useGrammar) {
                val r = engine.generateBlocking(msgs, config, Grammar.openUi()) { piece ->
                    sb.append(piece)
                    val partial = OpenUiParser.parse(sb.toString())
                    if (partial.root != null) workspaceSource = sb.toString()
                }
                r
            } else generate(msgs, config) { piece ->
                sb.append(piece)
                // Progressive rendering: parse the valid prefix as it streams.
                val partial = OpenUiParser.parse(sb.toString())
                if (partial.root != null) workspaceSource = sb.toString()
            }
            uiGenerating = false
            if (!stats.ok || text.isBlank()) {
                uiNote = "Generation failed: ${stats.error}"; status = uiNote; return@launch
            }
            val program = OpenUiParser.parse(text)
            if (program.root == null) {
                uiNote = "Model output had no valid root. Errors: ${program.errors.joinToString("; ")}"
                status = uiNote; return@launch
            }
            val title = prompt.replace(Regex("\\s+"), " ").take(40)
            if (modify && activeWorkspace != null) {
                activeWorkspace!!.source = text
                activeWorkspace!!.updatedAt = System.currentTimeMillis()
            } else {
                val ws = Workspace(title = title, source = text)
                workspaces.add(0, ws); activeWorkspace = ws
            }
            workspaceSource = text
            persistWorkspaces()
            val truncated = stats.generatedTokens >= config.maxTokens
            uiNote = "Workspace saved · ${program.assignments.size} components" +
                (if (truncated) " · TRUNCATED at maxTokens (raise limit or simplify)" else "") +
                if (program.errors.isEmpty()) " · valid"
                else " · notes: ${program.errors.joinToString("; ")}"
            status = uiNote
        }
    }
    fun exportActiveA2Ui() {
        val ws = activeWorkspace ?: run { uiNote = "No workspace to export."; return }
        uiExport = A2UiAdapter.export(ws)
        uiNote = "A2UI export below (createSurface + updateComponents, flat IDs)."
    }
    /** Permission-controlled action dispatcher. Generated UI can only
     *  request allowlisted actions; sensitive ones need user confirmation
     *  (pendingUiAction surfaced in UI status + confirm via confirmUiAction). */
    fun dispatchUiAction(action: String, onNavigate: (String) -> Unit) {
        val kind = action.substringBefore(":")
        val arg = action.substringAfter(":", "")
        when (kind) {
            "toast" -> { uiNote = arg; status = arg }
            "open_tab" -> onNavigate(arg)
            "ask_agent" -> { pendingUiAction = action; uiNote = "Confirm agent request: $arg" }
            "teach_skill" -> { pendingUiAction = action; uiNote = "Confirm skill build: $arg" }
            else -> uiNote = "Blocked unregistered UI action: $kind"
        }
    }
    fun confirmUiAction(onNavigate: (String) -> Unit) {
        val action = pendingUiAction ?: return
        pendingUiAction = null
        val arg = action.substringAfter(":", "")
        when (action.substringBefore(":")) {
            "teach_skill" -> { onNavigate("knowledge"); runSkillBuild(arg) }
            "ask_agent" -> { onNavigate("chat"); uiNote = "Ask in chat: $arg" }
        }
    }
    fun dismissUiAction() { pendingUiAction = null }

    // PAW Mesh bundle exchange (v1.8.0)
    fun exportMeshBundle() {
        uiExport = Mesh.exportBundle("PAW edge node", skills.toList(), workspaces.toList())
        uiNote = "Mesh bundle exported below: KB + skills + workspaces, hash-deduped on import. " +
            "Share it to another PAW/companion node to converge knowledge."
    }
    fun importMeshBundle(json: String) {
        runCatching {
            val stats = Mesh.importBundle(json, skills, workspaces,
                reviewKb = if (config.teacherAutoAccept) null else { doc, text ->
                    pendingKb.add(KbProposal(doc, text, "Mesh import"))
                })
            persistSkills(); persistWorkspaces()
            uiNote = "Mesh import: +${stats.kbAdded} KB docs (${stats.kbSkipped} duplicates skipped), " +
                "+${stats.skillsAdded} skills, +${stats.workspacesAdded} workspaces" +
                if (config.teacherAutoAccept) "." else " (KB docs queued for review)."
        }.onFailure { uiNote = "Mesh import failed: ${it.message}" }
        status = uiNote
    }
    /** Reorder/remove root children (direct manipulation without drag). */
    fun moveRootChild(index: Int, delta: Int) {
        val program = OpenUiParser.parse(workspaceSource)
        val root = program.resolve(program.root ?: return) as? UiValue.Call ?: return
        val children = ((root.args.firstOrNull()?.let { program.resolve(it) })
            as? UiValue.Arr)?.v?.toMutableList() ?: return
        val target = index + delta
        if (index !in children.indices || target !in children.indices) return
        val item = children.removeAt(index); children.add(target, item)
        rewriteRoot(children)
    }
    fun removeRootChild(index: Int) {
        val program = OpenUiParser.parse(workspaceSource)
        val root = program.resolve(program.root ?: return) as? UiValue.Call ?: return
        val children = ((root.args.firstOrNull()?.let { program.resolve(it) })
            as? UiValue.Arr)?.v?.toMutableList() ?: return
        if (index !in children.indices) return
        children.removeAt(index); rewriteRoot(children)
    }
    private fun rewriteRoot(children: List<UiValue>) {
        val names = children.mapNotNull { (it as? UiValue.Ref)?.name }
        if (names.size != children.size) { uiNote = "Reorder needs named root children."; return }
        val lines = workspaceSource.lines().toMutableList()
        val rootIdx = lines.indexOfFirst { it.trimStart().startsWith("root =") }
        if (rootIdx < 0) return
        lines[rootIdx] = "root = Stack([${names.joinToString(", ")}])"
        applyWorkspaceSource(lines.joinToString("\n"))
    }
    fun rootChildNames(): List<String> {
        val program = OpenUiParser.parse(workspaceSource)
        val root = program.resolve(program.root ?: return emptyList()) as? UiValue.Call
            ?: return emptyList()
        val children = (root.args.firstOrNull()?.let { program.resolve(it) }
            as? UiValue.Arr)?.v ?: return emptyList()
        return children.map { (it as? UiValue.Ref)?.name ?: "inline" }
    }

    /** Self-consistency voting, wired: 3 local samples, majority pick,
     *  agreement stamped. Local-only so the vote measures the edge model. */
    fun voteAnswer(question: String) {
        if (uiGenerating) return
        if (!modelLoaded) { uiNote = "Vote needs a loaded on-device model."; return }
        uiGenerating = true; uiNote = "Voting ×3 on-device…"
        viewModelScope.launch {
            val ctx = Knowledge.contextBlock(question)
            val msgs = listOf(
                ChatMessage("system", "Answer from the retrieved knowledge. Cite [S#].\n$ctx"),
                ChatMessage("user", question))
            val answers = mutableListOf<String>()
            repeat(3) {
                val (text, stats) = generateLocal(msgs,
                    config.copy(temperature = 0.7f, maxTokens = 320))
                if (stats.ok && text.isNotBlank()) answers += text.trim()
            }
            uiGenerating = false
            if (answers.isEmpty()) { uiNote = "Vote failed: no valid samples."; return@launch }
            val (pick, agreement) = SelfConsistency.pickMajority(answers)
            uiExport = pick
            uiNote = "Vote ×${answers.size} · agreement ${"%.0f".format(agreement * 100)}% " +
                "(on-device: ${activeModel?.name ?: "local model"})"
            status = uiNote
        }
    }

    // LLM Training Lab (v1.9.0)
    var syntheticDataset by mutableStateOf(""); private set
    var trainLabNote by mutableStateOf(""); private set
    fun generateSyntheticDataset(topic: String) {
        if (topic.isBlank() || distillRunning) return
        distillRunning = true; trainLabNote = "Generating synthetic SFT data for: $topic…"
        viewModelScope.launch {
            val all = mutableListOf<Pair<String, String>>()
            repeat(3) {
                val (text, stats) = generate(TrainLab.syntheticPrompt(topic), config) {}
                if (stats.ok) all += TrainLab.parseQa(text)
            }
            distillRunning = false
            if (all.isEmpty()) {
                trainLabNote = "No parseable Q/A pairs returned. Try again or check route/model."
                return@launch
            }
            val formatted = TrainLab.sftFormat(all)
            val (prepared, ds) = TrainLab.prepare(formatted)
            syntheticDataset = prepared
            trainLabNote = "Synthetic dataset ready: ${all.size} Q/A pairs · " +
                "~${ds.estTokens} tokens · ${ds.duplicatesRemoved} duplicates removed. " +
                "Train with corpus 'Synthetic SFT' + SFT recipe."
            status = trainLabNote
        }
    }
    fun datasetStatsFor(source: String, pasted: String): String {
        val corpus = trainCorpus(source, pasted)
        val (_, ds) = TrainLab.prepare(corpus)
        return "${ds.chars} chars · ~${ds.estTokens} tokens · ${ds.uniqueLines} unique lines · " +
            "${ds.duplicatesRemoved} duplicates"
    }

    /** Gradient-density A/B: same base/data/recipe, ungated vs loss-gated.
     *  Verdict = final valLoss/ppl per datapoint trained. */
    fun runGradientDensityExperiment(base: InstalledModel, source: String, pasted: String,
                                     scope: Int, epochs: Int, lr: Float, nCtx: Int) {
        if (training || streaming) { status = "Training already running."; return }
        val corpus = trainCorpus(source, pasted)
        if (corpus.length < 4000) {
            trainLabNote = "Experiment needs >=4000 chars corpus (have ${corpus.length})."
            return
        }
        if (scope > 0 && !base.file.name.contains("F32", ignoreCase = true)) {
            trainLabNote = "Scope beyond norms needs F32 base, or use Norms-only."
            return
        }
        training = true
        trainLabNote = "Gradient-density A/B running: ungated first, then loss-gated. " +
            "Same base, data, recipe. Keep plugged in."
        viewModelScope.launch {
            unloadModel()
            suspend fun runOnce(mask: Int, suffix: String): org.json.JSONObject? {
                val out = java.io.File(store.modelsDir, base.name + suffix + ".gguf")
                val result = withContext(Dispatchers.Default) {
                    runCatching { NativeBridge.nativeTrain(base.file.absolutePath, corpus,
                        out.absolutePath, nCtx, epochs, lr, scope, config.threads, mask) }
                        .getOrElse { "{\"ok\":false,\"error\":\"${it.message}\"}" }
                }
                return runCatching { org.json.JSONObject(result) }.getOrNull()
            }
            val ungated = runOnce(0, "-exp-ungated")
            trainLabNote = "Ungated done. Running loss-gated…"
            val gated = runOnce(1, "-exp-gated")
            training = false
            fun finalVal(o: org.json.JSONObject?): Double {
                val arr = o?.optJSONArray("epochs") ?: return Double.NaN
                return if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)
                    .optDouble("valLoss", Double.NaN) else Double.NaN
            }
            val uv = finalVal(ungated); val gv = finalVal(gated)
            val kept = gated?.optInt("keptDatapoints") ?: 0
            val total = gated?.optInt("datapoints") ?: 0
            trainLabNote = "Gradient-density A/B verdict:\n" +
                "Ungated: valLoss ${"%.3f".format(uv)} (ppl ${"%.1f".format(kotlin.math.exp(uv))}) " +
                "on $total datapoints\n" +
                "Gated: valLoss ${"%.3f".format(gv)} (ppl ${"%.1f".format(kotlin.math.exp(gv))}) " +
                "on $kept/$total datapoints (band p20-p90, mean loss " +
                "${"%.2f".format(gated?.optDouble("gateMeanLoss") ?: 0.0)})\n" +
                when {
                    uv.isNaN() || gv.isNaN() -> "Inconclusive: a run failed — check logs."
                    gv < uv -> "GATED WINS: lower valLoss training on fewer datapoints. " +
                        "Gradient density is real on this data/base."
                    else -> "Ungated wins or ties here. Gating did not help this data/base — " +
                        "recorded honestly; try larger corpus or wider band."
                }
            status = trainLabNote
            installed.clear(); installed.addAll(
                runCatching { store.installedModels() }.getOrDefault(emptyList()))
        }
    }

    /** Image chat via libmtmd vision pair (SmolVLM-class). */
    fun sendVisionChat(text: String, agent: Agent, image: Attachment) {
        val mmproj = installed.firstOrNull { it.file.name.startsWith("mmproj-", true) }
        val visionModel = installed.firstOrNull {
            it.file.name.contains("SmolVLM", true) && !it.file.name.startsWith("mmproj-", true)
        }
        if (mmproj == null || visionModel == null) {
            status = "Vision pair not installed. Models tab: download SmolVLM2 500M Vision " +
                "+ its mmproj (or the 256M pair), then attach the image again."
            return
        }
        val conv = activeConversation ?: run { newConversation(agent.id); activeConversation!! }
        if (conv.messages.isEmpty()) conv.title = text.take(48)
        conv.messages += ChatMessage("user", "🖼 ${image.name}\n$text")
        val assistant = ChatMessage("assistant", "")
        conv.messages += assistant
        persistConversations()
        streaming = true
        genJob = viewModelScope.launch {
            unloadModel()
            val prompt = text.ifBlank { "Describe this image in detail." }
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    NativeBridge.nativeVision(visionModel.file.absolutePath,
                        mmproj.file.absolutePath, image.bytes, prompt,
                        config.maxTokens, config.threads) { piece ->
                        assistant.content += piece; bump(conv)
                    }
                }.getOrElse { "{\"ok\":false,\"error\":\"${it.message}\"}" }
            }
            streaming = false
            chatAttachments.remove(image)
            val o = runCatching { org.json.JSONObject(result) }.getOrNull()
            if (o?.optBoolean("ok") == true) {
                assistant.content += "\n\n[vision · ${visionModel.name} · " +
                    "${o.optInt("generatedTokens")} tok · " +
                    "${"%.1f".format(o.optDouble("tokensPerSec"))} tok/s · TTFT " +
                    "${"%.0f".format(o.optDouble("ttftMs"))} ms]"
            } else {
                assistant.content = "Vision failed: ${o?.optString("error") ?: result}"
            }
            persistConversations()
        }
    }

    fun addChatAttachment(uri: android.net.Uri) {
        viewModelScope.launch {
            val att = withContext(Dispatchers.IO) { readAttachment(uri) }
            if (att != null) {
                chatAttachments += att
                status = "Attached ${att.name}" +
                    if (att.isImage) " (image: no vision model yet)" else " (${att.text.length} chars)"
            } else status = "Could not read that file."
        }
    }

    private fun readAttachment(uri: android.net.Uri): Attachment? = runCatching {
        val resolver = appContext.contentResolver
        val name = resolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
        } ?: uri.lastPathSegment ?: "file"
        val type = resolver.getType(uri) ?: ""
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (type.startsWith("image/")) return Attachment(name, "", true, bytes)
        val text = if (name.endsWith(".docx", true)) runCatching {
            var xml = ""
            java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (e.name == "word/document.xml") {
                        xml = zip.readBytes().toString(Charsets.UTF_8); break
                    }
                    e = zip.nextEntry
                }
            }
            xml.replace(Regex("<w:p[ >]"), "\n<w:p ").replace(Regex("<[^>]+>"), "")
        }.getOrDefault("")
        else String(bytes.take(512_000).toByteArray(), Charsets.UTF_8)
        Attachment(name, text, false)
    }.getOrNull()

    fun importForgeFile(uri: android.net.Uri) {
        val project = forgeProject ?: run { status = "Open a Forge project first."; return }
        viewModelScope.launch {
            val att = withContext(Dispatchers.IO) { readAttachment(uri) }
            if (att != null && !att.isImage) {
                Forge.writeText(project, att.name, att.text)
                forgeFiles.clear()
                forgeFiles.addAll(Forge.listFiles(project).map { it.relativeTo(project).path })
                status = "Imported ${att.name} into ${project.name}."
            } else status = "Only text/code files import into Forge projects."
        }
    }

    fun writeExport(uri: android.net.Uri, bytes: ByteArray, label: String) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                }.isSuccess
            }
            status = if (ok) "Exported $label (${bytes.size / 1024} KB)." else "Export failed."
        }
    }

    fun forgeZipBytes(): ByteArray? = forgeProject?.let { DevTeam.zipProject(it) }

    /** Full-stack dev team: 6 sequential roles into a new Forge project. */
    fun runDevTeam(spec: String) {
        if (devTeamRunning || streaming) { status = "Team already running."; return }
        if (spec.isBlank()) { devTeamNote = "Describe the application to build."; return }
        devTeamRunning = true
        val slug = spec.lowercase().replace(Regex("[^a-z0-9]+"), "-").take(32).trim('-')
        val project = java.io.File(Forge.projectsDir(store.root), "devteam-$slug")
            .apply { mkdirs() }
        devTeamNote = "Dev team started: ${DevTeam.roles.joinToString(" → ") { it.name }}"
        viewModelScope.launch {
            var filesWritten = 0
            for (role in DevTeam.roles) {
                devTeamNote = "${role.name} working… ($filesWritten files so far)"
                val existing = Forge.listFiles(project).map { it.relativeTo(project).path }
                val (reply, _) = generate(listOf(
                    ChatMessage("system", "You are a senior ${role.name}. " +
                        "Output only <<<FILE>>> blocks."),
                    ChatMessage("user", DevTeam.rolePrompt(role, spec, existing))),
                    config) { }
                if (reply.isBlank()) {
                    devTeamNote = "${role.name} produced nothing (no model/route?). " +
                        "Check Sovereign keys or load a local model, then re-run."
                    break
                }
                val changes = ChangeSets.parse(reply)
                changes.forEach { ch ->
                    if (ChangeSets.apply(project, ch).isSuccess) filesWritten++
                }
                if (changes.isEmpty()) saveToKb("devteam/${role.name}-notes",
                    reply, "dev-team ${role.name} output (unparsed)")
            }
            devTeamRunning = false
            refreshForgeProjects()
            openForgeProject(project)
            devTeamNote = "Dev team done: $filesWritten files in ${project.name}. " +
                "Review in Forge, then Export ZIP for a deployment-ready package."
            status = devTeamNote
        }
    }

    /** Chat-driven teaching: teacher generates synthetic SFT data on a topic,
     *  then the local model fine-tunes on it. "Teach the local model to X". */
    fun teachLocalModel(topic: String) {
        if (training || streaming) { status = "Busy — wait for current work."; return }
        val base = installed.firstOrNull { it.file.name.contains("F32", true) }
            ?: installed.firstOrNull()
        if (base == null) {
            status = "No local model installed. Download one from Models first " +
                "(SmolLM2-360M F32 recommended for training)."
            return
        }
        status = "Teaching local model: $topic — generating teacher dataset first…"
        viewModelScope.launch {
            generateSyntheticDataset(topic)
            // wait for dataset generation to finish
            var waited = 0
            while (syntheticDataset.isBlank() && waited < 120) {
                kotlinx.coroutines.delay(2000); waited++
            }
            if (syntheticDataset.length < 2000) {
                status = "Teacher dataset too small to train (${syntheticDataset.length} chars). " +
                    "Check Sovereign/Gemini route and try again."
                return@launch
            }
            val scope = if (base.file.name.contains("F32", true)) 2 else 0
            status = "Dataset ready (${syntheticDataset.length} chars). Fine-tuning " +
                "${base.name} (scope=$scope) on '$topic'…"
            runFineTune(base, "synthetic", "", scope, 2,
                if (scope == 0) 1e-3f else 5e-5f, 256)
        }
    }

    fun cancelFineTune() {
        if (training) { NativeBridge.nativeTrainCancel(); trainNote = "Cancelling after current epoch…" }
    }

    fun runBenchmarkUi() {
        if (!engine.isLoaded) { status = "Load a model before benchmarking."; return }
        busy = true; status = "Benchmarking (measured, greedy, 160 tokens)…"
        viewModelScope.launch {
            val r = runCatching { benchmarkInternal() }
            busy = false
            status = r.fold({ "Benchmark: ${"%.1f".format(it.tokensPerSec)} tok/s · TTFT ${"%.0f".format(it.ttftMs)} ms · thermal ${it.thermal}" },
                { "Benchmark failed: ${it.message}" })
        }
    }

    /** Controlled self-optimization: benchmark thread counts, recommend, apply only on tap. */
    fun runOptimizer() {
        val m = activeModel
        if (m == null) { status = "Select/load a model before optimizing."; return }
        busy = true; optimizerReport = "Benchmarking thread counts on your silicon…"
        viewModelScope.launch {
            val report = StringBuilder()
            val original = config.copy()
            var bestThreads = original.threads; var bestTps = -1.0
            for (threads in listOf(2, 3, 4, 6)) {
                val hw = Hardware.probe(appContext)
                if (hw.thermal.startsWith("HOT") || hw.thermal.startsWith("CRITICAL")) {
                    report.appendLine("Stopped at $threads threads: thermal ${hw.thermal}. Let the phone cool.")
                    break
                }
                val err = withContext(Dispatchers.IO) { engine.load(m.file, original, threads, original.ctx) }
                if (err.isNotEmpty()) { report.appendLine("$threads threads: load failed ($err)"); continue }
                val r = runCatching { benchmarkInternal() }.getOrNull()
                if (r != null) {
                    report.appendLine("$threads threads: ${"%.1f".format(r.tokensPerSec)} tok/s · TTFT ${"%.0f".format(r.ttftMs)} ms · ${r.thermal}")
                    if (r.tokensPerSec > bestTps) { bestTps = r.tokensPerSec; bestThreads = threads }
                }
            }
            // Restore original configuration (rollback) until user applies.
            withContext(Dispatchers.IO) { engine.load(m.file, original, original.threads, original.ctx) }
            report.appendLine("Recommendation: $bestThreads threads (${"%.1f".format(bestTps)} tok/s measured). " +
                "Original ${original.threads}-thread config restored — tap Apply to keep the recommendation.")
            optimizerReport = report.toString()
            busy = false; status = "Optimizer finished. Recommendation: $bestThreads threads."
            pendingOptimizerThreads = bestThreads
        }
    }
    var pendingOptimizerThreads by mutableStateOf<Int?>(null); private set
    fun applyOptimizer() {
        val t = pendingOptimizerThreads ?: return
        updateConfig { it.threads = t; it.profile = Profile.CUSTOM }
        activeModel?.let { loadModel(it) }
        status = "Applied $t threads (reversible in Hardware → profile)."
    }

    fun toggleApi() {
        if (apiRunning) {
            server.stop(); apiRunning = false; status = "Local API stopped."
            if (!engine.isLoaded) InferenceService.stop(appContext)
        } else {
            val msg = server.start(config.apiPort)
            apiRunning = server.running; status = msg +
                if (config.apiToken.isBlank()) " No bearer token set — localhost only, set one in Developer." else " Bearer token required."
            if (apiRunning) InferenceService.start(appContext)
        }
    }
}
