package io.github.ddastoor.eventtracker.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.outlined.Event as CalendarEventIcon
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.SyncStatus
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.stats.DueCalculator
import io.github.ddastoor.eventtracker.stats.DueState
import io.github.ddastoor.eventtracker.stats.DueStatus
import io.github.ddastoor.eventtracker.stats.ExpiryCalculator
import io.github.ddastoor.eventtracker.stats.ExpiryState
import io.github.ddastoor.eventtracker.stats.ExpiryStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    snapshot: Snapshot,
    status: SyncStatus,
    onRefresh: () -> Unit,
    onQuickAdd: (EventType) -> Unit,
    onAddWithDetails: (EventType) -> Unit,
    onOpenEvent: (String) -> Unit,
    onCreateType: () -> Unit,
    onManageTypes: () -> Unit,
    dueByTypeId: Map<String, DueStatus> = emptyMap(),
    expiryByEventId: Map<String, ExpiryStatus> = emptyMap(),
    activeWorkspaceName: String? = null,
    onNaturalLanguageSubmit: (String) -> Unit = {},
    onOpenCalendarForEvent: (Event, EventType) -> Unit = { _, _ -> },
    checkDuplicateCooldownSeconds: (String) -> Long? = { null },
) {
    if (snapshot.types.isEmpty()) {
        PullToRefreshBox(isRefreshing = status.running, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (!activeWorkspaceName.isNullOrBlank()) {
                    WorkspacePill(activeWorkspaceName, Modifier.padding(start = 16.dp, top = 8.dp))
                }
                EmptyState(
                    title = if (status.running && status.lastSuccess == null) "Loading your data…" else "No event types yet",
                    body = "Create a type such as “Haircut” or “New car”. Each type gets a one-tap button here.",
                ) { Button(onClick = onCreateType) { Text("Create an event type") } }
            }
        }
        return
    }
    val ctx = LocalContext.current
    var quickInput by rememberSaveable { mutableStateOf("") }
    var duplicateConfirm by remember { mutableStateOf<Pair<EventType, Long>?>(null) }

    val voiceQuickLogLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                quickInput = ""
                onNaturalLanguageSubmit(spoken)
            }
        }
    }

    fun submitQuickInput() {
        val text = quickInput.trim()
        if (text.isNotEmpty()) {
            quickInput = ""
            onNaturalLanguageSubmit(text)
        }
    }

    val now = nowEpochSeconds()
    val presets = snapshot.types.filter { it.isPreset }
    val stats = remember(snapshot.events) {
        DueCalculator.pastEvents(snapshot.events, now)
            .groupBy { it.typeId }
            .mapValues { (_, list) -> list.size to list.maxOf { it.timestamp } }
    }
    val upcoming = remember(snapshot.events) { DueCalculator.upcomingEvents(snapshot.events, now) }
    val expiring = remember(snapshot.events, expiryByEventId) {
        if (expiryByEventId.isNotEmpty()) {
            snapshot.events.mapNotNull { e ->
                val st = expiryByEventId[e.id] ?: return@mapNotNull null
                if (st.state == ExpiryState.EXPIRED || st.state == ExpiryState.EXPIRING_SOON) e to st else null
            }.sortedBy { it.second.expiresAt }
        } else {
            ExpiryCalculator.expiringOrExpiredEvents(snapshot.events, now)
        }
    }
    val recent = remember(snapshot.events) { DueCalculator.recentEvents(snapshot.events, now, limit = 10) }

    PullToRefreshBox(isRefreshing = status.running, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (!activeWorkspaceName.isNullOrBlank()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    WorkspacePill(activeWorkspaceName, Modifier.padding(horizontal = 4.dp))
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                OutlinedTextField(
                    value = quickInput,
                    onValueChange = { quickInput = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            "Quick log: e.g. Dentist tomorrow 11am…",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitQuickInput() }),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Quick log event")
                                    }
                                    try {
                                        voiceQuickLogLauncher.launch(intent)
                                    } catch (_: ActivityNotFoundException) {
                                        Toast.makeText(ctx, "Voice input is not available on this device", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            ) {
                                Icon(Icons.Outlined.Mic, "Voice quick log")
                            }
                            if (quickInput.isNotBlank()) {
                                IconButton(onClick = ::submitQuickInput) {
                                    Icon(Icons.AutoMirrored.Filled.Send, "Submit quick log")
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    if (presets.isEmpty()) "No preset buttons yet." else "Tap to log now · long-press to add date, note or file",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (presets.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedButton(onClick = onManageTypes) { Text("Turn on “Preset button” for a type") }
                }
            }
            items(presets, key = { it.id }) { type ->
                val (count, last) = stats[type.id] ?: (0 to null)
                PresetButton(
                    type = type,
                    count = count,
                    last = last,
                    due = dueByTypeId[type.id],
                    onClick = {
                        val elapsed = checkDuplicateCooldownSeconds(type.id)
                        if (elapsed != null) {
                            duplicateConfirm = type to elapsed
                        } else {
                            onQuickAdd(type)
                        }
                    },
                    onLongClick = { onAddWithDetails(type) },
                )
            }
            if (upcoming.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Upcoming",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                    )
                }
                items(upcoming, key = { "u-" + it.id }, span = { GridItemSpan(maxLineSpan) }) { e ->
                    val type = snapshot.type(e.typeId)
                    UpcomingRow(
                        e = e,
                        type = type,
                        now = now,
                        onClick = { onOpenEvent(e.id) },
                        onOpenCalendar = type?.let { t -> { onOpenCalendarForEvent(e, t) } },
                    )
                }
            }
            if (expiring.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Expiring soon",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                    )
                }
                items(expiring, key = { "x-" + it.first.id }, span = { GridItemSpan(maxLineSpan) }) { (e, expStatus) ->
                    ExpiringRow(
                        e = e,
                        type = snapshot.type(e.typeId),
                        status = expStatus,
                        onClick = { onOpenEvent(e.id) },
                    )
                }
            }
            if (recent.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Recent",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                    )
                }
                items(recent, key = { "r-" + it.id }, span = { GridItemSpan(maxLineSpan) }) { e ->
                    RecentRow(e, snapshot.type(e.typeId)) { onOpenEvent(e.id) }
                }
            }
        }
    }

    duplicateConfirm?.let { (type, elapsed) ->
        AlertDialog(
            onDismissRequest = { duplicateConfirm = null },
            title = { Text("Logged recently") },
            text = { Text("${type.name} was logged ${Fmt.cooldownAgo(elapsed)}. Log it again?") },
            confirmButton = {
                Button(onClick = {
                    duplicateConfirm = null
                    onQuickAdd(type)
                }) { Text("Log again") }
            },
            dismissButton = {
                TextButton(onClick = { duplicateConfirm = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun WorkspacePill(name: String, modifier: Modifier = Modifier) {
    Row(modifier) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Text(
                text = "Workspace: $name",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetButton(
    type: EventType,
    count: Int,
    last: Long?,
    due: DueStatus?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val bg = type.composeColor
    val fg = contentColorOn(bg)
    Card(
        colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 104.dp)
            .combinedClickable(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                },
                onLongClick = onLongClick,
                onClickLabel = "Log ${type.name} now",
                onLongClickLabel = "Add ${type.name} with details",
            ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (type.emoji.isNotBlank()) Text(type.emoji, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(end = 6.dp))
                Text(
                    type.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                if (last == null) "Never logged" else "$count× · last ${Fmt.relative(last)}",
                style = MaterialTheme.typography.bodySmall,
                color = fg.copy(alpha = 0.85f),
            )
            if (due?.state == DueState.OVERDUE || due?.state == DueState.DUE_SOON) {
                val isOverdue = due.state == DueState.OVERDUE
                val badgeText = when {
                    isOverdue -> "Overdue ${-due.daysUntilDue}d"
                    due.daysUntilDue == 0 -> "Due today"
                    else -> "Due in ${due.daysUntilDue}d"
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isOverdue) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = if (isOverdue) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun UpcomingRow(
    e: Event,
    type: EventType?,
    now: Long,
    onClick: () -> Unit,
    onOpenCalendar: (() -> Unit)?,
) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        ListItem(
            leadingContent = { TypeAvatar(type, 32.dp) },
            headlineContent = { Text(type?.name ?: "Unknown type", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Column {
                    Text(
                        "${Fmt.relativeFuture(e.timestamp, now)} · ${Fmt.dateTime(e.timestamp)}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (e.note.isNotBlank()) {
                        Text(
                            e.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            trailingContent = onOpenCalendar?.let { action ->
                {
                    IconButton(onClick = action) {
                        Icon(
                            Icons.Outlined.CalendarEventIcon,
                            if (e.calendarEventId != null) "Open in Google Calendar" else "Add to Google Calendar",
                        )
                    }
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Composable
private fun ExpiringRow(
    e: Event,
    type: EventType?,
    status: ExpiryStatus,
    onClick: () -> Unit,
) {
    val isExpired = status.state == ExpiryState.EXPIRED
    val pillText = when {
        status.daysUntilExpiry < 0 -> "Expired ${-status.daysUntilExpiry}d ago"
        status.daysUntilExpiry == 0 -> "Expires today"
        else -> "Expires in ${status.daysUntilExpiry}d"
    }
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        ListItem(
            leadingContent = { TypeAvatar(type, 32.dp) },
            headlineContent = { Text(type?.name ?: "Unknown type", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Text(
                    e.note.ifBlank { Fmt.date(e.timestamp) },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isExpired) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = if (isExpired) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Text(
                        text = pillText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Composable
private fun RecentRow(e: Event, type: EventType?, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        ListItem(
            leadingContent = { TypeAvatar(type, 32.dp) },
            headlineContent = { Text(type?.name ?: "Unknown type", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Text(
                    Fmt.dateTime(e.timestamp) + if (e.note.isNotBlank()) " · ${e.note}" else "",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = { if (e.attachment != null) Icon(Icons.Filled.AttachFile, "Has file", Modifier.size(18.dp)) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}
