package io.github.ddastoor.eventtracker.integrations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

class TextDateParserTest {
    private val zone = ZoneOffset.UTC

    // Fixed anchor: Monday, 2026-12-14 10:30:00 UTC
    private val anchorDate = LocalDate.of(2026, 12, 14)
    private val anchorTime = LocalTime.of(10, 30)
    private val now = ZonedDateTime.of(anchorDate, anchorTime, zone).toEpochSecond()

    private fun epoch(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(LocalDate.of(year, month, day), LocalTime.of(hour, minute), zone).toEpochSecond()

    @Test
    fun `parses relative days today, tomorrow, and yesterday`() {
        val todayRes = TextDateParser.parse("Haircut today", now, zone)!!
        assertEquals(now, todayRes.epochSeconds)
        assertFalse(todayRes.hasExplicitTime)
        assertEquals("today", todayRes.matchedText)

        val tomorrowRes = TextDateParser.parse("Dentist tomorrow", now, zone)!!
        assertEquals(epoch(2026, 12, 15, 9, 0), tomorrowRes.epochSeconds)
        assertFalse(tomorrowRes.hasExplicitTime)

        val yesterdayRes = TextDateParser.parse("Gym yesterday", now, zone)!!
        assertEquals(epoch(2026, 12, 13, 9, 0), yesterdayRes.epochSeconds)
        assertFalse(yesterdayRes.hasExplicitTime)
    }

    @Test
    fun `parses next day of week`() {
        // Anchor is Monday 2026-12-14 -> next friday is 2026-12-18
        val res = TextDateParser.parse("Meet Dr. Patel next friday", now, zone)!!
        assertEquals(epoch(2026, 12, 18, 9, 0), res.epochSeconds)
        assertFalse(res.hasExplicitTime)
        assertEquals("next friday", res.matchedText)
    }

    @Test
    fun `parses day-month, month-day-year, ISO, and numeric slash dates`() {
        val dayMonth = TextDateParser.parse("Service on 18 Dec", now, zone)!!
        assertEquals(epoch(2026, 12, 18, 9, 0), dayMonth.epochSeconds)
        assertFalse(dayMonth.hasExplicitTime)

        val monthDayYear = TextDateParser.parse("Renewal Dec 18, 2026", now, zone)!!
        assertEquals(epoch(2026, 12, 18, 9, 0), monthDayYear.epochSeconds)
        assertFalse(monthDayYear.hasExplicitTime)

        val iso = TextDateParser.parse("Invoice dated 2026-12-18", now, zone)!!
        assertEquals(epoch(2026, 12, 18, 9, 0), iso.epochSeconds)
        assertFalse(iso.hasExplicitTime)

        val numericSlash = TextDateParser.parse("Warranty until 18/12/2026", now, zone)!!
        assertEquals(epoch(2026, 12, 18, 9, 0), numericSlash.epochSeconds)
        assertFalse(numericSlash.hasExplicitTime)
    }

    @Test
    fun `parses explicit 12-hour and 24-hour times attached to dates`() {
        val pmRes = TextDateParser.parse("Appointment on 18 Dec at 4:30 pm", now, zone)!!
        assertEquals(epoch(2026, 12, 18, 16, 30), pmRes.epochSeconds)
        assertTrue(pmRes.hasExplicitTime)

        val twentyFourRes = TextDateParser.parse("Oil change tomorrow 16:30", now, zone)!!
        assertEquals(epoch(2026, 12, 15, 16, 30), twentyFourRes.epochSeconds)
        assertTrue(twentyFourRes.hasExplicitTime)

        val compactAmRes = TextDateParser.parse("Dentist next friday 11am Dr. Patel", now, zone)!!
        assertEquals(epoch(2026, 12, 18, 11, 0), compactAmRes.epochSeconds)
        assertTrue(compactAmRes.hasExplicitTime)
    }

    @Test
    fun `parses standalone time anchored on today`() {
        val res = TextDateParser.parse("Call clinic at 5:30 pm", now, zone)
        assertNotNull(res)
        res!!
        assertEquals(epoch(2026, 12, 14, 17, 30), res.epochSeconds)
        assertTrue(res.hasExplicitTime)
        val parsedLocal = Instant.ofEpochSecond(res.epochSeconds).atZone(zone)
        assertEquals(anchorDate, parsedLocal.toLocalDate())
        assertEquals(LocalTime.of(17, 30), parsedLocal.toLocalTime())
    }

    @Test
    fun `returns null for blank or non-date text`() {
        assertNull(TextDateParser.parse("", now, zone))
        assertNull(TextDateParser.parse("   ", now, zone))
        assertNull(TextDateParser.parse("Synthetic 5W-30 oil change at Bosch", now, zone))
        assertNull(TextDateParser.parse("Odometer 42500 km", now, zone))
    }
}
