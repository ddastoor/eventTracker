package io.github.ddastoor.eventtracker.integrations

import io.github.ddastoor.eventtracker.data.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

class NaturalLanguageParserTest {
    private val zone = ZoneOffset.UTC

    // Fixed anchor: Monday, 2026-12-14 10:30:00 UTC
    private val now = ZonedDateTime.of(LocalDate.of(2026, 12, 14), LocalTime.of(10, 30), zone).toEpochSecond()

    private val haircut = EventType(id = "haircut", name = "Haircut")
    private val dentist = EventType(id = "dentist", name = "Dentist")
    private val oil = EventType(id = "oil", name = "Oil change", defaultUnit = "km")
    private val gym = EventType(id = "gym", name = "Gym")
    private val types = listOf(haircut, dentist, oil, gym)

    private fun epoch(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(LocalDate.of(year, month, day), LocalTime.of(hour, minute), zone).toEpochSecond()

    @Test
    fun `parses type, relative date with time, and note`() {
        val result = NaturalLanguageParser.parse("haircut yesterday 5pm with Sam", types, now, zone)
        assertEquals(haircut, result.type)
        assertEquals(epoch(2026, 12, 13, 17, 0), result.timestamp)
        assertEquals("with Sam", result.note)
        assertNull(result.numericValue)
        assertEquals("", result.valueUnit)
    }

    @Test
    fun `parses future weekday appointment with doctor note`() {
        val result = NaturalLanguageParser.parse("dentist next friday 11am Dr. Patel", types, now, zone)
        assertEquals(dentist, result.type)
        assertEquals(epoch(2026, 12, 18, 11, 0), result.timestamp)
        assertEquals("Dr. Patel", result.note)
        assertNull(result.numericValue)
        assertEquals("", result.valueUnit)
    }

    @Test
    fun `parses multi-word type with numeric reading and unit`() {
        val result = NaturalLanguageParser.parse("oil change 42500 km synthetic", types, now, zone)
        assertEquals(oil, result.type)
        assertNull(result.timestamp)
        assertEquals(42_500.0, result.numericValue!!, 1e-6)
        assertEquals("km", result.valueUnit)
        assertEquals("synthetic", result.note)
    }

    @Test
    fun `parses currency prefix value with commas and preserves note`() {
        val result = NaturalLanguageParser.parse("gym ₹1,200 monthly", types, now, zone)
        assertEquals(gym, result.type)
        assertNull(result.timestamp)
        assertEquals(1_200.0, result.numericValue!!, 1e-6)
        assertEquals("₹", result.valueUnit)
        assertEquals("monthly", result.note)
    }

    @Test
    fun `unknown event type returns null type and preserves full note`() {
        val result = NaturalLanguageParser.parse("car wash waxed exterior", types, now, zone)
        assertNull(result.type)
        assertNull(result.timestamp)
        assertNull(result.numericValue)
        assertEquals("", result.valueUnit)
        assertEquals("car wash waxed exterior", result.note)
    }
}
