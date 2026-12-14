package io.github.ddastoor.eventtracker.integrations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Photo attachment helpers: reads EXIF capture timestamps and optionally downscales/compresses
 * large photos while preserving EXIF date & orientation metadata. Never modifies PDFs or non-images.
 */
object PhotoHelper {
    private val exifDateFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    private val preservedTags = listOf(
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
    )

    fun readExifTimestamp(file: File, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val exif = ExifInterface(file.absolutePath)
            val rawDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.takeIf { it.isNotBlank() }
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)?.takeIf { it.isNotBlank() }
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)?.takeIf { it.isNotBlank() }
                ?: return@runCatching null
            val offsetStr = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)?.takeIf { it.isNotBlank() }
                ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME)?.takeIf { it.isNotBlank() }
            val ldt = LocalDateTime.parse(rawDate.trim(), exifDateFormatter)
            val resolvedZone = offsetStr?.let { runCatching { ZoneOffset.of(it.trim()) }.getOrNull() } ?: zone
            ldt.atZone(resolvedZone).toEpochSecond()
        }.getOrNull()
    }

    /**
     * Downscales and compresses large raster images in-place when larger than [minBytesToCompress].
     * Preserves EXIF date/orientation tags and only replaces [file] if the result is strictly smaller.
     * Returns true if [file] was replaced with a smaller optimized image.
     */
    fun optimizeImageIfNeeded(
        file: File,
        mimeType: String,
        maxDimension: Int = 2000,
        quality: Int = 85,
        minBytesToCompress: Long = 500_000L,
    ): Boolean {
        val mime = mimeType.lowercase()
        if (!mime.startsWith("image/") || mime == "image/gif" || mime == "image/svg+xml") return false
        if (!file.exists() || !file.isFile) return false
        val originalSize = file.length()
        if (originalSize <= minBytesToCompress) return false

        val format = when (mime) {
            "image/png" -> Bitmap.CompressFormat.PNG
            "image/webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            else -> Bitmap.CompressFormat.JPEG
        }

        val savedExif = runCatching {
            val exif = ExifInterface(file.absolutePath)
            preservedTags.mapNotNull { tag -> exif.getAttribute(tag)?.let { tag to it } }.toMap()
        }.getOrDefault(emptyMap())

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return false

        var sampleSize = 1
        while ((rawW / (sampleSize * 2)) >= maxDimension || (rawH / (sampleSize * 2)) >= maxDimension) {
            sampleSize *= 2
        }

        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sampleSize },
        ) ?: return false

        var scaled: Bitmap? = null
        val tmp = File(file.parentFile, "${file.name}.opt.tmp")
        try {
            val largest = max(decoded.width, decoded.height)
            val target = if (largest > maxDimension) {
                val ratio = maxDimension.toDouble() / largest.toDouble()
                val newW = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
                val newH = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
                decoded.scale(newW, newH).also { scaled = it }
            } else {
                decoded
            }

            val ok = tmp.outputStream().use { out -> target.compress(format, quality, out) }
            if (!ok || !tmp.exists()) {
                tmp.delete()
                return false
            }

            if (savedExif.isNotEmpty() && format != Bitmap.CompressFormat.PNG) {
                runCatching {
                    val outExif = ExifInterface(tmp.absolutePath)
                    savedExif.forEach { (tag, value) -> outExif.setAttribute(tag, value) }
                    outExif.saveAttributes()
                }
            }

            val newSize = tmp.length()
            if (newSize in 1 until originalSize) {
                if (!tmp.renameTo(file)) {
                    file.delete()
                    if (!tmp.renameTo(file)) {
                        tmp.delete()
                        return false
                    }
                }
                return true
            } else {
                tmp.delete()
                return false
            }
        } catch (_: Throwable) {
            tmp.delete()
            return false
        } finally {
            if (scaled != null && scaled !== decoded) scaled?.recycle()
            decoded.recycle()
        }
    }
}
