package io.github.ddastoor.eventtracker.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class Workspace(
    val id: String,
    val name: String,
    val spreadsheetId: String? = null,
) {
    val isPersonal: Boolean get() = id == PERSONAL_ID && spreadsheetId == null

    companion object {
        const val PERSONAL_ID = "personal"
        val PERSONAL = Workspace(id = PERSONAL_ID, name = "Personal", spreadsheetId = null)
    }
}

/**
 * Persists the user's configured workspaces (built-in Personal + optional shared family sheets)
 * and the currently active workspace id.
 */
class WorkspaceStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadWorkspaces(): List<Workspace> {
        val raw = prefs.getString(KEY_WORKSPACES, null)
        val custom = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { json.decodeFromString(listSerializer, raw) }.getOrDefault(emptyList())
                .filter { it.id != Workspace.PERSONAL_ID && !it.spreadsheetId.isNullOrBlank() }
                .distinctBy { it.id }
        }
        return listOf(Workspace.PERSONAL) + custom
    }

    fun saveWorkspaces(workspaces: List<Workspace>) {
        val custom = workspaces
            .filter { it.id != Workspace.PERSONAL_ID && !it.spreadsheetId.isNullOrBlank() }
            .distinctBy { it.id }
        prefs.edit { putString(KEY_WORKSPACES, json.encodeToString(listSerializer, custom)) }
    }

    fun activeWorkspaceId(): String = prefs.getString(KEY_ACTIVE_ID, Workspace.PERSONAL_ID) ?: Workspace.PERSONAL_ID

    fun setActiveWorkspaceId(id: String) {
        prefs.edit { putString(KEY_ACTIVE_ID, id) }
    }

    fun addWorkspace(workspace: Workspace): List<Workspace> {
        val updated = (loadWorkspaces().filterNot { it.id == workspace.id } + workspace)
        saveWorkspaces(updated)
        return loadWorkspaces()
    }

    fun removeWorkspace(id: String): List<Workspace> {
        if (id == Workspace.PERSONAL_ID) return loadWorkspaces()
        val updated = loadWorkspaces().filterNot { it.id == id }
        saveWorkspaces(updated)
        if (activeWorkspaceId() == id) setActiveWorkspaceId(Workspace.PERSONAL_ID)
        return loadWorkspaces()
    }

    fun clear() {
        prefs.edit { clear() }
    }

    companion object {
        private const val PREFS_NAME = "eventtracker_workspaces"
        private const val KEY_WORKSPACES = "workspaces"
        private const val KEY_ACTIVE_ID = "active_workspace_id"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        private val listSerializer = ListSerializer(Workspace.serializer())

        private val urlPattern = Regex("""(?:/spreadsheets/d/|/d/|[?&]id=)([A-Za-z0-9_-]{10,})""")
        private val rawIdPattern = Regex("""^[A-Za-z0-9_-]{15,}$""")

        /** Extracts a Google Spreadsheet ID from either a full Google Sheets URL or a bare ID. */
        fun parseSpreadsheetIdFromInput(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            urlPattern.find(trimmed)?.let { return it.groupValues[1] }
            if (rawIdPattern.matches(trimmed)) return trimmed
            return null
        }
    }
}
