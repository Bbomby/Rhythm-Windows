// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import chromahub.rhythm.desktop.platform.AppDirs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage
import java.io.File
import java.security.MessageDigest

/** Cover art: memory cache, then %LOCALAPPDATA%\Rhythm\cache\art, then the network. */
object ArtCache {
    private val http = OkHttpClient()
    private val mem = object : LinkedHashMap<String, ImageBitmap>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 300
    }

    private fun key(url: String): String {
        // the URL carries a per-request salt/token: cache by the stable part (cover id + size)
        val stable = url.replace(Regex("[?&](t|s|u|p|v|c)=[^&]*"), "")
        return MessageDigest.getInstance("SHA-256").digest(stable.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }

    suspend fun load(url: String): ImageBitmap? {
        val k = key(url)
        synchronized(mem) { mem[k] }?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val f = File(AppDirs.art, k)
                val bytes = if (f.isFile) f.readBytes()
                else if (url.startsWith("local:")) (chromahub.rhythm.desktop.data.LocalLibrary.embeddedArt(url.removePrefix("local:")) ?: return@runCatching null).also { f.writeBytes(it) }
                else http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) return@runCatching null
                    r.body.bytes().also { f.writeBytes(it) }
                }
                SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap().also { synchronized(mem) { mem[k] = it } }
            }.getOrNull()
        }
    }
}

@Composable
fun Artwork(url: String?, shape: Shape, modifier: Modifier = Modifier) {
    var img by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url) { img = url?.let { ArtCache.load(it) } }
    Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val i = img
        if (i != null) Image(i, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
