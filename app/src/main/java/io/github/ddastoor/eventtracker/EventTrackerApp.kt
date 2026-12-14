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

    private fun refreshCalendarObserver() {
        val shouldObserve = connectToGoogle &&
            _calendarSyncEnabled.value &&
            CalendarSyncManager.hasPermissions(app)
        if (shouldObserve && calendarObserver == null) {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    calendarObserverJob?.cancel()
                    calendarObserverJob = scope.launch {
                        delay(1_500L)
                        runCatching { pullExternalScheduleChanges() }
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

    /**
     * Saves [event] locally immediately (offline-first), then pushes updates to Android Calendar
     * (`CalendarContract`) and/or Google Tasks when enabled or already linked.
     */
    suspend fun saveEventWithExternalSync(
        event: Event,
        type: EventType?,
        syncCalendar: Boolean,
        syncTasks: Boolean,
    ): ExternalSyncOutcome {
        repository.submit(Op.UpsertEvent(event))
        if (type == null) {
            FutureEventAlertScheduler.syncAll(app, repository.snapshot.value.apply(Op.UpsertEvent(event)))
            return ExternalSyncOutcome(event)
        }

        var updated = event
        var calendarSynced = false
        var fallbackCalendarIntent = false
        var tasksSynced = false
        var syncedGoogleTaskLink: String? = null
        var tasksError: String? = null

        val wantsCalendar = syncCalendar || updated.calendarEventId != null
        if (wantsCalendar) {
            if (CalendarSyncManager.hasPermissions(app)) {
                val calId = withContext(Dispatchers.IO) {
                    CalendarSyncManager.upsertCalendarEvent(app, _account.value, type, updated)
                }
                if (calId != null) {
                    calendarSynced = true
                    if (calId != updated.calendarEventId) {
                        updated = updated.copy(calendarEventId = calId)
                        repository.submit(Op.UpsertEvent(updated))
                    }
                } else if (syncCalendar) {
                    fallbackCalendarIntent = true
                }
            } else if (syncCalendar) {
                fallbackCalendarIntent = true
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

        FutureEventAlertScheduler.syncAll(app, repository.snapshot.value.apply(Op.UpsertEvent(updated)))

        val syncedToGoogleTasks = tasksSynced && syncTasks &&
            io.github.ddastoor.eventtracker.integrations.CalendarHelper.isFutureEvent(updated.timestamp)
        return ExternalSyncOutcome(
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
     * Pulls rescheduled/postponed timestamps from Android Calendar Provider and Google Tasks,
     * updating local events (which sync right back to Google Sheets) and cross-propagating when
     * an event is linked to both providers. Returns the number of rescheduled events updated.
     */
    suspend fun pullExternalScheduleChanges(): Int = externalPullMutex.withLock {
        withContext(Dispatchers.IO) {
            val snap = repository.snapshot.value
            val updatedEvents = linkedMapOf<String, Event>()
            val movedByCalendar = mutableSetOf<String>()
            val movedByTasks = mutableSetOf<String>()

            if (_calendarSyncEnabled.value && CalendarSyncManager.hasPermissions(app)) {
                val calChanges = CalendarSyncManager.pullCalendarReschedules(app, snap.events)
                for ((event, newTs) in calChanges) {
                    updatedEvents[event.id] = event.copy(timestamp = newTs)
                    movedByCalendar += event.id
                }
            }

            if (_tasksSyncEnabled.value) {
                for (event in snap.events) {
                    val taskId = event.googleTaskId ?: continue
                    if (event.id in movedByCalendar) continue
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
                val type = snap.type(updated.typeId) ?: continue
                if (id in movedByCalendar && updated.googleTaskId != null && _tasksSyncEnabled.value) {
                    val dueIso = ExternalScheduleReconciler.formatTaskDueIso(updated.timestamp)
                    val taskTitle = ExternalScheduleReconciler.formatTaskTitleWithTime(type.name, updated.timestamp)
                    val taskNotes = ExternalScheduleReconciler.formatTaskNotesWithSchedule(updated.note, updated.timestamp)
                    runCatching { tasksApi.updateTask(updated.googleTaskId, taskTitle, taskNotes, dueIso) }
                }
                if (id in movedByTasks && updated.calendarEventId != null && _calendarSyncEnabled.value && CalendarSyncManager.hasPermissions(app)) {
                    runCatching { CalendarSyncManager.upsertCalendarEvent(app, _account.value, type, updated) }
                }
            }

            if (updatedEvents.isNotEmpty()) {
                FutureEventAlertScheduler.syncAll(app, updatedSnap)
            }

            updatedEvents.size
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
        val existing = repository.snapshot.value.events.firstOrNull { it.id == eventId }
        val deleteOp = Op.DeleteEvent(eventId, existing?.shard.orEmpty())
        repository.submit(deleteOp)
        FutureEventAlertScheduler.cancel(app, eventId)
        FutureEventAlertScheduler.syncAll(app, repository.snapshot.value.apply(deleteOp))
        if (existing != null) {
            existing.calendarEventId?.let { calId ->
                scope.launch { runCatching { CalendarSyncManager.deleteCalendarEvent(app, calId) } }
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
    }
}
