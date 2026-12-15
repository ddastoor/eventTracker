package io.github.ddastoor.eventtracker.integrations

import io.github.ddastoor.eventtracker.data.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinkParserTest {
    @Test
    fun `parses basic query deep link`() {
        val action = DeepLinkParser.parseRawUrl("eventtracker://log?type=Haircut")
        assertEquals(DeepLinkParser.DeepLinkAction(typeQuery = "Haircut", note = "", openEditor = false), action)
    }

    @Test
    fun `parses url encoded spaces, notes, and edit flags`() {
        val a1 = DeepLinkParser.parseRawUrl("eventtracker://log?type=Oil+change&note=Synthetic%205W-30&edit=true")!!
        assertEquals("Oil change", a1.typeQuery)
        assertEquals("Synthetic 5W-30", a1.note)
        assertTrue(a1.openEditor)

        val a2 = DeepLinkParser.parseRawUrl("eventtracker://log?type=Haircut&note=NFC+tap&edit=1")!!
        assertEquals("Haircut", a2.typeQuery)
        assertEquals("NFC tap", a2.note)
        assertTrue(a2.openEditor)

        val a3 = DeepLinkParser.parseRawUrl("eventtracker://log?type=Haircut&edit=false")!!
        assertFalse(a3.openEditor)
    }

    @Test
    fun `parses path form deep link`() {
        val a1 = DeepLinkParser.parseRawUrl("eventtracker://log/Haircut")!!
        assertEquals("Haircut", a1.typeQuery)
        assertEquals("", a1.note)
        assertFalse(a1.openEditor)

        val a2 = DeepLinkParser.parseRawUrl("eventtracker://log/Oil%20change?note=Quick+lube&edit=1")!!
        assertEquals("Oil change", a2.typeQuery)
        assertEquals("Quick lube", a2.note)
        assertTrue(a2.openEditor)
    }

    @Test
    fun `returns null for invalid scheme, host, or blank type`() {
        assertNull(DeepLinkParser.parseRawUrl(""))
        assertNull(DeepLinkParser.parseRawUrl("   "))
        assertNull(DeepLinkParser.parseRawUrl("https://log?type=Haircut"))
        assertNull(DeepLinkParser.parseRawUrl("eventtracker://other?type=Haircut"))
        assertNull(DeepLinkParser.parseRawUrl("eventtracker://log"))
        assertNull(DeepLinkParser.parseRawUrl("eventtracker://log?type=%20%20"))
        assertNull(DeepLinkParser.parseRawUrl("eventtracker://log/"))
        assertNull(DeepLinkParser.parseRawUrl("not a valid ::: uri"))
    }

    @Test
    fun `resolveType matches by id, exact name, and case-insensitive trimmed name`() {
        val haircut = EventType(id = "type-1", name = "Haircut")
        val oil = EventType(id = "type-2", name = "Oil change")
        val types = listOf(haircut, oil)

        assertEquals(haircut, DeepLinkParser.resolveType(types, "type-1"))
        assertEquals(haircut, DeepLinkParser.resolveType(types, "Haircut"))
        assertEquals(oil, DeepLinkParser.resolveType(types, "  oIl ChAnGe  "))
        assertNull(DeepLinkParser.resolveType(types, "Unknown"))
        assertNull(DeepLinkParser.resolveType(types, "   "))
    }

    @Test
    fun `buildDeepLink round-trips through parseRawUrl`() {
        val type = EventType(id = "t-oil", name = "Oil & filter change")
        val link = DeepLinkParser.buildDeepLink(type)
        val parsed = DeepLinkParser.parseRawUrl(link)
        assertEquals(DeepLinkParser.DeepLinkAction(typeQuery = "Oil & filter change", note = "", openEditor = false), parsed)
        assertEquals(type, DeepLinkParser.resolveType(listOf(type), parsed!!.typeQuery))
    }

    @Test
    fun `parseRawSearchUrl parses bare search and query parameter variants`() {
        assertEquals(
            DeepLinkParser.SearchDeepLink(query = ""),
            DeepLinkParser.parseRawSearchUrl("eventtracker://search"),
        )
        assertEquals(
            DeepLinkParser.SearchDeepLink(query = "AC service"),
            DeepLinkParser.parseRawSearchUrl("eventtracker://search?q=AC+service"),
        )
        assertEquals(
            DeepLinkParser.SearchDeepLink(query = "Oil change"),
            DeepLinkParser.parseRawSearchUrl("eventtracker://search?query=Oil%20change"),
        )
        assertNull(DeepLinkParser.parseRawSearchUrl("eventtracker://log?type=Haircut"))
        assertNull(DeepLinkParser.parseRawSearchUrl("https://search?q=AC"))
        assertNull(DeepLinkParser.parseRawSearchUrl(""))
    }

    @Test
    fun `parseRawEventUrl parses query, path, and edit variants and rejects invalid urls`() {
        assertEquals(
            EventDeepLink(eventId = "evt-1", openEditor = true),
            DeepLinkParser.parseRawEventUrl("eventtracker://event?id=evt-1&edit=true"),
        )
        assertEquals(
            EventDeepLink(eventId = "evt-2", openEditor = false),
            DeepLinkParser.parseRawEventUrl("eventtracker://event/evt-2"),
        )
        assertEquals(
            EventDeepLink(eventId = "evt-3", openEditor = true),
            DeepLinkParser.parseRawEventUrl("eventtracker://event/evt-3?edit=1"),
        )
        assertEquals(
            EventDeepLink(eventId = "evt-4", openEditor = false),
            DeepLinkParser.parseRawEventUrl("eventtracker://event?id=evt-4&edit=false"),
        )
        assertEquals(
            EventDeepLink(eventId = "evt 5&special", openEditor = true),
            DeepLinkParser.parseRawEventUrl("eventtracker://event?id=evt+5%26special&edit=1"),
        )

        assertNull(DeepLinkParser.parseRawEventUrl(""))
        assertNull(DeepLinkParser.parseRawEventUrl("   "))
        assertNull(DeepLinkParser.parseRawEventUrl("https://event?id=evt-1"))
        assertNull(DeepLinkParser.parseRawEventUrl("eventtracker://log?id=evt-1"))
        assertNull(DeepLinkParser.parseRawEventUrl("eventtracker://event"))
        assertNull(DeepLinkParser.parseRawEventUrl("eventtracker://event?id=%20%20"))
        assertNull(DeepLinkParser.parseRawEventUrl("eventtracker://event/"))
        assertNull(DeepLinkParser.parseRawEventUrl("not a valid ::: uri"))
    }

    @Test
    fun `buildEventDeepLink round-trips through parseRawEventUrl for view and edit modes`() {
        val viewLink = DeepLinkParser.buildEventDeepLink("evt-42", openEditor = false)
        assertEquals("eventtracker://event?id=evt-42", viewLink)
        assertEquals(EventDeepLink(eventId = "evt-42", openEditor = false), DeepLinkParser.parseRawEventUrl(viewLink))

        val editLink = DeepLinkParser.buildEventDeepLink("evt/42 & more", openEditor = true)
        assertTrue(editLink.startsWith("eventtracker://event?id="))
        assertTrue(editLink.endsWith("&edit=true"))
        assertEquals(
            EventDeepLink(eventId = "evt/42 & more", openEditor = true),
            DeepLinkParser.parseRawEventUrl(editLink),
        )
    }
}
