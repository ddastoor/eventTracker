package io.github.ddastoor.eventtracker

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.content.edit
import com.google.android.gms.auth.api.identity.AuthorizationResult
import io.github.ddastoor.eventtracker.auth.GoogleAuth
import io.github.ddastoor.eventtracker.data.AttachmentStore
import io.github.ddastoor.eventtracker.data.AuthRequiredException
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.GoogleApi
import io.github.ddastoor.eventtracker.data.LocalStore
import io.github.ddastoor.eventtracker.data.Op
import io.github.ddastoor.eventtracker.data.Repository
import io.github.ddastoor.eventtracker.data.SheetsBackend
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.Workspace
import io.github.ddastoor.eventtracker.data.WorkspaceStore
import io.github.ddastoor.eventtracker.data.newId
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.ShortcutsManager
import io.github.ddastoor.eventtracker.reminders.ReminderPreferences
import io.github.ddastoor.eventtracker.reminders.ReminderScheduler
import io.github.ddastoor.eventtracker.stats.DueCalculator
import io.github.ddastoor.eventtracker.sync.SyncScheduler
import io.github.ddastoor.eventtracker.widgets.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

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

    /** Optional hook invoked whenever the local snapshot changes (e.g. widgets/shortcuts refresh). */
    @Volatile
    var onSnapshotUpdated: ((Snapshot) -> Unit)? = null

    val auth = GoogleAuth(app)
    val api = GoogleApi(auth)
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

    private val _account = MutableStateFlow(prefs.getString(KEY_ACCOUNT, null))
    /** Email of the signed-in Google account, or null when signed out. */
    val account: StateFlow<String?> = _account.asStateFlow()

    private var backend: SheetsBackend? = null
    val spreadsheetUrl: String? get() = backend?.spreadsheetUrl

    init {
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
        app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = repository.requestSync()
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
        val shard = repository.snapshot.value.events.firstOrNull { it.id == eventId }?.shard.orEmpty()
        repository.submit(Op.DeleteEvent(eventId, shard))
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
        prefs.edit { remove(KEY_ACCOUNT) }
        _account.value = null
        if (connectToGoogle) {
            SyncScheduler.cancel(app)
            ReminderScheduler.syncSchedule(app, false)
        }
    }

    private companion object {
        const val KEY_ACCOUNT = "account"
        const val KEY_COMPRESS_PHOTOS = "compress_photos"
    }
}
