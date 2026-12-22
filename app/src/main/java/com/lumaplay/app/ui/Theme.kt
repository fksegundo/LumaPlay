package com.lumaplay.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object LumaColors {
    val Bg = Color(0xFF090C12)
    val Surface = Color(0xFF121722)
    val Card = Color(0xFF181F2E)
    val Border = Color(0xFF253045)
    val Text = Color(0xFFF1F5F9)
    val Muted = Color(0xFF94A3B8)
    val Accent = Color(0xFF38BDF8)
    val AccentStrong = Color(0xFF0EA5E9)
    val Indigo = Color(0xFF6366F1)
    val Gold = Color(0xFFFACC15)
    val Danger = Color(0xFFEF4444)
    val Twitch = Color(0xFF9146FF)
    val Kick = Color(0xFF53FC18)
}

private val LumaDarkScheme = darkColorScheme(
    primary = LumaColors.AccentStrong,
    secondary = LumaColors.Indigo,
    background = LumaColors.Bg,
    surface = LumaColors.Surface,
    onPrimary = Color.White,
    onBackground = LumaColors.Text,
    onSurface = LumaColors.Text
)

@Composable
fun LumaPlayTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LumaDarkScheme, content = content)
}

/** Adds high-contrast cyan focus ring when navigated via Android TV D-Pad. */
fun Modifier.tvFocusRing(cornerRadius: Dp = 12.dp): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused }
        .border(
            width = if (focused) 2.5.dp else 1.dp,
            color = if (focused) LumaColors.Accent else LumaColors.Border,
            shape = RoundedCornerShape(cornerRadius)
        )
        .focusable()
}

fun parseHexColor(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(LumaColors.AccentStrong)
