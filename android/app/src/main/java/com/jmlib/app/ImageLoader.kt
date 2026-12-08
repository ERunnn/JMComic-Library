package com.jmlib.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 图片加载：内存 LRU + 磁盘缓存，够用且不引三方库。 */
object ImageLoader {

    private val maxKb = (Runtime.getRuntime().maxMemory() / 1024 / 6).toInt()

    private val mem = object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private fun cacheDir(): File = File(App.instance.cacheDir, "img").apply { mkdirs() }

    private fun diskFile(key: String): File = File(cacheDir(), JmCrypto.md5(key) + ".bin")

    fun peek(key: String): Bitmap? = mem.get(key)

    private fun headers(): Map<String, String> {
        val referer = JmApi.currentDomains().firstOrNull() ?: ""
        return mapOf(
            "User-Agent" to Http.UA,
            "Referer" to "https://$referer",
            "Accept" to "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
        )
    }

    private suspend fun bytes(key: String, url: String): ByteArray? = withContext(Dispatchers.IO) {
        val f = diskFile(key)
        if (f.exists() && f.length() > 0) {
            try {
                return@withContext f.readBytes()
            } catch (_: Exception) {
            }
        }
        try {
            val data = Http.get(url, headers(), 25000)
            try {
                f.writeBytes(data)
            } catch (_: Exception) {
            }
            data
        } catch (_: Exception) {
            null
        }
    }

    /** 普通图片（封面等）。 */
    suspend fun load(key: String, url: String): Bitmap? {
        mem.get(key)?.let { return it }
        val data = bytes(key, url) ?: return null
        val bmp = withContext(Dispatchers.Default) {
            BitmapFactory.decodeByteArray(data, 0, data.size)
        } ?: return null
        mem.put(key, bmp)
        return bmp
    }

    /** 阅读页：需要按分割数还原。 */
    suspend fun loadPage(photoId: String, filename: String): Bitmap? {
        val key = "p:$photoId:$filename"
        mem.get(key)?.let { return it }
        val url = JmApi.imageUrl(photoId, filename)
        val data = bytes(key, url) ?: return null

        val bmp = withContext(Dispatchers.Default) {
            val raw = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return@withContext null
            val sid = ScrambleIdCache.get(photoId)
            val num = Scramble.cutNum(sid, photoId, filename)
            if (num <= 0) raw else Scramble.decode(raw, num)
        } ?: return null
        mem.put(key, bmp)
        return bmp
    }
}

/** scrambleId 一次会话内取一次就够。 */
object ScrambleIdCache {
    private val map = HashMap<String, Int>()

    @Synchronized
    fun get(photoId: String): Int = map.getOrPut(photoId) { JmApi.scrambleId(photoId) }
}

@Composable
fun RemoteImage(
    key: String,
    url: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderColor: Color = Color(0xFF262A33),
) {
    var bmp by remember(key) { mutableStateOf(ImageLoader.peek(key)) }

    LaunchedEffect(key) {
        if (bmp == null) bmp = ImageLoader.load(key, url)
    }

    Box(modifier.background(placeholderColor), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        }
    }
}
