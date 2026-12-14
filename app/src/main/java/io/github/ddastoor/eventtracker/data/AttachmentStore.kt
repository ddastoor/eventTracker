package io.github.ddastoor.eventtracker.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import io.github.ddastoor.eventtracker.integrations.PhotoHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Files attached to events. New files are copied into [pendingDir] until they are uploaded to
 * Drive; downloaded files are kept in [cacheDir] so the viewer opens them instantly next time;
 * starred event files can also be pinned permanently in [vaultDir] for guaranteed offline access.
 */
class AttachmentStore(
    private val pendingDir: File,
    private val cacheDir: File,
    private val api: GoogleApi,
    private val vaultDir: File? = null,
) {
    private val downloadLock = Mutex()

    fun pendingFile(localKey: String) = File(pendingDir, localKey)

    private fun cachedFile(fileId: String) = File(cacheDir, fileId)

    fun vaultFile(fileId: String): File? = vaultDir?.let { File(it, fileId) }

    fun isInVault(attachment: Attachment): Boolean =
        if (attachment.isLocal) {
            pendingFile(attachment.localKey).exists()
        } else {
            vaultFile(attachment.fileId)?.exists() == true
        }

    /** Copies a picked document into app storage and returns a not-yet-uploaded attachment. */
    suspend fun import(
        resolver: ContentResolver,
        uri: Uri,
        compressPhotos: Boolean = false,
    ): Attachment = withContext(Dispatchers.IO) {
        val key = UUID.randomUUID().toString()
        val dest = pendingFile(key).also { it.parentFile?.mkdirs() }
        val input = resolver.openInputStream(uri) ?: throw IOException("Could not open the selected file")
        input.use { inp -> dest.outputStream().use { inp.copyTo(it) } }
        var name: String? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0)
        }
        val mime = resolver.getType(uri)
            ?: name?.substringAfterLast('.', "")?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase()) }
            ?: "application/octet-stream"
        if (compressPhotos) {
            PhotoHelper.optimizeImageIfNeeded(dest, mime)
        }
        Attachment(Attachment.LOCAL_PREFIX + key, name ?: "file-$key", mime)
    }

    /** A fresh file for the camera app to write a photo into. */
    fun newPhotoTarget(): Pair<Attachment, File> {
        val key = UUID.randomUUID().toString()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = pendingFile(key).also { it.parentFile?.mkdirs() }
        return Attachment(Attachment.LOCAL_PREFIX + key, "photo_$stamp.jpg", "image/jpeg") to file
    }

    /** Optimizes a newly captured local camera photo in-place if it exceeds the compression threshold. */
    fun optimizeLocalPhoto(attachment: Attachment): Boolean {
        if (!attachment.isLocal) return false
        return PhotoHelper.optimizeImageIfNeeded(pendingFile(attachment.localKey), attachment.mimeType)
    }

    /** Reads the EXIF capture timestamp (epoch seconds) if the file is available locally and has EXIF date tags. */
    fun readExifTimestamp(attachment: Attachment, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val file = when {
            attachment.isLocal -> pendingFile(attachment.localKey)
            vaultFile(attachment.fileId)?.exists() == true -> vaultFile(attachment.fileId)!!
            else -> cachedFile(attachment.fileId)
        }
        if (!file.exists()) return null
        return PhotoHelper.readExifTimestamp(file, zone)
    }

    /** After upload, keep the local copy as the cached copy of the Drive file. */
    fun adopt(localKey: String, driveFileId: String) {
        val src = pendingFile(localKey)
        if (!src.exists()) return
        cacheDir.mkdirs()
        if (!src.renameTo(cachedFile(driveFileId))) src.delete()
    }

    fun discard(localKey: String) {
        pendingFile(localKey).delete()
    }

    /** Ensures [attachment] is copied into the persistent offline [vaultDir] (downloading if needed). */
    suspend fun ensureInVault(attachment: Attachment): File? {
        if (attachment.isLocal) {
            return pendingFile(attachment.localKey).takeIf { it.exists() }
        }
        val target = vaultFile(attachment.fileId) ?: return null
        if (target.exists()) return target
        val source = open(attachment)
        if (source == target) return target
        return withContext(Dispatchers.IO) {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            source.inputStream().use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    return@withContext null
                }
            }
            target
        }
    }

    fun removeFromVault(fileId: String) {
        vaultFile(fileId)?.delete()
    }

    /** Returns a local file with the attachment's content, checking pending -> vault -> cache -> remote. */
    suspend fun open(attachment: Attachment): File {
        if (attachment.isLocal) {
            val f = pendingFile(attachment.localKey)
            if (f.exists()) return f
            throw IOException("This file is no longer on the device")
        }
        vaultFile(attachment.fileId)?.takeIf { it.exists() }?.let { return it }
        val cached = cachedFile(attachment.fileId)
        if (cached.exists()) return cached
        return downloadLock.withLock {
            vaultFile(attachment.fileId)?.takeIf { it.exists() }?.let { return@withLock it }
            if (!cached.exists()) api.download(attachment.fileId, cached)
            cached
        }
    }

    fun clearAll() {
        pendingDir.deleteRecursively()
        cacheDir.deleteRecursively()
        vaultDir?.deleteRecursively()
    }
}
