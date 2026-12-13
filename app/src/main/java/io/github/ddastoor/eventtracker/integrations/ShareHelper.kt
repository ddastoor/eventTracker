package io.github.ddastoor.eventtracker.integrations

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat

typealias IncomingShare = ShareHelper.IncomingShare

/** Extracts incoming Android share sheet payloads (text, files, and Direct Share target IDs). */
object ShareHelper {
    data class IncomingShare(
        val text: String?,
        val subject: String?,
        val streamUri: Uri?,
        val mimeType: String?,
        val shortcutTypeId: String?,
    )

    fun parse(intent: Intent?): IncomingShare? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null

        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.ifBlank { null }
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.ifBlank { null }
        val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val mimeType = intent.type?.takeIf { it.isNotBlank() }

        val rawShortcutId = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
        val shortcutTypeId = rawShortcutId
            ?.takeIf { it.startsWith(ShortcutsManager.SHORTCUT_PREFIX) }
            ?.removePrefix(ShortcutsManager.SHORTCUT_PREFIX)
            ?.takeIf { it.isNotBlank() }

        if (text == null && subject == null && streamUri == null) return null

        return IncomingShare(
            text = text,
            subject = subject,
            streamUri = streamUri,
            mimeType = mimeType,
            shortcutTypeId = shortcutTypeId,
        )
    }

    fun buildInitialNote(share: IncomingShare): String {
        val subject = share.subject?.trim().orEmpty()
        val text = share.text?.trim().orEmpty()
        return when {
            subject.isBlank() -> text
            text.isBlank() -> subject
            text.startsWith(subject, ignoreCase = true) -> text
            else -> "$subject\n$text"
        }
    }
}
