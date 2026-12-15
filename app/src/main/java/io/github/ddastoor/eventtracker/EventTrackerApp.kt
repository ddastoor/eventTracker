package io.github.ddastoor.eventtracker

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import androidx.core.content.edit
import com.google.android.gms.auth.api.identity.AuthorizationResult
import io.github.ddastoor.eventtracker.auth.GoogleAuth
import io.github.ddastoor.eventtracker.data.AttachmentStore
import io.github.ddastoor.eventtracker.data.AuthRequiredException
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.GoogleApi
import io.github.ddastoor.eventtracker.data.GoogleTasksApi
import io.github.ddastoor.eventtracker.data.LocalStore
import io.github.ddastoor.eventtracker.data.Op
import io.github.ddastoor.eventtracker.data.RemoteTask
import io.github.ddastoor.eventtracker.data.Repository
import io.github.ddastoor.eventtracker.data.SheetsBackend
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.Workspace
import io.github.ddastoor.eventtracker.data.WorkspaceStore
import io.github.ddastoor.eventtracker.data.newId
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.CalendarSyncManager
import io.github.ddastoor.eventtracker.integrations.ExternalScheduleReconciler
import io.github.ddastoor.eventtracker.integrations.ShortcutsManager
import io.github.ddastoor.eventtracker.reminders.FutureEventAlertScheduler
import io.github.ddastoor.eventtracker.reminders.ReminderPreferences
import io.github.ddastoor.eventtracker.reminders.ReminderScheduler
import io.github.ddastoor.eventtracker.stats.DueCalculator
import io.github.ddastoor.eventtracker.sync.SyncScheduler
import io.github.ddastoor.eventtracker.widgets.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Outcome of saving an event along with optional 2-way Calendar and Google Tasks synchronization. */
data class ExternalSyncOutcome(
    val event: Event,
    val calendarSynced: Boolean = false,
    val fallbackCalendarIntent: Boolean = false,
    val tasksSynced: Boolean = false,
    val syncedToGoogleTasks: Boolean = false,
    val syncedGoogleTaskLink: String? = null,
    val tasksError: String? = null,
)

open class EventTrackerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = createContainer()
    }

    /** Overridden by UI tests to run without contacting Google. */
    protected open fun createContainer() = AppContainer(this)
}

