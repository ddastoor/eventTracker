package io.github.ddastoor.eventtracker.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.auth.api.identity.AuthorizationResult
import io.github.ddastoor.eventtracker.EventTrackerApp
import io.github.ddastoor.eventtracker.ExternalSyncOutcome
import io.github.ddastoor.eventtracker.data.Attachment
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Op
import io.github.ddastoor.eventtracker.data.Workspace
import io.github.ddastoor.eventtracker.data.newId
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.stats.DeltaCalculator
import io.github.ddastoor.eventtracker.stats.DueCalculator
import io.github.ddastoor.eventtracker.stats.DueStatus
import io.github.ddastoor.eventtracker.stats.EventDelta
import io.github.ddastoor.eventtracker.stats.ExpiryCalculator
import io.github.ddastoor.eventtracker.stats.ExpiryStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as EventTrackerApp).container
    private val repo = container.repository

    val auth = container.auth
    val attachments = container.attachments
    val account = container.account
    val snapshot = repo.snapshot
    val status = repo.status
    val pendingOps = repo.pendingOps
    val remindersEnabled: StateFlow<Boolean> = container.remindersEnabled
    val compressPhotos: StateFlow<Boolean> = container.compressPhotos
    val calendarSyncEnabled: StateFlow<Boolean> = container.calendarSyncEnabled
    val tasksSyncEnabled: StateFlow<Boolean> = container.tasksSyncEnabled
    val workspaces: StateFlow<List<Workspace>> = container.workspaces
    val activeWorkspace: StateFlow<Workspace> = container.activeWorkspace

    /** Ids of events/types with changes still waiting to reach Google. */
    val pendingIds: StateFlow<Set<String>> = repo.pendingOps.map { ops ->
        ops.mapTo(mutableSetOf()) {
            when (it) {
                is Op.UpsertEvent -> it.event.id
                is Op.DeleteEvent -> it.eventId
                is Op.UpsertType -> it.type.id
                is Op.DeleteType -> it.typeId
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val dueByTypeId: StateFlow<Map<String, DueStatus>> = repo.snapshot
        .map { snap -> DueCalculator.computeAll(snap, nowEpochSeconds()) }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            DueCalculator.computeAll(repo.snapshot.value, nowEpochSeconds()),
        )

    val deltasByEventId: StateFlow<Map<String, EventDelta>> = repo.snapshot
        .map { snap -> DeltaCalculator.computeAll(snap.events) }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            DeltaCalculator.computeAll(repo.snapshot.value.events),
        )

    val expiryByEventId: StateFlow<Map<String, ExpiryStatus>> = repo.snapshot
        .map { snap -> ExpiryCalculator.computeAll(snap.events, nowEpochSeconds()) }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            ExpiryCalculator.computeAll(repo.snapshot.value.events, nowEpochSeconds()),
        )

    val spreadsheetUrl: String? get() = container.spreadsheetUrl

    fun setRemindersEnabled(enabled: Boolean) = container.setRemindersEnabled(enabled)

    fun setCompressPhotos(enabled: Boolean) = container.setCompressPhotos(enabled)

    fun setCalendarSyncEnabled(enabled: Boolean) = container.setCalendarSyncEnabled(enabled)

    fun setTasksSyncEnabled(enabled: Boolean) = container.setTasksSyncEnabled(enabled)

    suspend fun authorizeTasks(): AuthorizationResult = auth.authorizeTasks()

    /**
     * Executes [AppContainer.saveEventWithExternalSync] on [AppContainer.scope] so screen
     * rotation or UI disposal never cancels an in-flight Google Calendar or Google Tasks update.
     */
    suspend fun saveEventWithExternalSync(
        event: Event,
        type: EventType?,
        syncCalendar: Boolean,
        syncTasks: Boolean = false,
    ): ExternalSyncOutcome = container.scope.async {
        container.saveEventWithExternalSync(event, type, syncCalendar, syncTasks)
    }.await()

    fun recordPendingCalendarLink(eventId: String) = container.recordPendingCalendarLink(eventId)

    fun pullExternalScheduleChanges() {
        viewModelScope.launch { runCatching { container.pullExternalScheduleChanges() } }
    }

    fun switchWorkspace(workspaceId: String) = container.switchWorkspace(workspaceId)

    suspend fun createSharedWorkspace(name: String): Pair<Workspace, String> =
        container.createSharedWorkspace(name)

    fun joinSharedWorkspace(name: String, sheetInput: String): Workspace? =
        container.joinSharedWorkspace(name, sheetInput)

    fun removeWorkspace(workspaceId: String) = container.removeWorkspace(workspaceId)

    fun syncStarredVault() = container.syncStarredVault()

    fun checkDuplicateCooldownSeconds(typeId: String): Long? =
        container.checkDuplicateCooldownSeconds(typeId)

    /** Logs an event of [type] right now. Returns it so the UI can offer "Undo". */
    fun quickAdd(type: EventType, note: String = ""): Event {
        val event = Event(id = newId(), timestamp = nowEpochSeconds(), typeId = type.id, note = note.trim())
        repo.submit(Op.UpsertEvent(event))
        return event
    }

    fun saveEvent(event: Event) = repo.submit(Op.UpsertEvent(event))

    fun toggleStar(event: Event) {
        val updated = event.copy(isStarred = !event.isStarred)
        repo.submit(Op.UpsertEvent(updated))
        val att = updated.attachment
        if (att != null && !att.isLocal) {
            if (updated.isStarred) {
                viewModelScope.launch { runCatching { attachments.ensureInVault(att) } }
            } else {
                val stillReferenced = snapshot.value.events.any {
                    it.id != updated.id && it.isStarred && it.attachment?.fileId == att.fileId
                }
                if (!stillReferenced) attachments.removeFromVault(att.fileId)
            }
        }
    }

    fun deleteEvent(id: String) = container.deleteEvent(id)

    fun saveType(type: EventType) = repo.submit(Op.UpsertType(type))

    fun deleteType(id: String) = repo.submit(Op.DeleteType(id))

    fun sync() {
        container.requestExternalSchedulePull()
        repo.requestSync()
    }

    fun discardPending() = repo.discardPending()

    suspend fun importAttachment(uri: Uri): Attachment =
        attachments.import(
            resolver = getApplication<Application>().contentResolver,
            uri = uri,
            compressPhotos = compressPhotos.value,
        )

    fun newPhotoTarget(): Pair<Attachment, File> = attachments.newPhotoTarget()

    fun optimizePhotoIfEnabled(attachment: Attachment): Boolean =
        if (compressPhotos.value) attachments.optimizeLocalPhoto(attachment) else false

    fun readAttachmentExifTimestamp(attachment: Attachment): Long? =
        attachments.readExifTimestamp(attachment)

    fun discardLocalAttachment(a: Attachment?) {
        if (a != null && a.isLocal) attachments.discard(a.localKey)
    }

    suspend fun completeSignIn(result: AuthorizationResult) = container.completeSignIn(result)

    fun signOut() {
        viewModelScope.launch { container.signOut() }
    }
}
