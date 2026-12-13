package io.github.ddastoor.eventtracker.stats

import io.github.ddastoor.eventtracker.data.Attachment
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DueCalculatorTest {
    private val day = 86_400L
    private val now = 1_750_000_000L

    private fun type(id: String = "t1", name: String = "Haircut", reminderDays: Int? = null) =
        EventType(id = id, name = name, reminderDays = reminderDays)

    private fun event(
        id: String,
        daysAgo: Int,
        typeId: String = "t1",
        note: String = "",
        attachment: Attachment? = null,
    ) = Event(
        id = id,
        timestamp = now - daysAgo * day,
        typeId = typeId,
        note = note,
        attachment = attachment,
    )

    @Test
    fun `returns null when never logged or fewer than two events without custom reminder`() {
        val noCustom = type(reminderDays = null)
        assertNull(DueCalculator.compute(noCustom, emptyList(), now))
        assertNull(DueCalculator.compute(noCustom, listOf(event("e1", daysAgo = 5)), now))

        // Even with custom reminderDays, never logged still returns null.
        val withCustom = type(reminderDays = 14)
        assertNull(DueCalculator.compute(withCustom, emptyList(), now))
    }

    @Test
    fun `uses custom reminderDays override over typical gap`() {
        val t = type(reminderDays = 10)
        // Auto gap would be 30d, custom override is 10d.
        val events = listOf(event("e1", daysAgo = 35), event("e2", daysAgo = 5))
        val status = DueCalculator.compute(t, events, now)
        assertNotNull(status)
        status!!
        assertEquals(10, status.intervalDays)
        assertTrue(status.isCustomInterval)
        assertEquals(5, status.daysSinceLast)
        assertEquals(5, status.daysUntilDue)
        assertEquals(DueState.OK, status.state)
    }

    @Test
    fun `auto typical gap computes rounded mean gap`() {
        val t = type(reminderDays = null)
        // Events at 60d ago, 30d ago, 10d ago -> span = 50d across 2 gaps = 25d mean gap.
        val events = listOf(event("e1", daysAgo = 60), event("e2", daysAgo = 30), event("e3", daysAgo = 10))
        val status = DueCalculator.compute(t, events, now)!!
        assertEquals(25, status.intervalDays)
        assertFalse(status.isCustomInterval)
        assertEquals(10, status.daysSinceLast)
        assertEquals(15, status.daysUntilDue)
        assertEquals(DueState.OK, status.state)
    }

    @Test
    fun `state boundaries for OK, DUE_SOON, and OVERDUE`() {
        // intervalDays = 30 -> soonThreshold = (30 * 0.2).toInt().coerceIn(1, 3) = 3
        val t = type(reminderDays = 30)

        val ok = DueCalculator.compute(t, listOf(event("e1", daysAgo = 26)), now)!!
        assertEquals(4, ok.daysUntilDue)
        assertEquals(DueState.OK, ok.state)

        val soonEdge = DueCalculator.compute(t, listOf(event("e1", daysAgo = 27)), now)!!
        assertEquals(3, soonEdge.daysUntilDue)
        assertEquals(DueState.DUE_SOON, soonEdge.state)

        val dueToday = DueCalculator.compute(t, listOf(event("e1", daysAgo = 30)), now)!!
        assertEquals(0, dueToday.daysUntilDue)
        assertEquals(DueState.DUE_SOON, dueToday.state)

        val overdue = DueCalculator.compute(t, listOf(event("e1", daysAgo = 31)), now)!!
        assertEquals(-1, overdue.daysUntilDue)
        assertEquals(DueState.OVERDUE, overdue.state)

        // Small interval (e.g. 2 days) -> soonThreshold coerced to min 1
        val small = type(reminderDays = 2)
        val smallSoon = DueCalculator.compute(small, listOf(event("e1", daysAgo = 1)), now)!!
        assertEquals(1, smallSoon.daysUntilDue)
        assertEquals(DueState.DUE_SOON, smallSoon.state)
    }

    @Test
    fun `computeAll maps only types with computable status`() {
        val t1 = type("t1", "Haircut", reminderDays = 30)
        val t2 = type("t2", "Gym", reminderDays = null)
        val snap = Snapshot(
            types = listOf(t1, t2),
            events = listOf(event("e1", daysAgo = 35, typeId = "t1"), event("e2", daysAgo = 2, typeId = "t2")),
        )
        val all = DueCalculator.computeAll(snap, now)
        assertEquals(setOf("t1"), all.keys)
        assertEquals(DueState.OVERDUE, all["t1"]?.state)
    }

    @Test
    fun `predictedNextEpochSeconds returns future candidate or rolls over when overdue`() {
        val t = type(reminderDays = 30)

        // Last event 10d ago -> candidate is now + 20d (in future)
        val futureNext = DueCalculator.predictedNextEpochSeconds(t, listOf(event("e1", daysAgo = 10)), now)
        assertEquals(now + 20 * day, futureNext)

        // Last event 35d ago -> candidate is now - 5d (<= now) -> rolls over to now + 30d
        val overdueNext = DueCalculator.predictedNextEpochSeconds(t, listOf(event("e1", daysAgo = 35)), now)
        assertEquals(now + 30 * day, overdueNext)

        // Last event exactly 30d ago -> candidate == now (<= now) -> rolls over to now + 30d
        val exactDueNext = DueCalculator.predictedNextEpochSeconds(t, listOf(event("e1", daysAgo = 30)), now)
        assertEquals(now + 30 * day, exactDueNext)

        // Never logged and no custom reminder -> falls back to 30d from now
        val defaultNext = DueCalculator.predictedNextEpochSeconds(type(reminderDays = null), emptyList(), now)
        assertEquals(now + 30 * day, defaultNext)
    }

    @Test
    fun `lastNoteForType skips blank notes and returns newest non-blank`() {
        val events = listOf(
            event("e1", daysAgo = 20, typeId = "t1", note = "Older note"),
            event("e2", daysAgo = 10, typeId = "t1", note = "Newest real note"),
            event("e3", daysAgo = 2, typeId = "t1", note = "   "),
            event("e4", daysAgo = 1, typeId = "t1", note = ""),
            event("e5", daysAgo = 0, typeId = "t2", note = "Other type note"),
        )
        assertEquals("Newest real note", DueCalculator.lastNoteForType(events, "t1"))
        assertEquals("Other type note", DueCalculator.lastNoteForType(events, "t2"))
        assertNull(DueCalculator.lastNoteForType(events, "t3"))
    }

    @Test
    fun `filterEvents handles type filter, queries, attachment flag, date cutoff, and newest-first order`() {
        val types = mapOf(
            "t1" to type("t1", "Haircut"),
            "t2" to type("t2", "Oil change"),
            "t3" to type("t3", "Dentist"),
        )
        val eOld = event("e1", daysAgo = 60, typeId = "t1", note = "Fade with Sam")
        val eMid = event(
            "e2",
            daysAgo = 15,
            typeId = "t2",
            note = "Synthetic 5W-30",
            attachment = Attachment("f1", "garage-invoice.pdf", "application/pdf"),
        )
        val eNew = event("e3", daysAgo = 3, typeId = "t3", note = "Annual cleaning")
        val all = listOf(eOld, eNew, eMid)

        // Default order is newest first
        assertEquals(listOf("e3", "e2", "e1"), DueCalculator.filterEvents(all, types, emptySet(), "", false, null).map { it.id })

        // Multi-type filter
        assertEquals(listOf("e3", "e1"), DueCalculator.filterEvents(all, types, listOf("t1", "t3"), "", false, null).map { it.id })

        // Note query (case-insensitive)
        assertEquals(listOf("e1"), DueCalculator.filterEvents(all, types, emptySet(), "  SAM ", false, null).map { it.id })

        // Attachment filename query
        assertEquals(listOf("e2"), DueCalculator.filterEvents(all, types, emptySet(), "invoice.pdf", false, null).map { it.id })

        // Type name query
        assertEquals(listOf("e3"), DueCalculator.filterEvents(all, types, emptySet(), "dentist", false, null).map { it.id })

        // Has attachment only
        assertEquals(listOf("e2"), DueCalculator.filterEvents(all, types, emptySet(), "", true, null).map { it.id })

        // Since epoch seconds cutoff
        assertEquals(listOf("e3", "e2"), DueCalculator.filterEvents(all, types, emptySet(), "", false, now - 30 * day).map { it.id })
    }
}
