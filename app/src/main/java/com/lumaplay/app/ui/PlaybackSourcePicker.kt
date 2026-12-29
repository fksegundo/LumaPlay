package com.lumaplay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumaplay.app.data.PlaybackOption
import kotlinx.coroutines.CompletableDeferred

internal class PlaybackSourcePicker {
    data class Request(val options: List<PlaybackOption>, val result: CompletableDeferred<PlaybackOption?>)

    var request by mutableStateOf<Request?>(null)
        private set

    suspend fun choose(options: List<PlaybackOption>): PlaybackOption? {
        if (options.size < 2) return options.firstOrNull()
        request?.result?.complete(null)
        val next = Request(options, CompletableDeferred())
        request = next
        return try {
            next.result.await()
        } finally {
            if (request === next) request = null
        }
    }
}

@Composable
internal fun PlaybackSourceDialog(picker: PlaybackSourcePicker) {
    val req = picker.request ?: return
    AlertDialog(
        onDismissRequest = { req.result.complete(null) },
        title = { Text("Escolher versão", fontWeight = FontWeight.ExtraBold) },
        text = {
            val bases = req.options.mapIndexed { index, option ->
                "${option.source.ifBlank { "Fonte ${index + 1}" }} • ${option.quality.ifBlank { "Qualidade não informada" }}"
            }
            val counts = bases.groupingBy { it }.eachCount()
            val labels = run {
                val seen = mutableMapOf<String, Int>()
                bases.map { base ->
                    if (counts.getValue(base) > 1) {
                        val occurrence = (seen[base] ?: 0) + 1
                        seen[base] = occurrence
                        "$base #$occurrence"
                    } else base
                }
            }
            LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                itemsIndexed(req.options) { index, option ->
                    TextButton(
                        onClick = { req.result.complete(option) },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    ) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Text(labels[index], color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            if (option.detail.isNotBlank()) {
                                Text(option.detail, color = LumaColors.Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { req.result.complete(null) }) { Text("Cancelar") }
        }
    )
}

@Composable
internal fun LiveChannelBadge(label: String) {
    if (label.isBlank()) return
    val tint = when (label) {
        "Xtream Codes" -> Color(0xFF60A5FA)
        "Add-on" -> Color(0xFFF87171)
        "M3U" -> Color(0xFF4ADE80)
        else -> LumaColors.Accent
    }
    Text(
        text = label,
        color = tint,
        fontSize = 10.sp,
        fontWeight = FontWeight.ExtraBold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}
