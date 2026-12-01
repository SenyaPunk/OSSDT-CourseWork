// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.roundToInt
import ru.senyapunk.devsyncmessenger.domain.model.PendingAttachment

private const val MAX_ATTACHMENT_BYTES = 1_048_576
private const val LARGE_PHOTO_EDGE = 1600
private const val PREVIEW_EDGE = 960
internal const val MAX_AVATAR_BYTES = 48 * 1024
private const val AVATAR_EDGE = 256

internal fun attachmentMimeType(name: String): String =
    MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.ROOT))
        ?: "application/octet-stream"

internal object AttachmentImages {
    fun readAttachment(resolver: ContentResolver, uri: Uri): PendingAttachment {
        val originalName =
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        val safeName = originalName.orEmpty().replace(Regex("[\\\\/\\p{Cntrl}]"), "_").trim()
        val mime = resolver.getType(uri) ?: attachmentMimeType(safeName)
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        val fullName =
            when {
                safeName.isEmpty() -> "attachment." + (extension ?: "bin")
                mime.startsWith("image/") &&
                    !attachmentMimeType(safeName).startsWith("image/") &&
                    extension != null -> "$safeName.$extension"
                else -> safeName
            }
        val name = boundedName(fullName)
        val open: () -> InputStream = {
            resolver.openInputStream(uri) ?: throw IOException("Unable to open the attachment.")
        }
        val bytes = open().use(::readUpToAttachmentLimit)
        if (bytes.isEmpty()) throw IOException("Choose a file that is not empty.")
        if (bytes.size <= MAX_ATTACHMENT_BYTES) return PendingAttachment(name, bytes)

        if (
            mime !in
                setOf(
                    "image/jpeg",
                    "image/png",
                    "image/webp",
                    "image/heic",
                    "image/heif",
                    "image/avif",
                )
        ) {
            throw IOException("This file exceeds 1 MiB. Choose a smaller file.")
        }
        val bitmap =
            if (Build.VERSION.SDK_INT >= 28) {
                decodeModern(ImageDecoder.createSource(resolver, uri), LARGE_PHOTO_EDGE)
            } else {
                decodeLegacy(open, LARGE_PHOTO_EDGE)
            } ?: throw IOException("Unable to read this photo. Choose a JPEG, PNG or WebP image.")
        return encodePhoto(name, bitmap)
    }

    fun preview(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty() || bytes.size > MAX_ATTACHMENT_BYTES) return null
        return if (Build.VERSION.SDK_INT >= 28) {
            decodeModern(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), PREVIEW_EDGE)
        } else {
            decodeLegacy({ bytes.inputStream() }, PREVIEW_EDGE)
        }
    }

    fun avatarPreview(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty() || bytes.size > 384 * 1024) return null
        return if (Build.VERSION.SDK_INT >= 28) {
            decodeModern(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), AVATAR_EDGE)
        } else {
            decodeLegacy({ bytes.inputStream() }, AVATAR_EDGE)
        }
    }

    fun prepareAvatar(resolver: ContentResolver, uri: Uri): ByteArray {
        val bitmap =
            if (Build.VERSION.SDK_INT >= 28) {
                decodeModern(ImageDecoder.createSource(resolver, uri), AVATAR_EDGE)
            } else {
                decodeLegacy(
                    { resolver.openInputStream(uri) ?: throw IOException("Photo unavailable") },
                    AVATAR_EDGE,
                )
            } ?: throw IOException("Unable to read this photo")
        try {
            val side = minOf(bitmap.width, bitmap.height)
            val cropped =
                Bitmap.createBitmap(
                    bitmap,
                    (bitmap.width - side) / 2,
                    (bitmap.height - side) / 2,
                    side,
                    side,
                )
            try {
                for (quality in intArrayOf(84, 70, 55)) {
                    val output = ByteArrayOutputStream()
                    if (
                        cropped.compress(Bitmap.CompressFormat.JPEG, quality, output) &&
                            output.size() in 1..MAX_AVATAR_BYTES
                    )
                        return output.toByteArray()
                }
            } finally {
                if (cropped !== bitmap) cropped.recycle()
            }
            throw IOException("Unable to resize the profile photo")
        } finally {
            bitmap.recycle()
        }
    }

    @androidx.annotation.RequiresApi(28)
    private fun decodeModern(source: ImageDecoder.Source, edge: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = info.size
            val factor = minOf(1.0, edge.toDouble() / maxOf(size.width, size.height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(
                (size.width * factor).roundToInt().coerceAtLeast(1),
                (size.height * factor).roundToInt().coerceAtLeast(1),
            )
        }

    private fun decodeLegacy(open: () -> InputStream, edge: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > edge * 2) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        val bitmap = open().use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val orientation =
            try {
                open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
            } catch (_: IOException) {
                ExifInterface.ORIENTATION_NORMAL
            }
        val matrix = Matrix()
        val mirrored = orientation in setOf(2, 4, 5, 7)
        val angle =
            when (orientation) {
                3,
                4 -> 180f
                5,
                8 -> 270f
                6,
                7 -> 90f
                else -> 0f
            }
        if (mirrored) matrix.postScale(-1f, 1f)
        if (angle != 0f) matrix.postRotate(angle)
        val factor = minOf(1f, edge.toFloat() / maxOf(bitmap.width, bitmap.height))
        if (factor < 1f) matrix.postScale(factor, factor)
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun encodePhoto(name: String, bitmap: Bitmap): PendingAttachment {
        val transparent = bitmap.hasAlpha()
        val format =
            when {
                !transparent -> Bitmap.CompressFormat.JPEG
                Build.VERSION.SDK_INT >= 30 -> Bitmap.CompressFormat.WEBP_LOSSY
                else -> Bitmap.CompressFormat.WEBP
            }
        val extension = if (transparent) "webp" else "jpg"
        var photo = bitmap
        try {
            for (edge in intArrayOf(LARGE_PHOTO_EDGE, 1200, 900, 600)) {
                val scale = minOf(1f, edge.toFloat() / maxOf(photo.width, photo.height))
                if (scale < 1f) {
                    val scaled =
                        Bitmap.createScaledBitmap(
                            photo,
                            (photo.width * scale).roundToInt().coerceAtLeast(1),
                            (photo.height * scale).roundToInt().coerceAtLeast(1),
                            true,
                        )
                    if (scaled !== photo) photo.recycle()
                    photo = scaled
                }
                val output = ByteArrayOutputStream()
                if (
                    photo.compress(format, 84, output) && output.size() in 1..MAX_ATTACHMENT_BYTES
                ) {
                    val stem = name.substringBeforeLast('.', name).ifBlank { "photo" }
                    return PendingAttachment(boundedName("$stem.$extension"), output.toByteArray())
                }
            }
            throw IOException("Unable to prepare this photo. Choose a smaller image.")
        } finally {
            photo.recycle()
        }
    }

    private fun boundedName(name: String): String {
        if (name.length <= 120) return name
        val extension = name.substringAfterLast('.', "")
        if (extension.length !in 1..12) return name.take(120)
        return name.substringBeforeLast('.').take(119 - extension.length) + ".$extension"
    }

    private fun readUpToAttachmentLimit(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() <= MAX_ATTACHMENT_BYTES) {
            val count =
                input.read(buffer, 0, minOf(buffer.size, MAX_ATTACHMENT_BYTES + 1 - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
