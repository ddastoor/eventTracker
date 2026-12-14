package io.github.ddastoor.eventtracker.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ddastoor.eventtracker.BuildConfig
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/** Subtle Material 3 pill showing the app version (e.g. "v1.0.3") synced with the build/release. */
@Composable
fun VersionBadge(
    modifier: Modifier = Modifier,
    versionName: String = BuildConfig.VERSION_NAME,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = "v$versionName",
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

val EventType.composeColor: Color get() = Color(color)

/** Readable text color on top of [background]. */
fun contentColorOn(background: Color): Color = if (background.luminance() > 0.45f) Color(0xFF1B1B1F) else Color.White

/** Round badge with the type's emoji, or its first letter, on the type's color. */
@Composable
fun TypeAvatar(type: EventType?, size: Dp = 36.dp, modifier: Modifier = Modifier) {
    val bg = type?.composeColor ?: MaterialTheme.colorScheme.outline
    Box(
        modifier.size(size).background(bg, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val label = type?.emoji?.ifBlank { null } ?: type?.name?.take(1)?.uppercase() ?: "?"
        Text(
            label,
            color = contentColorOn(bg),
            fontSize = (size.value * 0.45f).sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
        )
        action?.invoke()
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            Button(onClick = { onConfirm(); onDismiss() }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickDialog(initial: LocalDate, onPicked: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) { DatePicker(state) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickDialog(hour: Int, minute: Int, onPicked: (Int, Int) -> Unit, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val state = rememberTimePickerState(hour, minute, android.text.format.DateFormat.is24HourFormat(ctx))
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onPicked(state.hour, state.minute); onDismiss() }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = { TimePicker(state) },
    )
}

object Fmt {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val date = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy")
    private val shortDate = DateTimeFormatter.ofPattern("MMM d, yyyy")
    private val month = DateTimeFormatter.ofPattern("MMMM yyyy")
    private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

    fun dateTime(epochSeconds: Long): String {
        val t = local(epochSeconds)
        return "${date.format(t)} · ${time.format(t)}"
    }

    fun date(epochSeconds: Long): String = date.format(local(epochSeconds))
    fun date(d: LocalDate): String = shortDate.format(d)
    fun time(epochSeconds: Long): String = time.format(local(epochSeconds))
    fun month(epochSeconds: Long): String = month.format(local(epochSeconds))

    fun local(epochSeconds: Long): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochSecond(epochSeconds), zone)

    fun toEpoch(t: LocalDateTime): Long = t.atZone(zone).toEpochSecond()

    /** "today", "yesterday", "5 days ago", "in 3 days", "2 months ago", ... (by calendar day). */
    fun relative(epochSeconds: Long, today: LocalDate = LocalDate.now(zone)): String {
        val d = local(epochSeconds).toLocalDate()
        val days = ChronoUnit.DAYS.between(d, today)
        val future = days < 0
        val n = kotlin.math.abs(days)
        val text = when {
            n == 0L -> return "today"
            n == 1L -> return if (future) "tomorrow" else "yesterday"
            n < 45 -> "$n days"
            n < 365 * 2 -> "${(n / 30.4).toInt()} months"
            else -> "${"%.1f".format(n / 365.25)} years"
        }
        return if (future) "in $text" else "$text ago"
    }

    /** Human-friendly future countdown (e.g. "in 3 hours", "tomorrow", "in 4 days", "in 2 weeks", "in 3 months"). */
    fun relativeFuture(epochSeconds: Long, nowSeconds: Long = nowEpochSeconds()): String {
        val diff = epochSeconds - nowSeconds
        if (diff <= 60L) return "soon"
        val nowLocal = local(nowSeconds)
        val targetLocal = local(epochSeconds)
        val dayDiff = ChronoUnit.DAYS.between(nowLocal.toLocalDate(), targetLocal.toLocalDate())
        return when {
            dayDiff < 0L -> relative(epochSeconds, nowLocal.toLocalDate())
            dayDiff == 0L -> {
                val mins = (diff / 60L).coerceAtLeast(1L)
                if (mins < 60L) {
                    if (mins == 1L) "in 1 min" else "in $mins min"
                } else {
                    val hours = ((diff + 1800L) / 3600L).coerceAtLeast(1L)
                    if (hours == 1L) "in 1 hour" else "in $hours hours"
                }
            }
            dayDiff == 1L -> "tomorrow"
            dayDiff < 14L -> "in $dayDiff days"
            dayDiff < 45L -> {
                val weeks = (dayDiff / 7L).coerceAtLeast(2L)
                "in $weeks weeks"
            }
            dayDiff < 365L * 2L -> {
                val months = ((dayDiff + 15L) / 30L).coerceAtLeast(2L)
                "in $months months"
            }
            else -> "in ${"%.1f".format(dayDiff / 365.25)} years"
        }
    }

    /** Short elapsed duration for duplicate-tap cooldown warnings (e.g. "just now", "4 min ago", "1 hr ago"). */
    fun cooldownAgo(elapsedSeconds: Long): String {
        val sec = elapsedSeconds.coerceAtLeast(0L)
        return when {
            sec < 60L -> "just now"
            sec < 3600L -> "${sec / 60L} min ago"
            else -> {
                val hours = sec / 3600L
                val remMin = (sec % 3600L) / 60L
                if (remMin == 0L) "$hours hr ago" else "${hours}h ${remMin}m ago"
            }
        }
    }

    fun gap(days: Double): String = when {
        days < 1.5 -> "%.1f days".format(days)
        days < 60 -> "${days.toInt()} days"
        days < 730 -> "%.1f months".format(days / 30.44)
        else -> "%.1f years".format(days / 365.25)
    }
}

fun Context.openUrl(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show()
    }
}
