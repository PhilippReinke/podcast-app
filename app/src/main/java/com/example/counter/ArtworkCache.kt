package com.example.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.LruCache
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Small thumbnails on disk survive process restarts and work offline. */
internal object ArtworkCache {
    private const val DISK_LIMIT = 32L * 1024 * 1024
    private val locks = ConcurrentHashMap<String, Any>()
    private val memory = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun peek(address: String): Bitmap? = memory.get(address)

    // Read a local cover before trying the network.
    private fun loadCached(context: Context, address: String): Bitmap? {
        if (address.isBlank()) return null
        memory.get(address)?.let { return it }
        val file = cacheFile(context, address)
        return runCatching {
            AtomicFile(file).openRead().use { BitmapFactory.decodeStream(it) }
        }.getOrNull()?.also {
            memory.put(address, it)
            file.setLastModified(System.currentTimeMillis())
        }
    }

    private fun cacheFile(context: Context, address: String): File {
        val directory = File(context.cacheDir, "artwork").apply { mkdirs() }
        val key = MessageDigest.getInstance("SHA-256")
            .digest(address.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, "$key.png")
    }

    // Call on an IO thread. Lock per URL so prefetch and visible covers share work.
    fun load(context: Context, address: String): Bitmap? {
        if (address.isBlank()) return null
        memory.get(address)?.let { return it }
        return synchronized(locks.getOrPut(address) { Any() }) {
            memory.get(address) ?: loadDiskOrNetwork(context, address)?.also {
                memory.put(address, it)
            }
        }
    }

    private fun loadDiskOrNetwork(context: Context, address: String): Bitmap? {
        loadCached(context, address)?.let { return it }
        val file = cacheFile(context, address)
        val atomic = AtomicFile(file)
        // A missing or corrupt entry can be retried without losing other covers.
        val bitmap = runCatching {
            val bytes = httpBytes(address, 4 * 1024 * 1024)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val options = BitmapFactory.Options().apply {
                inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 256)
                    .coerceAtLeast(1)
            }
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size, options) ?: return null
            val scale = 256f / maxOf(decoded.width, decoded.height)
            if (scale < 1) {
                Bitmap.createScaledBitmap(decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1), true)
            } else decoded
        }.getOrNull() ?: return null
        runCatching {
            val stream = atomic.startWrite()
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                atomic.finishWrite(stream)
            } catch (error: Exception) {
                atomic.failWrite(stream)
                throw error
            }
            trim(file.parentFile!!)
        }
        return bitmap
    }

    @Synchronized
    private fun trim(directory: File) {
        val files = directory.listFiles()?.filter { it.extension == "png" }
            ?.sortedBy { it.lastModified() }.orEmpty()
        var size = files.sumOf { it.length() }
        for (file in files) {
            if (size <= DISK_LIMIT) break
            val length = file.length()
            if (file.delete()) size -= length
        }
    }
}
