package com.lumaplay.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.lumaplay.app.data.ProfileStore
import com.lumaplay.app.data.XtreamClient
import com.lumaplay.app.ui.LumaPlayRoot
import com.lumaplay.app.ui.LumaPlayTheme
import okhttp3.OkHttpClient
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // High-performance Coil ImageLoader: 25% RAM cache + 120MB disk cache + no-Referer (Imgur fix)
        val imageHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .removeHeader("Referer")
                    .header("User-Agent", "LumaPlay/1.0")
                    .build()
                chain.proceed(req)
            }
            .build()
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .okHttpClient(imageHttp)
                .memoryCache {
                    MemoryCache.Builder(this)
                        .maxSizePercent(0.25)
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(File(cacheDir, "image_cache"))
                        .maxSizeBytes(120L * 1024L * 1024L)
                        .build()
                }
                .allowHardware(true)
                .crossfade(180)
                .build()
        )

        val store = ProfileStore(this)
        val client = XtreamClient(store.account, cacheDir)

        setContent {
            LumaPlayTheme {
                LumaPlayRoot(store = store, client = client)
            }
        }
    }
}
