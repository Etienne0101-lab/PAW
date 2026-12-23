package com.ecogreen.paw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ecogreen.paw.PawViewModel
import com.ecogreen.paw.core.Knowledge
import com.ecogreen.paw.core.OpenUiParser
import com.ecogreen.paw.core.UiProgram
import com.ecogreen.paw.core.UiValue

/**
 * AGIE native renderer: OpenUI Lang program -> Jetpack Compose.
 * Only registered components render; unknown/invalid nodes degrade to a
 * labelled placeholder (error recovery), never a crash. Interactive
 * state (toggle/slider/input) is local to the workspace instance.
 * Actions go through vm.dispatchUiAction (allowlist + confirmation).
 */
@Composable
fun StudioScreen(vm: PawViewModel, onNavigate: (String) -> Unit) {
    var prompt by remember { mutableStateOf("") }
    var showSource by remember { mutableStateOf(false) }
    var sourceDraft by remember(vm.activeWorkspace?.id, vm.workspaceSource) {
        mutableStateOf(vm.workspaceSource)
    }
    val program = remember(vm.workspaceSource) { OpenUiParser.parse(vm.workspaceSource) }

    LazyColumn(Modifier.fillMaxSize().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionTitle("Studio — Generative UI",
                "Describe a workspace; PAW generates OpenUI Lang and renders it natively. " +
                "Saved workspaces are data, not code, and render offline without a model.")
            Spacer(Modifier.height(8.dp))
            PawField(prompt, { prompt = it },
                "e.g. Hempcrete curing dashboard with moisture metric, strength chart, teach button",
                Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PawButton(if (vm.uiGenerating) "Generating…" else "Generate workspace",
                    Modifier.weight(1f), enabled = !vm.uiGenerating && prompt.isNotBlank()) {
                    vm.generateWorkspace(prompt)
                }
                GhostButton("Modify current", Modifier.weight(1f)) {
                    if (prompt.isNotBlank()) vm.generateWorkspace(prompt, modify = true)
                }
                GhostButton("Vote ×3", Modifier.weight(1f)) {
                    if (prompt.isNotBlank()) vm.voteAnswer(prompt)
                }
            }
            if (vm.uiNote.isNotBlank())
                Text(vm.uiNote, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
            if (vm.pendingUiAction != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PawButton("Confirm action", Modifier.weight(1f)) { vm.confirmUiAction(onNavigate) }
                    GhostButton("Dismiss", Modifier.weight(1f)) { vm.dismissUiAction() }
                }
            }
            if (vm.workspaces.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    vm.workspaces.forEach { ws ->
                        FilterChip(selected = vm.activeWorkspace?.id == ws.id,
                            onClick = { vm.openWorkspace(ws) },
                            label = { Text(ws.title.take(28), fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Teal, selectedLabelColor = Ink,
                                containerColor = Panel2, labelColor = Mist))
                    }
                }
            }
        }
        item {
            if (program.root == null) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("No workspace yet. Generate one above, or load the built-in example:",
                        color = Mist, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    GhostButton("Load example workspace") { vm.loadExampleWorkspace() }
                }
            } else {
                RenderNode(vm, program, program.root!!, onNavigate, depth = 0)
            }
            if (program.errors.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("Validation: " + program.errors.joinToString("; "),
                    color = Amber, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(if (showSource) "Hide source" else "Edit OpenUI source",
                    Modifier.weight(1f)) { showSource = !showSource }
                GhostButton("Export A2UI", Modifier.weight(1f)) { vm.exportActiveA2Ui() }
                GhostButton("Mesh bundle", Modifier.weight(1f)) { vm.exportMeshBundle() }
                vm.activeWorkspace?.let { ws ->
                    IconButton(onClick = { vm.deleteWorkspace(ws) }) {
                        Icon(Icons.Default.DeleteOutline, "Delete workspace", tint = Rose)
                    }
                }
            }
            if (showSource) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(sourceDraft, { sourceDraft = it }, Modifier.fillMaxWidth(),
                    minLines = 8, maxLines = 20,
                    textStyle = LocalTextStyle.current.copy(
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Snow),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
                        focusedContainerColor = Panel, unfocusedContainerColor = Panel,
                        focusedTextColor = Snow, unfocusedTextColor = Snow))
                Spacer(Modifier.height(8.dp))
                PawButton("Apply source", Modifier.fillMaxWidth()) {
                    vm.applyWorkspaceSource(sourceDraft)
                }
            }
            val childNames = vm.rootChildNames()
            if (childNames.size > 1) {
                Spacer(Modifier.height(8.dp))
                Text("Arrange root components", color = Snow, fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp)
                childNames.forEachIndexed { i, name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, color = Mist, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.moveRootChild(i, -1) }) {
                            Text("Up", color = Teal, fontSize = 11.sp) }
                        TextButton(onClick = { vm.moveRootChild(i, 1) }) {
                            Text("Down", color = Teal, fontSize = 11.sp) }
                        TextButton(onClick = { vm.removeRootChild(i) }) {
                            Text("Remove", color = Rose, fontSize = 11.sp) }
                    }
                }
            }
            if (vm.uiExport.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(vm.uiExport.take(4000), color = Mist, fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
            }
        }
    }
}

