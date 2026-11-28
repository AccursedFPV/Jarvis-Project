package com.jarvisproject.app

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.IOException

/** A photo or file waiting to go out with the next message. */
data class Pending(val uri: Uri, val name: String, val image: Boolean)

object Attachments {
    private const val MAX_FILE_BYTES = 20 * 1024 * 1024
    private const val MAX_IMAGE_SIDE = 1600

    fun displayName(resolver: ContentResolver, uri: Uri, fallback: String): String {
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: fallback
    }

    fun isImage(resolver: ContentResolver, uri: Uri, name: String): Boolean {
        val type = resolver.getType(uri) ?: ""
        return type.startsWith("image/") ||
            name.lowercase().substringAfterLast('.', "") in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif")
    }

    /** Bytes to upload and the name to give them. Photos are shrunk to JPEG so they send fast. */
    fun read(resolver: ContentResolver, item: Pending): Pair<String, ByteArray> {
        if (item.image) {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, item.uri)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = minOf(1f, MAX_IMAGE_SIDE.toFloat() / maxOf(w, h))
                decoder.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bitmap.recycle()
            return item.name.substringBeforeLast('.') + ".jpg" to out.toByteArray()
        }
        val bytes = resolver.openInputStream(item.uri)?.use { input ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                buffer.write(chunk, 0, n)
                if (buffer.size() > MAX_FILE_BYTES) throw IOException("${item.name} is over 20 MB")
            }
            buffer.toByteArray()
        } ?: throw IOException("could not open ${item.name}")
        return item.name to bytes
    }
}
