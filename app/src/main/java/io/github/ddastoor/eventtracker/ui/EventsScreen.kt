package io.github.ddastoor.eventtracker.ui

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Event as CalendarEventIcon
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.SyncStatus
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.CalendarHelper
import io.github.ddastoor.eventtracker.stats.DeltaCalculator
import io.github.ddastoor.eventtracker.stats.DueCalculator
import io.github.ddastoor.eventtracker.stats.EventDelta
import io.github.ddastoor.eventtracker.stats.ExpiryCalculator
import io.github.ddastoor.eventtracker.stats.ExpiryState
import io.github.ddastoor.eventtracker.stats.ExpiryStatus
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

enum class EventDateFilter(val label: String) {
    ALL("All time"),
    DAYS_30("30 days"),
    THIS_YEAR("This year"),
}

private sealed interface ListRow {
    data class Header(val title: String) : ListRow
    data class Item(val event: Event) : ListRow
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsScreen(
    vm: AppViewModel,
    snapshot: Snapshot,
    pendingIds: Set<String>,
    status: SyncStatus,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onEdit: (Event) -> Unit,
    onDelete: (Event) -> Unit,
    onCreateType: () -> Unit,
    deltasByEventId: Map<String, EventDelta> = emptyMap(),
    expiryByEventId: Map<String, ExpiryStatus> = emptyMap(),
    searchRequest: Pair<Int, String>? = null,
    onToggleStar: (Event) -> Unit = {},
    onAddExpiryToCalendar: (Event, EventType) -> Unit = { _, _ -> },
) {
    var filter by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var hasAttachmentOnly by rememberSaveable { mutableStateOf(false) }
    var starredOnly by rememberSaveable { mutableStateOf(false) }
    var dateFilter by rememberSaveable { mutableStateOf(EventDateFilter.ALL) }
    var searchFocused by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Event?>(null) }

    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(searchRequest?.first) {
        val req = searchRequest ?: return@LaunchedEffect
        if (req.second.isNotBlank()) {
            searchQuery = req.second
        }
        runCatching { searchFocusRequester.requestFocus() }
    }

    val typesById = remember(snapshot.types) { snapshot.types.associateBy { it.id } }
    val sinceEpochSeconds = remember(dateFilter) {
        when (dateFilter) {
            EventDateFilter.ALL -> null
            EventDateFilter.DAYS_30 -> nowEpochSeconds() - 30L * 86_400L
            EventDateFilter.THIS_YEAR -> LocalDate.now(ZoneId.systemDefault())
                .withDayOfYear(1)
                .atStartOfDay(ZoneId.systemDefault())
                .toEpochSecond()
        }
    }
    val events = remember(snapshot.events, typesById, filter, searchQuery, hasAttachmentOnly, starredOnly, sinceEpochSeconds) {
        DueCalculator.filterEvents(
            events = snapshot.events,
            typesById = typesById,
            selectedTypeIds = filter,
            query = searchQuery,
            hasAttachmentOnly = hasAttachmentOnly,
            sinceEpochSeconds = sinceEpochSeconds,
            starredOnly = starredOnly,
        ).sortedWith(compareByDescending<Event> { it.timestamp }.thenBy { it.id })
    }
    val rows = remember(events) {
        buildList<ListRow> {
            var month: String? = null
            events.forEach { e ->
                val m = Fmt.month(e.timestamp)
                if (m != month) { add(ListRow.Header(m)); month = m }
                add(ListRow.Item(e))
            }
        }
    }
    val selectedIndex = events.indexOfFirst { it.id == selectedId }
    val selected = events.getOrNull(selectedIndex)

