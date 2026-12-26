package com.ecogreen.paw.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ecogreen.paw.PawViewModel
import com.ecogreen.paw.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PawField(value: String, onChange: (String) -> Unit, label: String,
                     modifier: Modifier = Modifier, singleLine: Boolean = false,
                     password: Boolean = false) {
    OutlinedTextField(value, onChange, modifier, label = { Text(label, color = Mist) },
        singleLine = singleLine, maxLines = if (singleLine) 1 else 6,
        visualTransformation = if (password) androidx.compose.ui.text.input.PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Snow, unfocusedTextColor = Snow,
            focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
            focusedContainerColor = Panel, unfocusedContainerColor = Panel))
}

@Composable
private fun ToggleRow(label: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Snow, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = Mist, fontSize = 11.sp)
        }
        Switch(checked, onChange, colors = SwitchDefaults.colors(
            checkedThumbColor = Ink, checkedTrackColor = Teal,
            uncheckedThumbColor = Mist, uncheckedTrackColor = Panel2))
    }
}

@Composable
fun AgentsScreen(vm: PawViewModel) {
    var objective by remember { mutableStateOf("") }
    var leadId by remember { mutableStateOf("general") }
    var editing by remember { mutableStateOf<Agent?>(null) }
    val lead = vm.agents.firstOrNull { it.id == leadId } ?: vm.agents.first()

    LazyColumn(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionTitle("Agent Studio", "Sequential multi-agent orchestration — one resident model, explicit tool permissions.")
            Spacer(Modifier.height(10.dp))
            PawField(objective, { objective = it }, "Objective for the agent team", Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                vm.agents.forEach { a ->
                    FilterChip(selected = leadId == a.id, onClick = { leadId = a.id },
                        label = { Text("Lead: ${a.name}", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Teal,
                            selectedLabelColor = Ink, containerColor = Panel2, labelColor = Mist))
                }
            }
            ToggleRow("Allow HTTP GET tool", "Agents may fetch public HTTPS pages when their tool list includes http_get. Off = blocked.",
                vm.httpConfirmed) { vm.httpConfirmed = it }
            PawButton(if (vm.agentRunning) "Running…" else "Run workflow",
                enabled = !vm.agentRunning && objective.isNotBlank() && vm.modelLoaded,
                modifier = Modifier.fillMaxWidth()) { vm.runAgentWorkflow(objective.trim(), lead) }
            if (!vm.modelLoaded) Text("Load a model first — agents run on the resident local model.", color = Amber, fontSize = 12.sp)
        }
        items(vm.agentSteps) { step ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row { Chip(step.agent, Lime); Spacer(Modifier.width(8.dp))
                    Text(step.task, color = Snow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                if (step.output.isNotBlank()) Text(step.output, color = Snow, fontSize = 13.sp, lineHeight = 19.sp)
                else Text("Working…", color = Mist, fontSize = 12.sp)
                if (step.stats.isNotBlank()) Text(step.stats, color = Mist, fontSize = 10.sp)
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Agents", color = Snow, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                GhostButton("New agent") {
                    val a = Agent(newId(), "New Agent", "Custom role", "You are a helpful local assistant.")
                    vm.agents += a; vm.persistAgents(); editing = a
                }
            }
        }
        items(vm.agents) { a ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.name, color = Snow, fontWeight = FontWeight.Bold)
                        Text("${a.role} · ${a.runs} runs · tools: ${a.tools.joinToString().ifBlank { "none" }}",
                            color = Mist, fontSize = 11.sp)
                        Text(a.systemPrompt, color = Mist, fontSize = 12.sp, maxLines = 3)
                    }
                    IconButton(onClick = { editing = a }) { Icon(Icons.Default.Edit, "Edit", tint = Teal) }
                    if (vm.agents.size > 1) IconButton(onClick = { vm.agents.remove(a); vm.persistAgents() }) {
                        Icon(Icons.Default.DeleteOutline, "Delete", tint = Rose)
                    }
                }
            }
        }
    }

    editing?.let { a ->
        var name by remember(a.id) { mutableStateOf(a.name) }
        var role by remember(a.id) { mutableStateOf(a.role) }
        var prompt by remember(a.id) { mutableStateOf(a.systemPrompt) }
        var tools by remember(a.id) { mutableStateOf(a.tools.toSet()) }
        var useRag by remember(a.id) { mutableStateOf(a.useRag) }
        var useMemory by remember(a.id) { mutableStateOf(a.useMemory) }
        AlertDialog(onDismissRequest = { editing = null }, containerColor = Panel,
            title = { Text("Edit agent", color = Snow) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PawField(name, { name = it }, "Name", Modifier.fillMaxWidth(), singleLine = true)
                    PawField(role, { role = it }, "Role", Modifier.fillMaxWidth(), singleLine = true)
                    PawField(prompt, { prompt = it }, "System instructions", Modifier.fillMaxWidth())
                    ToggleRow("Use knowledge (RAG)", "Inject retrieved local chunks with citations.", useRag) { useRag = it }
                    ToggleRow("Use memories", "Inject user-approved long-term memories.", useMemory) { useMemory = it }
                    Text("Tool permissions", color = Snow, fontWeight = FontWeight.Bold)
                    Tools.catalog.forEach { (tool, desc) ->
                        ToggleRow(tool, desc, tool in tools) { on ->
                            tools = if (on) tools + tool else tools - tool
                        }
                    }
                    Text("No shell tool exists. Destructive actions are not exposed to agents.",
                        color = Amber, fontSize = 11.sp)
                }
            },
            confirmButton = {
                PawButton("Save") {
                    a.name = name; a.role = role; a.systemPrompt = prompt
                    a.tools = tools.toMutableSet(); a.useRag = useRag; a.useMemory = useMemory
                    val idx = vm.agents.indexOf(a); if (idx >= 0) vm.agents[idx] = a
                    vm.persistAgents(); editing = null
                }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel", color = Mist) } })
    }
}

