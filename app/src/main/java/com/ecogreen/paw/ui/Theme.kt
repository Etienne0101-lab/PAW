package com.ecogreen.paw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Ink = Color(0xFF070B12)
val Panel = Color(0xFF0E1622)
val Panel2 = Color(0xFF13202F)
val Teal = Color(0xFF2DD4BF)
val Lime = Color(0xFFA3E635)
val Amber = Color(0xFFFBBF24)
val Rose = Color(0xFFFB7185)
val Mist = Color(0xFF94A3B8)
val Snow = Color(0xFFE6EEF7)

@Composable
fun PawTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Teal, onPrimary = Ink, secondary = Lime, onSecondary = Ink,
            background = Ink, onBackground = Snow, surface = Panel, onSurface = Snow,
            surfaceVariant = Panel2, onSurfaceVariant = Mist, outline = Color(0xFF233449),
            error = Rose
        ),
        typography = Typography(
            headlineMedium = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            titleLarge = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            titleMedium = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
        ),
        content = content
    )
}

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Panel2, Panel)))
            .border(1.dp, Color(0xFF1E3247), RoundedCornerShape(20.dp))
            .padding(16.dp),
        content = content
    )
}

@Composable
fun Metric(label: String, value: String, accent: Color = Teal, modifier: Modifier = Modifier) {
    GlassCard(modifier) {
        Text(label.uppercase(), color = Mist, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Spacer(Modifier.height(4.dp))
        Text(value, color = accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2)
    }
}

@Composable
fun Chip(text: String, color: Color = Teal) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f))
        .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(50)).padding(horizontal = 9.dp, vertical = 3.dp)) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SectionTitle(title: String, subtitle: String = "") {
    Column {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Snow)
        if (subtitle.isNotBlank()) Text(subtitle, color = Mist, fontSize = 13.sp)
    }
}

@Composable
fun PawButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick, modifier, enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Teal, contentColor = Ink)) {
        Text(text, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun GhostButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier, enabled = enabled, shape = RoundedCornerShape(14.dp)) {
        Text(text, color = Teal, fontWeight = FontWeight.SemiBold)
    }
}
