package io.github.ddastoor.eventtracker.integrations

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import io.github.ddastoor.eventtracker.MainActivity
import io.github.ddastoor.eventtracker.R
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Snapshot

/** Manages Android dynamic launcher shortcuts, Direct Share targets, and pinned preset shortcuts. */
object ShortcutsManager {
    const val SHORTCUT_PREFIX = "preset_"
    const val SEARCH_SHORTCUT_ID = "quick_search"
    const val SHARE_CATEGORY = "io.github.ddastoor.eventtracker.category.SHARE_TARGET"

    private const val MAX_DYNAMIC_SHORTCUTS = 4
    private const val MAX_PRESET_SHORTCUTS = MAX_DYNAMIC_SHORTCUTS - 1
    private const val ICON_SIZE_PX = 96
    private const val SEARCH_BADGE_COLOR = 0xFF1E5AA8.toInt()

    fun refreshDynamicShortcuts(context: Context, snapshot: Snapshot) {
        val lastTimestampByType = HashMap<String, Long>()
        val countByType = HashMap<String, Int>()
        for (event in snapshot.events) {
            val prev = lastTimestampByType[event.typeId]
            if (prev == null || event.timestamp > prev) {
                lastTimestampByType[event.typeId] = event.timestamp
            }
            countByType[event.typeId] = (countByType[event.typeId] ?: 0) + 1
        }

        val topPresets = snapshot.types
            .filter { it.isPreset }
            .sortedWith(
                compareByDescending<EventType> { lastTimestampByType[it.id] ?: Long.MIN_VALUE }
                    .thenByDescending { countByType[it.id] ?: 0 }
                    .thenBy { it.name.lowercase() },
            )
            .take(MAX_PRESET_SHORTCUTS)

        val shortcuts = buildList(topPresets.size + 1) {
            add(buildSearchShortcut(context))
            topPresets.forEach { type ->
                add(buildShortcutInfo(context, type, includeShareCategory = true))
            }
        }

        runCatching {
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
    }

    fun pinPresetShortcut(context: Context, type: EventType): Boolean {
        return runCatching {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
            val shortcut = buildShortcutInfo(context, type, includeShareCategory = false)
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        }.getOrDefault(false)
    }

    private fun buildSearchShortcut(context: Context): ShortcutInfoCompat {
        val intent = Intent(
            Intent.ACTION_VIEW,
            "eventtracker://search".toUri(),
            context,
            MainActivity::class.java,
        )
        val shortLabel = runCatching { context.getString(R.string.shortcut_search_short) }
            .getOrDefault("When did I last?")
        val longLabel = runCatching { context.getString(R.string.shortcut_search_long) }
            .getOrDefault("Search past events")

        return ShortcutInfoCompat.Builder(context, SEARCH_SHORTCUT_ID)
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(buildSearchBadgeIcon())
            .setIntent(intent)
            .build()
    }

    private fun buildSearchBadgeIcon(): IconCompat {
        val bitmap = createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = ICON_SIZE_PX / 2f
        val radius = center - 4f

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SEARCH_BADGE_COLOR
        }
        canvas.drawCircle(center, center, radius, circlePaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
        }
        val lensCenterX = center - 5f
        val lensCenterY = center - 5f
        val lensRadius = 17f
        canvas.drawCircle(lensCenterX, lensCenterY, lensRadius, strokePaint)
        canvas.drawLine(
            lensCenterX + 12f,
            lensCenterY + 12f,
            center + 21f,
            center + 21f,
            strokePaint,
        )

        return IconCompat.createWithBitmap(bitmap)
    }

    private fun buildShortcutInfo(
        context: Context,
        type: EventType,
        includeShareCategory: Boolean,
    ): ShortcutInfoCompat {
        val shortLabel = type.name.ifBlank { "Event" }
        val longLabel = if (type.emoji.isNotBlank()) "${type.emoji} $shortLabel" else shortLabel
        val intent = Intent(
            Intent.ACTION_VIEW,
            "eventtracker://log?type=${Uri.encode(type.id)}".toUri(),
            context,
            MainActivity::class.java,
        )

        val builder = ShortcutInfoCompat.Builder(context, "$SHORTCUT_PREFIX${type.id}")
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(buildBadgeIcon(type))
            .setIntent(intent)

        if (includeShareCategory) {
            builder.setCategories(setOf(SHARE_CATEGORY))
            builder.setLongLived(true)
        }

        return builder.build()
    }

    private fun buildBadgeIcon(type: EventType): IconCompat {
        val bitmap = createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = ICON_SIZE_PX / 2f
        val radius = center - 4f

        val rawColor = type.color.toInt()
        val bgColor = if (Color.alpha(rawColor) == 0) rawColor or 0xFF000000.toInt() else rawColor

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = bgColor
        }
        canvas.drawCircle(center, center, radius, circlePaint)

        val label = type.emoji.trim().ifBlank {
            type.name.trim().take(1).uppercase().ifBlank { "?" }
        }
        val fgColor = if (ColorUtils.calculateLuminance(bgColor) > 0.45) {
            0xFF1B1B1F.toInt()
        } else {
            Color.WHITE
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fgColor
            textAlign = Paint.Align.CENTER
            textSize = if (type.emoji.isNotBlank()) 42f else 46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val baseline = center - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, center, baseline, textPaint)

        return IconCompat.createWithBitmap(bitmap)
    }
}
