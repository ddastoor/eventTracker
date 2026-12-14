package io.github.ddastoor.eventtracker.integrations

import io.github.ddastoor.eventtracker.data.EventType
import java.time.ZoneId

data class NaturalLanguageResult(
    val type: EventType?,
    val timestamp: Long?,
    val note: String,
    val numericValue: Double?,
    val valueUnit: String,
)

/**
 * Pure parser for natural-language quick-log entries, e.g.:
 * `"Car service 42500 km yesterday at Bosch"` or `"Haircut ₹1,200 today"`.
 */
object NaturalLanguageParser {
    private val prefixCurrencyRegex = Regex("""(₹|\$|€|£|¥)\s*([0-9][0-9,]*(?:\.[0-9]+)?)""")

    private val valueWithUnitRegex = Regex(
        """\b([0-9][0-9,]*(?:\.[0-9]+)?)\s*(km|mi|miles|m|cm|mm|kg|g|lb|lbs|l|ml|oz|hrs?|hours?|mins?|minutes?|sec|steps|kcal|cal|bpm|mmhg|%|usd|inr|eur|gbp|rs)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val bareNumberRegex = Regex("""\b([0-9][0-9,]*(?:\.[0-9]+)?)\b""")

    private val multiSpaceRegex = Regex("""\s+""")

    fun parse(
        input: String,
        types: List<EventType>,
        nowEpochSeconds: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): NaturalLanguageResult {
        var remaining = input.trim()
        if (remaining.isEmpty()) {
            return NaturalLanguageResult(null, null, "", null, "")
        }

        // 1. Match longest EventType.name (case-insensitive word-boundary or prefix match).
        val (matchedType, afterType) = matchType(remaining, types)
        remaining = afterType

        // 2. Extract date/time before numeric values so dates/times aren't parsed as measurements.
        val parsedDate = TextDateParser.parse(remaining, nowEpochSeconds, zone)
        if (parsedDate != null) {
            remaining = removeSpan(remaining, parsedDate.startIndex, parsedDate.endIndex)
        }

        // 3. Extract optional numeric value + unit.
        val (value, unit, afterValue) = extractValueAndUnit(remaining, matchedType?.defaultUnit.orEmpty())
        remaining = afterValue

        val note = cleanNote(remaining)
        return NaturalLanguageResult(
            type = matchedType,
            timestamp = parsedDate?.epochSeconds,
            note = note,
            numericValue = value,
            valueUnit = unit,
        )
    }

    private fun matchType(text: String, types: List<EventType>): Pair<EventType?, String> {
        val sortedTypes = types
            .filter { it.name.isNotBlank() }
            .sortedByDescending { it.name.trim().length }

        // First pass: exact word-boundary match anywhere in the input.
        for (type in sortedTypes) {
            val name = type.name.trim()
            val regex = Regex("""(?<!\p{Alnum})${Regex.escape(name)}(?!\p{Alnum})""", RegexOption.IGNORE_CASE)
            val m = regex.find(text)
            if (m != null) {
                return type to removeSpan(text, m.range.first, m.range.last + 1)
            }
        }

        // Second pass: prefix match at start of input (e.g. "hair" -> "Haircut", >= 3 chars).
        val firstToken = text.takeWhile { !it.isWhitespace() }
        if (firstToken.length >= 3) {
            val prefixMatch = sortedTypes.firstOrNull {
                it.name.trim().startsWith(firstToken, ignoreCase = true)
            }
            if (prefixMatch != null) {
                return prefixMatch to removeSpan(text, 0, firstToken.length)
            }
        }

        return null to text
    }

    private data class ValueExtraction(val value: Double?, val unit: String, val remaining: String)

    private fun extractValueAndUnit(text: String, defaultUnit: String): ValueExtraction {
        // 1. Prefix currency (e.g. ₹1,200 or $45.50)
        prefixCurrencyRegex.find(text)?.let { m ->
            val unit = m.groupValues[1]
            val num = parseDouble(m.groupValues[2])
            if (num != null) {
                return ValueExtraction(num, unit, removeSpan(text, m.range.first, m.range.last + 1))
            }
        }

        // 2. Explicit match against matched type's defaultUnit (if custom unit not in standard list)
        val trimmedDefault = defaultUnit.trim()
        if (trimmedDefault.isNotEmpty()) {
            val customUnitRegex = Regex(
                """\b([0-9][0-9,]*(?:\.[0-9]+)?)\s*${Regex.escape(trimmedDefault)}(?!\p{Alnum})""",
                RegexOption.IGNORE_CASE,
            )
            customUnitRegex.find(text)?.let { m ->
                val num = parseDouble(m.groupValues[1])
                if (num != null) {
                    return ValueExtraction(num, trimmedDefault, removeSpan(text, m.range.first, m.range.last + 1))
                }
            }
        }

        // 3. Value followed by a known unit (e.g. "42500 km", "65.5 kg")
        valueWithUnitRegex.find(text)?.let { m ->
            val num = parseDouble(m.groupValues[1])
            val unit = m.groupValues[2]
            if (num != null) {
                return ValueExtraction(num, unit, removeSpan(text, m.range.first, m.range.last + 1))
            }
        }

        // 4. Bare number when matched type has a defaultUnit
        if (trimmedDefault.isNotEmpty()) {
            bareNumberRegex.find(text)?.let { m ->
                val num = parseDouble(m.groupValues[1])
                if (num != null) {
                    return ValueExtraction(num, trimmedDefault, removeSpan(text, m.range.first, m.range.last + 1))
                }
            }
        }

        return ValueExtraction(null, "", text)
    }

    private fun parseDouble(raw: String): Double? = raw.replace(",", "").toDoubleOrNull()

    private fun removeSpan(text: String, start: Int, end: Int): String {
        val before = text.substring(0, start)
        val after = text.substring(end)
        return "$before $after"
    }

    private fun cleanNote(text: String): String = text
        .replace(multiSpaceRegex, " ")
        .trim()
        .trimStart('-', ':', ',', '·')
        .trimEnd('-', ':', ',', '·')
        .trim()
}
