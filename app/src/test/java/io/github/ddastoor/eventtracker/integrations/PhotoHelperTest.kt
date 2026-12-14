package io.github.ddastoor.eventtracker.integrations

import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhotoHelperTest {

    @Test
    fun `readExifTimestamp extracts TAG_DATETIME_ORIGINAL from temp JPEG`() {
        val cacheDir = RuntimeEnvironment.getApplication().cacheDir
        val jpegFile = File.createTempFile("exif_test_", ".jpg", cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            jpegFile.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            bitmap.recycle()

            val exif = ExifInterface(jpegFile.absolutePath)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:10:15 14:25:30")
            exif.saveAttributes()

            val parsed = PhotoHelper.readExifTimestamp(jpegFile, ZoneOffset.UTC)
            val expected = LocalDateTime.of(2026, 10, 15, 14, 25, 30)
                .atZone(ZoneOffset.UTC)
                .toEpochSecond()
            assertNotNull(parsed)
            assertEquals(expected, parsed)
        } finally {
            jpegFile.delete()
        }
    }

    @Test
    fun `readExifTimestamp returns null for missing file`() {
        val missing = File(RuntimeEnvironment.getApplication().cacheDir, "does_not_exist.jpg")
        assertNull(PhotoHelper.readExifTimestamp(missing, ZoneOffset.UTC))
    }

    @Test
    fun `optimizeImageIfNeeded safely skips PDFs and small images`() {
        val cacheDir = RuntimeEnvironment.getApplication().cacheDir

        // 1. Large PDF (> 500 KB) must never be modified
        val pdfFile = File.createTempFile("doc_test_", ".pdf", cacheDir)
        val pdfBytes = ByteArray(600_000) { idx -> (idx % 127).toByte() }
        pdfFile.writeBytes(pdfBytes)

        // 2. Small JPEG (< 500 KB) must be skipped untouched
        val smallJpeg = File.createTempFile("small_test_", ".jpg", cacheDir)
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        smallJpeg.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bitmap.recycle()
        val originalSmallBytes = smallJpeg.readBytes()

        try {
            assertFalse(PhotoHelper.optimizeImageIfNeeded(pdfFile, "application/pdf"))
            assertArrayEquals(pdfBytes, pdfFile.readBytes())

            assertFalse(PhotoHelper.optimizeImageIfNeeded(smallJpeg, "image/jpeg"))
            assertArrayEquals(originalSmallBytes, smallJpeg.readBytes())
        } finally {
            pdfFile.delete()
            smallJpeg.delete()
        }
    }
}
