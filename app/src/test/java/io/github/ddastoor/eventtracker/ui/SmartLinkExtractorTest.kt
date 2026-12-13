package io.github.ddastoor.eventtracker.ui

import io.github.ddastoor.eventtracker.ui.SmartLinkExtractor.LinkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartLinkExtractorTest {
    @Test
    fun `extracts https, http, and www urls while stripping trailing punctuation`() {
        val text = "See https://example.com/path?a=1, http://foo.bar/test. and www.example.org/help!"
        val links = SmartLinkExtractor.extract(text)
        assertEquals(3, links.size)

        assertEquals("https://example.com/path?a=1", links[0].text)
        assertEquals("https://example.com/path?a=1", links[0].uri)
        assertEquals(LinkKind.URL, links[0].kind)

        assertEquals("http://foo.bar/test", links[1].text)
        assertEquals("http://foo.bar/test", links[1].uri)
        assertEquals(LinkKind.URL, links[1].kind)

        assertEquals("www.example.org/help", links[2].text)
        assertEquals("https://www.example.org/help", links[2].uri)
        assertEquals(LinkKind.URL, links[2].kind)
    }

    @Test
    fun `classifies google maps urls as MAPS`() {
        val urls = listOf(
            "https://maps.google.com/?q=37.422,-122.084",
            "https://maps.app.goo.gl/abc123XYZ",
            "https://www.google.com/maps/place/Central+Park",
            "https://goo.gl/maps/xyz789",
        )
        for (url in urls) {
            val links = SmartLinkExtractor.extract("Location: $url")
            assertEquals("Expected 1 link for $url", 1, links.size)
            assertEquals(LinkKind.MAPS, links[0].kind)
            assertEquals(url, links[0].uri)
        }
    }

    @Test
    fun `extracts email addresses as mailto`() {
        val links = SmartLinkExtractor.extract("Receipt sent to billing+shop@example.co.in for records")
        assertEquals(1, links.size)
        assertEquals("billing+shop@example.co.in", links[0].text)
        assertEquals("mailto:billing+shop@example.co.in", links[0].uri)
        assertEquals(LinkKind.EMAIL, links[0].kind)
    }

    @Test
    fun `extracts international, US, and India phone numbers as tel`() {
        val us = SmartLinkExtractor.extract("Call (415) 555-0199 before arrival")
        assertEquals(1, us.size)
        assertEquals(LinkKind.PHONE, us[0].kind)
        assertEquals("tel:4155550199", us[0].uri)

        val india = SmartLinkExtractor.extract("Mechanic +91 98765 43210")
        assertEquals(1, india.size)
        assertEquals(LinkKind.PHONE, india[0].kind)
        assertEquals("tel:+919876543210", india[0].uri)

        val intl = SmartLinkExtractor.extract("Support: +1-800-555-0142")
        assertEquals(1, intl.size)
        assertEquals(LinkKind.PHONE, intl[0].kind)
        assertEquals("tel:+18005550142", intl[0].uri)
    }

    @Test
    fun `does not misidentify dates or plain text as links`() {
        assertTrue(SmartLinkExtractor.extract("").isEmpty())
        assertTrue(SmartLinkExtractor.extract("   ").isEmpty())
        assertTrue(SmartLinkExtractor.extract("Oil change on 2026-12-13 at 45000 km").isEmpty())
        assertTrue(SmartLinkExtractor.extract("Next visit 13/12/2026 or 13.12.2026, cost 45.50").isEmpty())
        assertTrue(SmartLinkExtractor.extract("Synthetic 5W-30 filter replaced").isEmpty())
    }

    @Test
    fun `extracts multiple mixed links in source order without overlaps`() {
        val note = "Shop https://maps.app.goo.gl/shop1 — email info@auto.example or call +91 98200 12345; site www.auto.example"
        val links = SmartLinkExtractor.extract(note)
        assertEquals(4, links.size)
        assertEquals(listOf(LinkKind.MAPS, LinkKind.EMAIL, LinkKind.PHONE, LinkKind.URL), links.map { it.kind })
        assertTrue(links.zipWithNext().all { (a, b) -> a.end <= b.start })
    }
}
