package com.ecogreen.paw.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ecogreen.paw.PawViewModel
import com.ecogreen.paw.core.ChangeKind
import com.ecogreen.paw.core.Forge
import com.ecogreen.paw.core.ForgeModes
import com.ecogreen.paw.core.Aei
import com.ecogreen.paw.core.AeiAutoImprove
import com.ecogreen.paw.core.AeiCurriculum

@Composable
fun ForgeScreen(vm: PawViewModel) {
    var prompt by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("Build") }
    var search by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<String>>(emptyList()) }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importForgeZip(it) }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importForgeFile(it) }
    }
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val bytes = vm.forgeZipBytes()
        if (uri != null && bytes != null)
            vm.writeExport(uri, bytes, (vm.forgeProject?.name ?: "project") + ".zip")
    }
    var teamSpec by remember { mutableStateOf("") }
    var aeiReport by remember { mutableStateOf("") }

    LazyColumn(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionTitle("Forge", "Coding workspace: import a project ZIP, edit files, ask AI, review every change before it lands.")
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Projects", color = Snow, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    GhostButton("Import ZIP") { zipPicker.launch(arrayOf("application/zip", "*/*")) }
                    GhostButton("Import file") { filePicker.launch(arrayOf("*/*")) }
                    GhostButton("Export ZIP") {
                        exportPicker.launch((vm.forgeProject?.name ?: "paw-project") + ".zip")
                    }
                }
                if (vm.forgeProjects.isEmpty())
                    Text("No projects yet. Export any repo as ZIP (GitHub: Code → Download ZIP) and import it. " +
                        "Projects stay in app-private storage.", color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                vm.forgeProjects.forEach { project ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(project.name, color = if (vm.forgeProject == project) Teal else Snow,
                            fontSize = 13.sp, modifier = Modifier.weight(1f))
                        GhostButton(if (vm.forgeProject == project) "Open ●" else "Open") {
                            vm.openForgeProject(project)
                        }
                    }
                }
            }
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("Full-stack dev team", color = Snow, fontWeight = FontWeight.Bold)
                Text("Architect → Backend → Frontend → Database → DevOps → QA build a " +
                    "complete application into a new project. Export ZIP = deployment-ready package.",
                    color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                OutlinedTextField(teamSpec, { teamSpec = it }, Modifier.fillMaxWidth(),
                    placeholder = { Text("Describe the app: e.g. hempcrete curing tracker " +
                        "with REST API, web UI, Postgres, Docker deploy", color = Mist) },
                    maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
                        focusedContainerColor = Panel, unfocusedContainerColor = Panel,
                        focusedTextColor = Snow, unfocusedTextColor = Snow))
                PawButton(if (vm.devTeamRunning) "Team working…" else "Build with dev team",
                    Modifier.fillMaxWidth(), enabled = !vm.devTeamRunning) {
                    vm.runDevTeam(teamSpec)
                }
                if (vm.devTeamNote.isNotBlank())
                    Text(vm.devTeamNote, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("APEX Engineering Intelligence", color = Snow, fontWeight = FontWeight.Bold)
                Text("AEI specialists are in Agents (Architect → Purple-Team). Primary model: " +
                    "Qwen2.5-Coder-3B-Instruct Q4_K_M in Models. " + Aei.trainingGuidance(),
                    color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Purple-scan open file", Modifier.weight(1f)) {
                        aeiReport = if (vm.forgeOpenContent.isBlank())
                            "Open a Forge file first, then scan it."
                        else Aei.scanReport(vm.forgeOpenPath, vm.forgeOpenContent)
                    }
                    GhostButton("Train AEI (norms)", Modifier.weight(1f)) {
                        val base = vm.installed.firstOrNull {
                            it.file.name.contains("coder-3b", ignoreCase = true) }
                            ?: vm.installed.firstOrNull()
                        if (base == null) aeiReport =
                            "Download Qwen2.5-Coder-3B (AEI primary) from Models first."
                        else {
                            aeiReport = "Norms-training ${base.name} on the AEI seed corpus + KB. " +
                                "Watch progress in Developer → Training; result lands in Models."
                            vm.runFineTune(base, "aei", "", 0, 2, 1e-3f, 256)
                        }
                    }
                }
                if (aeiReport.isNotBlank())
                    Text(aeiReport, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
                Text("Autonomous edge improvement", color = Snow, fontWeight = FontWeight.Bold)
                Text(AeiAutoImprove.guidance(), color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                ToggleRow("Arm 15-minute gated checks",
                    "Off by default. Arming is your approval for gated candidate training only — never silent promotion.",
                    vm.config.aeiAutoEnabled) { on -> vm.setAeiAutoEnabled(on) }
                ToggleRow("Require charging",
                    "Recommended. Cycles also skip on hot thermal, low battery/RAM/storage, or while the model is in use.",
                    vm.config.aeiAutoRequireCharging) { on ->
                        vm.updateConfig { it.aeiAutoRequireCharging = on }
                        if (vm.config.aeiAutoEnabled) vm.setAeiAutoEnabled(true) }
                ToggleRow("Pre-approve bounded auto-promotion",
                    "Off = every candidate waits for your Approve tap. On = auto-promote only if held-out valLoss improves >=2%; regressions are deleted, rollback stays available.",
                    vm.config.aeiAutoPreApprovedPromote) { on ->
                        vm.updateConfig { it.aeiAutoPreApprovedPromote = on } }
                ToggleRow("Rigorous-criteria bypass",
                    "Certain improvements only (norms curriculum candidates, environments, mastery). " +
                    "Bypasses approval ONLY if every criterion passes with evidence: >=5% held-out " +
                    "valLoss improvement, applied-knowledge tasks mean >=0.75, no critical corpus " +
                    "findings, valid GGUF, >=3 prior cycles, rollback retained. Anything else waits for you.",
                    vm.config.aeiAutoRigorousBypass) { on ->
                        vm.updateConfig { it.aeiAutoRigorousBypass = on } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Check now (gated)", Modifier.weight(1f)) { vm.runAeiAutoCheckNow() }
                    GhostButton("Refresh status", Modifier.weight(1f)) { vm.refreshAeiAuto() }
                    GhostButton("Rollback model", Modifier.weight(1f)) { vm.rollbackAeiModel() }
                }
                if (vm.aeiPendingCandidate.isNotBlank()) {
                    Text("Candidate awaiting your approval: " +
                        vm.aeiPendingCandidate.substringAfterLast("/"),
                        color = Amber, fontSize = 12.sp, lineHeight = 18.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PawButton("Approve + promote", Modifier.weight(1f)) { vm.approveAeiCandidate() }
                        GhostButton("Reject + delete", Modifier.weight(1f)) { vm.rejectAeiCandidate() }
                    }
                }
                if (vm.aeiAutoReport.isNotBlank())
                    Text("Last cycle: " + vm.aeiAutoReport, color = Teal, fontSize = 12.sp, lineHeight = 18.sp)
                Text("Autonomous curriculum", color = Snow, fontWeight = FontWeight.Bold)
                Text(AeiCurriculum.guidance(), color = Mist, fontSize = 12.sp, lineHeight = 18.sp)
                Text(vm.aeiCurriculumSummary, color = Mist, fontSize = 11.sp, lineHeight = 16.sp)
                GhostButton("Generate coding environment (weakest domain)", Modifier.fillMaxWidth()) {
                    vm.generateAeiEnvironment()
                }
            }
        }
        if (vm.forgeProject != null) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("Ask Forge", color = Snow, fontWeight = FontWeight.Bold)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ForgeModes.modes.forEach { (name, _) ->
                            GhostButton(if (mode == name) "● $name" else name) { mode = name }
                        }
                    }
                    OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(),
                        label = { Text("Task (repo map + relevant files are attached automatically)", color = Mist) },
                        minLines = 2, maxLines = 5,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Snow, unfocusedTextColor = Snow,
                            focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
                            focusedContainerColor = Panel, unfocusedContainerColor = Panel))
                    PawButton(if (vm.forgeRunning) "Working…" else "Run $mode",
                        Modifier.fillMaxWidth(), enabled = !vm.forgeRunning && prompt.isNotBlank()) {
                        vm.runForge(prompt, mode)
                    }
                    if (vm.forgeReply.isNotBlank()) {
                        Text(vm.forgeReply.take(6000), color = Mist, fontSize = 12.sp, lineHeight = 17.sp)
                        GhostButton("Save reply to KB") {
                            vm.saveToKb("Forge $mode: " + prompt.take(48), vm.forgeReply, "Forge/$mode")
                        }
                    }
                }
            }
            if (vm.forgeChanges.isNotEmpty()) {
                item { Text("Review changes — nothing is written until you accept",
                    color = Snow, fontWeight = FontWeight.Bold) }
                items(vm.forgeChanges.toList()) { change ->
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text(change.describe(), color = Snow, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        val current = vm.forgeProject?.let { Forge.readText(it, change.path) } ?: ""
                        Text(change.diffPreview(current).take(3000), color = Mist, fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PawButton(if (change.kind == ChangeKind.DELETE) "Accept delete" else "Accept",
                                Modifier.weight(1f)) { vm.applyForgeChange(change) }
                            GhostButton("Reject", Modifier.weight(1f)) { vm.rejectForgeChange(change) }
                        }
                    }
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("Files (${vm.forgeFiles.size})", color = Snow, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(search, { search = it }, Modifier.weight(1f),
                            label = { Text("Search in project", color = Mist) }, singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Snow, unfocusedTextColor = Snow,
                                focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
                                focusedContainerColor = Panel, unfocusedContainerColor = Panel))
                        GhostButton("Search") {
                            hits = vm.forgeProject?.let { Forge.search(it, search) } ?: emptyList()
                        }
                    }
                    hits.forEach { Text(it, color = Mist, fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace, lineHeight = 15.sp) }
                }
            }
            items(vm.forgeFiles.take(300)) { path ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(path, color = if (vm.forgeOpenPath == path) Teal else Snow,
                        fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f))
                    GhostButton("Edit") { vm.openForgeFile(path) }
                }
            }
            if (vm.forgeOpenPath.isNotBlank()) {
                item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(vm.forgeOpenPath, color = Snow, fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp, modifier = Modifier.weight(1f))
                            PawButton("Save") { vm.saveForgeFile() }
                        }
                        OutlinedTextField(vm.forgeOpenContent, { vm.forgeOpenContent = it },
                            Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 520.dp),
                            textStyle = LocalTextStyle.current.copy(
                                fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Snow, unfocusedTextColor = Snow,
                                focusedBorderColor = Teal, unfocusedBorderColor = Panel2,
                                focusedContainerColor = Panel, unfocusedContainerColor = Panel))
                    }
                }
            }
        }
    }
}
