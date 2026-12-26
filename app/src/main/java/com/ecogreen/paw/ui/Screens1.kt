package com.ecogreen.paw.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ecogreen.paw.PawViewModel
import com.ecogreen.paw.core.*
import kotlinx.coroutines.launch

@Composable
fun CommandScreen(vm: PawViewModel, go: (Screen) -> Unit) {
    val hw = vm.hardware
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionTitle("AI Command Center", "Measured live from your phone — nothing simulated.")
        if (hw == null) { Text("Probing hardware…", color = Mist); return@Column }
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(vm.activeModel?.name ?: "No model selected", color = Snow,
                        fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(when {
                        vm.modelLoaded -> "Live · ${vm.engine.loadedThreads} threads · ctx ${vm.engine.loadedCtx} · CPU-only"
                        vm.activeModel != null -> "Installed, not loaded"
                        else -> "Download SmolLM2 360M to run your first on-device model"
                    }, color = Mist, fontSize = 12.sp)
                }
                Chip(hw.thermal, if (hw.thermal == "NORMAL") Lime else Amber)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (vm.modelLoaded) {
                    PawButton("Open Chat") { go(Screen.CHAT) }
                    GhostButton("Unload") { vm.unloadModel() }
                } else if (vm.activeModel != null) {
                    PawButton("Load model", enabled = !vm.busy) { vm.activeModel?.let { vm.loadModel(it) } }
                    GhostButton("Models") { go(Screen.MODELS) }
                } else {
                    PawButton("Get a model") { go(Screen.MODELS) }
                }
            }
            if (vm.adaptNote.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("Adaptive guardrail: ${vm.adaptNote}", color = Amber, fontSize = 12.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric("Free RAM", fmtBytes(hw.availRam), Teal, Modifier.weight(1f))
            Metric("Battery", "${hw.batteryPct}%${if (hw.charging) " ⚡" else ""}", Lime, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric("CPU", "${hw.cores.size} cores", Teal, Modifier.weight(1f))
            Metric("Last speed", vm.lastStats?.let { "%.1f tok/s".format(it.tokensPerSec) } ?: "—", Lime, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric("Agents", "${vm.agents.size} ready", Teal, Modifier.weight(1f))
            Metric("Knowledge", "${Knowledge.chunkCount} chunks", Lime, Modifier.weight(1f))
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("This device", color = Snow, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(hw.summary(), color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(8.dp))
            Text(Hardware.recommend(vm.config, hw), color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton("Benchmark", Modifier.weight(1f)) { vm.runBenchmarkUi() }
            GhostButton("Optimize threads", Modifier.weight(1f)) { vm.runOptimizer() }
        }
        if (vm.optimizerReport.isNotBlank()) GlassCard(Modifier.fillMaxWidth()) {
            Text("Optimizer (measured)", color = Snow, fontWeight = FontWeight.Bold)
            Text(vm.optimizerReport, color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
            if (vm.pendingOptimizerThreads != null)
                PawButton("Apply ${vm.pendingOptimizerThreads} threads") { vm.applyOptimizer() }
        }
        if (vm.benchmarks.isNotEmpty()) GlassCard(Modifier.fillMaxWidth()) {
            Text("Recent benchmarks", color = Snow, fontWeight = FontWeight.Bold)
            vm.benchmarks.take(5).forEach { b ->
                Text("${b.model} · ${b.threads}t · ctx ${b.ctx} · ${"%.1f".format(b.tokensPerSec)} tok/s · TTFT ${"%.0f".format(b.ttftMs)} ms · ${b.thermal}",
                    color = Mist, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun ChatScreen(vm: PawViewModel, voiceText: String?, clearVoice: () -> Unit,
               onVoice: () -> Unit, onSpeak: (String) -> Unit) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var agentId by remember { mutableStateOf(vm.activeConversation?.agentId ?: "general") }
    var showConvs by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    val agent = vm.agents.firstOrNull { it.id == agentId } ?: vm.agents.first()
    val conv = vm.activeConversation
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(voiceText) { if (!voiceText.isNullOrBlank()) { input = voiceText; clearVoice() } }
    LaunchedEffect(conv?.messages?.size, conv?.messages?.lastOrNull()?.content?.length) {
        if ((conv?.messages?.size ?: 0) > 0) scope.launch { listState.animateScrollToItem(conv!!.messages.size - 1) }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vm.agents.forEach { a ->
                FilterChip(selected = agentId == a.id, onClick = { agentId = a.id },
                    label = { Text(a.name, fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Teal, selectedLabelColor = Ink,
                        containerColor = Panel2, labelColor = Mist))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showConvs = true }) {
                Icon(Icons.Default.Forum, null, tint = Teal); Spacer(Modifier.width(4.dp))
                Text(conv?.title?.take(28) ?: "Conversations", color = Snow, fontSize = 12.sp)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.newConversation(agentId) }) { Icon(Icons.Default.AddComment, "New", tint = Teal) }
            IconButton(onClick = {
                val text = conv?.messages?.joinToString("\n\n") { "${it.role}: ${it.content}" } ?: ""
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
                    putExtra(Intent.EXTRA_SUBJECT, conv?.title ?: "PAW conversation")
                }
                context.startActivity(Intent.createChooser(intent, "Export conversation"))
            }) { Icon(Icons.Default.Share, "Export", tint = Teal) }
        }
        if (!vm.modelLoaded && !(vm.config.cloudEnabled && vm.config.cloudModel.isNotBlank()))
            Text("No model loaded — load one in Models, or enable a cloud provider in Developer.",
                color = Amber, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))

        LazyColumn(state = listState, modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
            items(conv?.messages ?: emptyList()) { msg ->
                val mine = msg.role == "user"
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    Column(Modifier.fillMaxWidth(0.88f).clip(RoundedCornerShape(18.dp))
                        .background(if (mine) Teal.copy(alpha = 0.16f) else Panel2)
                        .padding(13.dp)) {
                        Text(if (mine) "You" else agent.name, color = if (mine) Teal else Lime,
                            fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(msg.content.ifBlank { "…" }, color = Snow, fontSize = 14.sp, lineHeight = 20.sp)
                        if (msg.stats.isNotBlank()) Text(msg.stats, color = Mist, fontSize = 10.sp)
                        if (!mine && msg.content.isNotBlank()) Row {
                            TextButton(onClick = { onSpeak(msg.content) }) {
                                Icon(Icons.Default.VolumeUp, null, tint = Mist, modifier = Modifier.size(16.dp))
                                Text(" Speak", color = Mist, fontSize = 11.sp)
                            }
                            TextButton(onClick = {
                                val lastUser = conv?.messages?.lastOrNull { it.role == "user" }?.content
                                if (lastUser != null && !vm.streaming) vm.sendChat(lastUser, agent)
                            }) { Text("Regenerate", color = Mist, fontSize = 11.sp) }
                            TextButton(onClick = {
                                val q = conv?.messages?.lastOrNull { it.role == "user" }?.content ?: "Chat"
                                vm.saveToKb(q.take(64), msg.content,
                                    msg.stats.substringBefore(" · ").ifBlank { "Chat" })
                            }) { Text("Save to KB", color = Teal, fontSize = 11.sp) }
                        }
                    }
                }
            }
        }

        if (vm.chatAttachments.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                vm.chatAttachments.forEach { a ->
                    Box(Modifier.clickable { vm.chatAttachments.remove(a) }) {
                        Chip((if (a.isImage) "🖼 " else "📄 ") + a.name + " ✕")
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 10.dp)) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f),
                placeholder = { Text("Ask ${agent.name}…", color = Mist) },
                shape = RoundedCornerShape(18.dp), maxLines = 4,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
                    focusedContainerColor = Panel, unfocusedContainerColor = Panel,
                    focusedTextColor = Snow, unfocusedTextColor = Snow))
            val attachPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()) { uri ->
                uri?.let { vm.addChatAttachment(it) }
            }
            IconButton(onClick = { attachPicker.launch(arrayOf("*/*")) }) {
                Icon(Icons.Default.AttachFile, "Attach file or image", tint = Teal)
            }
            IconButton(onClick = onVoice) { Icon(Icons.Default.Mic, "Voice", tint = Teal) }
            if (vm.streaming) {
                FilledIconButton(onClick = { vm.stopGeneration() },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Rose, contentColor = Ink)) {
                    Icon(Icons.Default.Stop, "Stop")
                }
            } else {
                FilledIconButton(onClick = {
                    val t = input.trim(); if (t.isNotEmpty()) { input = ""; vm.sendChat(t, agent) }
                }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = Teal, contentColor = Ink)) {
                    Icon(Icons.Default.Send, "Send")
                }
            }
        }
    }

    if (showConvs) AlertDialog(onDismissRequest = { showConvs = false },
        containerColor = Panel, title = { Text("Conversations", color = Snow) },
        text = {
            Column {
                OutlinedTextField(search, { search = it }, placeholder = { Text("Search…", color = Mist) },
                    singleLine = true, colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Snow, unfocusedTextColor = Snow,
                        focusedBorderColor = Teal, unfocusedBorderColor = Panel2))
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(vm.conversations.filter {
                        search.isBlank() || it.title.contains(search, true) ||
                            it.messages.any { m -> m.content.contains(search, true) }
                    }) { c ->
                        Row(Modifier.fillMaxWidth().clickable {
                            vm.activeConversation = c; agentId = c.agentId; showConvs = false
                        }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(c.title, color = Snow, fontSize = 13.sp, maxLines = 1)
                                Text("${c.messages.size} messages", color = Mist, fontSize = 11.sp)
                            }
                            IconButton(onClick = { vm.deleteConversation(c) }) {
                                Icon(Icons.Default.DeleteOutline, "Delete", tint = Rose)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showConvs = false }) { Text("Close", color = Teal) } })
}

