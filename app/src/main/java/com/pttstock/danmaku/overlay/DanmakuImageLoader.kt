package com.pttstock.danmaku.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Asynchronous image downloader and downsampling LRU cache for inline image danmaku.
 * Caps download size and decoded dimensions so large images never stall rendering or OOM.
 */
class DanmakuImageLoader {

    companion object {
        private const val TAG = "DanmakuImageLoader"
        private const val MAX_DOWNLOAD_BYTES = 3 * 1024 * 1024 // 3 MB cap
        private const val MAX_DECODED_WIDTH = 480
        private const val MAX_DECODED_HEIGHT = 320
        private const val CACHE_ENTRIES = 24
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val cache = object : LruCache<String, Bitmap>(CACHE_ENTRIES) {}

    suspend fun loadBitmap(primaryUrl: String, fallbackUrl: String? = null): Bitmap? =
        withContext(Dispatchers.IO) {
            cache.get(primaryUrl)?.let { return@withContext it }
            if (fallbackUrl != null) {
                cache.get(fallbackUrl)?.let { return@withContext it }
            }

            val primaryBitmap = fetchAndDecode(primaryUrl)
            if (primaryBitmap != null) {
                cache.put(primaryUrl, primaryBitmap)
                return@withContext primaryBitmap
            }

            if (fallbackUrl != null) {
                val fallbackBitmap = fetchAndDecode(fallbackUrl)
                if (fallbackBitmap != null) {
                    cache.put(fallbackUrl, fallbackBitmap)
                    cache.put(primaryUrl, fallbackBitmap)
                    return@withContext fallbackBitmap
                }
            }
            null
        }

    fun shutdown() {
        cache.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    private fun fetchAndDecode(url: String): Bitmap? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "image/webp,image/png,image/jpeg,image/gif,*/*;q=0.8")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val contentType = response.header("Content-Type").orEmpty()
                if (contentType.isNotBlank() &&
                    !contentType.startsWith("image/", ignoreCase = true) &&
                    !contentType.startsWith("application/octet-stream", ignoreCase = true)
                ) {
                    return null
                }

                val body = response.body ?: return null
                val bytes = readLimitedBytes(body.byteStream(), MAX_DOWNLOAD_BYTES) ?: return null
                decodeSampledBitmap(bytes)
            }
        } catch (t: Throwable) {
            Log.d(TAG, "Image fetch failed for $url: ${t.message}")
            null
        }
    }

    private fun readLimitedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return if (total > 0) out.toByteArray() else null
    }

    private fun decodeSampledBitmap(bytes: ByteArray): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sampleSize = 1
        while ((srcW / sampleSize) > MAX_DECODED_WIDTH * 2 ||
            (srcH / sampleSize) > MAX_DECODED_HEIGHT * 2
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }
}
