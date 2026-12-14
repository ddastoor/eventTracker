package io.github.ddastoor.eventtracker.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.newId
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.DeepLinkParser
import io.github.ddastoor.eventtracker.integrations.ShortcutsManager
import io.github.ddastoor.eventtracker.stats.DueState
import io.github.ddastoor.eventtracker.stats.DueStatus

@Composable
fun TypesScreen(
    snapshot: Snapshot,
    pendingIds: Set<String>,
    onEdit: (EventType) -> Unit,
    onTogglePreset: (EventType) -> Unit,
    onCreate: () -> Unit,
    dueByTypeId: Map<String, DueStatus> = emptyMap(),
) {
    val ctx = LocalContext.current
    if (snapshot.types.isEmpty()) {
        EmptyState("No event types", "Event types are the things you track, e.g. Haircut, Oil change, New fridge.") {
            Button(onClick = onCreate) { Text("Create an event type") }
        }
        return
    }
    val counts = remember(snapshot.events) { snapshot.events.groupingBy { it.typeId }.eachCount() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(snapshot.types.sortedBy { it.name.lowercase() }, key = { it.id }) { t ->
            ListItem(
                modifier = Modifier.clickable { onEdit(t) },
                leadingContent = { TypeAvatar(t, 40.dp) },
                headlineContent = { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    val n = counts[t.id] ?: 0
                    val countLabel = if (n == 1) "1 event" else "$n events"
                    val reminderSuffix = t.reminderDays?.takeIf { it > 0 }?.let { " · every ${it}d" } ?: ""
                    val unitSuffix = t.defaultUnit.trim().takeIf { it.isNotEmpty() }?.let { " · unit: $it" } ?: ""
                    val cooldownSuffix = t.cooldownMinutes?.takeIf { it > 0 }?.let { " · ${it}m guard" } ?: ""
                    val due = dueByTypeId[t.id]
                    val dueSuffix = when (due?.state) {
                        DueState.OVERDUE -> " · Overdue ${-due.daysUntilDue}d"
                        DueState.DUE_SOON -> if (due.daysUntilDue == 0) " · Due today" else " · Due in ${due.daysUntilDue}d"
                        else -> ""
                    }
                    Text(countLabel + reminderSuffix + unitSuffix + cooldownSuffix + dueSuffix, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (t.id in pendingIds) {
                            Icon(Icons.Filled.CloudUpload, "Not synced yet", Modifier.size(16.dp).padding(end = 4.dp))
                        }
                        IconButton(
                            onClick = {
                                val ok = ShortcutsManager.pinPresetShortcut(ctx, t)
                                Toast.makeText(
                                    ctx,
                                    if (ok) "Pinned ${t.name} shortcut" else "Pinned shortcuts not supported by launcher",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        ) {
                            Icon(Icons.Outlined.PushPin, "Pin shortcut")
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Switch(checked = t.isPreset, onCheckedChange = { onTogglePreset(t) })
                            Text("Preset", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                },
            )
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TypeEditor(
    initial: EventType,
    existing: List<EventType>,
    eventCount: Int,
    onDismiss: () -> Unit,
    onSave: (EventType) -> Unit,
    onDelete: (String) -> Unit,
    dueStatus: DueStatus? = null,
) {
    val ctx = LocalContext.current
    val isNew = initial.id.isEmpty()
    var name by remember { mutableStateOf(initial.name) }
    var emoji by remember { mutableStateOf(initial.emoji) }
    var color by remember { mutableStateOf(initial.color) }
    var preset by remember { mutableStateOf(initial.isPreset) }
    var reminderDaysText by remember { mutableStateOf(initial.reminderDays?.toString().orEmpty()) }
    var cooldownText by remember { mutableStateOf(initial.cooldownMinutes?.toString().orEmpty()) }
    var defaultUnit by remember { mutableStateOf(initial.defaultUnit) }
    var noteTemplate by remember { mutableStateOf(initial.noteTemplate) }
    var confirmDelete by remember { mutableStateOf(false) }

    val trimmed = name.trim()
    val duplicate = existing.any { it.id != initial.id && it.name.equals(trimmed, ignoreCase = true) }
    val trimmedReminder = reminderDaysText.trim()
    val parsedReminderDays = if (trimmedReminder.isEmpty()) null else trimmedReminder.toIntOrNull()
    val reminderError = trimmedReminder.isNotEmpty() && (parsedReminderDays == null || parsedReminderDays <= 0)
    val trimmedCooldown = cooldownText.trim()
    val parsedCooldown = if (trimmedCooldown.isEmpty()) null else trimmedCooldown.toIntOrNull()
    val cooldownError = trimmedCooldown.isNotEmpty() && (parsedCooldown == null || parsedCooldown <= 0)

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp).widthIn(max = 560.dp),
        title = { Text(if (isNew) "New event type" else "Edit event type") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    placeholder = { Text("e.g. Haircut") },
                    singleLine = true,
                    isError = duplicate,
                    supportingText = { if (duplicate) Text("A type with this name already exists") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = emoji,
                    onValueChange = { emoji = it.take(8) },
                    label = { Text("Emoji (optional)") },
                    placeholder = { Text("✂️") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Color", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EventType.DEFAULT_COLORS.forEach { c ->
                        val selected = c == color
                        Box(
                            Modifier
                                .size(36.dp)
                                .background(Color(c), CircleShape)
                                .border(if (selected) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                .clickable { color = c }
                                .semantics { contentDescription = "Color ${io.github.ddastoor.eventtracker.data.SheetSchema.colorToHex(c)}" },
                            contentAlignment = Alignment.Center,
                        ) { if (selected) Icon(Icons.Filled.Check, null, tint = contentColorOn(Color(c))) }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Preset button", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Show a one-tap button on the Quick add screen",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = preset, onCheckedChange = { preset = it })
                }
                OutlinedTextField(
                    value = reminderDaysText,
                    onValueChange = { input -> reminderDaysText = input.filter { it.isDigit() }.take(4) },
                    label = { Text("Reminder interval (days)") },
                    placeholder = { Text("Optional") },
                    singleLine = true,
                    isError = reminderError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = {
                        when {
                            reminderError -> Text("Enter a positive number of days")
                            dueStatus != null && !dueStatus.isCustomInterval -> Text("Auto typical gap: ~${dueStatus.intervalDays}d")
                            dueStatus != null -> Text("Current interval: every ${dueStatus.intervalDays}d")
                            else -> Text("Leave blank to auto-detect from history")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cooldownText,
                    onValueChange = { input -> cooldownText = input.filter { it.isDigit() }.take(4) },
                    label = { Text("Duplicate guard cooldown (min)") },
                    placeholder = { Text("Optional") },
                    singleLine = true,
                    isError = cooldownError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = {
                        if (cooldownError) {
                            Text("Enter a positive number of minutes")
                        } else {
                            Text("Warn if tapped again within N min")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = defaultUnit,
                    onValueChange = { defaultUnit = it.take(16) },
                    label = { Text("Default metric unit (optional)") },
                    placeholder = { Text("e.g. km, ₹, kg") },
                    singleLine = true,
                    supportingText = { Text("Used for auto-delta calculations") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = noteTemplate,
                    onValueChange = { noteTemplate = it },
                    label = { Text("Default note template") },
                    placeholder = { Text("e.g. Odometer:\nCost:\nShop:") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isNew) {
                    OutlinedButton(
                        onClick = {
                            val link = DeepLinkParser.buildDeepLink(initial.copy(name = trimmed.ifEmpty { initial.name }))
                            ctx.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Event Tracker deep link", link))
                            Toast.makeText(ctx, "NFC / deep link copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
                        Text("Copy NFC / Deep link", Modifier.padding(start = 6.dp))
                    }
                    TextButton(onClick = { confirmDelete = true }, contentPadding = PaddingValues(0.dp)) {
                        Text("Delete this type…", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = trimmed.isNotEmpty() && !duplicate && !reminderError && !cooldownError,
                onClick = {
                    onSave(
                        initial.copy(
                            id = initial.id.ifEmpty { newId() },
                            name = trimmed,
                            emoji = emoji.trim(),
                            color = color,
                            isPreset = preset,
                            createdAt = if (isNew) nowEpochSeconds() else initial.createdAt,
                            reminderDays = parsedReminderDays,
                            noteTemplate = noteTemplate.trimEnd(),
                            cooldownMinutes = parsedCooldown,
                            defaultUnit = defaultUnit.trim(),
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )

    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete “${initial.name}”?",
            text = if (eventCount == 0) "This type has no events." else
                "This also deletes its $eventCount event(s) from your Google Sheet, and moves their attached files to your Drive trash.",
            confirmLabel = "Delete",
            onConfirm = { onDelete(initial.id) },
            onDismiss = { confirmDelete = false },
        )
    }
}