@Composable
fun ModelsScreen(vm: PawViewModel, onImport: () -> Unit) {
    val hw = vm.hardware
    var hfQuery by remember { mutableStateOf("") }
    var hfResults by remember { mutableStateOf<List<Downloader.HfModel>>(emptyList()) }
    var hfFiles by remember { mutableStateOf<Pair<String, List<Pair<String, Long>>>?>(null) }
    var hfStatus by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    LazyColumn(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionTitle("Model Manager", "GGUF only · HTTPS only · license shown before install · peak RAM estimated before load.")
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PawButton("Import .gguf", Modifier.weight(1f)) { onImport() }
                GhostButton("Refresh", Modifier.weight(1f)) { vm.refreshInstalled(); vm.refreshHardware() }
            }
            if (vm.downloadingId != null) {
                Spacer(Modifier.height(10.dp))
                vm.downloadProgress?.let { p ->
                    LinearProgressIndicator({ p.fraction }, Modifier.fillMaxWidth(), color = Lime, trackColor = Panel2)
                    Text("${fmtBytes(p.doneBytes)} / ${fmtBytes(p.totalBytes)} · ${fmtBytes(p.bytesPerSec.toLong())}/s",
                        color = Mist, fontSize = 12.sp)
                }
                GhostButton("Cancel download (keeps partial for resume)") { vm.cancelDownload() }
            }
        }
        item { Text("Installed", color = Snow, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
        if (vm.installed.isEmpty()) item {
            Text("None yet. SmolLM2 360M Q4_K_M (~258 MB) is the fastest first run.", color = Mist, fontSize = 13.sp)
        }
        items(vm.installed) { m ->
            val loaded = vm.engine.loadedPath == m.file.absolutePath && vm.modelLoaded
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, color = Snow, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(listOf(fmtBytes(m.bytes),
                            if (m.nParams > 0) "${m.nParams / 1_000_000}M params" else "",
                            m.arch, if (m.nCtxTrain > 0) "train ctx ${m.nCtxTrain}" else "")
                            .filter { it.isNotBlank() }.joinToString(" · "), color = Mist, fontSize = 11.sp)
                        if (m.desc.isNotBlank()) Text(m.desc, color = Mist, fontSize = 11.sp)
                        if (m.sha256.isNotBlank()) Text("SHA-256 ${m.sha256.take(20)}…", color = Mist, fontSize = 10.sp)
                        if (hw != null) Text(
                            "Est. peak @ctx ${vm.config.ctx}: ${fmtBytes(Catalog.estimatePeakBytes(m.bytes, vm.config.ctx))} · " +
                                Catalog.verdict(m.bytes, vm.config.ctx, hw.availRam),
                            color = Teal, fontSize = 11.sp)
                    }
                    if (loaded) Chip("LIVE", Lime)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (m.file.name.startsWith("mmproj-", true))
                        Chip("VISION PROJECTOR")
                    else if (loaded) GhostButton("Unload") { vm.unloadModel() }
                    else PawButton("Load", enabled = !vm.busy) { vm.loadModel(m) }
                    GhostButton("Delete") { vm.deleteModel(m) }
                }
            }
        }
        item { Text("Curated for 8 GB (S24 FE class)", color = Snow, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
        items(Catalog.models) { m ->
            val already = vm.installed.any { it.file.name == m.fileName }
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${m.name} · ${m.quant}", color = Snow, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text("${m.family} · ${m.params} · ~${fmtBytes(m.approxBytes)} · license: ${m.license}",
                            color = Mist, fontSize = 11.sp)
                        Text(m.note, color = Mist, fontSize = 12.sp)
                        if (hw != null) Text("Est. peak: ${fmtBytes(Catalog.estimatePeakBytes(m.approxBytes, vm.config.ctx))} · " +
                            Catalog.verdict(m.approxBytes, vm.config.ctx, hw.availRam), color = Teal, fontSize = 11.sp)
                    }
                    Chip(m.quant, Teal)
                }
                Spacer(Modifier.height(10.dp))
                PawButton(if (already) "Installed" else "Download ${fmtBytes(m.approxBytes)}",
                    enabled = !already && vm.downloadingId == null && !vm.config.offlineMode) {
                    vm.downloadCatalog(m)
                }
            }
        }
        item {
            SectionTitle("Hugging Face discovery", "Live search. Review the model card and license before installing anything.")
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(hfQuery, { hfQuery = it }, Modifier.weight(1f),
                    placeholder = { Text("e.g. Qwen2.5 GGUF", color = Mist) }, singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Snow, unfocusedTextColor = Snow,
                        focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
                        focusedContainerColor = Panel, unfocusedContainerColor = Panel))
                Spacer(Modifier.width(8.dp))
                PawButton("Search", enabled = !vm.config.offlineMode) {
                    hfStatus = "Searching Hugging Face…"
                    scope.launch {
                        Downloader.searchHuggingFace(hfQuery).fold(
                            { hfResults = it; hfStatus = "${it.size} GGUF repos (by downloads)" },
                            { hfStatus = "Search failed: ${it.message}" })
                    }
                }
            }
            if (hfStatus.isNotBlank()) Text(hfStatus, color = Mist, fontSize = 12.sp)
            if (vm.config.offlineMode) Text("Offline mode: discovery and downloads disabled.", color = Amber, fontSize = 12.sp)
        }
        items(hfResults) { r ->
            GlassCard(Modifier.fillMaxWidth()) {
                Text(r.id, color = Snow, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text("${r.downloads} downloads · ${r.likes} likes · license: ${r.license}", color = Mist, fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                GhostButton("List GGUF files") {
                    scope.launch {
                        Downloader.listRepoGgufs(r.id).fold(
                            { hfFiles = r.id to it; hfStatus = "${it.size} GGUF file(s) in ${r.id}" },
                            { hfStatus = "Could not list files: ${it.message}" })
                    }
                }
                if (hfFiles?.first == r.id) hfFiles!!.second.take(12).forEach { (path, size) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("$path · ${fmtBytes(size)}", color = Mist, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            vm.downloadUrl("https://huggingface.co/${r.id}/resolve/main/$path",
                                path.substringAfterLast("/"))
                        }, enabled = vm.downloadingId == null) { Text("Install", color = Lime, fontSize = 12.sp) }
                    }
                }
            }
        }
        item {
            Text("BitNet / 1.58-bit note: ternary models need bitnet.cpp kernels, not stock llama.cpp GGUF paths. " +
                "PAW's backend interface is ready for a second engine; v1 ships llama.cpp only and says so. See docs/LIMITATIONS.md.",
                color = Mist, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}
