package io.github.ddastoor.eventtracker.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.ddastoor.eventtracker.BuildConfig
import io.github.ddastoor.eventtracker.auth.GoogleAuth
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.SyncStatus
import io.github.ddastoor.eventtracker.data.Workspace
import io.github.ddastoor.eventtracker.data.newId
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.CalendarHelper
import io.github.ddastoor.eventtracker.integrations.CalendarSyncManager
import io.github.ddastoor.eventtracker.integrations.DeepLinkParser
import io.github.ddastoor.eventtracker.integrations.NaturalLanguageParser
import io.github.ddastoor.eventtracker.integrations.ShareHelper
import io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver
import io.github.ddastoor.eventtracker.reminders.ReminderNotifications
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class Tab(val label: String, val title: String, val icon: ImageVector) {
    Home("Quick add", "Event Tracker", Icons.Filled.TouchApp),
    Events("Events", "Events", Icons.AutoMirrored.Filled.ViewList),
    Charts("Charts", "Charts", Icons.AutoMirrored.Filled.ShowChart),
    Types("Types", "Event types", Icons.Filled.Category),
}

@Composable
fun AppRoot(
    vm: AppViewModel = viewModel(),
    incomingIntents: StateFlow<Intent?> = remember { MutableStateFlow(null) },
    onIntentConsumed: () -> Unit = {},
) {
    val account by vm.account.collectAsStateWithLifecycle()
    if (account == null) {
        SignInScreen(vm)
    } else {
        MainScreen(
            vm = vm,
            account = account!!,
            incomingIntents = incomingIntents,
            onIntentConsumed = onIntentConsumed,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    vm: AppViewModel,
    account: String,
    incomingIntents: StateFlow<Intent?> = remember { MutableStateFlow(null) },
    onIntentConsumed: () -> Unit = {},
) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val pendingOps by vm.pendingOps.collectAsStateWithLifecycle()
    val pendingIds by vm.pendingIds.collectAsStateWithLifecycle()
    val dueByTypeId by vm.dueByTypeId.collectAsStateWithLifecycle()
    val deltasByEventId by vm.deltasByEventId.collectAsStateWithLifecycle()
    val expiryByEventId by vm.expiryByEventId.collectAsStateWithLifecycle()
    val remindersEnabled by vm.remindersEnabled.collectAsStateWithLifecycle()
    val compressPhotos by vm.compressPhotos.collectAsStateWithLifecycle()
    val calendarSyncEnabled by vm.calendarSyncEnabled.collectAsStateWithLifecycle()
    val tasksSyncEnabled by vm.tasksSyncEnabled.collectAsStateWithLifecycle()
    val workspaces by vm.workspaces.collectAsStateWithLifecycle()
    val activeWorkspace by vm.activeWorkspace.collectAsStateWithLifecycle()
    val incomingIntent by incomingIntents.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    var selectedEventId by rememberSaveable { mutableStateOf<String?>(null) }
    var searchRequest by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var eventDraft by remember { mutableStateOf<EventDraft?>(null) }
    var typeDraft by remember { mutableStateOf<EventType?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var askedFutureNotifPermission by rememberSaveable { mutableStateOf(false) }

    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var futureCalendarSnackbarJob by remember { mutableStateOf<Job?>(null) }
    val reconnect = rememberGoogleAuthorizer(vm) { authError = it }
    val requestFutureAlertNotificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Exact-time future-event alerts will show automatically once notifications are allowed. */ }

    fun requestNotificationPermissionForFutureEventIfNeeded(event: Event) {
        if (askedFutureNotifPermission) return
        if (!CalendarHelper.isFutureEvent(event.timestamp)) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            askedFutureNotifPermission = true
            runCatching {
                requestFutureAlertNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    fun newType() {
        typeDraft = EventType(id = "", name = "", color = EventType.DEFAULT_COLORS[snapshot.types.size % EventType.DEFAULT_COLORS.size])
    }

    fun openSearch(query: String = "") {
        val nextSeq = (searchRequest?.first ?: 0) + 1
        searchRequest = nextSeq to query
        tab = Tab.Events
    }

    LaunchedEffect(incomingIntent, snapshot.types.isNotEmpty(), snapshot.events, status.running) {
        val intent = incomingIntent ?: return@LaunchedEffect
        val share = ShareHelper.parse(intent)
        if (share != null) {
            val imported = share.streamUri?.let { uri ->
                runCatching { vm.importAttachment(uri) }
                    .onFailure {
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(it.message ?: "Could not import shared file")
                        }
                    }
                    .getOrNull()
            }
            val note = ShareHelper.buildInitialNote(share)
            eventDraft = EventDraft(
                id = null,
                typeId = share.shortcutTypeId,
                timestamp = nowEpochSeconds(),
                note = note,
                attachment = imported,
            )
            onIntentConsumed()
            return@LaunchedEffect
        }

        val eventAction = DeepLinkParser.parseEvent(intent.data)
        if (eventAction != null) {
            val notifId = intent.getIntExtra(FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, -1)
            if (notifId > 0) {
                ReminderNotifications.cancel(ctx, notifId)
            }
            val targetEvent = snapshot.events.firstOrNull { it.id == eventAction.eventId }
            if (targetEvent != null) {
                tab = Tab.Events
                selectedEventId = targetEvent.id
                if (eventAction.openEditor) {
                    eventDraft = EventDraft.from(targetEvent)
                }
                onIntentConsumed()
            } else if (snapshot.events.isNotEmpty() || !status.running) {
                onIntentConsumed()
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar("Event not found")
                }
            }
            return@LaunchedEffect
        }

        val searchAction = DeepLinkParser.parseSearch(intent.data)
        if (searchAction != null) {
            openSearch(searchAction.query)
            onIntentConsumed()
            return@LaunchedEffect
        }

        val action = DeepLinkParser.parse(intent.data)
        if (action == null) {
            onIntentConsumed()
            return@LaunchedEffect
        }

        val type = DeepLinkParser.resolveType(snapshot.types, action.typeQuery)
        if (type != null) {
            onIntentConsumed()
            if (!action.openEditor) {
                val event = vm.quickAdd(type, action.note)
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val r = snackbar.showSnackbar(
                        "Logged ${type.name} at ${Fmt.time(event.timestamp)}",
                        actionLabel = "Undo",
                        duration = SnackbarDuration.Short,
                    )
                    if (r == SnackbarResult.ActionPerformed) vm.deleteEvent(event.id)
                }
            } else {
                eventDraft = EventDraft.new(type.id).copy(
                    note = action.note.ifBlank { type.noteTemplate },
                )
            }
        } else if (snapshot.types.isNotEmpty() || !status.running) {
            onIntentConsumed()
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar("Event type not found: ${action.typeQuery}")
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (tab == Tab.Home) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = tab.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            VersionBadge()
                        }
                    } else {
                        Text(
                            text = tab.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (tab == Tab.Home) {
                        IconButton(onClick = { openSearch() }) {
                            Icon(Icons.Outlined.Search, "Search events")
                        }
                    }
                    if (tab == Tab.Events && snapshot.types.isNotEmpty()) {
                        IconButton(onClick = { eventDraft = EventDraft.new(null) }) { Icon(Icons.Filled.Add, "Add event") }
                    }
                    SyncButton(status, pendingOps.size) { vm.sync() }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, "Settings") }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
        floatingActionButton = {
            when (tab) {
                // No FAB on Events: it would cover the file viewer. "+" is in the top bar there.
                Tab.Home -> if (snapshot.types.isNotEmpty()) {
                    ExtendedFloatingActionButton(
                        onClick = { eventDraft = EventDraft.new(null) },
                        icon = { Icon(Icons.Filled.Add, "New event") },
                        text = { Text("Event") },
                    )
                }
                Tab.Types -> ExtendedFloatingActionButton(
                    onClick = { newType() },
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text("Type") },
                )
                Tab.Events, Tab.Charts -> Unit
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SyncBanner(status, authError, onReconnect = { authError = null; reconnect() }, onRetry = { vm.sync() })
            when (tab) {
                Tab.Home -> HomeScreen(
                    snapshot = snapshot,
                    status = status,
                    onRefresh = { vm.sync() },
                    onQuickAdd = { type ->
                        val event = vm.quickAdd(type)
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            val r = snackbar.showSnackbar(
                                "Logged ${type.name} at ${Fmt.time(event.timestamp)}",
                                actionLabel = "Undo",
                                duration = SnackbarDuration.Short,
                            )
                            if (r == SnackbarResult.ActionPerformed) vm.deleteEvent(event.id)
                        }
                    },
                    onAddWithDetails = { type -> eventDraft = EventDraft.new(type.id) },
                    onOpenEvent = { selectedEventId = it; tab = Tab.Events },
                    onCreateType = { newType() },
                    onManageTypes = { tab = Tab.Types },
                    dueByTypeId = dueByTypeId,
                    expiryByEventId = expiryByEventId,
                    activeWorkspaceName = activeWorkspace.name.takeIf { activeWorkspace.id != Workspace.PERSONAL_ID },
                    onNaturalLanguageSubmit = { text ->
                        val now = nowEpochSeconds()
                        val parsed = NaturalLanguageParser.parse(text, snapshot.types, now)
                        val matchedType = parsed.type
                        val isFuture = parsed.timestamp != null && CalendarHelper.isFutureEvent(parsed.timestamp, now)
                        if (matchedType != null && !isFuture && vm.checkDuplicateCooldownSeconds(matchedType.id) == null) {
                            val event = Event(
                                id = newId(),
                                timestamp = parsed.timestamp ?: now,
                                typeId = matchedType.id,
                                note = parsed.note,
                                numericValue = parsed.numericValue,
                                valueUnit = parsed.valueUnit,
                            )
                            vm.saveEvent(event)
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val r = snackbar.showSnackbar(
                                    "Logged ${matchedType.name}",
                                    actionLabel = "Undo",
                                    duration = SnackbarDuration.Short,
                                )
                                if (r == SnackbarResult.ActionPerformed) vm.deleteEvent(event.id)
                            }
                        } else {
                            eventDraft = EventDraft(
                                id = null,
                                typeId = matchedType?.id,
                                timestamp = parsed.timestamp ?: now,
                                note = parsed.note,
                                attachment = null,
                                numericValue = parsed.numericValue,
                                valueUnit = parsed.valueUnit,
                            )
                        }
                    },
                    onOpenCalendarForEvent = { event, type ->
                        val linkedCalId = event.calendarEventId
                        val opened = if (linkedCalId != null) {
                            CalendarHelper.openViewEvent(ctx, linkedCalId, event.timestamp)
                        } else {
                            if (calendarSyncEnabled || tasksSyncEnabled) {
                                vm.recordPendingCalendarLink(event.id)
                            }
                            CalendarHelper.openAddEvent(ctx, type, event)
                        }
                        if (!opened) {
                            Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                        }
                    },
                    checkDuplicateCooldownSeconds = { vm.checkDuplicateCooldownSeconds(it) },
                )
                Tab.Events -> EventsScreen(
                    vm = vm,
                    snapshot = snapshot,
                    pendingIds = pendingIds,
                    status = status,
                    selectedId = selectedEventId,
                    onSelect = { selectedEventId = it },
                    onEdit = { eventDraft = EventDraft.from(it) },
                    onDelete = { vm.deleteEvent(it.id) },
                    onCreateType = { newType() },
                    deltasByEventId = deltasByEventId,
                    expiryByEventId = expiryByEventId,
                    searchRequest = searchRequest,
                    onToggleStar = { vm.toggleStar(it) },
                    onAddExpiryToCalendar = { event, type ->
                        if (!CalendarHelper.openExpiryReminder(ctx, type, event)) {
                            Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                Tab.Charts -> ChartsScreen(
                    snapshot = snapshot,
                    onOpenEvent = { selectedEventId = it; tab = Tab.Events },
                )
                Tab.Types -> TypesScreen(
                    snapshot = snapshot,
                    pendingIds = pendingIds,
                    onEdit = { typeDraft = it },
                    onTogglePreset = { vm.saveType(it.copy(isPreset = !it.isPreset)) },
                    onCreate = { newType() },
                    dueByTypeId = dueByTypeId,
                )
            }
        }
    }

    eventDraft?.let { draft ->
        EventEditor(
            vm = vm,
            initial = draft,
            types = snapshot.types,
            onDismiss = { eventDraft = null },
            onSave = { event ->
                vm.saveEvent(event)
                requestNotificationPermissionForFutureEventIfNeeded(event)
                selectedEventId = event.id
                eventDraft = null
            },
            onAddToCalendar = { event, type ->
                futureCalendarSnackbarJob?.cancel()
                futureCalendarSnackbarJob = null
                snackbar.currentSnackbarData?.dismiss()
                val linkedCalId = event.calendarEventId
                val opened = if (linkedCalId != null) {
                    CalendarHelper.openViewEvent(ctx, linkedCalId, event.timestamp)
                } else {
                    if (calendarSyncEnabled || tasksSyncEnabled) {
                        vm.recordPendingCalendarLink(event.id)
                    }
                    CalendarHelper.openAddEvent(ctx, type, event)
                }
                if (!opened) {
                    Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                }
            },
            calendarSyncEnabled = calendarSyncEnabled,
            onSaveWithExternalSync = { event, type, syncCalendar ->
                selectedEventId = event.id
                eventDraft = null
                futureCalendarSnackbarJob?.cancel()
                futureCalendarSnackbarJob = null
                if (syncCalendar) {
                    snackbar.currentSnackbarData?.dismiss()
                }
                scope.launch {
                    val outcome = vm.saveEventWithExternalSync(
                        event = event,
                        type = type,
                        syncCalendar = syncCalendar,
                        syncTasks = event.googleTaskId != null,
                    )
                    if (outcome.fallbackCalendarIntent && type != null) {
                        if (!CalendarHelper.openAddEvent(ctx, type, outcome.event)) {
                            Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        requestNotificationPermissionForFutureEventIfNeeded(outcome.event)
                    }
                    when {
                        outcome.tasksError != null -> {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(
                                message = outcome.tasksError,
                                duration = SnackbarDuration.Long,
                            )
                        }
                        outcome.calendarSynced && outcome.tasksSynced -> {
                            futureCalendarSnackbarJob = scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val calId = outcome.event.calendarEventId
                                val r = snackbar.showSnackbar(
                                    message = "2-way synced with Calendar & Google Tasks",
                                    actionLabel = if (calId != null) "Open" else null,
                                    duration = SnackbarDuration.Short,
                                )
                                if (r == SnackbarResult.ActionPerformed && calId != null) {
                                    if (!CalendarHelper.openViewEvent(ctx, calId, outcome.event.timestamp)) {
                                        Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                        outcome.calendarSynced -> {
                            futureCalendarSnackbarJob = scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val calId = outcome.event.calendarEventId
                                val r = snackbar.showSnackbar(
                                    message = "2-way synced with Google Calendar",
                                    actionLabel = if (calId != null) "Open" else null,
                                    duration = SnackbarDuration.Short,
                                )
                                if (r == SnackbarResult.ActionPerformed && calId != null) {
                                    if (!CalendarHelper.openViewEvent(ctx, calId, outcome.event.timestamp)) {
                                        Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                        outcome.tasksSynced -> {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(
                                message = "2-way synced with Google Tasks",
                                duration = SnackbarDuration.Short,
                            )
                        }
                        !syncCalendar && CalendarHelper.isFutureEvent(event.timestamp) && type != null -> {
                            futureCalendarSnackbarJob = scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val linkedCalId = outcome.event.calendarEventId
                                val r = snackbar.showSnackbar(
                                    message = "Saved · reminder set for ${Fmt.dateTime(event.timestamp)}",
                                    actionLabel = if (linkedCalId != null) "Open Calendar" else "Add to Calendar",
                                    duration = SnackbarDuration.Long,
                                )
                                if (r == SnackbarResult.ActionPerformed) {
                                    val opened = if (linkedCalId != null) {
                                        CalendarHelper.openViewEvent(ctx, linkedCalId, outcome.event.timestamp)
                                    } else {
                                        if (calendarSyncEnabled || tasksSyncEnabled) {
                                            vm.recordPendingCalendarLink(outcome.event.id)
                                        }
                                        CalendarHelper.openAddEvent(ctx, type, outcome.event)
                                    }
                                    if (!opened) {
                                        Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }
            },
            onDelete = { id ->
                vm.deleteEvent(id)
                eventDraft = null
            },
            allEvents = snapshot.events,
        )
    }

    typeDraft?.let { draft ->
        TypeEditor(
            initial = draft,
            existing = snapshot.types,
            eventCount = snapshot.events.count { it.typeId == draft.id },
            onDismiss = { typeDraft = null },
            onSave = { vm.saveType(it); typeDraft = null },
            onDelete = { vm.deleteType(it); typeDraft = null },
            dueStatus = dueByTypeId[draft.id],
        )
    }

    if (showSettings) {
        SettingsDialog(
            vm = vm,
            account = account,
            status = status,
            pendingCount = pendingOps.size,
            remindersEnabled = remindersEnabled,
            compressPhotos = compressPhotos,
            calendarSyncEnabled = calendarSyncEnabled,
            tasksSyncEnabled = tasksSyncEnabled,
            workspaces = workspaces,
            activeWorkspace = activeWorkspace,
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun SyncButton(status: SyncStatus, pending: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        when {
            status.running -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            status.error != null -> BadgedBox(badge = { if (pending > 0) Badge { Text("$pending") } }) {
                Icon(Icons.Filled.CloudOff, "Sync problem — tap to retry", tint = MaterialTheme.colorScheme.error)
            }
            pending > 0 -> BadgedBox(badge = { Badge { Text("$pending") } }) {
                Icon(Icons.Filled.CloudUpload, "$pending changes waiting to sync")
            }
            else -> Icon(Icons.Filled.CloudDone, "Synced — tap to refresh")
        }
    }
}

@Composable
private fun SyncBanner(status: SyncStatus, authError: String?, onReconnect: () -> Unit, onRetry: () -> Unit) {
    val message = authError ?: status.error ?: return
    if (status.running && authError == null) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    message == io.github.ddastoor.eventtracker.data.GoogleApi.DRIVE_PERMISSION_MISSING -> message
                    status.needsAuth -> "Google access needs approval. $message"
                    else -> "Not synced: $message"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
                maxLines = 3,
            )
            if (status.needsAuth || authError != null) {
                TextButton(onClick = onReconnect) { Text("Reconnect") }
            } else {
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsDialog(
    vm: AppViewModel,
    account: String,
    status: SyncStatus,
    pendingCount: Int,
    remindersEnabled: Boolean,
    compressPhotos: Boolean,
    calendarSyncEnabled: Boolean,
    tasksSyncEnabled: Boolean,
    workspaces: List<Workspace>,
    activeWorkspace: Workspace,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var showCreateWorkspace by remember { mutableStateOf(false) }
    var showJoinWorkspace by remember { mutableStateOf(false) }
    var confirmRemoveWorkspace by remember { mutableStateOf<Workspace?>(null) }
    var createdWorkspaceResult by remember { mutableStateOf<Pair<Workspace, String>?>(null) }
    var authorizingTasks by remember { mutableStateOf(false) }
    var tasksAuthError by remember { mutableStateOf<String?>(null) }
    val requestNotificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            vm.setRemindersEnabled(true)
        } else {
            Toast.makeText(ctx, "Notification permission is required for reminders", Toast.LENGTH_SHORT).show()
        }
    }
    val requestCalendarPermissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.READ_CALENDAR] == true &&
            grants[Manifest.permission.WRITE_CALENDAR] == true
        if (granted) {
            vm.setCalendarSyncEnabled(true)
            vm.pullExternalScheduleChanges()
        } else {
            Toast.makeText(
                ctx,
                "Calendar read & write permissions are required for 2-way sync",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    val tasksAuthLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { res ->
        scope.launch {
            try {
                if (res.resultCode != Activity.RESULT_OK) {
                    tasksAuthError = "Google Tasks authorization was cancelled."
                } else {
                    val result = vm.auth.resultFromIntent(res.data)
                    if (vm.auth.hasTasksAccess(result)) {
                        vm.auth.acceptTasks(result)
                        vm.setTasksSyncEnabled(true)
                        vm.pullExternalScheduleChanges()
                        tasksAuthError = null
                    } else {
                        tasksAuthError = GoogleAuth.TASKS_PERMISSION_MISSING
                    }
                }
            } catch (e: Exception) {
                tasksAuthError = GoogleAuth.describe(e)
            } finally {
                authorizingTasks = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Signed in as", style = MaterialTheme.typography.labelMedium)
                Text(account, style = MaterialTheme.typography.bodyLarge)
                HorizontalDivider()
                Text("Sync", style = MaterialTheme.typography.labelMedium)
                Text(
                    buildString {
                        append(status.lastSuccess?.let { "Last synced ${Fmt.dateTime(it / 1000)}" } ?: "Not synced yet")
                        append("\n")
                        append(if (pendingCount == 0) "All changes are saved to Google." else "$pendingCount change(s) waiting to upload.")
                        status.error?.let { append("\nLast error: $it") }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { vm.sync() }) { Text("Sync now") }
                    vm.spreadsheetUrl?.let { url ->
                        OutlinedButton(onClick = { ctx.openUrl(url) }) { Text("Open Sheet") }
                    }
                }
                if (pendingCount > 0) {
                    TextButton(onClick = { confirmDiscard = true }) { Text("Discard unsynced changes…") }
                }
                HorizontalDivider()
                Text("2-way Calendar & Tasks sync", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("2-way Google Calendar sync", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Auto-links Calendar events & pulls postponements from Google Calendar",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = calendarSyncEnabled,
                        onCheckedChange = { checked ->
                            if (checked) {
                                if (CalendarSyncManager.hasPermissions(ctx)) {
                                    vm.setCalendarSyncEnabled(true)
                                    vm.pullExternalScheduleChanges()
                                } else {
                                    requestCalendarPermissions.launch(
                                        arrayOf(
                                            Manifest.permission.READ_CALENDAR,
                                            Manifest.permission.WRITE_CALENDAR,
                                        ),
                                    )
                                }
                            } else {
                                vm.setCalendarSyncEnabled(false)
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = "2-way Google Calendar sync" },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("2-way Google Tasks sync", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Auto-links Tasks created via Calendar · syncs date changes (Google API hides times)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = tasksSyncEnabled,
                        enabled = !authorizingTasks,
                        onCheckedChange = { checked ->
                            if (checked) {
                                authorizingTasks = true
                                tasksAuthError = null
                                scope.launch {
                                    try {
                                        val result = vm.authorizeTasks()
                                        val pending = result.pendingIntent
                                        if (result.hasResolution() && pending != null) {
                                            tasksAuthLauncher.launch(
                                                IntentSenderRequest.Builder(pending.intentSender).build(),
                                            )
                                            return@launch
                                        }
                                        if (vm.auth.hasTasksAccess(result)) {
                                            vm.auth.acceptTasks(result)
                                            vm.setTasksSyncEnabled(true)
                                            vm.pullExternalScheduleChanges()
                                        } else {
                                            tasksAuthError = GoogleAuth.TASKS_PERMISSION_MISSING
                                        }
                                    } catch (e: Exception) {
                                        tasksAuthError = GoogleAuth.describe(e)
                                    }
                                    authorizingTasks = false
                                }
                            } else {
                                tasksAuthError = null
                                vm.setTasksSyncEnabled(false)
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = "2-way Google Tasks sync" },
                    )
                }
                tasksAuthError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { ctx.openUrl("https://console.cloud.google.com/apis/library/tasks.googleapis.com") },
                    ) {
                        Text("Enable Tasks API")
                    }
                }
                HorizontalDivider()
                Text("Reminders", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Due & overdue reminders", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Daily notification when tracked events are due or overdue",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = remindersEnabled,
                        onCheckedChange = { checked ->
                            if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val granted = ContextCompat.checkSelfPermission(
                                    ctx,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) {
                                    vm.setRemindersEnabled(true)
                                } else {
                                    requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            } else {
                                vm.setRemindersEnabled(checked)
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = "Due & overdue reminders" },
                    )
                }
                HorizontalDivider()
                Text("Photos", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Optimize photo size", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Shrink large photos before Drive upload",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = compressPhotos,
                        onCheckedChange = { vm.setCompressPhotos(it) },
                        modifier = Modifier.semantics { contentDescription = "Optimize photo size" },
                    )
                }
                HorizontalDivider()
                Text("Workspaces (Personal / Shared)", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    workspaces.forEach { ws ->
                        FilterChip(
                            selected = ws.id == activeWorkspace.id,
                            onClick = { vm.switchWorkspace(ws.id) },
                            label = { Text(ws.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { showCreateWorkspace = true }) { Text("New shared") }
                    OutlinedButton(onClick = { showJoinWorkspace = true }) { Text("Join sheet") }
                    if (activeWorkspace.id != Workspace.PERSONAL_ID) {
                        OutlinedButton(onClick = { confirmRemoveWorkspace = activeWorkspace }) { Text("Remove") }
                    }
                }
                HorizontalDivider()
                Text("App", style = MaterialTheme.typography.labelMedium)
                Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
                SetupInfo()
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { confirmSignOut = true }) { Text("Sign out") } },
    )
    if (confirmSignOut) {
        ConfirmDialog(
            title = "Sign out?",
            text = (if (pendingCount > 0) "$pendingCount change(s) have not reached Google yet and will be lost. " else "") +
                "Your data stays in your Google Drive; this phone's copy is removed.",
            confirmLabel = "Sign out",
            onConfirm = { vm.signOut(); onDismiss() },
            onDismiss = { confirmSignOut = false },
        )
    }
    if (confirmDiscard) {
        ConfirmDialog(
            title = "Discard unsynced changes?",
            text = "The $pendingCount change(s) not yet saved to Google will be undone on this phone.",
            confirmLabel = "Discard",
            onConfirm = { vm.discardPending() },
            onDismiss = { confirmDiscard = false },
        )
    }
    if (showCreateWorkspace) {
        var wsName by remember { mutableStateOf("") }
        var creating by remember { mutableStateOf(false) }
        var createError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { if (!creating) showCreateWorkspace = false },
            title = { Text("New shared workspace") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Creates a shared Google Sheet in your Drive that family or teammates can join.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = wsName,
                        onValueChange = { wsName = it; createError = null },
                        label = { Text("Workspace name") },
                        placeholder = { Text("e.g. Family") },
                        singleLine = true,
                        enabled = !creating,
                        isError = createError != null,
                        supportingText = { createError?.let { Text(it) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = wsName.trim().isNotEmpty() && !creating,
                    onClick = {
                        creating = true
                        createError = null
                        scope.launch {
                            runCatching { vm.createSharedWorkspace(wsName.trim()) }
                                .onSuccess { result ->
                                    creating = false
                                    showCreateWorkspace = false
                                    createdWorkspaceResult = result
                                }
                                .onFailure {
                                    creating = false
                                    createError = it.message ?: "Could not create shared workspace"
                                }
                        }
                    },
                ) { Text(if (creating) "Creating…" else "Create") }
            },
            dismissButton = {
                TextButton(enabled = !creating, onClick = { showCreateWorkspace = false }) { Text("Cancel") }
            },
        )
    }
    createdWorkspaceResult?.let { (ws, url) ->
        AlertDialog(
            onDismissRequest = { createdWorkspaceResult = null },
            title = { Text("Shared workspace created") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "“${ws.name}” is now active. Share its Google Sheet with others so they can join with its link.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = { ctx.openUrl(url) }) { Text("Open Sheet") }
                        OutlinedButton(onClick = {
                            ctx.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Shared Sheet link", url))
                            Toast.makeText(ctx, "Sheet link copied", Toast.LENGTH_SHORT).show()
                        }) { Text("Copy link") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { createdWorkspaceResult = null }) { Text("Done") } },
        )
    }
    if (showJoinWorkspace) {
        var joinName by remember { mutableStateOf("") }
        var joinInput by remember { mutableStateOf("") }
        var joinError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showJoinWorkspace = false },
            title = { Text("Join shared sheet") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = joinName,
                        onValueChange = { joinName = it },
                        label = { Text("Workspace name") },
                        placeholder = { Text("e.g. Family") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = joinInput,
                        onValueChange = { joinInput = it; joinError = null },
                        label = { Text("Google Sheet URL or ID") },
                        placeholder = { Text("https://docs.google.com/spreadsheets/d/…") },
                        minLines = 2,
                        isError = joinError != null,
                        supportingText = { joinError?.let { Text(it) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = joinInput.trim().isNotEmpty(),
                    onClick = {
                        val joined = vm.joinSharedWorkspace(joinName.trim(), joinInput.trim())
                        if (joined != null) {
                            showJoinWorkspace = false
                            Toast.makeText(ctx, "Switched to ${joined.name}", Toast.LENGTH_SHORT).show()
                        } else {
                            joinError = "Enter a valid Google Sheets URL or spreadsheet ID"
                        }
                    },
                ) { Text("Join") }
            },
            dismissButton = { TextButton(onClick = { showJoinWorkspace = false }) { Text("Cancel") } },
        )
    }
    confirmRemoveWorkspace?.let { ws ->
        ConfirmDialog(
            title = "Remove “${ws.name}”?",
            text = "This removes the workspace from this phone. The shared Google Sheet in Drive is not deleted.",
            confirmLabel = "Remove",
            onConfirm = { vm.removeWorkspace(ws.id) },
            onDismiss = { confirmRemoveWorkspace = null },
        )
    }
}
