package io.github.ddastoor.eventtracker.integrations

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

data class ParsedDateTime(
    val epochSeconds: Long,
    val matchedText: String,
    val startIndex: Int,
    val endIndex: Int,
    val hasExplicitTime: Boolean,
)

/**
 * Pure `java.time` parser that detects human-written dates and times inside notes or quick-log
 * strings (relative days, month-name dates, ISO/numeric dates, and explicit times).
 */
object TextDateParser {
    private val MONTHS = mapOf(
        "jan" to Month.JANUARY, "january" to Month.JANUARY,
        "feb" to Month.FEBRUARY, "february" to Month.FEBRUARY,
        "mar" to Month.MARCH, "march" to Month.MARCH,
        "apr" to Month.APRIL, "april" to Month.APRIL,
        "may" to Month.MAY,
        "jun" to Month.JUNE, "june" to Month.JUNE,
        "jul" to Month.JULY, "july" to Month.JULY,
        "aug" to Month.AUGUST, "august" to Month.AUGUST,
        "sep" to Month.SEPTEMBER, "sept" to Month.SEPTEMBER, "september" to Month.SEPTEMBER,
        "oct" to Month.OCTOBER, "october" to Month.OCTOBER,
        "nov" to Month.NOVEMBER, "november" to Month.NOVEMBER,
        "dec" to Month.DECEMBER, "december" to Month.DECEMBER,
    )

    private val DAYS = mapOf(
        "mon" to DayOfWeek.MONDAY, "monday" to DayOfWeek.MONDAY,
        "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY, "tuesday" to DayOfWeek.TUESDAY,
        "wed" to DayOfWeek.WEDNESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thu" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY, "thursday" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "friday" to DayOfWeek.FRIDAY,
        "sat" to DayOfWeek.SATURDAY, "saturday" to DayOfWeek.SATURDAY,
        "sun" to DayOfWeek.SUNDAY, "sunday" to DayOfWeek.SUNDAY,
    )

    private const val MONTH_PATTERN =
        "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"

    private const val DOW_PATTERN =
        "mon(?:day)?|tue(?:s(?:day)?)?|wed(?:nesday)?|thu(?:r(?:s(?:day)?)?)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?"

