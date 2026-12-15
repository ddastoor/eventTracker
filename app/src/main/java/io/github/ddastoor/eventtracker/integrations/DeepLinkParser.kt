package io.github.ddastoor.eventtracker.integrations

import android.net.Uri
import io.github.ddastoor.eventtracker.data.EventType
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

typealias DeepLinkAction = DeepLinkParser.DeepLinkAction
typealias SearchDeepLink = DeepLinkParser.SearchDeepLink
typealias EventDeepLink = DeepLinkParser.EventDeepLink

/**
 * Parses and constructs `eventtracker://log`, `eventtracker://search`, and `eventtracker://event`
 * deep links for shortcuts, NFC tags, automations, and notifications. [parseRawUrl],
 * [parseRawSearchUrl], and [parseRawEventUrl] rely exclusively on standard JVM APIs so they can be
 * unit-tested without Android mocks.
 */
object DeepLinkParser {
    private const val SCHEME = "eventtracker"
    private const val HOST_LOG = "log"
    private const val HOST_SEARCH = "search"
    const val HOST_EVENT = "event"

    data class DeepLinkAction(
        val typeQuery: String,
        val note: String = "",
        val openEditor: Boolean = false,
    )

    data class SearchDeepLink(
        val query: String = "",
    )

    data class EventDeepLink(
        val eventId: String,
        val openEditor: Boolean = false,
    )

    fun parse(uri: Uri?): DeepLinkAction? = uri?.toString()?.let(::parseRawUrl)

    fun parseSearch(uri: Uri?): SearchDeepLink? = uri?.toString()?.let(::parseRawSearchUrl)

    fun parseEvent(uri: Uri?): EventDeepLink? = uri?.toString()?.let(::parseRawEventUrl)

    fun parseRawUrl(raw: String): DeepLinkAction? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST_LOG.equals(uri.host, ignoreCase = true)) return null

        val params = parseQuery(uri.rawQuery)
        val typeFromQuery = params["type"]?.trim().orEmpty()
        val typeFromPath = uri.rawPath
            ?.trim('/')
            ?.substringBefore('/')
            ?.takeIf { it.isNotBlank() }
            ?.let(::decodeUrl)
            ?.trim()
            .orEmpty()

        val typeQuery = typeFromQuery.ifBlank { typeFromPath }
        if (typeQuery.isBlank()) return null

        val note = params["note"]?.trim().orEmpty()
        val editRaw = params["edit"]?.trim()?.lowercase()
        val openEditor = editRaw == "true" || editRaw == "1"

        return DeepLinkAction(
            typeQuery = typeQuery,
            note = note,
            openEditor = openEditor,
        )
    }

    fun parseRawSearchUrl(raw: String): SearchDeepLink? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST_SEARCH.equals(uri.host, ignoreCase = true)) return null

        val params = parseQuery(uri.rawQuery)
        val query = params["q"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["query"]?.trim().orEmpty()
        return SearchDeepLink(query = query)
    }

    fun parseRawEventUrl(raw: String): EventDeepLink? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST_EVENT.equals(uri.host, ignoreCase = true)) return null

        val params = parseQuery(uri.rawQuery)
        val idFromQuery = params["id"]?.trim().orEmpty()
        val idFromPath = uri.rawPath
            ?.trim('/')
            ?.substringBefore('/')
            ?.takeIf { it.isNotBlank() }
            ?.let(::decodeUrl)
            ?.trim()
            .orEmpty()

        val eventId = idFromQuery.ifBlank { idFromPath }
        if (eventId.isBlank()) return null

        val editRaw = params["edit"]?.trim()?.lowercase()
        val openEditor = editRaw == "true" || editRaw == "1"

        return EventDeepLink(
            eventId = eventId,
            openEditor = openEditor,
        )
    }

    fun resolveType(types: List<EventType>, query: String): EventType? {
        val normalized = query.trim()
        if (normalized.isEmpty()) return null
        return types.firstOrNull { it.id == normalized }
            ?: types.firstOrNull { it.name.trim().equals(normalized, ignoreCase = true) }
    }

    fun buildDeepLink(type: EventType): String =
        "$SCHEME://$HOST_LOG?type=${URLEncoder.encode(type.name, StandardCharsets.UTF_8.name())}"

    fun buildEventDeepLink(eventId: String, openEditor: Boolean = false): String =
        "$SCHEME://$HOST_EVENT?id=${URLEncoder.encode(eventId, StandardCharsets.UTF_8.name())}" +
            if (openEditor) "&edit=true" else ""

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIndex = pair.indexOf('=')
            val key = if (eqIndex >= 0) decodeUrl(pair.substring(0, eqIndex)) else decodeUrl(pair)
            val value = if (eqIndex >= 0) decodeUrl(pair.substring(eqIndex + 1)) else ""
            if (key.isNotBlank()) {
                result[key] = value
            }
        }
        return result
    }

    private fun decodeUrl(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
}
