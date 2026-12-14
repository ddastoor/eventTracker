package io.github.ddastoor.eventtracker.stats

import io.github.ddastoor.eventtracker.data.Event
import kotlin.math.floor

enum class ExpiryState {
    NONE,
    OK,
    EXPIRING_SOON,
    EXPIRED,
}

data class ExpiryStatus(
    val eventId: String,
    val expiresAt: Long,
    val daysUntilExpiry: Int,
    val state: ExpiryState,
)

/** Pure, deterministic expiry/warranty/renewal date status calculator. */
object ExpiryCalculator {
    private const val SECONDS_PER_DAY = 86_400L
    const val DEFAULT_WINDOW_DAYS = 30

    fun compute(
        event: Event,
        nowEpochSeconds: Long,
        windowDays: Int = DEFAULT_WINDOW_DAYS,
    ): ExpiryStatus? {
        val expiresAt = event.expiresAt?.takeIf { it > 0 } ?: return null
        val daysUntilExpiry = floor((expiresAt - nowEpochSeconds).toDouble() / SECONDS_PER_DAY.toDouble()).toInt()
        val state = when {
            daysUntilExpiry < 0 -> ExpiryState.EXPIRED
            daysUntilExpiry <= windowDays -> ExpiryState.EXPIRING_SOON
            else -> ExpiryState.OK
        }
        return ExpiryStatus(
            eventId = event.id,
            expiresAt = expiresAt,
            daysUntilExpiry = daysUntilExpiry,
            state = state,
        )
    }

    fun computeAll(
        events: List<Event>,
        nowEpochSeconds: Long,
        windowDays: Int = DEFAULT_WINDOW_DAYS,
    ): Map<String, ExpiryStatus> {
        val result = LinkedHashMap<String, ExpiryStatus>()
        for (event in events) {
            val status = compute(event, nowEpochSeconds, windowDays)
            if (status != null) result[event.id] = status
        }
        return result
    }

    fun expiringOrExpiredEvents(
        events: List<Event>,
        nowEpochSeconds: Long,
        windowDays: Int = DEFAULT_WINDOW_DAYS,
    ): List<Pair<Event, ExpiryStatus>> = events.mapNotNull { event ->
        val status = compute(event, nowEpochSeconds, windowDays) ?: return@mapNotNull null
        if (status.state == ExpiryState.EXPIRED || status.state == ExpiryState.EXPIRING_SOON) {
            event to status
        } else {
            null
        }
    }.sortedBy { it.second.expiresAt }
}