    // Keep a valid selection: default to the newest event.
    LaunchedEffect(events, selectedId) {
        if (selected == null && events.isNotEmpty()) onSelect(events.first().id)
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun move(delta: Int) {
        if (events.isEmpty()) return
        val next = (selectedIndex + delta).coerceIn(0, events.lastIndex)
        onSelect(events[next].id)
    }
    // Scroll so the selected row is visible (arrow buttons, keyboard, or opened from elsewhere).
    LaunchedEffect(selectedId, rows) {
        val rowIndex = rows.indexOfFirst { it is ListRow.Item && it.event.id == selectedId }
        if (rowIndex < 0) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val fully = visible.filter { it.offset >= 0 && it.offset + it.size <= listState.layoutInfo.viewportEndOffset }
        if (fully.none { it.index == rowIndex }) {
            listState.animateScrollToItem((rowIndex - 1).coerceAtLeast(0))
        }
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (searchRequest == null) runCatching { focus.requestFocus() }
    }

    Column(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onPreviewKeyEvent { ev ->
                if (searchFocused || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp, Key.K -> { move(-1); true }
                    Key.DirectionDown, Key.J -> { move(1); true }
                    Key.Enter -> { selected?.let(onEdit); selected != null }
                    else -> false
                }
            }
            .focusable(),
    ) {
        if (snapshot.types.isEmpty()) {
            EmptyState("No events yet", "Create an event type first, then log events.") {
                Button(onClick = onCreateType) { Text("Create an event type") }
            }
            return@Column
        }
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Outlined.Close, "Clear search")
                    }
                }
            } else {
                null
            },
            placeholder = { Text("Search notes, files, types…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp)
                .focusRequester(searchFocusRequester)
                .onFocusChanged { searchFocused = it.isFocused },
        )
        QuickFilterRow(
            starredOnly = starredOnly,
            onToggleStarred = { starredOnly = !starredOnly },
            hasAttachmentOnly = hasAttachmentOnly,
            onToggleAttachment = { hasAttachmentOnly = !hasAttachmentOnly },
            dateFilter = dateFilter,
            onDateFilterChange = { dateFilter = it },
        )
        TypeFilterRow(snapshot, filter) { filter = it }
        if (searchQuery.isNotBlank() && events.isNotEmpty()) {
            val now = nowEpochSeconds()
            val top = events.firstOrNull { it.timestamp <= now + 60L } ?: events.first()
            val topType = typesById[top.typeId]
            val topDelta = deltasByEventId[top.id]
            val snippet = listOfNotNull(
                topDelta?.let { DeltaCalculator.formatValueWithDelta(it) },
                top.note.trim().takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            Surface(
                onClick = { onSelect(top.id) },
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = "Last ${topType?.name ?: "Event"}: ${Fmt.relative(top.timestamp)}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (snippet.isNotEmpty()) {
                        Text(
                            text = snippet,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        val hasActiveFilter = filter.isNotEmpty() || searchQuery.isNotBlank() || hasAttachmentOnly || starredOnly || dateFilter != EventDateFilter.ALL
        if (events.isEmpty()) {
            PullToRefreshBox(isRefreshing = status.running, onRefresh = { vm.sync() }, modifier = Modifier.fillMaxSize()) {
                EmptyState(
                    "No events",
                    if (!hasActiveFilter) {
                        "Use the buttons on the Quick add tab or the + button to log one."
                    } else {
                        "No events match your current search or filters."
                    },
                ) {
                    if (hasActiveFilter) {
                        OutlinedButton(onClick = {
                            filter = emptyList()
                            searchQuery = ""
                            hasAttachmentOnly = false
                            starredOnly = false
                            dateFilter = EventDateFilter.ALL
                        }) { Text("Clear filters") }
                    }
                }
            }
            return@Column
        }

        val list: @Composable (Modifier) -> Unit = { m ->
            PullToRefreshBox(isRefreshing = status.running, onRefresh = { vm.sync() }, modifier = m) {
                EventList(
                    rows = rows,
                    snapshot = snapshot,
                    pendingIds = pendingIds,
                    selectedId = selectedId,
                    deltasByEventId = deltasByEventId,
                    expiryByEventId = expiryByEventId,
                    state = listState,
                    onSelect = { e ->
                        if (e.id == selectedId) onEdit(e) else onSelect(e.id)
                    },
                    onLongPress = onEdit,
                )
            }
        }
        val detail: @Composable (Modifier) -> Unit = { m ->
            DetailPane(
                vm = vm,
                event = selected,
                snapshot = snapshot,
                delta = selected?.let { deltasByEventId[it.id] },
                expiry = selected?.let { expiryByEventId[it.id] },
                position = selectedIndex + 1,
                total = events.size,
                onUp = { move(-1) },
                onDown = { move(1) },
                onToggleStar = { selected?.let(onToggleStar) },
                onAddExpiryToCalendar = onAddExpiryToCalendar,
                onEdit = { selected?.let(onEdit) },
                onDelete = { confirmDelete = selected },
                modifier = m,
            )
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth >= 640.dp) {
                Row(Modifier.fillMaxSize()) {
                    list(Modifier.weight(1f).fillMaxHeight())
                    VerticalDivider()
                    detail(Modifier.weight(1.2f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    list(Modifier.weight(0.45f).fillMaxWidth())
                    HorizontalDivider()
                    detail(Modifier.weight(0.55f).fillMaxWidth())
                }
            }
        }
    }

    confirmDelete?.let { e ->
        ConfirmDialog(
            title = "Delete event?",
            text = "${snapshot.type(e.typeId)?.name ?: "Event"} on ${Fmt.dateTime(e.timestamp)}" +
                if (e.attachment != null) "\nThe attached file will be moved to your Drive trash." else "",
            confirmLabel = "Delete",
            onConfirm = {
                val idx = events.indexOf(e)
                val neighbor = events.getOrNull(idx + 1) ?: events.getOrNull(idx - 1)
                onDelete(e)
                onSelect(neighbor?.id)
                scope.launch { runCatching { focus.requestFocus() } }
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun QuickFilterRow(
    starredOnly: Boolean,
    onToggleStarred: () -> Unit,
    hasAttachmentOnly: Boolean,
    onToggleAttachment: () -> Unit,
    dateFilter: EventDateFilter,
    onDateFilterChange: (EventDateFilter) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = starredOnly,
            onClick = onToggleStarred,
            label = { Text("Starred") },
            leadingIcon = {
                Icon(
                    if (starredOnly) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    null,
                    Modifier.size(16.dp),
                )
            },
        )
        FilterChip(
            selected = hasAttachmentOnly,
            onClick = onToggleAttachment,
            label = { Text("Has attachment") },
            leadingIcon = { Icon(Icons.Filled.AttachFile, null, Modifier.size(16.dp)) },
        )
        EventDateFilter.entries.forEach { df ->
            FilterChip(
                selected = dateFilter == df,
                onClick = { onDateFilterChange(df) },
                label = { Text(df.label) },
            )
        }
    }
}

@Composable
private fun TypeFilterRow(snapshot: Snapshot, filter: List<String>, onChange: (List<String>) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(selected = filter.isEmpty(), onClick = { onChange(emptyList()) }, label = { Text("All") })
        snapshot.types.forEach { t ->
            val on = t.id in filter
            FilterChip(
                selected = on,
                onClick = { onChange(if (on) filter - t.id else filter + t.id) },
                label = { Text(t.name) },
                leadingIcon = { TypeAvatar(t, 18.dp) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EventList(
    rows: List<ListRow>,
    snapshot: Snapshot,
    pendingIds: Set<String>,
    selectedId: String?,
    deltasByEventId: Map<String, EventDelta>,
    expiryByEventId: Map<String, ExpiryStatus>,
    state: androidx.compose.foundation.lazy.LazyListState,
    onSelect: (Event) -> Unit,
    onLongPress: (Event) -> Unit,
) {
    LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
        items(rows, key = { r -> if (r is ListRow.Item) r.event.id else "h-" + (r as ListRow.Header).title }) { r ->
            when (r) {
                is ListRow.Header -> Text(
                    r.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
                is ListRow.Item -> {
                    val e = r.event
                    val type = snapshot.type(e.typeId)
                    val isSelected = e.id == selectedId
                    val delta = deltasByEventId[e.id]
                    val expiry = expiryByEventId[e.id]
                    val subtitle = buildString {
                        append(Fmt.dateTime(e.timestamp))
                        if (delta != null) {
                            append(" · ")
                            append(DeltaCalculator.formatValueWithDelta(delta))
                        }
                        if (e.note.isNotBlank()) {
                            append(" · ")
                            append(e.note)
                        }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                            .combinedClickable(onClick = { onSelect(e) }, onLongClick = { onLongPress(e) })
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TypeAvatar(type, 32.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(
                                type?.name ?: "Unknown type",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (expiry != null && (expiry.state == ExpiryState.EXPIRING_SOON || expiry.state == ExpiryState.EXPIRED)) {
                                val isExpired = expiry.state == ExpiryState.EXPIRED
                                val expLabel = when {
                                    isExpired -> "Expired"
                                    expiry.daysUntilExpiry == 0 -> "Exp today"
                                    else -> "Exp in ${expiry.daysUntilExpiry}d"
                                }
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (isExpired) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = if (isExpired) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(top = 3.dp),
                                ) {
                                    Text(
                                        text = expLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                        if (e.isStarred) {
                            Icon(
                                Icons.Filled.Star,
                                "Starred",
                                Modifier.size(16.dp).padding(end = 2.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (e.id in pendingIds) Icon(Icons.Filled.CloudUpload, "Not synced yet", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                        if (e.attachment != null) Icon(Icons.Filled.AttachFile, "Has file", Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailPane(
    vm: AppViewModel,
    event: Event?,
    snapshot: Snapshot,
    delta: EventDelta?,
    expiry: ExpiryStatus?,
    position: Int,
    total: Int,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onToggleStar: () -> Unit,
    onAddExpiryToCalendar: (Event, EventType) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var fullScreen by remember { mutableStateOf(false) }
    val type = event?.let { snapshot.type(it.typeId) }
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize()) {
            // Navigation + actions (left cluster scrolls horizontally if narrow/large font so actions never clip).
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalIconButton(onClick = onUp, enabled = position > 1) {
                        Icon(Icons.Filled.KeyboardArrowUp, "Previous (newer) event")
                    }
                    FilledTonalIconButton(onClick = onDown, enabled = position in 1 until total) {
                        Icon(Icons.Filled.KeyboardArrowDown, "Next (older) event")
                    }
                    Text(
                        if (position > 0) "$position / $total" else "",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
                }
                IconButton(onClick = onToggleStar, enabled = event != null) {
                    Icon(
                        imageVector = if (event?.isStarred == true) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        contentDescription = if (event?.isStarred == true) "Unstar event" else "Star for offline vault",
                        tint = if (event?.isStarred == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val isFuture = event != null && CalendarHelper.isFutureEvent(event.timestamp)
                val linkedCalendarId = event?.calendarEventId
                IconButton(
                    onClick = {
                        if (event != null && type != null) {
                            val opened = when {
                                isFuture && linkedCalendarId != null -> CalendarHelper.openViewEvent(
                                    context = ctx,
                                    calendarEventId = linkedCalendarId,
                                    startEpochSeconds = event.timestamp,
                                )
                                isFuture -> {
                                    vm.recordPendingCalendarLink(event.id)
                                    CalendarHelper.openAddEvent(
                                        context = ctx,
                                        type = type,
                                        event = event,
                                    )
                                }
                                else -> CalendarHelper.openScheduleNext(
                                    context = ctx,
                                    type = type,
                                    events = snapshot.events,
                                    extraNote = event.note,
                                )
                            }
                            if (!opened) {
                                Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = event != null && type != null,
                ) {
                    Icon(
                        Icons.Outlined.CalendarEventIcon,
                        when {
                            isFuture && linkedCalendarId != null -> "Open event in Google Calendar"
                            isFuture -> "Add event to Google Calendar"
                            else -> "Schedule next in Google Calendar"
                        },
                    )
                }
                IconButton(onClick = onEdit, enabled = event != null) { Icon(Icons.Filled.Edit, "Edit event") }
                IconButton(onClick = onDelete, enabled = event != null) { Icon(Icons.Filled.Delete, "Delete event") }
            }
            if (event == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Text("Select an event") }
                return@Column
            }
            val att = event.attachment
            val eventHeader: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TypeAvatar(type, 40.dp)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(
                            type?.name ?: "Unknown type",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${Fmt.dateTime(event.timestamp)} · ${Fmt.relative(event.timestamp)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val eventBadges: @Composable () -> Unit = {
                val expiresAt = event.expiresAt
                val hasCalendarSync = event.calendarEventId != null
                val hasTasksSync = event.googleTaskId != null
                if (delta != null || expiresAt != null || hasCalendarSync || hasTasksSync) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (delta != null) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Text(
                                    text = DeltaCalculator.formatValueWithDelta(delta),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        if (hasCalendarSync) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Outlined.CalendarEventIcon, null, Modifier.size(14.dp))
                                    Text(
                                        text = "Calendar 2-way synced",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (hasTasksSync) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Outlined.TaskAlt, null, Modifier.size(14.dp))
                                    Text(
                                        text = "Tasks 2-way synced",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (expiresAt != null) {
                            val expStatus = expiry ?: ExpiryCalculator.compute(event, nowEpochSeconds())
                            val expSuffix = when {
                                expStatus == null -> ""
                                expStatus.daysUntilExpiry < 0 -> " · Expired ${-expStatus.daysUntilExpiry}d ago"
                                expStatus.daysUntilExpiry == 0 -> " · Expires today"
                                else -> " · in ${expStatus.daysUntilExpiry}d"
                            }
                            val expBg = when (expStatus?.state) {
                                ExpiryState.EXPIRED -> MaterialTheme.colorScheme.errorContainer
                                ExpiryState.EXPIRING_SOON -> MaterialTheme.colorScheme.tertiaryContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            }
                            val expFg = when (expStatus?.state) {
                                ExpiryState.EXPIRED -> MaterialTheme.colorScheme.onErrorContainer
                                ExpiryState.EXPIRING_SOON -> MaterialTheme.colorScheme.onTertiaryContainer
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = expBg,
                                contentColor = expFg,
                            ) {
                                Text(
                                    text = "Expires ${Fmt.date(expiresAt)}$expSuffix",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                            if (type != null) {
                                AssistChip(
                                    onClick = { onAddExpiryToCalendar(event, type) },
                                    label = { Text("Add expiry to Calendar") },
                                    leadingIcon = { Icon(Icons.Outlined.CalendarEventIcon, null, Modifier.size(16.dp)) },
                                )
                            }
                        }
                    }
                }
            }
            val attachmentBar: @Composable () -> Unit = {
                if (att != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.AttachFile, null, Modifier.size(16.dp))
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(
                                att.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (event.isStarred) {
                                Text(
                                    "Saved offline",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(onClick = { fullScreen = true }) { Icon(Icons.Filled.OpenInFull, "Full screen") }
                        IconButton(onClick = {
                            scope.launch {
                                runCatching { vm.attachments.open(att) }.onSuccess { openExternally(ctx, it, att) }
                            }
                        }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open with another app") }
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val compactThreshold = if (delta != null || event.expiresAt != null || event.calendarEventId != null || event.googleTaskId != null) 280.dp else 240.dp
                when {
                    att == null -> {
                        val scrollState = rememberScrollState()
                        LaunchedEffect(event.id) { scrollState.scrollTo(0) }
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .padding(bottom = 8.dp),
                        ) {
                            eventHeader()
                            eventBadges()
                            if (event.note.isNotBlank()) {
                                SmartNoteText(
                                    text = event.note,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                                Text(
                                    "No file attached",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            } else {
                                Box(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("No file attached", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    maxHeight < compactThreshold -> {
                        val scrollState = rememberScrollState()
                        LaunchedEffect(event.id) { scrollState.scrollTo(0) }
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .padding(bottom = 8.dp),
                        ) {
                            eventHeader()
                            eventBadges()
                            if (event.note.isNotBlank()) {
                                SmartNoteText(
                                    text = event.note,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                            attachmentBar()
                            AttachmentViewer(
                                att,
                                vm.attachments,
                                Modifier
                                    .fillMaxWidth()
                                    .height(180.dp)
                                    .padding(horizontal = 8.dp),
                            )
                        }
                    }
                    else -> {
                        Column(Modifier.fillMaxSize()) {
                            eventHeader()
                            eventBadges()
                            if (event.note.isNotBlank()) {
                                val noteScrollState = rememberScrollState()
                                LaunchedEffect(event.id) { noteScrollState.scrollTo(0) }
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 104.dp)
                                        .verticalScroll(noteScrollState)
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                ) {
                                    SmartNoteText(
                                        text = event.note,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                            attachmentBar()
                            AttachmentViewer(
                                att,
                                vm.attachments,
                                Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                                    .padding(bottom = 8.dp),
                            )
                        }
                    }
                }
            }
            if (att != null && fullScreen) {
                Dialog(onDismissRequest = { fullScreen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                                Text(att.name, Modifier.weight(1f).padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                IconButton(onClick = { fullScreen = false }) {
                                    Icon(Icons.Filled.Close, "Close")
                                }
                            }
                            AttachmentViewer(att, vm.attachments, Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}
