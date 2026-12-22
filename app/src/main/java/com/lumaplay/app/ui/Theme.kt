package com.lumaplay.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object LumaColors {
    val Bg = Color(0xFF070A10)
    val Surface = Color(0xFF101522)
    val Card = Color(0xFF161D2E)
    val Border = Color(0xFF232F46)
    val Text = Color(0xFFF8FAFC)
    val Muted = Color(0xFF94A3B8)
    val Accent = Color(0xFF38BDF8)
    val AccentStrong = Color(0xFF0EA5E9)
    val Cyan = Color(0xFF22D3EE)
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

/** Custom vector brand mark for LumaPlay (luminous prism ring + sculpted play triangle). */
@Composable
fun LumaLogoMark(size: Dp = 32.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val grad = Brush.linearGradient(
            colors = listOf(LumaColors.Indigo, LumaColors.Accent, LumaColors.Cyan),
            start = Offset(0f, 0f),
            end = Offset(w, h)
        )
        // Soft luminous halo
        drawCircle(
            color = LumaColors.Accent.copy(alpha = 0.16f),
            radius = w * 0.48f,
            center = Offset(w / 2f, h / 2f)
        )
        // Open luminous arc ring
        val stroke = w * 0.105f
        val pad = stroke * 1.1f
        drawArc(
            brush = grad,
            startAngle = -90f,
            sweepAngle = 255f,
            useCenter = false,
            topLeft = Offset(pad, pad),
            size = Size(w - pad * 2f, h - pad * 2f),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        // Accent spark dot
        drawCircle(
            color = LumaColors.Cyan,
            radius = w * 0.055f,
            center = Offset(w * 0.16f, h * 0.62f)
        )
        // Sculpted play triangle
        val playPath = Path().apply {
            moveTo(w * 0.40f, h * 0.31f)
            lineTo(w * 0.72f, h * 0.50f)
            lineTo(w * 0.40f, h * 0.69f)
            close()
        }
        drawPath(
            path = playPath,
            brush = Brush.linearGradient(listOf(Color.White, Color(0xFFBAE6FD)))
        )
    }
}

@Composable
fun LumaWordmark(iconSize: Dp = 30.dp, textSizeSp: Int = 19) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LumaLogoMark(size = iconSize)
        Spacer(Modifier.width(9.dp))
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.ExtraBold)) {
                    append("Luma")
                }
                withStyle(SpanStyle(color = LumaColors.Accent, fontWeight = FontWeight.Bold)) {
                    append("Play")
                }
            },
            fontSize = textSizeSp.sp,
            letterSpacing = (-0.3).sp
        )
    }
}

/** High-contrast cyan focus ring for Android TV D-Pad navigation; subtle border on touch. */
fun Modifier.tvFocusRing(cornerRadius: Dp = 12.dp): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused }
        .border(
            width = if (focused) 2.5.dp else 1.dp,
            color = if (focused) LumaColors.Accent else Color(0x22FFFFFF),
            shape = RoundedCornerShape(cornerRadius)
        )
        .focusable()
}

fun parseHexColor(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(LumaColors.AccentStrong)
