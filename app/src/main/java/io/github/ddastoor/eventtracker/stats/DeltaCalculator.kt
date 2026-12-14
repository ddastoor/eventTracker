package io.github.ddastoor.eventtracker.stats

import io.github.ddastoor.eventtracker.data.Event
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs

data class EventDelta(
    val eventId: String,
    val value: Double,
    val unit: String,
    val previousValue: Double?,
    val delta: Double?,
)

/** Pure calculator for numeric readings and deltas between consecutive occurrences of the same type. */
object DeltaCalculator {
    private val prefixUnits = setOf("₹", "$", "€", "£", "¥")

    fun computeAll(events: List<Event>): Map<String, EventDelta> {
        val result = LinkedHashMap<String, EventDelta>()
        val grouped = events.filter { it.numericValue != null }.groupBy { it.typeId }
        for ((_, typeEvents) in grouped) {
            val sorted = typeEvents.sortedWith(compareBy<Event> { it.timestamp }.thenBy { it.id })
            var prev: Event? = null
            for (event in sorted) {
                val value = event.numericValue ?: continue
                val unit = event.valueUnit.trim()
                val prevValue = prev?.numericValue
                val unitsMatch = prev != null && prev.valueUnit.trim().equals(unit, ignoreCase = true)
                val delta = if (unitsMatch && prevValue != null) value - prevValue else null
                result[event.id] = EventDelta(
                    eventId = event.id,
                    value = value,
                    unit = unit,
                    previousValue = if (unitsMatch) prevValue else null,
                    delta = delta,
                )
                prev = event
            }
        }
        return result
    }

    fun formatNumber(v: Double): String {
        val clean = if (abs(v) < 1e-9) 0.0 else v
        val df = DecimalFormat("#,##0.##", DecimalFormatSymbols(Locale.US))
        return df.format(clean)
    }

    fun formatValue(value: Double, unit: String): String {
        val u = unit.trim()
        val negative = value < -1e-9
        val num = formatNumber(abs(value))
        val sign = if (negative) "-" else ""
        return when {
            u.isEmpty() -> "$sign$num"
            u in prefixUnits -> "$sign$u$num"
            else -> "$sign$num $u"
        }
    }

    fun formatValueWithDelta(d: EventDelta): String {
        val base = formatValue(d.value, d.unit)
        val delta = d.delta ?: return base
        val sign = if (delta >= -1e-9) "+" else "-"
        val deltaStr = formatValue(abs(delta), d.unit)
        return "$base ($sign$deltaStr)"
    }
}
