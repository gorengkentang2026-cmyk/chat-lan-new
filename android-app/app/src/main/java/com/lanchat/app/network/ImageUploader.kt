package com.lanchat.app.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ImageUploader {
    private val memoryCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun saveAvatarLocally(context: Context, uri: Uri): String? {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val original = BitmapFactory.decodeStream(input)
            input.close()
            if (original == null) return null
            val scaled = scaleBitmap(original, 400)
            val file = java.io.File(context.filesDir, "my_avatar.jpg")
            file.outputStream().use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, fos)
            }
            Uri.fromFile(file).toString()
        } catch (_: Exception) {
            null
        }
    }

    suspend fun uploadImageUri(
        context: Context,
        serverBaseUrl: String,
        uri: Uri,
        maxDimension: Int = 1080
    ): String? = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
            val original = BitmapFactory.decodeStream(input)
            input.close()
            if (original == null) return@withContext null

            val scaled = scaleBitmap(original, maxDimension)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

            val payload = JSONObject().apply {
                put("filename", "android_${System.currentTimeMillis()}.jpg")
                put("data", base64)
            }.toString()

            val url = URL("$serverBaseUrl/api/upload")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("Content-Type", "application/json")
            }

            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(body)
                val uploadedUrl = json.optString("url", null)
                if (!uploadedUrl.isNullOrBlank()) {
                    memoryCache.put(cacheKeyFor(uploadedUrl), scaled)
                    saveToDiskCache(context, uploadedUrl, scaled)
                }
                return@withContext uploadedUrl
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun uploadVideoUri(
        context: Context,
        serverBaseUrl: String,
        uri: Uri
    ): String? = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
            val bytes = input.use { it.readBytes() }
            val url = URL("$serverBaseUrl/api/upload-raw?ext=mp4")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10000
                readTimeout = 30000
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "video/mp4")
            }
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().readText()
                return@withContext JSONObject(body).optString("url", null)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun cacheKeyFor(urlOrPath: String): String {
        val clean = urlOrPath.trim()
        return if (clean.contains("/uploads/")) {
            clean.substringAfterLast("/").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        } else {
            clean.hashCode().toString()
        }
    }

    private fun saveToDiskCache(context: Context, urlOrPath: String, bmp: Bitmap) {
        runCatching {
            val dir = java.io.File(context.filesDir, "img_cache").apply { mkdirs() }
            val outFile = java.io.File(dir, cacheKeyFor(urlOrPath))
            outFile.outputStream().use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            }
        }
    }

    private fun loadFromDiskCache(context: Context, urlOrPath: String): Bitmap? {
        return runCatching {
            val dir = java.io.File(context.filesDir, "img_cache")
            val f = java.io.File(dir, cacheKeyFor(urlOrPath))
            if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath) else null
        }.getOrNull()
    }

    fun loadInto(
        scope: CoroutineScope,
        serverBaseUrl: String,
        relativeOrFullUrl: String,
        imageView: ImageView,
        placeholderRes: Int? = null
    ) {
        if (relativeOrFullUrl.isBlank()) {
            imageView.tag = null
            if (placeholderRes != null) {
                imageView.setImageResource(placeholderRes)
            } else {
                imageView.setImageDrawable(null)
            }
            return
        }
        val fullUrl = when {
            relativeOrFullUrl.startsWith("http") -> relativeOrFullUrl
            relativeOrFullUrl.startsWith("file://") -> relativeOrFullUrl
            else -> "$serverBaseUrl$relativeOrFullUrl"
        }

        val memKey = cacheKeyFor(relativeOrFullUrl)
        imageView.tag = fullUrl
        val cached = memoryCache.get(memKey) ?: memoryCache.get(fullUrl)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }

        val appCtx = imageView.context.applicationContext
        val diskCached = loadFromDiskCache(appCtx, relativeOrFullUrl)
        if (diskCached != null) {
            memoryCache.put(memKey, diskCached)
            imageView.setImageBitmap(diskCached)
            return
        }

        if (placeholderRes != null) {
            imageView.setImageResource(placeholderRes)
        } else {
            imageView.setImageDrawable(null)
        }

        scope.launch(Dispatchers.IO) {
            try {
                val bmp = if (fullUrl.startsWith("file://")) {
                    val path = Uri.parse(fullUrl).path
                    if (path != null) BitmapFactory.decodeFile(path) else null
                } else {
                    val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 8000
                    }
                    conn.inputStream.use { BitmapFactory.decodeStream(it) }
                }
                if (bmp != null) {
                    memoryCache.put(memKey, bmp)
                    memoryCache.put(fullUrl, bmp)
                    saveToDiskCache(appCtx, relativeOrFullUrl, bmp)
                    withContext(Dispatchers.Main) {
                        if (imageView.tag == fullUrl) {
                            imageView.setImageBitmap(bmp)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun scaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
        val newW = (w * ratio).toInt().coerceAtLeast(1)
        val newH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, newW, newH, true)
    }
}
