package com.ecogreen.paw.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ecogreen.paw.PawViewModel
import java.util.Locale

enum class Screen(val label: String, val icon: ImageVector) {
    COMMAND("Command", Icons.Default.Dashboard),
    CHAT("Chat", Icons.Default.ChatBubbleOutline),
    MODELS("Models", Icons.Default.Memory),
    AGENTS("Agents", Icons.Default.Groups),
    FORGE("Forge", Icons.Default.Code),
    STUDIO("Studio", Icons.Default.AutoAwesome),
    HARDWARE("Hardware", Icons.Default.Speed),
    KNOWLEDGE("Knowledge", Icons.Default.MenuBook),
    DEV("Developer", Icons.Default.Terminal)
}

@Composable
fun PawApp(vm: PawViewModel) {
    var screen by remember { mutableStateOf(Screen.COMMAND) }
    val context = LocalContext.current
    var voiceText by remember { mutableStateOf<String?>(null) }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importModel(it) }
    }
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importDocument(it) }
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            voiceText = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        }
    }
    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) engine?.language = Locale.US
        }
        engine
    }
    DisposableEffect(Unit) { onDispose { tts?.shutdown() } }

    Scaffold(
        containerColor = Ink,
        bottomBar = {
            NavigationBar(containerColor = Panel, tonalElevation = 0.dp) {
                Screen.entries.forEach { s ->
                    NavigationBarItem(
                        selected = screen == s,
                        onClick = { screen = s },
                        icon = { Icon(s.icon, s.label, Modifier.size(20.dp)) },
                        label = { Text(s.label, fontSize = 9.sp, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Ink, selectedTextColor = Teal,
                            indicatorColor = Teal, unselectedIconColor = Mist, unselectedTextColor = Mist)
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)
            .background(Brush.verticalGradient(listOf(Ink, Panel, Ink)))) {
            // Header
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(38.dp).background(
                    Brush.linearGradient(listOf(Teal, Lime)),
                    androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center) {
                    Text("P", color = Ink, fontWeight = FontWeight.Black, fontSize = 20.sp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("PAW", color = Snow, fontWeight = FontWeight.Black, fontSize = 20.sp, letterSpacing = 2.sp)
                    Text("Pocket AI Workstation · CPU-only · on-device", color = Mist, fontSize = 11.sp)
                }
                Chip(if (vm.modelLoaded) "MODEL LIVE" else "NO MODEL", if (vm.modelLoaded) Lime else Amber)
            }
            if (vm.busy || vm.streaming || vm.agentRunning) LinearProgressIndicator(
                Modifier.fillMaxWidth(), color = Teal, trackColor = Panel2)
            Text(vm.status, color = Mist, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp), maxLines = 3)

            val tick = vm.uiTick // read to recompose on streaming tokens
            Box(Modifier.weight(1f)) {
                when (screen) {
                    Screen.COMMAND -> CommandScreen(vm) { screen = it }
                    Screen.CHAT -> ChatScreen(vm, voiceText, { voiceText = null },
                        onVoice = {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to PAW")
                            }
                            runCatching { speech.launch(intent) }
                                .onFailure { vm.statusHint("No speech recognizer available on this device.") }
                        },
                        onSpeak = { text -> tts?.speak(text.take(1200), TextToSpeech.QUEUE_FLUSH, null, "paw") })
                    Screen.MODELS -> ModelsScreen(vm) { modelPicker.launch(arrayOf("*/*")) }
                    Screen.AGENTS -> AgentsScreen(vm)
                    Screen.FORGE -> ForgeScreen(vm)
                    Screen.STUDIO -> StudioScreen(vm) { tab ->
                        screen = when (tab.lowercase()) {
                            "chat" -> Screen.CHAT; "models" -> Screen.MODELS
                            "agents" -> Screen.AGENTS; "forge" -> Screen.FORGE
                            "hardware" -> Screen.HARDWARE; "knowledge" -> Screen.KNOWLEDGE
                            "developer" -> Screen.DEV; "studio" -> Screen.STUDIO
                            else -> Screen.COMMAND
                        }
                    }
                    Screen.HARDWARE -> HardwareScreen(vm)
                    Screen.KNOWLEDGE -> KnowledgeScreen(vm) { docPicker.launch(arrayOf("*/*")) }
                    Screen.DEV -> DevScreen(vm)
                }
            }
        }
    }
}