private fun UiProgram.str(v: UiValue?): String = when (val r = v?.let { resolve(it) }) {
    is UiValue.Str -> r.v
    is UiValue.Num -> if (r.v == r.v.toLong().toDouble()) r.v.toLong().toString() else "%.2f".format(r.v)
    is UiValue.Bool -> r.v.toString()
    else -> ""
}
private fun UiProgram.num(v: UiValue?, default: Double = 0.0): Double =
    (v?.let { resolve(it) } as? UiValue.Num)?.v ?: default
private fun UiProgram.children(v: UiValue?): List<UiValue> =
    (v?.let { resolve(it) } as? UiValue.Arr)?.v ?: emptyList()

@Composable
private fun RenderNode(vm: PawViewModel, program: UiProgram, value: UiValue,
                       onNavigate: (String) -> Unit, depth: Int) {
    if (depth > 12) { Text("…", color = Mist); return }
    val node = program.resolve(value)
    if (node !is UiValue.Call) {
        if (node != null) Text(program.str(node), color = Snow, fontSize = 13.sp)
        return
    }
    val args = node.args
    when (node.component) {
        "Stack" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            program.children(args.getOrNull(0)).forEach {
                RenderNode(vm, program, it, onNavigate, depth + 1)
            }
        }
        "Row" -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            program.children(args.getOrNull(0)).forEach {
                Box(Modifier.weight(1f)) { RenderNode(vm, program, it, onNavigate, depth + 1) }
            }
        }
        "Card" -> GlassCard(Modifier.fillMaxWidth()) {
            Text(program.str(args.getOrNull(0)), color = Snow,
                fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                program.children(args.getOrNull(1)).forEach {
                    RenderNode(vm, program, it, onNavigate, depth + 1)
                }
            }
        }
        "Section" -> {
            var open by remember { mutableStateOf(true) }
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(program.str(args.getOrNull(0)), color = Snow,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { open = !open }) {
                        Text(if (open) "Collapse" else "Expand", color = Teal, fontSize = 11.sp)
                    }
                }
                if (open) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    program.children(args.getOrNull(1)).forEach {
                        RenderNode(vm, program, it, onNavigate, depth + 1)
                    }
                }
            }
        }
        "Heading" -> Text(program.str(args.getOrNull(0)), color = Snow,
            fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
        "Text" -> Text(program.str(args.getOrNull(0)), color = Mist,
            fontSize = 13.sp, lineHeight = 19.sp)
        "Metric" -> Metric(program.str(args.getOrNull(0)),
            program.str(args.getOrNull(1)) + program.str(args.getOrNull(2)))
        "Tag" -> Chip(program.str(args.getOrNull(0)), Teal)
        "Status" -> {
            val state = program.str(args.getOrNull(1)).lowercase()
            val color = when (state) {
                "ok" -> Lime; "warn" -> Amber; "error" -> Rose; else -> Teal
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(color))
                Spacer(Modifier.width(8.dp))
                Text(program.str(args.getOrNull(0)), color = Snow, fontSize = 13.sp)
            }
        }
        "Button" -> PawButton(program.str(args.getOrNull(0)), Modifier.fillMaxWidth()) {
            vm.dispatchUiAction(program.str(args.getOrNull(1)), onNavigate)
        }
        "Toggle" -> {
            var on by remember { mutableStateOf(
                (program.resolve(args.getOrNull(1) ?: UiValue.Bool(false)) as? UiValue.Bool)?.v ?: false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(program.str(args.getOrNull(0)), color = Snow,
                    fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(on, { on = it }, colors = SwitchDefaults.colors(
                    checkedThumbColor = Ink, checkedTrackColor = Teal))
            }
        }
        "Slider" -> {
            val min = program.num(args.getOrNull(2), 0.0).toFloat()
            val max = program.num(args.getOrNull(3), 100.0).toFloat()
            var v by remember { mutableStateOf(
                program.num(args.getOrNull(1), min.toDouble()).toFloat().coerceIn(min, max)) }
            Column {
                Text("${program.str(args.getOrNull(0))}: ${"%.1f".format(v)}",
                    color = Snow, fontSize = 13.sp)
                Slider(v, { v = it }, valueRange = min..max,
                    colors = SliderDefaults.colors(thumbColor = Teal, activeTrackColor = Teal))
            }
        }
        "Input" -> {
            var text by remember { mutableStateOf("") }
            PawField(text, { text = it },
                program.str(args.getOrNull(0)) + " — " + program.str(args.getOrNull(1)),
                Modifier.fillMaxWidth(), singleLine = true)
        }
        "Progress" -> Column {
            Text(program.str(args.getOrNull(0)), color = Snow, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { program.num(args.getOrNull(1)).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(), color = Teal, trackColor = Panel2)
        }
        "Table" -> {
            val headers = program.children(args.getOrNull(0)).map { program.str(it) }
            val rows = program.children(args.getOrNull(1))
            GlassCard(Modifier.fillMaxWidth()) {
                Row { headers.forEach {
                    Text(it, color = Teal, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                } }
                rows.forEach { row ->
                    Spacer(Modifier.height(4.dp))
                    Row { program.children(row).forEach { cell ->
                        Text(program.str(cell), color = Snow, fontSize = 12.sp,
                            modifier = Modifier.weight(1f))
                    } }
                }
            }
        }
        "BarChart" -> {
            val labels = program.children(args.getOrNull(1)).map { program.str(it) }
            val values = program.children(args.getOrNull(2)).map { program.num(it) }
            val max = (values.maxOrNull() ?: 1.0).coerceAtLeast(0.0001)
            GlassCard(Modifier.fillMaxWidth()) {
                Text(program.str(args.getOrNull(0)), color = Snow, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                values.forEachIndexed { i, v ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(labels.getOrElse(i) { "" }, color = Mist, fontSize = 11.sp,
                            modifier = Modifier.width(64.dp))
                        Box(Modifier.weight(1f).height(16.dp)
                            .clip(RoundedCornerShape(4.dp)).background(Panel2)) {
                            Box(Modifier.fillMaxWidth((v / max).toFloat().coerceIn(0f, 1f))
                                .height(16.dp).background(Teal))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(program.str(UiValue.Num(v)), color = Snow, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        "ListItem" -> Column {
            Text(program.str(args.getOrNull(0)), color = Snow, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold)
            Text(program.str(args.getOrNull(1)), color = Mist, fontSize = 12.sp)
        }
        "Divider" -> HorizontalDivider(color = Panel2)
        "Spacer" -> Spacer(Modifier.height(program.num(args.getOrNull(0), 8.0).dp))
        "HardwareCard" -> GlassCard(Modifier.fillMaxWidth()) {
            Text("Hardware (live)", color = Snow, fontWeight = FontWeight.Bold)
            Text(vm.hardware?.summary() ?: "Probing…", color = Mist,
                fontSize = 12.sp, lineHeight = 18.sp)
        }
        "KnowledgeCard" -> GlassCard(Modifier.fillMaxWidth()) {
            Text("Knowledge (live)", color = Snow, fontWeight = FontWeight.Bold)
            Text("${Knowledge.documents.size} documents · ${Knowledge.chunkCount} chunks · " +
                "${vm.skills.size} skills · ${vm.kbGaps.size} open gaps",
                color = Mist, fontSize = 12.sp)
            vm.skills.take(4).forEach {
                Text("${it.title}: mastery ${"%.0f".format(it.mastery * 100)}%",
                    color = Mist, fontSize = 12.sp)
            }
        }
        "ModelCard" -> GlassCard(Modifier.fillMaxWidth()) {
            Text("Model (live)", color = Snow, fontWeight = FontWeight.Bold)
            Text(if (vm.modelLoaded) "Loaded: ${vm.activeModel?.name ?: "on-device model"}"
                 else "No model loaded", color = Mist, fontSize = 12.sp)
            Text("Route: ${vm.config.routeMode} · threads ${vm.config.threads} · ctx ${vm.config.ctx}",
                color = Mist, fontSize = 12.sp)
        }
        else -> GlassCard(Modifier.fillMaxWidth()) {
            Text("Unsupported component: ${node.component}", color = Amber, fontSize = 12.sp)
        }
    }
}
