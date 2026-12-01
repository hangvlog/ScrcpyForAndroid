package io.github.miuzarte.scrcpyforandroid.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal object LocalWeChatPluginDownloader {

    suspend fun downloadWithSha256(
        url: String,
        dest: File,
        onProgress: (progress: Float?, statusText: String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            useCaches = false
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("插件包下载失败（HTTP $code）")
            val total = conn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var readTotal = 0L
            var lastEmit = 0L
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (!isActive) throw CancellationException()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || (total > 0 && readTotal >= total)) {
                            lastEmit = now
                            val mbRead = readTotal / (1024f * 1024f)
                            val mbTot = if (total > 0) total / (1024f * 1024f) else 0f
                            val pct = if (total > 0) {
                                (readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            }
                            val text = if (mbTot > 0f) {
                                "下载插件中 ${((pct ?: 0f) * 100).toInt()}%（${"%.1f".format(mbRead)} / ${"%.1f".format(mbTot)} MB）"
                            } else {
                                "下载插件中（${"%.1f".format(mbRead)} MB）"
                            }
                            onProgress(pct, text)
                        }
                    }
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
