package io.github.ddastoor.eventtracker.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspaceStoreTest {
    private lateinit var store: WorkspaceStore

    @Before
    fun setUp() {
        store = WorkspaceStore(RuntimeEnvironment.getApplication())
        store.clear()
    }

    @Test
    fun `starts with built-in Personal workspace active`() {
        val workspaces = store.loadWorkspaces()
        assertEquals(listOf(Workspace.PERSONAL), workspaces)
        assertEquals(Workspace.PERSONAL_ID, store.activeWorkspaceId())
    }

    @Test
    fun `adds, switches, and removes custom workspaces while protecting Personal`() {
        val family = Workspace(id = "ws-family", name = "Family", spreadsheetId = "1AbCdEfGhIjKlMnOpQrStUv")
        val afterAdd = store.addWorkspace(family)
        assertEquals(listOf(Workspace.PERSONAL, family), afterAdd)
        assertEquals(listOf(Workspace.PERSONAL, family), store.loadWorkspaces())

        store.setActiveWorkspaceId(family.id)
        assertEquals(family.id, store.activeWorkspaceId())

        // Attempting to remove Personal is ignored
        val afterRemovePersonal = store.removeWorkspace(Workspace.PERSONAL_ID)
        assertEquals(listOf(Workspace.PERSONAL, family), afterRemovePersonal)
        assertEquals(family.id, store.activeWorkspaceId())

        // Removing the active custom workspace reverts active workspace to Personal
        val afterRemoveFamily = store.removeWorkspace(family.id)
        assertEquals(listOf(Workspace.PERSONAL), afterRemoveFamily)
        assertEquals(Workspace.PERSONAL_ID, store.activeWorkspaceId())
    }

    @Test
    fun `parseSpreadsheetIdFromInput extracts id from full Google Sheets URLs and raw IDs`() {
        val rawId = "1AbCdEfGhIjKlMnOpQrStUvWxYz"
        assertEquals(
            rawId,
            WorkspaceStore.parseSpreadsheetIdFromInput("https://docs.google.com/spreadsheets/d/$rawId/edit#gid=0"),
        )
        assertEquals(
            rawId,
            WorkspaceStore.parseSpreadsheetIdFromInput("https://docs.google.com/spreadsheets/d/$rawId/view?usp=sharing"),
        )
        assertEquals(
            rawId,
            WorkspaceStore.parseSpreadsheetIdFromInput("  $rawId  "),
        )
        assertNull(WorkspaceStore.parseSpreadsheetIdFromInput(""))
        assertNull(WorkspaceStore.parseSpreadsheetIdFromInput("   "))
        assertNull(WorkspaceStore.parseSpreadsheetIdFromInput("short"))
        assertNull(WorkspaceStore.parseSpreadsheetIdFromInput("https://example.com/not-a-sheet"))
    }
}
