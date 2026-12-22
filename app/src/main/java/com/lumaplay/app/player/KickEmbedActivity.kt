package com.lumaplay.app.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay

class KickEmbedActivity : ComponentActivity() {

    companion object {
        fun createIntent(context: Context, channel: String): Intent =
            Intent(context, KickEmbedActivity::class.java).putExtra("channel", channel)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val channel = intent.getStringExtra("channel") ?: ""
        val url = "https://player.kick.com/$channel?autoplay=true"

        setContent {
            var showBar by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                delay(2500)
                showBar = false
            }

            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            webChromeClient = WebChromeClient()
                            webViewClient = WebViewClient()
                            loadUrl(url)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                if (showBar) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xBB090C12))
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                            .align(Alignment.TopCenter),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("KICK • @$channel", color = Color(0xFF53FC18))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                try {
                                    startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
                                } catch (_: Throwable) {
                                    try { startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS)) } catch (_: Throwable) {}
                                }
                            }) { Text("📺 Espelhar") }
                            Button(onClick = { finish() }) { Text("← Sair") }
                        }
                    }
                }
            }
        }
    }
}