/** App-wide singletons. Lives as long as the process, so syncing survives screen rotations. */
class AppContainer(private val app: Application, private val connectToGoogle: Boolean = true) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = app.getSharedPreferences("eventtracker", Context.MODE_PRIVATE)
    private val snapshotListeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()
    private val externalPullMutex = Mutex()
    private var calendarObserver: ContentObserver? = null
    private var calendarObserverJob: Job? = null

    @Volatile
    private var suppressCalendarObserverUntilMs: Long = 0L

    /** Optional hook invoked whenever the local snapshot changes (e.g. widgets/shortcuts refresh). */
    @Volatile
    var onSnapshotUpdated: ((Snapshot) -> Unit)? = null

    val auth = GoogleAuth(app)
    val api = GoogleApi(auth)
    var tasksApi = GoogleTasksApi(tokenProvider = { force -> auth.getTasksAccessToken(force) })
    val attachments = AttachmentStore(
        pendingDir = File(app.filesDir, "pending"),
        cacheDir = File(app.cacheDir, "attachments"),
        api = api,
        vaultDir = File(app.filesDir, "vault"),
    )

    val workspaceStore = WorkspaceStore(app)
    private val _workspaces = MutableStateFlow(workspaceStore.loadWorkspaces())
    val workspaces: StateFlow<List<Workspace>> = _workspaces.asStateFlow()

    private val _activeWorkspace = MutableStateFlow(
        _workspaces.value.firstOrNull { it.id == workspaceStore.activeWorkspaceId() } ?: Workspace.PERSONAL,
    )
    val activeWorkspace: StateFlow<Workspace> = _activeWorkspace.asStateFlow()

    private fun storeDirFor(workspace: Workspace): File =
        if (workspace.isPersonal) File(app.filesDir, "data") else File(app.filesDir, "data/ws_${workspace.id}")

    val repository = Repository(
        local = LocalStore(storeDirFor(_activeWorkspace.value)),
        attachments = attachments,
        scope = scope,
        onSyncRequested = {
            if (connectToGoogle) SyncScheduler.schedule(app)
        },
        onSnapshotChanged = { snap ->
            notifySnapshotUpdated(snap)
        },
    )

    val reminderPrefs = ReminderPreferences(app)
    private val _remindersEnabled = MutableStateFlow(reminderPrefs.isEnabled)
    val remindersEnabled: StateFlow<Boolean> = _remindersEnabled.asStateFlow()

    private val _compressPhotos = MutableStateFlow(prefs.getBoolean(KEY_COMPRESS_PHOTOS, true))
    val compressPhotos: StateFlow<Boolean> = _compressPhotos.asStateFlow()

    private val _calendarSyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_CALENDAR_SYNC, false))
    val calendarSyncEnabled: StateFlow<Boolean> = _calendarSyncEnabled.asStateFlow()

    private val _tasksSyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_TASKS_SYNC, false))
    val tasksSyncEnabled: StateFlow<Boolean> = _tasksSyncEnabled.asStateFlow()

    private val _account = MutableStateFlow(prefs.getString(KEY_ACCOUNT, null))
    /** Email of the signed-in Google account, or null when signed out. */
    val account: StateFlow<String?> = _account.asStateFlow()

    private var backend: SheetsBackend? = null
    val spreadsheetUrl: String? get() = backend?.spreadsheetUrl

    init {
        addSnapshotListener { snap ->
            FutureEventAlertScheduler.syncAll(app, snap)
        }
        FutureEventAlertScheduler.syncAll(app, repository.snapshot.value)
        if (connectToGoogle) {
            addSnapshotListener { snap ->
                ShortcutsManager.refreshDynamicShortcuts(app, snap)
                WidgetUpdater.updateAll(app)
                if (_account.value != null) {
                    syncStarredVault(snap)
                }
            }
        }
        _account.value?.let { email ->
            auth.accountEmail = email.takeIf { it.contains('@') }
            connect()
            if (connectToGoogle && repository.pendingOps.value.isNotEmpty()) {
                SyncScheduler.schedule(app)
            }
        }
        refreshCalendarObserver()
        app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    repository.requestSync()
                    requestExternalSchedulePull()
                }
            },
        )
    }

    fun addSnapshotListener(listener: (Snapshot) -> Unit) {
        snapshotListeners += listener
    }

    fun notifySnapshotUpdated(snapshot: Snapshot = repository.snapshot.value) {
        onSnapshotUpdated?.invoke(snapshot)
        snapshotListeners.forEach { it(snapshot) }
    }

    fun setRemindersEnabled(enabled: Boolean) {
        reminderPrefs.isEnabled = enabled
        _remindersEnabled.value = enabled
        if (connectToGoogle) {
            ReminderScheduler.syncSchedule(app, enabled)
        }
    }

    fun setCompressPhotos(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_COMPRESS_PHOTOS, enabled) }
        _compressPhotos.value = enabled
    }

    fun setCalendarSyncEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_CALENDAR_SYNC, enabled) }
        _calendarSyncEnabled.value = enabled
        refreshCalendarObserver()
    }

    fun setTasksSyncEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_TASKS_SYNC, enabled) }
        _tasksSyncEnabled.value = enabled
    }

    /** Called when the app enters the foreground to refresh observers and pull external changes. */
    fun onAppForeground() {
        refreshCalendarObserver()
        requestExternalSchedulePull()
    }

    private fun markCalendarSelfWrite() {
        suppressCalendarObserverUntilMs = System.currentTimeMillis() + CALENDAR_OBSERVER_SELF_ECHO_MS
    }

    private fun refreshCalendarObserver() {
        val shouldObserve = connectToGoogle &&
            _calendarSyncEnabled.value &&
            CalendarSyncManager.hasPermissions(app)
        if (shouldObserve && calendarObserver == null) {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    if (selfChange || System.currentTimeMillis() < suppressCalendarObserverUntilMs) {
                        return
                    }
                    calendarObserverJob?.cancel()
                    calendarObserverJob = scope.launch {
                        delay(1_500L)
                        if (System.currentTimeMillis() < suppressCalendarObserverUntilMs) {
                            return@launch
                        }
                        runCatching { pullExternalScheduleChanges(fromCalendarObserver = true) }
                    }
                }
            }
            val registered = runCatching {
                app.contentResolver.registerContentObserver(
                    CalendarContract.Events.CONTENT_URI,
                    true,
                    observer,
                )
            }.isSuccess
            if (registered) {
                calendarObserver = observer
            }
        } else if (!shouldObserve && calendarObserver != null) {
            calendarObserverJob?.cancel()
            calendarObserverJob = null
            runCatching { app.contentResolver.unregisterContentObserver(calendarObserver!!) }
            calendarObserver = null
        }
    }

    private data class PendingCalendarLink(
        val eventId: String,
        val addedAt: Long,
        val minCalId: Long = 0L,
    )

    private val pendingLinksLock = Any()

    private fun parsePendingCalendarLink(entry: String): PendingCalendarLink? {
        val lastColon = entry.lastIndexOf(':')
        if (lastColon <= 0 || lastColon >= entry.lastIndex) return null
        val tail = entry.substring(lastColon + 1).toLongOrNull() ?: return null
        val prefix = entry.substring(0, lastColon)
        val prevColon = prefix.lastIndexOf(':')
        if (prevColon > 0 && prevColon < prefix.lastIndex) {
            val possibleAddedAt = prefix.substring(prevColon + 1).toLongOrNull()
            if (possibleAddedAt != null) {
                val id = prefix.substring(0, prevColon)
                if (id.isNotEmpty()) {
                    return PendingCalendarLink(
                        eventId = id,
                        addedAt = possibleAddedAt,
                        minCalId = tail.coerceAtLeast(0L),
                    )
                }
            }
        }
        return PendingCalendarLink(eventId = prefix, addedAt = tail, minCalId = 0L)
    }

    private fun loadPendingCalendarLinksLocked(
        nowSec: Long = nowEpochSeconds(),
    ): MutableMap<String, PendingCalendarLink> {
        val raw = prefs.getStringSet(KEY_PENDING_CALENDAR_LINKS, null).orEmpty()
        val cutoff = nowSec - PENDING_LINK_TTL_SECONDS
        val result = linkedMapOf<String, PendingCalendarLink>()
        var pruned = false
        for (entry in raw) {
            val parsed = parsePendingCalendarLink(entry)
            if (parsed == null || parsed.addedAt < cutoff) {
                pruned = true
                continue
            }
            val prev = result[parsed.eventId]
            if (prev == null || parsed.addedAt > prev.addedAt) {
                result[parsed.eventId] = parsed
            }
        }
        if (pruned) {
            savePendingCalendarLinksLocked(result)
        }
        return result
    }

    private fun savePendingCalendarLinksLocked(entries: Map<String, PendingCalendarLink>) {
        val serialized = entries.values.mapTo(HashSet(entries.size)) { link ->
            "${link.eventId}:${link.addedAt}:${link.minCalId}"
        }
        prefs.edit { putStringSet(KEY_PENDING_CALENDAR_LINKS, serialized) }
    }

    /** Records an unlinked event id so [pullExternalScheduleChanges] auto-links it once saved in Google Calendar (Event or Task). */
    fun recordPendingCalendarLink(
        eventId: String,
        nowSec: Long = nowEpochSeconds(),
        minCalId: Long? = null,
    ) {
        if (!_calendarSyncEnabled.value && !_tasksSyncEnabled.value) return
        val resolvedMinCalId = (minCalId ?: CalendarSyncManager.maxExistingCalendarEventId(app)).coerceAtLeast(0L)
        synchronized(pendingLinksLock) {
            val map = loadPendingCalendarLinksLocked(nowSec)
            map[eventId] = PendingCalendarLink(eventId = eventId, addedAt = nowSec, minCalId = resolvedMinCalId)
            savePendingCalendarLinksLocked(map)
        }
    }

    private fun removePendingCalendarLink(eventId: String) {
        synchronized(pendingLinksLock) {
            val map = loadPendingCalendarLinksLocked()
            if (map.remove(eventId) != null) {
                savePendingCalendarLinksLocked(map)
            }
        }
    }

    private fun pendingCalendarLinks(nowSec: Long = nowEpochSeconds()): List<PendingCalendarLink> =
        synchronized(pendingLinksLock) {
            loadPendingCalendarLinksLocked(nowSec).values.toList()
        }

    internal fun pendingCalendarLinkIds(nowSec: Long = nowEpochSeconds()): List<String> =
        pendingCalendarLinks(nowSec).map { it.eventId }

    /**
     * Saves [event] locally immediately (offline-first), then coordinates Google Calendar and/or
     * Google Tasks synchronization under [externalPullMutex] so background pulls never race with
     * or overwrite in-flight edits.
     *
     * - New/unlinked events with [syncCalendar] enabled NEVER silently insert into
     *   `CalendarContract.Events`; they always set [ExternalSyncOutcome.fallbackCalendarIntent]
     *   so Google Calendar opens pre-filled (letting the user pick Event or Task and tap Save),
     *   and record the event id (plus baseline max Calendar event ID) for automatic 2-way linking
     *   whenever 2-way Calendar or Tasks sync is enabled.
     * - Already-linked events update `CalendarContract.Events` in-place when [syncCalendar] is
     *   true, 2-way Calendar sync is enabled, and permissions are granted; if the linked Calendar
     *   row was deleted/canceled, the stale link is cleared and the composer fallback is offered.
     */
    suspend fun saveEventWithExternalSync(
        event: Event,
        type: EventType?,
        syncCalendar: Boolean,
        syncTasks: Boolean = false,
    ): ExternalSyncOutcome = externalPullMutex.withLock {
        val latestStored = repository.snapshot.value
            .applyAll(repository.pendingOps.value)
            .events
            .firstOrNull { it.id == event.id }
        var updated = event.copy(
            calendarEventId = event.calendarEventId ?: latestStored?.calendarEventId,
            googleTaskId = event.googleTaskId ?: latestStored?.googleTaskId,
        )

        repository.submit(Op.UpsertEvent(updated))
        if (type == null) {
            val freshSnap = repository.snapshot.value
                .applyAll(repository.pendingOps.value)
                .apply(Op.UpsertEvent(updated))
            FutureEventAlertScheduler.syncAll(app, freshSnap)
            return@withLock ExternalSyncOutcome(updated)
        }

        var calendarSynced = false
        var fallbackCalendarIntent = false
        var tasksSynced = false
        var syncedGoogleTaskLink: String? = null
        var tasksError: String? = null

        if (updated.calendarEventId == null) {
            // Case A — New / Unlinked Event: always pop up Google Calendar composer, never silently insert.
            if (syncCalendar) {
                fallbackCalendarIntent = true
                if (_calendarSyncEnabled.value || _tasksSyncEnabled.value) {
                    val minCalId = if (_calendarSyncEnabled.value) {
                        withContext(Dispatchers.IO) {
                            CalendarSyncManager.maxExistingCalendarEventId(app)
                        }
                    } else {
                        0L
                    }
                    recordPendingCalendarLink(updated.id, minCalId = minCalId)
                }
            }
        } else {
            // Case B — Already-Linked Event: only push when syncCalendar is requested.
            if (syncCalendar) {
                if (_calendarSyncEnabled.value && CalendarSyncManager.hasPermissions(app)) {
                    markCalendarSelfWrite()
                    val result = withContext(Dispatchers.IO) {
                        CalendarSyncManager.upsertCalendarEventDetailed(app, _account.value, type, updated)
                    }
                    when {
                        result.calendarEventId != null -> {
                            markCalendarSelfWrite()
                            calendarSynced = true
                            removePendingCalendarLink(updated.id)
                            if (result.calendarEventId != updated.calendarEventId) {
                                updated = updated.copy(calendarEventId = result.calendarEventId)
                                repository.submit(Op.UpsertEvent(updated))
                            }
                        }
                        result.rowMissingOrDeleted -> {
                            updated = updated.copy(calendarEventId = null)
                            repository.submit(Op.UpsertEvent(updated))
                            calendarSynced = false
                            fallbackCalendarIntent = true
                            val minCalId = withContext(Dispatchers.IO) {
                                CalendarSyncManager.maxExistingCalendarEventId(app)
                            }
                            recordPendingCalendarLink(updated.id, minCalId = minCalId)
                        }
                        else -> {
                            calendarSynced = false
                            fallbackCalendarIntent = true
                        }
                    }
                } else {
                    fallbackCalendarIntent = true
                }
            }
        }

        val wantsTasks = (syncTasks || updated.googleTaskId != null) && _tasksSyncEnabled.value
        if (wantsTasks) {
            val dueIso = ExternalScheduleReconciler.formatTaskDueIso(updated.timestamp)
            val taskTitle = ExternalScheduleReconciler.formatTaskTitleWithTime(type.name, updated.timestamp)
            val taskNotes = ExternalScheduleReconciler.formatTaskNotesWithSchedule(updated.note, updated.timestamp)
            try {
                val remote = if (updated.googleTaskId != null) {
                    tasksApi.updateTask(updated.googleTaskId!!, taskTitle, taskNotes, dueIso)
                } else {
                    tasksApi.createTask(taskTitle, taskNotes, dueIso)
                }
                tasksSynced = true
                syncedGoogleTaskLink = remote.webViewLink?.takeIf { it.isNotBlank() }
                if (remote.id.isNotBlank() && remote.id != updated.googleTaskId) {
                    updated = updated.copy(googleTaskId = remote.id)
                    repository.submit(Op.UpsertEvent(updated))
                }
            } catch (e: AuthRequiredException) {
                tasksError = e.message ?: "Google Tasks access needs approval in Settings."
            } catch (e: Exception) {
                tasksError = e.message ?: "Could not sync with Google Tasks."
            }
        }

        val freshSnap = repository.snapshot.value
            .applyAll(repository.pendingOps.value)
            .apply(Op.UpsertEvent(updated))
        FutureEventAlertScheduler.syncAll(app, freshSnap)

        val syncedToGoogleTasks = tasksSynced && syncTasks &&
            io.github.ddastoor.eventtracker.integrations.CalendarHelper.isFutureEvent(updated.timestamp)
        ExternalSyncOutcome(
            event = updated,
            calendarSynced = calendarSynced,
            fallbackCalendarIntent = fallbackCalendarIntent,
            tasksSynced = tasksSynced,
            syncedToGoogleTasks = syncedToGoogleTasks,
            syncedGoogleTaskLink = if (syncedToGoogleTasks) syncedGoogleTaskLink else null,
            tasksError = tasksError,
        )
    }

    /**
     * Auto-links recently created Google Calendar events and Tasks (created via Google Calendar's
     * Task tab) and pulls rescheduled/postponed timestamps (plus deleted Calendar links) from
     * Android Calendar Provider and Google Tasks, updating local events (which sync right back to
     * Google Sheets) and cross-propagating when an event is linked to both providers.
     * Returns the number of rescheduled events whose timestamp changed.
     */
    suspend fun pullExternalScheduleChanges(
        fromCalendarObserver: Boolean = false,
    ): Int = externalPullMutex.withLock {
        if (fromCalendarObserver && System.currentTimeMillis() < suppressCalendarObserverUntilMs) {
            return@withLock 0
        }
        withContext(Dispatchers.IO) {
            var snap = repository.snapshot.value.applyAll(repository.pendingOps.value)
            val updatedEvents = linkedMapOf<String, Event>()
            val movedByCalendar = mutableSetOf<String>()
            val movedByTasks = mutableSetOf<String>()
            val justAutoLinkedTaskEventIds = mutableSetOf<String>()
            var autoLinkedRescheduledCount = 0

            val canSyncCalendar = _calendarSyncEnabled.value && CalendarSyncManager.hasPermissions(app)
            val canSyncTasks = _tasksSyncEnabled.value

            if (canSyncCalendar || canSyncTasks) {
                // First: Auto-link any pending events saved via the Google Calendar composer (Event or Task).
                val pendingLinks = pendingCalendarLinks()
                var remoteTasksFetched = false
                var cachedRemoteTasks: List<RemoteTask> = emptyList()
                for (pending in pendingLinks) {
                    val eventId = pending.eventId
                    val event = snap.events.firstOrNull { it.id == eventId }
                    if (event == null || event.calendarEventId != null || event.googleTaskId != null) {
                        removePendingCalendarLink(eventId)
                        continue
                    }
                    val type = snap.type(event.typeId)
                    if (type == null) {
                        removePendingCalendarLink(eventId)
                        continue
                    }

                    var linked = false
                    if (canSyncCalendar) {
                        val existingLinkedIds = snap.events.mapNotNull { it.calendarEventId }.toSet()
                        val match = CalendarSyncManager.findMatchingCalendarEvent(
                            context = app,
                            typeName = type.name,
                            expectedTimestampSeconds = event.timestamp,
                            excludedIds = existingLinkedIds,
                            accountEmail = _account.value,
                            minEventId = pending.minCalId,
                        )
                        if (match != null) {
                            val reconciledTs = ExternalScheduleReconciler.reconcileCalendarStart(
                                event = event,
                                calendarStartMillis = match.startMillis,
                                isDeleted = false,
                            ) ?: event.timestamp
                            val linkedEvent = event.copy(
                                calendarEventId = match.calendarEventId,
                                timestamp = reconciledTs,
                            )
                            val linkOp = Op.UpsertEvent(linkedEvent)
                            repository.submit(linkOp)
                            snap = snap.apply(linkOp)
                            removePendingCalendarLink(eventId)
                            linked = true
                            if (reconciledTs != event.timestamp) {
                                autoLinkedRescheduledCount++
                                movedByCalendar += linkedEvent.id
                            }
                        }
                    }

                    if (!linked && canSyncTasks) {
                        if (!remoteTasksFetched) {
                            remoteTasksFetched = true
                            cachedRemoteTasks = runCatching { tasksApi.listTasks(showCompleted = false) }
                                .getOrDefault(emptyList())
                        }
                        if (cachedRemoteTasks.isNotEmpty()) {
                            val existingTaskIds = snap.events.mapNotNull { it.googleTaskId }.toSet()
                            val matchedTask = ExternalScheduleReconciler.selectBestMatchingTask(
                                typeName = type.name,
                                expectedTimestampSeconds = event.timestamp,
                                candidates = cachedRemoteTasks,
                                excludedIds = existingTaskIds,
                            )
                            if (matchedTask != null) {
                                val reconciledTs = ExternalScheduleReconciler.reconcileTaskDue(
                                    event = event,
                                    dueIso = matchedTask.due,
                                    status = matchedTask.status,
                                ) ?: event.timestamp
                                val linkedEvent = event.copy(
                                    googleTaskId = matchedTask.id,
                                    timestamp = reconciledTs,
                                )
                                val linkOp = Op.UpsertEvent(linkedEvent)
                                repository.submit(linkOp)
                                snap = snap.apply(linkOp)
                                removePendingCalendarLink(eventId)
                                justAutoLinkedTaskEventIds += linkedEvent.id
                                if (reconciledTs != event.timestamp) {
                                    autoLinkedRescheduledCount++
                                    movedByTasks += linkedEvent.id
                                }
                            }
                        }
                    }
                }
            }

            if (canSyncCalendar) {
                // Second: Pull reschedules and deleted links for all linked Calendar events on the updated snapshot.
                val calPull = CalendarSyncManager.pullCalendarChanges(app, snap.events)
                for (deletedEventId in calPull.deletedLinkEventIds) {
                    val existing = snap.events.firstOrNull { it.id == deletedEventId } ?: continue
                    if (existing.calendarEventId != null) {
                        val cleared = existing.copy(calendarEventId = null)
                        val clearOp = Op.UpsertEvent(cleared)
                        repository.submit(clearOp)
                        snap = snap.apply(clearOp)
                    }
                }
                for ((event, newTs) in calPull.reschedules) {
                    updatedEvents[event.id] = event.copy(timestamp = newTs)
                    movedByCalendar += event.id
                }
            }

            if (canSyncTasks) {
                for (event in snap.events) {
                    val taskId = event.googleTaskId ?: continue
                    if (event.id in movedByCalendar || event.id in justAutoLinkedTaskEventIds) continue
                    val remote = runCatching { tasksApi.getTask(taskId) }.getOrNull() ?: continue
                    if (remote.deleted) continue
                    val newTs = ExternalScheduleReconciler.reconcileTaskDue(event, remote.due, remote.status)
                    if (newTs != null) {
                        updatedEvents[event.id] = event.copy(timestamp = newTs)
                        movedByTasks += event.id
                    }
                }
            }

            var updatedSnap = snap
            for ((id, updated) in updatedEvents) {
                val op = Op.UpsertEvent(updated)
                repository.submit(op)
                updatedSnap = updatedSnap.apply(op)
                val type = updatedSnap.type(updated.typeId) ?: continue
                if (id in movedByCalendar && updated.googleTaskId != null && _tasksSyncEnabled.value) {
                    val dueIso = ExternalScheduleReconciler.formatTaskDueIso(updated.timestamp)
                    val taskTitle = ExternalScheduleReconciler.formatTaskTitleWithTime(type.name, updated.timestamp)
                    val taskNotes = ExternalScheduleReconciler.formatTaskNotesWithSchedule(updated.note, updated.timestamp)
                    runCatching { tasksApi.updateTask(updated.googleTaskId, taskTitle, taskNotes, dueIso) }
                }
                if (id in movedByTasks && updated.calendarEventId != null && _calendarSyncEnabled.value && CalendarSyncManager.hasPermissions(app)) {
                    markCalendarSelfWrite()
                    val calResult = runCatching {
                        CalendarSyncManager.upsertCalendarEventDetailed(app, _account.value, type, updated)
                    }.getOrNull()
                    if (calResult != null) {
                        if (calResult.calendarEventId != null) {
                            markCalendarSelfWrite()
                            if (calResult.calendarEventId != updated.calendarEventId) {
                                val relinked = updated.copy(calendarEventId = calResult.calendarEventId)
                                val relinkOp = Op.UpsertEvent(relinked)
                                repository.submit(relinkOp)
                                updatedSnap = updatedSnap.apply(relinkOp)
                            }
                        } else if (calResult.rowMissingOrDeleted) {
                            val unlinked = updated.copy(calendarEventId = null)
                            val unlinkOp = Op.UpsertEvent(unlinked)
                            repository.submit(unlinkOp)
                            updatedSnap = updatedSnap.apply(unlinkOp)
                        }
                    }
                }
            }

            if (autoLinkedRescheduledCount > 0 || updatedEvents.isNotEmpty()) {
                FutureEventAlertScheduler.syncAll(app, updatedSnap)
            }

            autoLinkedRescheduledCount + updatedEvents.size
        }
    }

    /** Triggers a background pull of external schedule changes when 2-way sync is active. */
    fun requestExternalSchedulePull() {
        if (!connectToGoogle || _account.value == null) return
        if (!_calendarSyncEnabled.value && !_tasksSyncEnabled.value) return
        scope.launch { runCatching { pullExternalScheduleChanges() } }
    }

    /** Deletes an event locally and removes any linked Calendar event or Google Task cleanly. */
    fun deleteEvent(eventId: String) {
        removePendingCalendarLink(eventId)
        val existing = repository.snapshot.value.events.firstOrNull { it.id == eventId }
        val deleteOp = Op.DeleteEvent(eventId, existing?.shard.orEmpty())
        repository.submit(deleteOp)
        FutureEventAlertScheduler.cancel(app, eventId)
        FutureEventAlertScheduler.syncAll(app, repository.snapshot.value.apply(deleteOp))
        if (existing != null) {
            existing.calendarEventId?.let { calId ->
                if (_calendarSyncEnabled.value && CalendarSyncManager.hasPermissions(app)) {
                    markCalendarSelfWrite()
                    scope.launch {
                        runCatching {
                            markCalendarSelfWrite()
                            CalendarSyncManager.deleteCalendarEvent(app, calId)
                            markCalendarSelfWrite()
                        }
                    }
                }
            }
            existing.googleTaskId?.let { taskId ->
                if (_tasksSyncEnabled.value) {
                    scope.launch { runCatching { tasksApi.deleteTask(taskId) } }
                }
            }
        }
    }

    /** Returns elapsed seconds since last log of [typeId] if inside its cooldown window, else null. */
    fun checkDuplicateCooldownSeconds(typeId: String, now: Long = nowEpochSeconds()): Long? {
        val snap = repository.snapshot.value
        val type = snap.type(typeId) ?: return null
        return DueCalculator.recentDuplicateSeconds(snap.events, typeId, now, type.cooldownMinutes)
    }

    /** Downloads and pins all starred event attachments into the offline vault in the background. */
    fun syncStarredVault(snapshot: Snapshot = repository.snapshot.value) {
        scope.launch {
            snapshot.events.forEach { event ->
                val att = event.attachment ?: return@forEach
                if (event.isStarred && !att.isLocal && !attachments.isInVault(att)) {
                    runCatching { attachments.ensureInVault(att) }
                }
            }
        }
    }

    /** Switches the active workspace (Personal or a shared family Google Sheet). */
    fun switchWorkspace(workspaceId: String) {
        val target = _workspaces.value.firstOrNull { it.id == workspaceId } ?: return
        if (target.id == _activeWorkspace.value.id) return
        workspaceStore.setActiveWorkspaceId(target.id)
        _activeWorkspace.value = target
        val newBackend = if (connectToGoogle && _account.value != null) {
            SheetsBackend(api, fixedSpreadsheetId = target.spreadsheetId)
        } else {
            null
        }
        backend = newBackend
        repository.switchStore(LocalStore(storeDirFor(target)), newBackend)
        notifySnapshotUpdated()
    }

    /** Creates a new shared Google Sheet in Drive, adds it as a workspace, and switches to it. */
    suspend fun createSharedWorkspace(name: String): Pair<Workspace, String> {
        val label = name.trim().ifEmpty { "Shared Events" }
        val (sheetId, url) = SheetsBackend(api).createSharedSpreadsheet(label)
        val workspace = Workspace(id = newId().take(8), name = label, spreadsheetId = sheetId)
        _workspaces.value = workspaceStore.addWorkspace(workspace)
        switchWorkspace(workspace.id)
        return workspace to url
    }

    /** Joins an existing shared Google Sheet by URL or spreadsheet ID and switches to it. */
    fun joinSharedWorkspace(name: String, sheetInput: String): Workspace? {
        val sheetId = WorkspaceStore.parseSpreadsheetIdFromInput(sheetInput) ?: return null
        val label = name.trim().ifEmpty { "Shared" }
        val workspace = Workspace(id = newId().take(8), name = label, spreadsheetId = sheetId)
        _workspaces.value = workspaceStore.addWorkspace(workspace)
        switchWorkspace(workspace.id)
        return workspace
    }

    /** Removes a custom shared workspace (Personal cannot be removed). */
    fun removeWorkspace(workspaceId: String) {
        if (workspaceId == Workspace.PERSONAL_ID) return
        if (_activeWorkspace.value.id == workspaceId) {
            switchWorkspace(Workspace.PERSONAL_ID)
        }
        _workspaces.value = workspaceStore.removeWorkspace(workspaceId)
        File(app.filesDir, "data/ws_$workspaceId").deleteRecursively()
    }

    /** Logs a single occurrence of [typeId] right now from background/widget/notification flows. */
    fun quickLogType(typeId: String, note: String = ""): Event? {
        if (repository.snapshot.value.type(typeId) == null) return null
        val event = Event(id = newId(), timestamp = nowEpochSeconds(), typeId = typeId, note = note)
        repository.submit(Op.UpsertEvent(event))
        if (connectToGoogle) SyncScheduler.schedule(app)
        return event
    }

    /** Deletes a recently quick-logged event and schedules sync. */
    fun undoEvent(eventId: String) {
        deleteEvent(eventId)
        if (connectToGoogle) SyncScheduler.schedule(app)
    }

    private fun connect() {
        if (!connectToGoogle) return
        backend = SheetsBackend(api, fixedSpreadsheetId = _activeWorkspace.value.spreadsheetId).also {
            repository.backend = it
        }
        repository.requestSync()
        ReminderScheduler.syncSchedule(app, reminderPrefs.isEnabled)
    }

    /** Called after the user approved access in Google's consent screen (or silently). */
    suspend fun completeSignIn(result: AuthorizationResult) {
        if (!auth.hasDriveAccess(result)) throw AuthRequiredException(GoogleApi.DRIVE_PERMISSION_MISSING)
        auth.accept(result)
        if (_account.value != null && backend != null) {
            // Re-approval for the account that is already signed in: keep local data, just sync.
            repository.requestSync()
            return
        }
        val email = auth.emailFrom(result) ?: runCatching { api.userEmail() }.getOrNull()
        auth.accountEmail = email
        val label = email ?: "Google account"
        prefs.edit { putString(KEY_ACCOUNT, label) }
        _account.value = label
        connect()
    }

    suspend fun signOut() {
        auth.signOut()
        repository.clearLocal()
        workspaceStore.clear()
        _workspaces.value = listOf(Workspace.PERSONAL)
        _activeWorkspace.value = Workspace.PERSONAL
        repository.switchStore(LocalStore(File(app.filesDir, "data")), null)
        backend = null
        prefs.edit {
            remove(KEY_ACCOUNT)
            remove(KEY_PENDING_CALENDAR_LINKS)
            putBoolean(KEY_CALENDAR_SYNC, false)
            putBoolean(KEY_TASKS_SYNC, false)
        }
        _account.value = null
        _calendarSyncEnabled.value = false
        _tasksSyncEnabled.value = false
        refreshCalendarObserver()
        FutureEventAlertScheduler.cancelAll(app)
        if (connectToGoogle) {
            SyncScheduler.cancel(app)
            ReminderScheduler.syncSchedule(app, false)
        }
    }

    private companion object {
        const val KEY_ACCOUNT = "account"
        const val KEY_COMPRESS_PHOTOS = "compress_photos"
        const val KEY_CALENDAR_SYNC = "calendar_sync_enabled"
        const val KEY_TASKS_SYNC = "tasks_sync_enabled"
        const val KEY_PENDING_CALENDAR_LINKS = "pending_calendar_link_ids"
        const val PENDING_LINK_TTL_SECONDS = 24L * 3600L
        const val CALENDAR_OBSERVER_SELF_ECHO_MS = 4_000L
    }
}
