package io.github.ddastoor.eventtracker.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink

/**
 * Pure, deterministic extractor for clickable URLs, Google Maps links, emails, and phone numbers
 * embedded inside free-form event notes.
 */
object SmartLinkExtractor {
    enum class LinkKind { URL, EMAIL, PHONE, MAPS }

    data class DetectedLink(
        val start: Int,
        val end: Int,
        val text: String,
        val uri: String,
        val kind: LinkKind,
    )

    private val URL_REGEX = Regex("""(?i)\b(?:https?://[^\s<>()\[\]{}"']+|www\.[^\s<>()\[\]{}"']+)""")
    private val EMAIL_REGEX = Regex("""(?<![\w.+-])[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
    private val PHONE_REGEX = Regex(
        """(?<![\w+$₹€£/.])(?:\+\d{1,3}[\s.-]?)?(?:\(\d{2,5}\)[\s.-]?|\d{2,5}[\s.-])\d{2,5}(?:[\s.-]\d{2,5})*(?![\w/])|(?<![\w+$₹€£/.])\+?\d{7,15}(?![\w/.])""",
    )
    private val ISO_DATE_REGEX = Regex("""^\d{4}[-.]\d{1,2}[-.]\d{1,2}$""")
    private val DMY_DATE_REGEX = Regex("""^\d{1,2}[-.]\d{1,2}[-.]\d{4}$""")
    private val DECIMAL_NUMBER_REGEX = Regex("""^\d+\.\d+$""")
    private val TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?')

    fun extract(text: String): List<DetectedLink> {
        if (text.isBlank()) return emptyList()
        val candidates = mutableListOf<DetectedLink>()

        for (match in URL_REGEX.findAll(text)) {
            val start = match.range.first
            var end = match.range.last + 1
            while (end > start && text[end - 1] in TRAILING_PUNCTUATION) {
                end--
            }
            if (end <= start) continue
            val raw = text.substring(start, end)
            val normalized = if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                raw
            } else {
                "https://$raw"
            }
            val lower = normalized.lowercase()
            val kind = if (
                lower.contains("maps.google.com") ||
                lower.contains("goo.gl/maps") ||
                lower.contains("maps.app.goo.gl") ||
                lower.contains("google.com/maps")
            ) {
                LinkKind.MAPS
            } else {
                LinkKind.URL
            }
            candidates += DetectedLink(start, end, raw, normalized, kind)
        }

        for (match in EMAIL_REGEX.findAll(text)) {
            val raw = match.value
            candidates += DetectedLink(
                start = match.range.first,
                end = match.range.last + 1,
                text = raw,
                uri = "mailto:$raw",
                kind = LinkKind.EMAIL,
            )
        }

        for (match in PHONE_REGEX.findAll(text)) {
            val raw = match.value.trim()
            if (raw.isEmpty()) continue
            if (ISO_DATE_REGEX.matches(raw) || DMY_DATE_REGEX.matches(raw) || DECIMAL_NUMBER_REGEX.matches(raw)) {
                continue
            }
            val digits = raw.filter { it.isDigit() }
            if (digits.length !in 7..15) continue
            val dialTarget = (if (raw.startsWith("+")) "+" else "") + digits
            candidates += DetectedLink(
                start = match.range.first,
                end = match.range.last + 1,
                text = raw,
                uri = "tel:$dialTarget",
                kind = LinkKind.PHONE,
            )
        }

        if (candidates.isEmpty()) return emptyList()

        // Resolve overlaps by keeping earliest, then longest match, preferring URLs/emails over phone numbers.
        val sorted = candidates.sortedWith(
            compareBy<DetectedLink>({ it.start }, { -(it.end - it.start) }, { priority(it.kind) }),
        )
        val accepted = mutableListOf<DetectedLink>()
        var lastEnd = 0
        for (link in sorted) {
            if (link.start >= lastEnd) {
                accepted += link
                lastEnd = link.end
            }
        }
        return accepted
    }

    private fun priority(kind: LinkKind): Int = when (kind) {
        LinkKind.MAPS -> 0
        LinkKind.URL -> 1
        LinkKind.EMAIL -> 2
        LinkKind.PHONE -> 3
    }
}

@Composable
fun SmartNoteText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    maxLines: Int = Int.MAX_VALUE,
) {
    val ctx = LocalContext.current
    val links = remember(text) { SmartLinkExtractor.extract(text) }
    if (links.isEmpty()) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    val linkColor = MaterialTheme.colorScheme.primary
    val linkStyles = remember(linkColor) {
        TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline,
            ),
        )
    }
    val annotated = remember(text, links, linkStyles) {
        buildAnnotatedString {
            var cursor = 0
            for (link in links) {
                if (link.start > cursor) {
                    append(text.substring(cursor, link.start))
                }
                withLink(
                    LinkAnnotation.Clickable(
                        tag = link.uri,
                        styles = linkStyles,
                    ) {
                        openDetectedLink(ctx, link)
                    },
                ) {
                    append(link.text)
                }
                cursor = link.end
            }
            if (cursor < text.length) {
                append(text.substring(cursor))
            }
        }
    }
    Text(
        text = annotated,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

private fun openDetectedLink(context: Context, link: SmartLinkExtractor.DetectedLink) {
    val action = when (link.kind) {
        SmartLinkExtractor.LinkKind.URL, SmartLinkExtractor.LinkKind.MAPS -> Intent.ACTION_VIEW
        SmartLinkExtractor.LinkKind.PHONE -> Intent.ACTION_DIAL
        SmartLinkExtractor.LinkKind.EMAIL -> Intent.ACTION_SENDTO
    }
    val intent = Intent(action, link.uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, "No app can open this link", Toast.LENGTH_SHORT).show()
    }
}
