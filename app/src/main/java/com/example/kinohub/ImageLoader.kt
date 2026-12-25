package com.example.kinohub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ImageLoader {
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 12; AndroidTV) KinoHubTV/2.0"
    private val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    private val cache = object : LruCache<String, Bitmap>((maxKb / 7).coerceAtLeast(6144)) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun clear() {
        cache.evictAll()
    }

    fun load(
        scope: CoroutineScope,
        url: String,
        target: ImageView,
        maxDimPx: Int = 420,
        onLoaded: (Boolean) -> Unit = {}
    ) {
        target.tag = url
        if (url.isBlank()) {
            target.setImageDrawable(null)
            onLoaded(false)
            return
        }
        cache.get(url)?.let {
            target.setImageBitmap(it)
            onLoaded(true)
            return
        }
        target.setImageDrawable(null)
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { fetchBitmap(url, maxDimPx) }
            if (target.tag == url) {
                if (bmp != null) {
                    cache.put(url, bmp)
                    target.setImageBitmap(bmp)
                    onLoaded(true)
                } else {
                    onLoaded(false)
                }
            }
        }
    }

    private fun fetchBitmap(startUrl: String, maxDimPx: Int): Bitmap? {
        return try {
            val bytes = downloadWithRedirects(startUrl) ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxDimPx || bounds.outHeight / sample > maxDimPx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadWithRedirects(startUrl: String): ByteArray? {
        var current = startUrl
        repeat(5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 9000
            conn.readTimeout = 9000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return null
                    current = URL(URL(current), loc).toString()
                } else if (code in 200..299) {
                    return conn.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                            if (out.size() > 4 * 1024 * 1024) return null
                        }
                        out.toByteArray()
                    }
                } else {
                    return null
                }
            } finally {
                conn.disconnect()
            }
        }
        return null
    }
}
