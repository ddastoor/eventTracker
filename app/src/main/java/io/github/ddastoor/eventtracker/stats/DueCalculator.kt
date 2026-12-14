package io.github.ddastoor.eventtracker.stats

import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Snapshot
import kotlin.math.roundToInt

enum class DueState {
    NONE,
    OK,
    DUE_SOON,
    OVERDUE,
}

data class DueStatus(
    val typeId: String,
    val lastTimestamp: Long?,
    val intervalDays: Int,
    val isCustomInterval: Boolean,
    val daysSinceLast: Int,
    val daysUntilDue: Int,
    val state: DueState,
)

/**
 * Pure, deterministic helpers for computing due/overdue status, predicted next occurrence,
 * last-used notes, and event search/filtering.
 */
object DueCalculator {
    private const val SECONDS_PER_DAY = 86_400L
    private const val FUTURE_GRACE_SECONDS = 60L

    fun pastEvents(events: List<Event>, nowEpochSeconds: Long): List<Event> =
        events.filter { it.timestamp <= nowEpochSeconds + FUTURE_GRACE_SECONDS }

    fun upcomingEvents(events: List<Event>, nowEpochSeconds: Long): List<Event> =
        events.filter { it.timestamp > nowEpochSeconds + FUTURE_GRACE_SECONDS }
            .sortedBy { it.timestamp }

    fun recentEvents(events: List<Event>, nowEpochSeconds: Long, limit: Int = 10): List<Event> =
        events.filter { it.timestamp <= nowEpochSeconds + FUTURE_GRACE_SECONDS }
            .sortedByDescending { it.timestamp }
            .take(limit)

    fun compute(type: EventType, events: List<Event>, nowEpochSeconds: Long): DueStatus? {
        val typeEvents = events
            .filter { it.typeId == type.id && it.timestamp <= nowEpochSeconds + FUTURE_GRACE_SECONDS }
            .sortedBy { it.timestamp }
        if (typeEvents.isEmpty()) return null

        val customDays = type.reminderDays?.takeIf { it > 0 }
        val intervalDays: Int
        val isCustomInterval: Boolean
        if (customDays != null) {
            intervalDays = customDays
            isCustomInterval = true
        } else if (typeEvents.size >= 2) {
            val spanSeconds = (typeEvents.last().timestamp - typeEvents.first().timestamp).toDouble()
            val meanGapDays = spanSeconds / (typeEvents.size - 1) / SECONDS_PER_DAY.toDouble()
            intervalDays = meanGapDays.roundToInt().coerceAtLeast(1)
            isCustomInterval = false
        } else {
            return null
        }

        val lastTimestamp = typeEvents.last().timestamp
        val daysSinceLast = ((nowEpochSeconds - lastTimestamp) / SECONDS_PER_DAY).toInt().coerceAtLeast(0)
        val daysUntilDue = intervalDays - daysSinceLast
        val soonThreshold = (intervalDays * 0.2).toInt().coerceIn(1, 3)
        val state = when {
            daysUntilDue < 0 -> DueState.OVERDUE
            daysUntilDue <= soonThreshold -> DueState.DUE_SOON
            else -> DueState.OK
        }
        return DueStatus(
            typeId = type.id,
            lastTimestamp = lastTimestamp,
            intervalDays = intervalDays,
            isCustomInterval = isCustomInterval,
            daysSinceLast = daysSinceLast,
            daysUntilDue = daysUntilDue,
            state = state,
        )
    }

    fun computeAll(snapshot: Snapshot, nowEpochSeconds: Long): Map<String, DueStatus> {
        val byType = snapshot.events.groupBy { it.typeId }
        val result = LinkedHashMap<String, DueStatus>()
        for (type in snapshot.types) {
            val status = compute(type, byType[type.id].orEmpty(), nowEpochSeconds)
            if (status != null) result[type.id] = status
        }
        return result
    }

    fun predictedNextEpochSeconds(type: EventType, events: List<Event>, nowEpochSeconds: Long): Long {
        val intervalDays = compute(type, events, nowEpochSeconds)?.intervalDays
            ?: type.reminderDays?.takeIf { it > 0 }
            ?: 30
        val base = events.asSequence()
            .filter { it.typeId == type.id && it.timestamp <= nowEpochSeconds + FUTURE_GRACE_SECONDS }
            .maxOfOrNull { it.timestamp }
            ?: nowEpochSeconds
        val candidate = base + intervalDays * SECONDS_PER_DAY
        return if (candidate <= nowEpochSeconds) nowEpochSeconds + intervalDays * SECONDS_PER_DAY else candidate
    }

    fun lastNoteForType(events: List<Event>, typeId: String): String? =
        events.asSequence()
            .filter { it.typeId == typeId && it.note.isNotBlank() }
            .maxByOrNull { it.timestamp }
            ?.note

    /**
     * Checks whether [typeId] was already logged within [cooldownMinutes] before [nowEpochSeconds].
     * Returns elapsed seconds `>= 0` if inside the cooldown window, or `null` otherwise.
     */
    fun recentDuplicateSeconds(
        events: List<Event>,
        typeId: String,
        nowEpochSeconds: Long,
        cooldownMinutes: Int?,
    ): Long? {
        if (cooldownMinutes == null || cooldownMinutes <= 0) return null
        val last = events.asSequence()
            .filter { it.typeId == typeId && it.timestamp <= nowEpochSeconds }
            .maxByOrNull { it.timestamp }
            ?: return null
        val elapsed = nowEpochSeconds - last.timestamp
        return if (elapsed in 0 until cooldownMinutes * 60L) elapsed else null
    }

    fun filterEvents(
        events: List<Event>,
        typesById: Map<String, EventType>,
        selectedTypeIds: Collection<String>,
        query: String,
        hasAttachmentOnly: Boolean,
        sinceEpochSeconds: Long?,
        starredOnly: Boolean = false,
    ): List<Event> {
        val typeFilter = if (selectedTypeIds is Set<String>) selectedTypeIds else selectedTypeIds.toSet()
        val q = query.trim()
        return events.filter { event ->
            if (typeFilter.isNotEmpty() && event.typeId !in typeFilter) return@filter false
            if (hasAttachmentOnly && event.attachment == null) return@filter false
            if (starredOnly && !event.isStarred) return@filter false
            if (sinceEpochSeconds != null && event.timestamp < sinceEpochSeconds) return@filter false
            if (q.isNotEmpty()) {
                val matchesNote = event.note.contains(q, ignoreCase = true)
                val matchesAttachment = event.attachment?.name?.contains(q, ignoreCase = true) == true
                val matchesType = typesById[event.typeId]?.name?.contains(q, ignoreCase = true) == true
                if (!matchesNote && !matchesAttachment && !matchesType) return@filter false
            }
            true
        }.sortedByDescending { it.timestamp }
    }
}