    private val relativeDayRegex = Regex("""\b(today|tomorrow|tmrw|tmr|yesterday)\b""", RegexOption.IGNORE_CASE)
    private val nextDowRegex = Regex("""\b(next|this)\s+($DOW_PATTERN)\b""", RegexOption.IGNORE_CASE)
    private val isoDateRegex = Regex("""\b(\d{4})-(\d{1,2})-(\d{1,2})\b""")
    private val numericDateRegex = Regex("""\b(\d{1,2})[/-](\d{1,2})(?:[/-](\d{2,4}))?\b""")
    private val dayMonthRegex = Regex(
        """\b(\d{1,2})(?:st|nd|rd|th)?\s+($MONTH_PATTERN)(?:\s*,?\s*(\d{4}))?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val monthDayRegex = Regex(
        """\b($MONTH_PATTERN)\s+(\d{1,2})(?:st|nd|rd|th)?(?:\s*,?\s*(\d{4}))?\b""",
        RegexOption.IGNORE_CASE,
    )

    // Matches time directly after a date: ", at 4:30 pm", " at 16:30", " 4:30pm", " 11 am", " 16:30"
    private val trailingTimeRegex = Regex(
        """^\s*,?\s*(?:(?:at|@)\s+)?(?:(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b|([01]?\d|2[0-3]):([0-5]\d)\b)""",
        RegexOption.IGNORE_CASE,
    )

    // Matches time directly before a date: "at 4:30 pm ", "4:30pm "
    private val leadingTimeRegex = Regex(
        """(?:(?:at|@)\s+)?(?:(\d{1,2})(?::(\d{2}))?\s*(am|pm)|([01]?\d|2[0-3]):([0-5]\d))\s*,?\s*$""",
        RegexOption.IGNORE_CASE,
    )

    // Standalone time when no date is present: "at 5:30 pm", "at 16:30", "5:30 pm", "11am"
    private val standaloneTimeRegex = Regex(
        """\b(?:(?:at|@)\s+(?:(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b|([01]?\d|2[0-3]):([0-5]\d)\b)|(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b)""",
        RegexOption.IGNORE_CASE,
    )

    private data class DateMatch(val date: LocalDate, val start: Int, val end: Int)

    fun parse(
        text: String,
        nowEpochSeconds: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): ParsedDateTime? {
        if (text.isBlank()) return null
        val nowZdt = Instant.ofEpochSecond(nowEpochSeconds).atZone(zone)
        val today = nowZdt.toLocalDate()

        val dateMatch = findBestDate(text, today)
        if (dateMatch != null) {
            var start = dateMatch.start
            var end = dateMatch.end
            var time: LocalTime? = null

            // Check for trailing time first (e.g. "18 Dec at 4:30 pm", "tomorrow 16:30")
            val after = text.substring(end)
            val trailing = trailingTimeRegex.find(after)
            if (trailing != null) {
                val parsed = extractTime(
                    trailing.groupValues[1],
                    trailing.groupValues[2],
                    trailing.groupValues[3],
                    trailing.groupValues[4],
                    trailing.groupValues[5],
                )
                if (parsed != null) {
                    time = parsed
                    end += trailing.range.last + 1
                }
            }

            // Otherwise check for leading time (e.g. "at 4:30 pm tomorrow")
            if (time == null && start > 0) {
                val before = text.substring(0, start)
                val leading = leadingTimeRegex.find(before)
                if (leading != null) {
                    val parsed = extractTime(
                        leading.groupValues[1],
                        leading.groupValues[2],
                        leading.groupValues[3],
                        leading.groupValues[4],
                        leading.groupValues[5],
                    )
                    if (parsed != null) {
                        time = parsed
                        start = leading.range.first
                    }
                }
            }

            val hasExplicitTime = time != null
            val resolvedTime = time ?: if (dateMatch.date == today) {
                nowZdt.toLocalTime().truncatedTo(ChronoUnit.SECONDS)
            } else {
                LocalTime.of(9, 0)
            }
            val epochSeconds = ZonedDateTime.of(dateMatch.date, resolvedTime, zone).toEpochSecond()
            return ParsedDateTime(
                epochSeconds = epochSeconds,
                matchedText = text.substring(start, end),
                startIndex = start,
                endIndex = end,
                hasExplicitTime = hasExplicitTime,
            )
        }

        // No date found: look for standalone time like "at 5:30 pm" or "11am"
        val timeMatch = standaloneTimeRegex.find(text) ?: return null
        val time = if (timeMatch.groupValues[6].isNotEmpty()) {
            extractTime(timeMatch.groupValues[6], timeMatch.groupValues[7], timeMatch.groupValues[8], "", "")
        } else {
            extractTime(
                timeMatch.groupValues[1],
                timeMatch.groupValues[2],
                timeMatch.groupValues[3],
                timeMatch.groupValues[4],
                timeMatch.groupValues[5],
            )
        } ?: return null

        val epochSeconds = ZonedDateTime.of(today, time, zone).toEpochSecond()
        val start = timeMatch.range.first
        val end = timeMatch.range.last + 1
        return ParsedDateTime(
            epochSeconds = epochSeconds,
            matchedText = text.substring(start, end),
            startIndex = start,
            endIndex = end,
            hasExplicitTime = true,
        )
    }

    private fun findBestDate(text: String, today: LocalDate): DateMatch? {
        val candidates = mutableListOf<DateMatch>()

        isoDateRegex.findAll(text).forEach { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return@forEach
            val mo = m.groupValues[2].toIntOrNull() ?: return@forEach
            val d = m.groupValues[3].toIntOrNull() ?: return@forEach
            safeDate(y, mo, d)?.let { candidates += DateMatch(it, m.range.first, m.range.last + 1) }
        }

        dayMonthRegex.findAll(text).forEach { m ->
            val d = m.groupValues[1].toIntOrNull() ?: return@forEach
            val mo = MONTHS[m.groupValues[2].lowercase()]?.value ?: return@forEach
            val y = m.groupValues[3].toIntOrNull() ?: today.year
            safeDate(y, mo, d)?.let { candidates += DateMatch(it, m.range.first, m.range.last + 1) }
        }

        monthDayRegex.findAll(text).forEach { m ->
            val mo = MONTHS[m.groupValues[1].lowercase()]?.value ?: return@forEach
            val d = m.groupValues[2].toIntOrNull() ?: return@forEach
            val y = m.groupValues[3].toIntOrNull() ?: today.year
            safeDate(y, mo, d)?.let { candidates += DateMatch(it, m.range.first, m.range.last + 1) }
        }

        numericDateRegex.findAll(text).forEach { m ->
            // Skip spans already covered by an ISO date
            if (candidates.any { m.range.first >= it.start && m.range.last < it.end }) return@forEach
            val first = m.groupValues[1].toIntOrNull() ?: return@forEach
            val second = m.groupValues[2].toIntOrNull() ?: return@forEach
            val rawYear = m.groupValues[3].toIntOrNull()
            val y = when {
                rawYear == null -> today.year
                rawYear < 100 -> 2000 + rawYear
                else -> rawYear
            }
            val (day, month) = when {
                first > 12 -> first to second
                second > 12 -> second to first
                else -> first to second // default DD/MM
            }
            safeDate(y, month, day)?.let { candidates += DateMatch(it, m.range.first, m.range.last + 1) }
        }

        nextDowRegex.findAll(text).forEach { m ->
            val qualifier = m.groupValues[1].lowercase()
            val dow = DAYS[m.groupValues[2].lowercase()] ?: return@forEach
            val date = if (qualifier == "next") {
                today.with(TemporalAdjusters.next(dow))
            } else {
                today.with(TemporalAdjusters.nextOrSame(dow))
            }
            candidates += DateMatch(date, m.range.first, m.range.last + 1)
        }

        relativeDayRegex.findAll(text).forEach { m ->
            val date = when (m.groupValues[1].lowercase()) {
                "today" -> today
                "tomorrow", "tmrw", "tmr" -> today.plusDays(1)
                "yesterday" -> today.minusDays(1)
                else -> return@forEach
            }
            candidates += DateMatch(date, m.range.first, m.range.last + 1)
        }

        // Prefer earliest match; break ties by longest match.
        return candidates.minWithOrNull(compareBy<DateMatch> { it.start }.thenByDescending { it.end - it.start })
    }

    private fun extractTime(
        h12Str: String,
        m12Str: String,
        ampmStr: String,
        h24Str: String,
        m24Str: String,
    ): LocalTime? {
        if (h12Str.isNotEmpty() && ampmStr.isNotEmpty()) {
            val h12 = h12Str.toIntOrNull() ?: return null
            val min = if (m12Str.isEmpty()) 0 else m12Str.toIntOrNull() ?: return null
            if (h12 !in 1..12 || min !in 0..59) return null
            val isPm = ampmStr.equals("pm", ignoreCase = true)
            val h24 = when {
                h12 == 12 && !isPm -> 0
                h12 == 12 && isPm -> 12
                isPm -> h12 + 12
                else -> h12
            }
            return LocalTime.of(h24, min)
        }
        if (h24Str.isNotEmpty() && m24Str.isNotEmpty()) {
            val h24 = h24Str.toIntOrNull() ?: return null
            val min = m24Str.toIntOrNull() ?: return null
            if (h24 !in 0..23 || min !in 0..59) return null
            return LocalTime.of(h24, min)
        }
        return null
    }

    private fun safeDate(year: Int, month: Int, day: Int): LocalDate? =
        try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            null
        }
}
