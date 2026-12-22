package com.lumaplay.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import coil.Coil
import coil.ImageLoader
import com.lumaplay.app.data.ProfileStore
import com.lumaplay.app.data.XtreamClient
import com.lumaplay.app.ui.LumaPlayRoot
import com.lumaplay.app.ui.LumaPlayTheme
import okhttp3.OkHttpClient

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Coil without Referer header so i.imgur.com channel icons always load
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
                .crossfade(true)
                .build()
        )

        val store = ProfileStore(this)
        val client = XtreamClient(store.account)

        setContent {
            LumaPlayTheme {
                LumaPlayRoot(store = store, client = client)
            }
        }
    }
}
