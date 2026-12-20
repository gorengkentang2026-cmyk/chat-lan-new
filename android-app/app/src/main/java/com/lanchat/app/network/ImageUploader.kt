package com.lanchat.app.network

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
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

    suspend fun savePhotoToGallery(
        context: Context,
        serverBaseUrl: String,
        relativeOrFullUrl: String
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val memKey = cacheKeyFor(relativeOrFullUrl)
            var bmp = memoryCache.get(memKey) ?: loadFromDiskCache(context.applicationContext, relativeOrFullUrl)
            if (bmp == null) {
                val fullUrl = when {
                    relativeOrFullUrl.startsWith("http") -> relativeOrFullUrl
                    relativeOrFullUrl.startsWith("file://") -> relativeOrFullUrl
                    else -> "$serverBaseUrl$relativeOrFullUrl"
                }
                bmp = if (fullUrl.startsWith("file://")) {
                    val path = Uri.parse(fullUrl).path
                    if (path != null) BitmapFactory.decodeFile(path) else null
                } else {
                    val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6000
                        readTimeout = 10000
                    }
                    conn.inputStream.use { BitmapFactory.decodeStream(it) }
                }
            }
            if (bmp == null) return@withContext false

            val fileName = "RDA_${System.currentTimeMillis()}.jpg"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/RDA Messenger")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                true
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
                if (!dir.exists()) dir.mkdirs()
                val outFile = java.io.File(dir, fileName)
                outFile.outputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), arrayOf("image/jpeg"), null)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun saveVideoToGallery(
        context: Context,
        serverBaseUrl: String,
        relativeOrFullUrl: String
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val fullUrl = when {
                relativeOrFullUrl.startsWith("http") -> relativeOrFullUrl
                relativeOrFullUrl.startsWith("file://") -> relativeOrFullUrl
                else -> "$serverBaseUrl$relativeOrFullUrl"
            }
            val bytes = if (fullUrl.startsWith("file://")) {
                val path = Uri.parse(fullUrl).path ?: return@withContext false
                java.io.File(path).readBytes()
            } else {
                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 30000
                }
                conn.inputStream.use { it.readBytes() }
            }
            if (bytes.isEmpty()) return@withContext false

            val fileName = "RDA_VID_${System.currentTimeMillis()}.mp4"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RDA Messenger")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext false
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                true
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
                if (!dir.exists()) dir.mkdirs()
                val outFile = java.io.File(dir, fileName)
                outFile.writeBytes(bytes)
                MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), arrayOf("video/mp4"), null)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getFileName(context: Context, uri: Uri): String {
        var name = "dokumen_${System.currentTimeMillis()}"
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val v = cursor.getString(idx)
                        if (!v.isNullOrBlank()) name = v
                    }
                }
            }
        }
        return name
    }

    suspend fun uploadDocumentUri(
        context: Context,
        serverBaseUrl: String,
        uri: Uri,
        fileName: String
    ): String? = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
            val bytes = input.use { it.readBytes() }
            if (bytes.isEmpty() || bytes.size > 50 * 1024 * 1024) return@withContext null
            val ext = fileName.substringAfterLast('.', "bin").replace(Regex("[^a-zA-Z0-9]"), "").ifBlank { "bin" }
            val url = URL("$serverBaseUrl/api/upload-raw?ext=$ext")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10000
                readTimeout = 30000
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "application/octet-stream")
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

    suspend fun saveDocumentToDownloads(
        context: Context,
        serverBaseUrl: String,
        relativeOrFullUrl: String,
        fileName: String
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val fullUrl = when {
                relativeOrFullUrl.startsWith("http") -> relativeOrFullUrl
                relativeOrFullUrl.startsWith("file://") -> relativeOrFullUrl
                else -> "$serverBaseUrl$relativeOrFullUrl"
            }
            val bytes = if (fullUrl.startsWith("file://")) {
                val path = Uri.parse(fullUrl).path ?: return@withContext false
                java.io.File(path).readBytes()
            } else {
                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 30000
                }
                conn.inputStream.use { it.readBytes() }
            }
            if (bytes.isEmpty()) return@withContext false

            val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "RDA_Doc_${System.currentTimeMillis()}" }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RDA Messenger")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext false
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                true
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                if (!dir.exists()) dir.mkdirs()
                val outFile = java.io.File(dir, safeName)
                outFile.writeBytes(bytes)
                MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), null, null)
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
