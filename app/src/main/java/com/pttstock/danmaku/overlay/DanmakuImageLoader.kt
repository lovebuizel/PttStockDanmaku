package com.pttstock.danmaku.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Asynchronous HTTPS-only image downloader and downsampling LRU cache for inline image danmaku.
 *
 * Security protections:
 * - Enforces HTTPS on initial request and across all redirects.
 * - Blocks DNS resolution to loopback, RFC1918 private LAN, link-local, CGNAT, ULA, and multicast IPs (anti-SSRF).
 * - Caps download payload size (3 MB) and decoded pixel count (anti-decompression-bomb).
 */
class DanmakuImageLoader {

    companion object {
        private const val MAX_DOWNLOAD_BYTES = 3 * 1024 * 1024 // 3 MB cap
        private const val MAX_SOURCE_DIMENSION = 10_000
        private const val MAX_SOURCE_PIXELS = 40_000_000L
        private const val MAX_DECODED_WIDTH = 480
        private const val MAX_DECODED_HEIGHT = 320
        private const val CACHE_ENTRIES = 24
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        internal fun isBlockedAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress
            ) {
                return true
            }
            if (addr is Inet4Address) {
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                val second = b[1].toInt() and 0xFF
                // CGNAT 100.64.0.0/10, benchmark 198.18.0.0/15, reserved >= 240.0.0.0
                if (first == 100 && second in 64..127) return true
                if (first == 198 && (second == 18 || second == 19)) return true
                if (first >= 240 || first == 0) return true
            } else if (addr is Inet6Address) {
                val first = addr.address[0].toInt() and 0xFF
                // Unique Local Addresses (fc00::/7)
                if ((first and 0xFE) == 0xFC) return true
            }
            return false
        }
    }

    private val safePublicDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val resolved = Dns.SYSTEM.lookup(hostname)
            val publicOnly = resolved.filterNot { isBlockedAddress(it) }
            if (publicOnly.isEmpty()) {
                throw UnknownHostException("Blocked non-public address for host")
            }
            return publicOnly
        }
    }

    private val client = OkHttpClient.Builder()
        .dns(safePublicDns)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            if (!req.isHttps) {
                throw IOException("Cleartext HTTP blocked")
            }
            chain.proceed(req)
        }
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
        if (!url.startsWith("https://", ignoreCase = true)) return null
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
        } catch (_: Throwable) {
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
        if (srcW > MAX_SOURCE_DIMENSION || srcH > MAX_SOURCE_DIMENSION) return null
        if (srcW.toLong() * srcH.toLong() > MAX_SOURCE_PIXELS) return null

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