@Composable
fun HardwareScreen(vm: PawViewModel) {
    val hw = vm.hardware
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionTitle("Hardware Optimization", "Topology measured from sysfs — core tiers by max frequency, never assumed by index.")
        if (hw == null) { Text("Probing…", color = Mist); return@Column }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("${hw.manufacturer} ${hw.model}", color = Snow, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(hw.summary(), color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(6.dp))
            Text("Process PSS: ${hw.processPssKb / 1024} MB · uptime ${"%.1f".format(hw.uptimeH)} h", color = Mist, fontSize = 11.sp)
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("CPU topology (measured)", color = Snow, fontWeight = FontWeight.Bold)
            hw.cores.forEach { c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text("cpu${c.index}", color = Teal, fontSize = 12.sp, modifier = Modifier.width(56.dp))
                    Text(c.tier, color = Snow, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(if (c.maxKhz > 0) "max ${"%.2f".format(c.maxKhz / 1e6)} GHz" else "freq n/a",
                        color = Mist, fontSize = 12.sp)
                }
                if (c.maxKhz > 0) LinearProgressIndicator(
                    { (c.curKhz.toFloat() / c.maxKhz).coerceIn(0f, 1f) },
                    Modifier.fillMaxWidth(), color = Lime, trackColor = Panel2)
            }
            Text("Android does not grant unprivileged apps CPU affinity/frequency control; PAW adapts thread count instead and never touches Samsung thermal limits.",
                color = Mist, fontSize = 11.sp)
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Performance profile", color = Snow, fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Profile.entries.forEach { p ->
                    FilterChip(selected = vm.config.profile == p, onClick = { vm.applyProfile(p) },
                        label = { Text(p.label, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Teal,
                            selectedLabelColor = Ink, containerColor = Panel2, labelColor = Mist))
                }
            }
            Spacer(Modifier.height(8.dp))
            SliderRow("Threads", vm.config.threads.toFloat(), 1f..10f) { v ->
                vm.updateConfig { it.threads = v.toInt(); it.profile = Profile.CUSTOM } }
            SliderRow("Context", vm.config.ctx.toFloat(), 512f..16384f, 15) { v ->
                vm.updateConfig { it.ctx = (v.toInt() / 512) * 512; it.profile = Profile.CUSTOM } }
            SliderRow("Batch", vm.config.batch.toFloat(), 64f..2048f, 30) { v ->
                vm.updateConfig { it.batch = (v.toInt() / 64) * 64; it.profile = Profile.CUSTOM } }
            SliderRow("Max tokens", vm.config.maxTokens.toFloat(), 64f..2048f, 30) { v ->
                vm.updateConfig { it.maxTokens = v.toInt() } }
            SliderRow("Temperature", vm.config.temperature, 0f..1.5f) { v ->
                vm.updateConfig { it.temperature = v } }
            SliderRow("Battery floor %", vm.config.batteryFloorPct.toFloat(), 5f..50f) { v ->
                vm.updateConfig { it.batteryFloorPct = v.toInt() } }
            Text("Changes apply on next model load. Thermal/battery guardrails may cap threads/context — the cap is shown, never silent.",
                color = Mist, fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PawButton("Reload model with settings", Modifier.weight(1f), enabled = vm.activeModel != null) {
                    vm.activeModel?.let { vm.loadModel(it) } }
                GhostButton("Benchmark", Modifier.weight(1f)) { vm.runBenchmarkUi() }
            }
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Memory budget", color = Snow, fontWeight = FontWeight.Bold)
            Text("Free ${fmtBytes(hw.availRam)} of ${fmtBytes(hw.totalRam)}. RAM Plus is swap, not RAM — PAW budgets against physical free memory only.",
                color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            vm.installed.forEach { m ->
                Text("${m.name}: est. peak ${fmtBytes(Catalog.estimatePeakBytes(m.bytes, vm.config.ctx))} — " +
                    Catalog.verdict(m.bytes, vm.config.ctx, hw.availRam), color = Teal, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>,
                      steps: Int = 0, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Mist, fontSize = 12.sp, modifier = Modifier.width(110.dp))
        Slider(value, onChange, Modifier.weight(1f), valueRange = range, steps = steps,
            colors = SliderDefaults.colors(thumbColor = Teal, activeTrackColor = Teal, inactiveTrackColor = Panel2))
        Text(if (value < 2f && label == "Temperature") "%.2f".format(value) else value.toInt().toString(),
            color = Snow, fontSize = 12.sp, modifier = Modifier.width(48.dp))
    }
}

@Composable
fun KnowledgeScreen(vm: PawViewModel, onImport: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Knowledge.Hit>>(emptyList()) }
    var newMemory by remember { mutableStateOf("") }
    var memoryKind by remember { mutableStateOf("long-term") }

    LazyColumn(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionTitle("Knowledge Center",
                "Local RAG: chunking + 384-dim hashing-vector retrieval. Lexical-semantic, fully offline — not a neural embedder, and labelled so.")
            Spacer(Modifier.height(10.dp))
            PawButton("Import document (.txt .md .docx .csv code)", Modifier.fillMaxWidth()) { onImport() }
            Spacer(Modifier.height(8.dp))
            Text("${Knowledge.documents.size} documents · ${Knowledge.chunkCount} chunks indexed",
                color = Mist, fontSize = 12.sp)
            Knowledge.documents.forEach { doc ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(doc, color = Snow, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = {
                        Knowledge.remove(doc); Knowledge.persist(vm.store.docsDir)
                        vm.statusHint("Removed $doc from the index.")
                    }) { Icon(Icons.Default.DeleteOutline, "Remove", tint = Rose) }
                }
            }
        }

        item {
            var topic by remember { mutableStateOf("") }
            GlassCard(Modifier.fillMaxWidth()) {
                Text("Recursive self-improvement", color = Snow, fontWeight = FontWeight.Bold)
                Text("Frontier/cloud models (Sovereign Router) or the on-device edge model teach the " +
                    "knowledge base; later local answers cite what they distilled. Gaps the KB cannot " +
                    "answer are logged and filled by teacher runs.",
                    color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                ToggleRow("Auto-distill chat output", "Strong replies (240+ chars, deduped, refusals filtered) are saved to the KB automatically with provenance.",
                    vm.config.autoDistill) { on -> vm.updateConfig { it.autoDistill = on } }
                ToggleRow("Teacher auto-accept", "Teacher entries go straight into the KB. Off = you review each entry first.",
                    vm.config.teacherAutoAccept) { on -> vm.updateConfig { it.teacherAutoAccept = on } }
                PawField(topic, { topic = it }, "Teach a topic (e.g. hempcrete curing chemistry)",
                    Modifier.fillMaxWidth(), singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PawButton(if (vm.distillRunning) "Working…" else "Teach topic",
                        Modifier.weight(1f), enabled = !vm.distillRunning && topic.isNotBlank()) {
                        vm.runTeacher(topic)
                    }
                    GhostButton("Fill KB gaps (${vm.kbGaps.size})", Modifier.weight(1f)) { vm.runGapFill() }
                }
                PawField(vm.config.teacherTopics, { v -> vm.updateConfig { it.teacherTopics = v } },
                    "Recurring teacher topics (comma-separated)", Modifier.fillMaxWidth(), singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Run all topics", Modifier.weight(1f)) { vm.runTeacherTopics() }
                    GhostButton("Reflect & improve", Modifier.weight(1f)) { vm.runReflect() }
                    if (vm.hasRollback) GhostButton("Rollback config", Modifier.weight(1f)) { vm.rollbackConfig() }
                }
                if (vm.distillNote.isNotBlank())
                    Text(vm.distillNote, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
                if (vm.kbGaps.isNotEmpty()) {
                    Text("Open gaps:", color = Snow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    vm.kbGaps.take(8).forEach { Text("· $it", color = Mist, fontSize = 11.sp) }
                }
            }
        }


        item {
            var directive by remember { mutableStateOf("") }
            GlassCard(Modifier.fillMaxWidth()) {
                Text("Teach PAW a skill", color = Snow, fontWeight = FontWeight.Bold)
                Text("Give a directive and PAW builds itself in real time: curriculum → teacher distills " +
                    "each module into the KB → self-quiz from the KB → reteaches its gaps → mastery score. " +
                    "Examples: 'Teach yourself Rust for embedded systems', 'Learn to build event-driven " +
                    "microservice architectures', 'Master hempcrete structural engineering'.",
                    color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                PawField(directive, { directive = it }, "Directive…", Modifier.fillMaxWidth())
                PawButton(if (vm.skillRunning) "Learning…" else "Build this skill",
                    Modifier.fillMaxWidth(), enabled = !vm.skillRunning && directive.isNotBlank()) {
                    vm.runSkillBuild(directive)
                }
                if (vm.skillNote.isNotBlank())
                    Text(vm.skillNote, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
                vm.skills.forEach { skill ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(skill.title, color = Snow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("mastery ${"%.0f".format(skill.mastery * 100)}%" +
                                (if (skill.answeringModel.isNotBlank()) " (on-device: ${skill.answeringModel})" else "") +
                                " · ${skill.modules.size} modules · ${skill.kbEntries} KB entries" +
                                (if (skill.pendingEntries > 0) " (+${skill.pendingEntries} pending review)" else "") +
                                " · ${skill.iterations} round(s)",
                                color = Mist, fontSize = 11.sp)
                            Text(skill.modules.joinToString(" → "), color = Mist, fontSize = 11.sp, lineHeight = 15.sp)
                        }
                        IconButton(onClick = { vm.deleteSkill(skill) }) {
                            Icon(Icons.Default.DeleteOutline, "Delete skill", tint = Rose)
                        }
                    }
                }
            }
        }
        item {
            var baseIdx by remember { mutableStateOf(0) }
            var source by remember { mutableStateOf("kb") }
            var scope by remember { mutableStateOf(0) }
            var epochs by remember { mutableStateOf(2f) }
            var pasted by remember { mutableStateOf("") }
            GlassCard(Modifier.fillMaxWidth()) {
                Text("LLM Training Lab — on-device fine-tuning", color = Snow, fontWeight = FontWeight.Bold)
                var synthTopic by remember { mutableStateOf("") }
                PawField(synthTopic, { synthTopic = it },
                    "Synthetic SFT topic (teacher generates Q/A training data)",
                    Modifier.fillMaxWidth(), singleLine = true)
                GhostButton("Generate synthetic dataset", Modifier.fillMaxWidth()) {
                    vm.generateSyntheticDataset(synthTopic)
                }
                if (vm.trainLabNote.isNotBlank())
                    Text(vm.trainLabNote, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
                Text("Real gradient training (llama.cpp training API, AdamW, cross-entropy) on this phone. " +
                    "Only F32 tensors train: Norms-only works on any model; last-layers/full need the " +
                    "SmolLM2-360M F32 base from Models. Output is a new GGUF in Models — compare it " +
                    "against the base before trusting it. Training unloads the chat model and can take " +
                    "minutes; keep the phone plugged in and cool.",
                    color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                if (vm.installed.isEmpty()) {
                    Text("Install a model first (Models tab).", color = Amber, fontSize = 12.sp)
                } else {
                    Text("Base model", color = Snow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        vm.installed.forEachIndexed { i, m ->
                            FilterChip(selected = baseIdx == i, onClick = { baseIdx = i },
                                label = { Text(m.name.take(34), fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Teal,
                                    selectedLabelColor = Ink, containerColor = Panel2, labelColor = Mist))
                        }
                    }
                    Text("Corpus", color = Snow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("kb" to "Knowledge base", "mcax" to "MCA-X gated", "skill" to "Latest skill", "synthetic" to "Synthetic SFT", "chats" to "Chat history", "paste" to "Paste text")
                            .forEach { (id, label) ->
                                FilterChip(selected = source == id, onClick = { source = id },
                                    label = { Text(label, fontSize = 11.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Teal,
                                        selectedLabelColor = Ink, containerColor = Panel2, labelColor = Mist))
                            }
                    }
                    if (source == "paste") PawField(pasted, { pasted = it },
                        "Paste training text (2,000+ chars)", Modifier.fillMaxWidth())
                    Text("Trainable scope", color = Snow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Norms only", "Last 2 layers", "Last 4 layers", "Last 8 layers", "Full model")
                            .forEachIndexed { i, label ->
                                FilterChip(selected = scope == i, onClick = { scope = i },
                                    label = { Text(label, fontSize = 11.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Teal,
                                        selectedLabelColor = Ink, containerColor = Panel2, labelColor = Mist))
                            }
                    }
                    Text("Epochs: ${epochs.toInt()}", color = Mist, fontSize = 12.sp)
                    Slider(epochs, { epochs = it }, valueRange = 1f..6f, steps = 4,
                        colors = SliderDefaults.colors(thumbColor = Teal, activeTrackColor = Teal))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PawButton(if (vm.training) "Training…" else "Start fine-tune",
                            Modifier.weight(1f), enabled = !vm.training) {
                            val base = vm.installed.getOrNull(baseIdx) ?: vm.installed.first()
                            val lr = when (scope) { 0 -> 1e-3f; 4 -> 1e-5f; else -> 5e-5f }
                            vm.runFineTune(base, source, pasted, scope, epochs.toInt(), lr, 256)
                        }
                        GhostButton("Gradient-density A/B", Modifier.weight(1f)) {
                            val base = vm.installed.getOrNull(baseIdx) ?: vm.installed.first()
                            val lr = when (scope) { 0 -> 1e-3f; 4 -> 1e-5f; else -> 5e-5f }
                            vm.runGradientDensityExperiment(base, source, pasted, scope, epochs.toInt(), lr, 256)
                        }
                        if (vm.training) GhostButton("Cancel", Modifier.weight(1f)) { vm.cancelFineTune() }
                    }
                    if (vm.training && vm.trainProgress.isNotBlank())
                        Text(vm.trainProgress, color = Teal, fontSize = 12.sp)
                    if (vm.trainNote.isNotBlank())
                        Text(vm.trainNote, color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }
        if (vm.pendingKb.isNotEmpty()) {
            item { Text("Teacher entries awaiting review", color = Snow, fontWeight = FontWeight.Bold) }
            items(vm.pendingKb.toList()) { entry ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(entry.title, color = Snow, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(entry.source, color = Mist, fontSize = 11.sp)
                    Text(entry.body.take(1200), color = Mist, fontSize = 12.sp, lineHeight = 17.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PawButton("Accept into KB", Modifier.weight(1f)) { vm.acceptKb(entry) }
                        GhostButton("Reject", Modifier.weight(1f)) { vm.rejectKb(entry) }
                    }
                }
            }
        }
        if (vm.proposals.isNotEmpty()) {
            item { Text("Self-improvement proposals — nothing applied until you accept",
                color = Snow, fontWeight = FontWeight.Bold) }
            items(vm.proposals.toList()) { proposal ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(proposal.describe(), color = Snow, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(proposal.rationale.take(900), color = Mist, fontSize = 12.sp, lineHeight = 17.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PawButton("Apply", Modifier.weight(1f)) { vm.applyProposal(proposal) }
                        GhostButton("Reject", Modifier.weight(1f)) { vm.rejectProposal(proposal) }
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PawField(query, { query = it }, "Semantic search", Modifier.weight(1f), singleLine = true)
                Spacer(Modifier.width(8.dp))
                PawButton("Search") { results = Knowledge.search(query, 6) }
            }
        }
        items(results) { hit ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row { Chip(hit.chunk.doc, Teal); Spacer(Modifier.width(8.dp))
                    Text("#${hit.chunk.index} · score ${"%.2f".format(hit.score)}", color = Mist, fontSize = 11.sp) }
                Text(hit.chunk.text, color = Snow, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        item {
            SectionTitle("Memories", "Only what you approve here is injected into agents. Stored locally; delete anytime.")
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("long-term", "project", "preference").forEach { k ->
                    FilterChip(selected = memoryKind == k, onClick = { memoryKind = k },
                        label = { Text(k, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Teal,
                            selectedLabelColor = Ink, containerColor = Panel2, labelColor = Mist))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PawField(newMemory, { newMemory = it }, "Remember this…", Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                PawButton("Save", enabled = newMemory.isNotBlank()) {
                    vm.memories.add(0, MemoryNote(text = newMemory.trim(), kind = memoryKind))
                    vm.persistMemories(); newMemory = ""
                }
            }
        }
        items(vm.memories) { m ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Chip(m.kind, Lime)
                        Text(m.text, color = Snow, fontSize = 13.sp)
                    }
                    IconButton(onClick = { vm.memories.remove(m); vm.persistMemories() }) {
                        Icon(Icons.Default.DeleteOutline, "Delete", tint = Rose)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderRow(vm: PawViewModel, preset: ProviderPreset) {
    val context = LocalContext.current
    var key by remember(preset.id) { mutableStateOf(vm.store.providerKey(preset.id)) }
    var model by remember(preset.id) {
        mutableStateOf(vm.config.providerModels[preset.id] ?: preset.defaultModel)
    }
    val used = vm.usageToday[preset.id] ?: 0
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(preset.name, color = Snow, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(preset.allowance + if (used > 0) " · used today: $used" else "",
                    color = Mist, fontSize = 11.sp, lineHeight = 15.sp)
                Text(preset.note, color = Mist, fontSize = 11.sp, lineHeight = 15.sp)
            }
            Switch(preset.id in vm.config.providerEnabled,
                { on -> vm.setProviderEnabled(preset.id, on) },
                colors = SwitchDefaults.colors(checkedThumbColor = Ink, checkedTrackColor = Teal,
                    uncheckedThumbColor = Mist, uncheckedTrackColor = Panel2))
        }
        if (preset.id == "companion")
            PawField(vm.config.companionUrl, { v -> vm.updateConfig { it.companionUrl = v } },
                "Companion URL (e.g. http://192.168.1.20:8080/v1)", Modifier.fillMaxWidth(), singleLine = true)
        if (preset.id == "cloudflare")
            PawField(vm.config.cloudflareAccountId, { v -> vm.updateConfig { it.cloudflareAccountId = v } },
                "Cloudflare account ID", Modifier.fillMaxWidth(), singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PawField(model, { model = it }, "Model", Modifier.weight(1f), singleLine = true)
            PawField(key, { key = it }, if (preset.keyOptional) "Key (optional)" else "API key",
                Modifier.weight(1f), singleLine = true, password = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("Save", Modifier.weight(1f)) {
                vm.setProviderModel(preset.id, model); vm.saveProviderKey(preset.id, key)
            }
            GhostButton("Test", Modifier.weight(1f)) { vm.testProvider(preset) }
            if (preset.signupUrl.isNotBlank())
                GhostButton("Get key", Modifier.weight(1f)) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(preset.signupUrl)))
                }
        }
    }
}

/**
 * MCA-X cognitive-layer settings: toggle (default OFF), base URL, API key
 * (Keystore Vault slot "mcax", write-only -- a stored key is never shown),
 * and a connection test. Disabled/unconfigured/unreachable = exact local
 * RAG behaviour (fail-open); nothing changes until Stephen configures it.
 */
@Composable
private fun McaXSettingsCard(vm: PawViewModel) {
    var enabled by remember { mutableStateOf(McaX.enabled) }
    var url by remember { mutableStateOf(McaX.baseUrl) }
    var keyInput by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(McaX.hasApiKey) }
    var note by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var reachable by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val urlError = if (url.isBlank()) null else McaX.validateBaseUrl(url)

    GlassCard(Modifier.fillMaxWidth()) {
        Text("MCA-X cognitive layer", color = Snow, fontWeight = FontWeight.Bold)
        Text("Epistemic/provenance-gated memory and guarded evidence from your deployed MCA-X, " +
            "appended to agent/chat context; TrainLab corpus source 'mcax' trains only on " +
            "VERIFIED/OBSERVED records with provenance. Off, unconfigured, or unreachable = " +
            "local RAG exactly as before. Promotion gates are untouched.",
            color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
        ToggleRow("Enable MCA-X grounding",
            "Default off. Takes effect once a valid base URL is saved; failures fall back to local RAG.",
            enabled) { on ->
                enabled = on; McaX.enabled = on; reachable = null
                note = if (on && McaX.baseUrl.isBlank())
                    "Enabled — now save a base URL below to activate grounding."
                else if (on) "MCA-X grounding enabled."
                else "MCA-X grounding off — local RAG only."
            }
        PawField(url, { url = it }, "Base URL (e.g. https://mca.example.com)",
            Modifier.fillMaxWidth(), singleLine = true)
        if (urlError != null) Text(urlError, color = Rose, fontSize = 11.sp)
        PawField(keyInput, { keyInput = it },
            if (hasKey) "API key (saved — leave blank to keep)" else "API key (Keystore-encrypted, never shown)",
            Modifier.fillMaxWidth(), singleLine = true, password = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("Save", Modifier.weight(1f)) {
                val err = if (url.isBlank()) null else McaX.validateBaseUrl(url)
                if (err != null) { note = err; return@GhostButton }
                McaX.baseUrl = url; url = McaX.baseUrl
                if (keyInput.isNotBlank()) { McaX.setApiKey(keyInput.trim()); keyInput = ""; hasKey = true }
                reachable = null
                note = "Saved." + if (hasKey) " API key in Keystore vault." else " No API key saved yet."
                vm.statusHint("MCA-X settings saved.")
            }
            GhostButton(if (testing) "Testing…" else "Test connection", Modifier.weight(1f)) {
                if (testing) return@GhostButton
                if (vm.config.offlineMode) { note = "Offline mode blocks connection tests."; return@GhostButton }
                val err = McaX.validateBaseUrl(url)
                if (err != null) { note = err; return@GhostButton }
                McaX.baseUrl = url; url = McaX.baseUrl
                if (keyInput.isNotBlank()) { McaX.setApiKey(keyInput.trim()); keyInput = ""; hasKey = true }
                testing = true; note = "Testing MCA-X…"
                scope.launch {
                    val result = withContext(Dispatchers.IO) { McaX.testConnection() }
                    testing = false
                    reachable = result.startsWith("Reachable")
                    note = result
                    PawLog.add("MCA-X connection test: $result")
                }
            }
            if (hasKey) GhostButton("Clear key", Modifier.weight(1f)) {
                McaX.clearApiKey(); hasKey = false; keyInput = ""; reachable = null
                note = "API key cleared from Keystore vault."
            }
        }
        Text("Status: " + when {
                !enabled -> "off — local RAG only"
                McaX.baseUrl.isBlank() -> "enabled, not configured (no base URL)"
                reachable == true -> "enabled · configured · reachable"
                reachable == false -> "enabled · configured · unreachable (fail-open to local RAG)"
                else -> "enabled · configured · not tested yet"
            } + if (hasKey) " · key saved" else " · no key",
            color = if (reachable == true) Lime else Teal, fontSize = 12.sp)
        if (note.isNotBlank()) Text(note, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
fun DevScreen(vm: PawViewModel) {
    val context = LocalContext.current
    var cloudKey by remember { mutableStateOf(vm.store.cloudApiKey) }
    var apiToken by remember { mutableStateOf(vm.config.apiToken) }
    var logs by remember { mutableStateOf(PawLog.all()) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionTitle("Developer Console", "Sovereign Router, local API, Termux bridge, logs. Secrets live in Android Keystore.")
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Backend", color = Snow, fontWeight = FontWeight.Bold)
            Text(NativeBridge.initInfo(), color = Mist, fontSize = 12.sp)
            Text("CPU features: ${NativeBridge.cpuFeatures()}", color = Mist, fontSize = 12.sp)
            Text("GPU: disabled by design (CPU-first). KleidiAI: build-time opt-in, see docs.", color = Mist, fontSize = 12.sp)
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Local API (OpenAI-compatible)", color = Snow, fontWeight = FontWeight.Bold)
            Text("Binds 127.0.0.1 only — never your LAN. POST /v1/chat/completions · GET /v1/models · GET /health · GET /v1/system/status",
                color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                PawField(vm.config.apiPort.toString(), { v ->
                    v.toIntOrNull()?.let { port -> vm.updateConfig { it.apiPort = port.coerceIn(1024, 65535) } }
                }, "Port", Modifier.width(120.dp), singleLine = true)
                Spacer(Modifier.width(10.dp))
                PawButton(if (vm.apiRunning) "Stop API" else "Start API") { vm.toggleApi() }
                Spacer(Modifier.width(8.dp))
                if (vm.apiRunning) Chip("127.0.0.1:${vm.config.apiPort}", Lime)
            }
            PawField(apiToken, { apiToken = it }, "Bearer token (optional, Keystore-encrypted)",
                Modifier.fillMaxWidth(), singleLine = true, password = true)
            GhostButton("Save token") {
                vm.updateConfig { it.apiToken = apiToken }
                vm.statusHint(if (apiToken.isBlank()) "API token cleared (localhost only)." else "API token saved to Keystore vault.")
            }
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Sovereign Router — no OpenRouter required", color = Snow, fontWeight = FontWeight.Bold)
            Text("Pools every free tier you hold a key for, in order, with 429 cooldowns, " +
                "then falls back to the on-device model that can never rate-limit. " +
                "Only legs you own (on-device, companion) are truly unlimited; hosted legs are quotas, pooled.",
                color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("sovereign" to "Sovereign", "local" to "Local only", "single" to "Single").forEach { (mode, label) ->
                    GhostButton(if (vm.config.routeMode == mode) "● $label" else label, Modifier.weight(1f)) {
                        vm.updateConfig { it.routeMode = mode }
                    }
                }
            }
            ToggleRow("On-device fallback", "If every hosted leg fails or is spent, answer with the loaded local model instead of erroring.",
                vm.config.localFallback) { on -> vm.updateConfig { it.localFallback = on } }
            Text(Sovereign.headroomNote(vm.sovereignLegs(), vm.usageToday),
                color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
            if (vm.providerNote.isNotBlank())
                Text(vm.providerNote, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
            Providers.presets.forEach { preset -> ProviderRow(vm, preset) }
        }
        McaXSettingsCard(vm)
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Single provider (legacy)", color = Snow, fontWeight = FontWeight.Bold)
            ToggleRow("Enable cloud routing", "When on (and a key+model are set), chat uses the cloud provider instead of the local model. Local remains the default.",
                vm.config.cloudEnabled) { on -> vm.updateConfig { it.cloudEnabled = on } }
            PawField(vm.config.cloudBaseUrl, { v -> vm.updateConfig { it.cloudBaseUrl = v } },
                "Base URL (OpenAI-compatible)", Modifier.fillMaxWidth(), singleLine = true)
            PawField(vm.config.cloudModel, { v -> vm.updateConfig { it.cloudModel = v } },
                "Cloud model id", Modifier.fillMaxWidth(), singleLine = true)
            PawField(cloudKey, { cloudKey = it }, "API key (Keystore-encrypted, never logged)",
                Modifier.fillMaxWidth(), singleLine = true, password = true)
            GhostButton("Save cloud key") {
                vm.store.cloudApiKey = cloudKey
                vm.statusHint(if (cloudKey.isBlank()) "Cloud key cleared." else "Cloud key saved to Keystore vault.")
            }
            Text("OpenForge provider layer", color = Snow, fontWeight = FontWeight.Bold)
            Text("OpenRouter free tier is quota-thresholded (20/min; 50 free/day, 1,000/day after \$10+ credits). " +
                "Model 'auto' routes across the health-ordered free pool with 429 cooldowns; a named paid model is never silently swapped.",
                color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton("OpenRouter preset", Modifier.weight(1f)) { vm.useOpenRouterPreset() }
                GhostButton("Fetch catalog", Modifier.weight(1f)) { vm.fetchRemoteCatalog() }
                GhostButton("Check quota", Modifier.weight(1f)) { vm.checkQuota() }
            }
            ToggleRow("Free-pool fallback", "auto and :free models may fall across free models on 429/empty. Paid models never swap.",
                vm.config.cloudAutoFree) { on -> vm.updateConfig { it.cloudAutoFree = on } }
            if (vm.providerNote.isNotBlank())
                Text(vm.providerNote, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
            vm.remoteModels.filter { it.isFree }.take(12).forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.id, color = Snow, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Text(m.meta(), color = Mist, fontSize = 11.sp)
                    Spacer(Modifier.width(8.dp))
                    GhostButton("Use") { vm.updateConfig { it.cloudModel = m.id; it.cloudBaseUrl = OpenRouter.BASE } }
                }
            }
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Privacy & offline", color = Snow, fontWeight = FontWeight.Bold)
            ToggleRow("Offline mode", "Blocks downloads, Hugging Face search, cloud routing and the http_get tool. Local inference, RAG and localhost API keep working.",
                vm.config.offlineMode) { on -> vm.updateConfig { it.offlineMode = on } }
            Text("No root. No bootloader changes. No telemetry. Conversations, memories and documents never leave the device unless you enable cloud routing.",
                color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Termux (optional developer mode)", color = Snow, fontWeight = FontWeight.Bold)
            val termuxInstalled = remember {
                runCatching { context.packageManager.getPackageInfo("com.termux", 0); true }.getOrDefault(false)
            }
            Text(if (termuxInstalled) "Termux detected. PAW never requires it; use it to build extra engines or run experiments, then import GGUFs here."
                 else "Termux not detected. PAW is fully self-contained without it.",
                color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (termuxInstalled) GhostButton("Open Termux") {
                    context.packageManager.getLaunchIntentForPackage("com.termux")?.let { context.startActivity(it) }
                }
                GhostButton("Get Termux (F-Droid)") {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/")))
                }
            }
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Runtime logs", color = Snow, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { logs = PawLog.all() }) { Text("Refresh", color = Teal) }
                TextButton(onClick = { PawLog.clear(); logs = emptyList() }) { Text("Clear", color = Rose) }
            }
            Text(logs.takeLast(60).joinToString("\n").ifBlank { "(no logs yet)" },
                color = Mist, fontSize = 10.sp, fontFamily = FontFamily.Monospace, lineHeight = 14.sp)
        }
    }
}
