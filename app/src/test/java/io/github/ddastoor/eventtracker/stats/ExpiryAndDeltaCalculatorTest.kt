package io.github.ddastoor.eventtracker.stats

import io.github.ddastoor.eventtracker.data.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ExpiryAndDeltaCalculatorTest {
    private val day = 86_400L
    private val now = 1_750_000_000L

    private fun event(
        id: String,
        timestamp: Long = now,
        typeId: String = "t1",
        expiresAt: Long? = null,
        numericValue: Double? = null,
        valueUnit: String = "",
    ) = Event(
        id = id,
        timestamp = timestamp,
        typeId = typeId,
        expiresAt = expiresAt,
        numericValue = numericValue,
        valueUnit = valueUnit,
    )

    // --- ExpiryCalculator ---

    @Test
    fun `ExpiryCalculator returns null when expiresAt is null or non-positive`() {
        assertNull(ExpiryCalculator.compute(event("e1", expiresAt = null), now))
        assertNull(ExpiryCalculator.compute(event("e2", expiresAt = 0L), now))
        assertNull(ExpiryCalculator.compute(event("e3", expiresAt = -100L), now))
    }

    @Test
    fun `ExpiryCalculator classifies OK, EXPIRING_SOON, and EXPIRED accurately`() {
        val ok = ExpiryCalculator.compute(event("ok", expiresAt = now + 31 * day), now)
        assertNotNull(ok)
        assertEquals(31, ok!!.daysUntilExpiry)
        assertEquals(ExpiryState.OK, ok.state)

        val soonEdge = ExpiryCalculator.compute(event("soon30", expiresAt = now + 30 * day), now)!!
        assertEquals(30, soonEdge.daysUntilExpiry)
        assertEquals(ExpiryState.EXPIRING_SOON, soonEdge.state)

        val soonToday = ExpiryCalculator.compute(event("today", expiresAt = now + 3600L), now)!!
        assertEquals(0, soonToday.daysUntilExpiry)
        assertEquals(ExpiryState.EXPIRING_SOON, soonToday.state)

        val expired = ExpiryCalculator.compute(event("exp", expiresAt = now - 3 * day), now)!!
        assertEquals(-3, expired.daysUntilExpiry)
        assertEquals(ExpiryState.EXPIRED, expired.state)

        val justExpired = ExpiryCalculator.compute(event("justExp", expiresAt = now - 60L), now)!!
        assertEquals(-1, justExpired.daysUntilExpiry)
        assertEquals(ExpiryState.EXPIRED, justExpired.state)
    }

    @Test
    fun `ExpiryCalculator expiringOrExpiredEvents filters and sorts by earliest expiresAt`() {
        val eNoExp = event("none", expiresAt = null)
        val eOk = event("ok", expiresAt = now + 90 * day)
        val eSoonLater = event("soon20", expiresAt = now + 20 * day)
        val eSoonEarlier = event("soon5", expiresAt = now + 5 * day)
        val eExpiredRecent = event("exp2", expiresAt = now - 2 * day)
        val eExpiredOld = event("exp10", expiresAt = now - 10 * day)

        val ordered = ExpiryCalculator.expiringOrExpiredEvents(
            listOf(eNoExp, eOk, eSoonLater, eExpiredRecent, eSoonEarlier, eExpiredOld),
            now,
        )

        assertEquals(
            listOf("exp10", "exp2", "soon5", "soon20"),
            ordered.map { it.first.id },
        )
        assertEquals(
            listOf(
                ExpiryState.EXPIRED,
                ExpiryState.EXPIRED,
                ExpiryState.EXPIRING_SOON,
                ExpiryState.EXPIRING_SOON,
            ),
            ordered.map { it.second.state },
        )

        val all = ExpiryCalculator.computeAll(listOf(eNoExp, eOk, eSoonEarlier), now)
        assertEquals(setOf("ok", "soon5"), all.keys)
    }

    // --- DeltaCalculator ---

    @Test
    fun `DeltaCalculator computes chronological deltas per type and handles unit matching`() {
        val events = listOf(
            // Deliberately out of chronological order
            event("oil3", timestamp = now - 1 * day, typeId = "oil", numericValue = 47_800.0, valueUnit = "km"),
            event("oil1", timestamp = now - 90 * day, typeId = "oil", numericValue = 42_150.0, valueUnit = "KM"),
            event("oil2", timestamp = now - 45 * day, typeId = "oil", numericValue = 45_000.0, valueUnit = " km "),
            // Unit mismatch breaks delta chain
            event("oil4", timestamp = now, typeId = "oil", numericValue = 30_000.0, valueUnit = "mi"),
            // Separate type should not interfere
            event("weight1", timestamp = now - 10 * day, typeId = "weight", numericValue = 75.5, valueUnit = "kg"),
            event("weight2", timestamp = now - 2 * day, typeId = "weight", numericValue = 73.0, valueUnit = "kg"),
            // Event without numeric value ignored
            event("noVal", timestamp = now - 5 * day, typeId = "oil", numericValue = null, valueUnit = "km"),
        )

        val deltas = DeltaCalculator.computeAll(events)
        assertNull(deltas["noVal"])

        // First oil reading: no previous value
        assertNull(deltas["oil1"]!!.previousValue)
        assertNull(deltas["oil1"]!!.delta)

        // Second oil reading: case-insensitive trimmed unit match ("KM" vs " km ")
        assertEquals(42_150.0, deltas["oil2"]!!.previousValue!!, 1e-6)
        assertEquals(2_850.0, deltas["oil2"]!!.delta!!, 1e-6)

        // Third oil reading
        assertEquals(45_000.0, deltas["oil3"]!!.previousValue!!, 1e-6)
        assertEquals(2_800.0, deltas["oil3"]!!.delta!!, 1e-6)

        // Fourth oil reading: unit switched from km to mi -> delta is null
        assertNull(deltas["oil4"]!!.previousValue)
        assertNull(deltas["oil4"]!!.delta)

        // Weight: negative delta
        assertEquals(75.5, deltas["weight2"]!!.previousValue!!, 1e-6)
        assertEquals(-2.5, deltas["weight2"]!!.delta!!, 1e-6)
    }

    @Test
    fun `DeltaCalculator formats positive, negative, zero, bare, and currency prefix values`() {
        assertEquals("47,800 km", DeltaCalculator.formatValue(47_800.0, "km"))
        assertEquals("-2.5 kg", DeltaCalculator.formatValue(-2.5, "kg"))
        assertEquals("0 km", DeltaCalculator.formatValue(-0.0, "km"))
        assertEquals("1,250", DeltaCalculator.formatValue(1_250.0, ""))
        assertEquals("₹1,200", DeltaCalculator.formatValue(1_200.0, "₹"))
        assertEquals("-$45.5", DeltaCalculator.formatValue(-45.5, "$"))
        assertEquals("€99.99", DeltaCalculator.formatValue(99.99, "€"))

        // formatValueWithDelta
        val pos = EventDelta("e1", value = 47_800.0, unit = "km", previousValue = 42_150.0, delta = 5_650.0)
        assertEquals("47,800 km (+5,650 km)", DeltaCalculator.formatValueWithDelta(pos))

        val neg = EventDelta("e2", value = 73.0, unit = "kg", previousValue = 75.5, delta = -2.5)
        assertEquals("73 kg (-2.5 kg)", DeltaCalculator.formatValueWithDelta(neg))

        val zero = EventDelta("e3", value = 100.0, unit = "km", previousValue = 100.0, delta = 0.0)
        assertEquals("100 km (+0 km)", DeltaCalculator.formatValueWithDelta(zero))

        val currency = EventDelta("e4", value = 1_500.0, unit = "₹", previousValue = 1_200.0, delta = 300.0)
        assertEquals("₹1,500 (+₹300)", DeltaCalculator.formatValueWithDelta(currency))

        val currencyDrop = EventDelta("e5", value = 900.0, unit = "₹", previousValue = 1_200.0, delta = -300.0)
        assertEquals("₹900 (-₹300)", DeltaCalculator.formatValueWithDelta(currencyDrop))

        val noDelta = EventDelta("e6", value = 42_150.0, unit = "km", previousValue = null, delta = null)
        assertEquals("42,150 km", DeltaCalculator.formatValueWithDelta(noDelta))
    }
}
