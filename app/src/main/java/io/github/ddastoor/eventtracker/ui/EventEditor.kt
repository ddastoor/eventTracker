package io.github.ddastoor.eventtracker.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Event as CalendarEventIcon
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import io.github.ddastoor.eventtracker.data.Attachment
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.newId
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.CalendarHelper
import io.github.ddastoor.eventtracker.integrations.TextDateParser
import io.github.ddastoor.eventtracker.stats.DueCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/** What the event editor starts from: a new event (id == null) or an existing one. */
data class EventDraft(
    val id: String?,
    val typeId: String?,
    val timestamp: Long,
    val note: String,
    val attachment: Attachment?,
    val shard: String = "",
    val expiresAt: Long? = null,
    val isStarred: Boolean = false,
    val numericValue: Double? = null,
    val valueUnit: String = "",
    val calendarEventId: Long? = null,
    val googleTaskId: String? = null,
) {
    companion object {
        fun new(typeId: String?) = EventDraft(null, typeId, nowEpochSeconds(), "", null)
        fun from(e: Event) = EventDraft(
            id = e.id,
            typeId = e.typeId,
            timestamp = e.timestamp,
            note = e.note,
            attachment = e.attachment,
            shard = e.shard,
            expiresAt = e.expiresAt,
            isStarred = e.isStarred,
            numericValue = e.numericValue,
            valueUnit = e.valueUnit,
            calendarEventId = e.calendarEventId,
            googleTaskId = e.googleTaskId,
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun earlierTodayEpochSeconds(nowSec: Long = nowEpochSeconds()): Long {
    val nowLocal = Fmt.local(nowSec)
    val nineThirty = nowLocal.toLocalDate().atTime(9, 30)
    return if (nowLocal.isBefore(nineThirty)) {
        nowSec - 3 * 3600L
    } else {
        Fmt.toEpoch(nowLocal.toLocalDate().atTime(9, 0))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EventEditor(
    vm: AppViewModel,
    initial: EventDraft,
    types: List<EventType>,
    onDismiss: () -> Unit,
    onSave: (Event) -> Unit,
    onDelete: (String) -> Unit,
    allEvents: List<Event> = emptyList(),
    onAddToCalendar: ((Event, EventType) -> Unit)? = null,
    calendarSyncEnabled: Boolean = false,
    tasksSyncEnabled: Boolean = false,
    onSaveWithExternalSync: ((Event, EventType?, Boolean, Boolean) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var typeId by remember(initial) { mutableStateOf(initial.typeId ?: types.singleOrNull()?.id) }
    var dateTime by remember(initial) { mutableStateOf(Fmt.local(initial.timestamp)) }
    val timestamp = Fmt.toEpoch(dateTime)
    val isFuture = CalendarHelper.isFutureEvent(timestamp)
    val hasExistingLink = initial.calendarEventId != null || initial.googleTaskId != null
    val showExternalSyncCard = isFuture || hasExistingLink
    var addToCalendar by remember(initial) { mutableStateOf(initial.calendarEventId != null && calendarSyncEnabled) }
    var addToTasks by remember(initial) { mutableStateOf(initial.googleTaskId != null) }
    var note by remember(initial) { mutableStateOf(initial.note) }
    var lastAutoTemplate by remember(initial) { mutableStateOf("") }
    var valueText by remember(initial) {
        mutableStateOf(
            initial.numericValue?.let { v ->
                if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
            }.orEmpty(),
        )
    }
    var valueUnit by remember(initial) { mutableStateOf(initial.valueUnit) }
    var lastAutoUnit by remember(initial) { mutableStateOf("") }
    var expiresAt by remember(initial) { mutableStateOf(initial.expiresAt) }
    var isStarred by remember(initial) { mutableStateOf(initial.isStarred) }
    var attachment by remember(initial) { mutableStateOf(initial.attachment) }
    var importing by remember(initial) { mutableStateOf(false) }
    var error by remember(initial) { mutableStateOf<String?>(null) }
    var pickDate by remember(initial) { mutableStateOf(false) }
    var pickTime by remember(initial) { mutableStateOf(false) }
    var pickExpiryDate by remember(initial) { mutableStateOf(false) }
    var confirmDelete by remember(initial) { mutableStateOf(false) }
    var photoTarget by remember(initial) { mutableStateOf<Pair<Attachment, File>?>(null) }

    val trimmedValue = valueText.trim().replace(",", "")
    val parsedNumericValue = if (trimmedValue.isEmpty()) null else trimmedValue.toDoubleOrNull()
    val valueError = trimmedValue.isNotEmpty() && parsedNumericValue == null

    val exifTs = remember(attachment) {
        val a = attachment
        if (a != null && a.isImage) vm.readAttachmentExifTimestamp(a) else null
    }
    val detectedNoteDate = remember(note) {
        if (note.isBlank()) null else TextDateParser.parse(note, nowEpochSeconds())
    }

    LaunchedEffect(initial, isFuture) {
        if (!isFuture) {
            if (initial.calendarEventId == null && addToCalendar) addToCalendar = false
            if (initial.googleTaskId == null && addToTasks) addToTasks = false
        }
    }

    val lastNote = remember(allEvents, typeId) {
        typeId?.let { DueCalculator.lastNoteForType(allEvents, it) }
    }

    // Auto-fill note template and default unit when creating a new event and switching types.
    LaunchedEffect(initial, typeId) {
        if (initial.id != null) return@LaunchedEffect
        val selectedType = types.firstOrNull { it.id == typeId } ?: return@LaunchedEffect
        val template = selectedType.noteTemplate
        if (note.isBlank() || note == lastAutoTemplate) {
            note = template
            lastAutoTemplate = template
        }
        val defaultUnit = selectedType.defaultUnit
        if (valueUnit.isBlank() || valueUnit == lastAutoUnit) {
            valueUnit = defaultUnit
            lastAutoUnit = defaultUnit
        }
    }

    /** Replace the current attachment, cleaning up a not-yet-saved file we created here. */
    fun setAttachment(a: Attachment?) {
        if (attachment != initial.attachment) vm.discardLocalAttachment(attachment)
        attachment = a
    }

    fun cancel() {
        if (attachment != initial.attachment) vm.discardLocalAttachment(attachment)
        onDismiss()
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            error = null
            scope.launch {
                runCatching { vm.importAttachment(uri) }
                    .onSuccess { setAttachment(it) }
                    .onFailure {
                        val msg = it.message ?: "Could not attach file"
                        error = msg
                        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                    }
                importing = false
            }
        }
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val target = photoTarget ?: return@rememberLauncherForActivityResult
        photoTarget = null
        if (ok && target.second.length() > 0) {
            importing = true
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { vm.optimizePhotoIfEnabled(target.first) }
                }
                setAttachment(target.first)
                importing = false
            }
        } else {
            vm.discardLocalAttachment(target.first)
        }
    }
    val dictateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                note = if (note.isBlank()) spoken else "${note.trimEnd()}\n$spoken"
            }
        }
    }
    val scanDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val pdfUri = GmsDocumentScanningResult.fromActivityResultIntent(res.data)?.pdf?.uri ?: return@rememberLauncherForActivityResult
        importing = true
        error = null
        scope.launch {
            runCatching { vm.importAttachment(pdfUri) }
                .onSuccess { setAttachment(it) }
                .onFailure { error = it.message ?: "Could not import scanned document." }
            importing = false
        }
    }

    Dialog(onDismissRequest = ::cancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = ::cancel) { Icon(Icons.Filled.Close, "Cancel") } },
                    title = { Text(if (initial.id == null) "New event" else "Edit event") },
                    actions = {
                        TextButton(
                            enabled = typeId != null && !importing && !valueError,
                            onClick = {
                                val savedEvent = Event(
                                    id = initial.id ?: newId(),
                                    timestamp = timestamp,
                                    typeId = typeId!!,
                                    note = note.trim(),
                                    attachment = attachment,
                                    shard = initial.shard,
                                    expiresAt = expiresAt,
                                    isStarred = isStarred,
                                    numericValue = parsedNumericValue,
                                    valueUnit = if (parsedNumericValue != null) valueUnit.trim() else "",
                                    calendarEventId = initial.calendarEventId,
                                    googleTaskId = initial.googleTaskId,
                                )
                                val selectedType = types.firstOrNull { it.id == savedEvent.typeId }
                                val shouldSyncCalendar = (isFuture || initial.calendarEventId != null) && addToCalendar
                                val shouldSyncTasks = (isFuture || initial.googleTaskId != null) && addToTasks
                                if (onSaveWithExternalSync != null) {
                                    onSaveWithExternalSync(savedEvent, selectedType, shouldSyncCalendar, shouldSyncTasks)
                                } else {
                                    onSave(savedEvent)
                                    if (shouldSyncCalendar && selectedType != null) {
                                        if (onAddToCalendar != null) {
                                            onAddToCalendar(savedEvent, selectedType)
                                        } else if (!CalendarHelper.openAddEvent(ctx, selectedType, savedEvent)) {
                                            Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                        ) { Text("Save") }
                    },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    error?.let { msg ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { error = null }) {
                                    Icon(Icons.Filled.Close, "Dismiss error", tint = MaterialTheme.colorScheme.onErrorContainer)
                                }
                            }
                        }
                    }

                    Text("Type", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        types.forEach { t ->
                            FilterChip(
                                selected = t.id == typeId,
                                onClick = { typeId = t.id },
                                label = { Text(t.name) },
                                leadingIcon = { TypeAvatar(t, 18.dp) },
                            )
                        }
                    }

                    Text("When", style = MaterialTheme.typography.labelLarge)
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AssistChip(
                            onClick = { dateTime = Fmt.local(nowEpochSeconds()) },
                            label = { Text("Now") },
                        )
                        AssistChip(
                            onClick = { dateTime = Fmt.local(nowEpochSeconds() - 3600L) },
                            label = { Text("1h ago") },
                        )
                        AssistChip(
                            onClick = { dateTime = Fmt.local(earlierTodayEpochSeconds()) },
                            label = { Text("Earlier today") },
                        )
                        AssistChip(
                            onClick = { dateTime = Fmt.local(nowEpochSeconds() - 86_400L) },
                            label = { Text("Yesterday") },
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = { pickDate = true }) {
                            Icon(Icons.Filled.CalendarMonth, null, Modifier.size(18.dp))
                            Text(Fmt.date(dateTime.toLocalDate()), Modifier.padding(start = 6.dp))
                        }
                        OutlinedButton(onClick = { pickTime = true }) {
                            Icon(Icons.Filled.Schedule, null, Modifier.size(18.dp))
                            Text(Fmt.time(timestamp), Modifier.padding(start = 6.dp))
                        }
                    }

                    val showExifChip = exifTs != null && abs(exifTs - timestamp) > 120L
                    val showNoteDateChip = detectedNoteDate != null && abs(detectedNoteDate.epochSeconds - timestamp) > 120L
                    if (showExifChip || showNoteDateChip) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (showExifChip) {
                                val photoTime = exifTs!!
                                AssistChip(
                                    onClick = { dateTime = Fmt.local(photoTime) },
                                    label = {
                                        Text(
                                            "Use photo time (${Fmt.dateTime(photoTime)})",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                            if (showNoteDateChip) {
                                val noteTime = detectedNoteDate!!.epochSeconds
                                AssistChip(
                                    onClick = { dateTime = Fmt.local(noteTime).withSecond(0) },
                                    label = {
                                        Text(
                                            "Set to ${Fmt.dateTime(noteTime)}",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    if (showExternalSyncCard) {
                        val calendarSubtitle = when {
                            initial.calendarEventId != null && calendarSyncEnabled ->
                                "2-way sync linked with Google Calendar"
                            calendarSyncEnabled ->
                                "Opens Google Calendar (Event or Task) · auto-links for 2-way sync"
                            else -> "Open Google Calendar after saving"
                        }
                        val tasksSubtitle = when {
                            tasksSyncEnabled || initial.googleTaskId != null ->
                                "Google API sets date only (no Tasks alert) · app alerts on time"
                            else -> "Enable Google Tasks sync in Settings"
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = 1.dp,
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .toggleable(
                                            value = addToCalendar,
                                            role = Role.Switch,
                                            onValueChange = { addToCalendar = it },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.CalendarEventIcon,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "Also add to Calendar",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                        Text(
                                            text = calendarSubtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = addToCalendar,
                                        onCheckedChange = null,
                                    )
                                }
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.14f),
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .toggleable(
                                            value = addToTasks,
                                            role = Role.Switch,
                                            onValueChange = { addToTasks = it },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.TaskAlt,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "Also add to Google Tasks",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                        Text(
                                            text = tasksSubtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = addToTasks,
                                        onCheckedChange = null,
                                    )
                                }
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Note", style = MaterialTheme.typography.labelLarge)
                        if (lastNote != null && note.trim() != lastNote.trim()) {
                            AssistChip(
                                onClick = { note = lastNote },
                                label = { Text("Copy last note") },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text("Note (optional)") },
                        minLines = 2,
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    error = null
                                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak event note")
                                    }
                                    try {
                                        dictateLauncher.launch(intent)
                                    } catch (_: ActivityNotFoundException) {
                                        error = "Voice dictation is not available on this device."
                                    }
                                },
                            ) {
                                Icon(Icons.Outlined.Mic, "Dictate note")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = valueText,
                            onValueChange = { input ->
                                valueText = input.filter { it.isDigit() || it == '.' || it == '-' || it == ',' }.take(16)
                            },
                            label = { Text("Value (optional)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            singleLine = true,
                            isError = valueError,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1.3f),
                        )
                        OutlinedTextField(
                            value = valueUnit,
                            onValueChange = { valueUnit = it.take(16) },
                            label = { Text("Unit", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            placeholder = { Text("km, ₹…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            singleLine = true,
                            modifier = Modifier.weight(0.7f),
                        )
                    }

                    Text("File (optional)", style = MaterialTheme.typography.labelLarge)
                    val a = attachment
                    when {
                        importing -> CircularProgressIndicator(Modifier.size(24.dp))
                        a != null -> Card(Modifier.fillMaxWidth()) {
                            Column {
                                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.AttachFile, null, Modifier.size(18.dp))
                                    Text(a.name, Modifier.weight(1f).padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    TextButton(onClick = { setAttachment(null) }) { Text("Remove") }
                                }
                                if (a.isImage || a.isPdf) {
                                    AttachmentViewer(a, vm.attachments, Modifier.fillMaxWidth().height(220.dp).padding(8.dp))
                                }
                            }
                        }
                        else -> FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(onClick = {
                                error = null
                                val activity = ctx.findActivity()
                                if (activity == null) {
                                    error = "Document scanner requires an active screen."
                                } else {
                                    val options = GmsDocumentScannerOptions.Builder()
                                        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                                        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
                                        .setGalleryImportAllowed(true)
                                        .build()
                                    GmsDocumentScanning.getClient(options)
                                        .getStartScanIntent(activity)
                                        .addOnSuccessListener { intentSender ->
                                            runCatching {
                                                scanDocumentLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                                            }.onFailure {
                                                error = it.message ?: "Could not start document scanner."
                                            }
                                        }
                                        .addOnFailureListener {
                                            error = it.message ?: "Document scanner is unavailable on this device."
                                        }
                                }
                            }) {
                                Icon(Icons.Outlined.DocumentScanner, null, Modifier.size(18.dp))
                                Text("Scan document", Modifier.padding(start = 6.dp))
                            }
                            OutlinedButton(onClick = { pickFile.launch(arrayOf("*/*")) }) {
                                Icon(Icons.Filled.AttachFile, null, Modifier.size(18.dp))
                                Text("Attach file", Modifier.padding(start = 6.dp))
                            }
                            OutlinedButton(onClick = {
                                val target = vm.newPhotoTarget()
                                photoTarget = target
                                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", target.second)
                                runCatching { takePhoto.launch(uri) }.onFailure {
                                    Toast.makeText(ctx, "No camera app available", Toast.LENGTH_SHORT).show()
                                }
                            }) {
                                Icon(Icons.Filled.PhotoCamera, null, Modifier.size(18.dp))
                                Text("Take photo", Modifier.padding(start = 6.dp))
                            }
                        }
                    }

                    Text("Expires on (optional)", style = MaterialTheme.typography.labelLarge)
                    expiresAt?.let { exp ->
                        Text(
                            text = Fmt.date(exp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AssistChip(
                            onClick = { expiresAt = Fmt.toEpoch(dateTime.toLocalDate().plusMonths(6).atTime(9, 0)) },
                            label = { Text("+6m") },
                        )
                        AssistChip(
                            onClick = { expiresAt = Fmt.toEpoch(dateTime.toLocalDate().plusYears(1).atTime(9, 0)) },
                            label = { Text("+1y") },
                        )
                        AssistChip(
                            onClick = { expiresAt = Fmt.toEpoch(dateTime.toLocalDate().plusYears(2).atTime(9, 0)) },
                            label = { Text("+2y") },
                        )
                        AssistChip(
                            onClick = { pickExpiryDate = true },
                            label = { Text("Pick date") },
                        )
                        if (expiresAt != null) {
                            AssistChip(
                                onClick = { expiresAt = null },
                                label = { Text("Clear") },
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = isStarred,
                                    role = Role.Switch,
                                    onValueChange = { isStarred = it },
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = if (isStarred) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                contentDescription = null,
                                tint = if (isStarred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Star & keep attachment offline",
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    text = "Pin this event and keep its file available offline",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = isStarred,
                                onCheckedChange = null,
                            )
                        }
                    }

                    if (initial.id != null) {
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = { confirmDelete = true }) {
                            Text("Delete this event", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    if (pickDate) {
        DatePickDialog(dateTime.toLocalDate(), onPicked = { d -> dateTime = dateTime.with(d).withSecond(0) }, onDismiss = { pickDate = false })
    }
    if (pickTime) {
        TimePickDialog(dateTime.hour, dateTime.minute, onPicked = { h, m -> dateTime = dateTime.withHour(h).withMinute(m).withSecond(0) }, onDismiss = { pickTime = false })
    }
    if (pickExpiryDate) {
        val initialExpiryDate = expiresAt?.let { Fmt.local(it).toLocalDate() } ?: dateTime.toLocalDate().plusYears(1)
        DatePickDialog(
            initial = initialExpiryDate,
            onPicked = { d -> expiresAt = Fmt.toEpoch(d.atTime(9, 0)) },
            onDismiss = { pickExpiryDate = false },
        )
    }
    if (confirmDelete && initial.id != null) {
        ConfirmDialog(
            title = "Delete event?",
            text = "This removes the event from your Google Sheet." +
                if (initial.attachment != null) " The attached file is moved to your Drive trash." else "",
            confirmLabel = "Delete",
            onConfirm = { onDelete(initial.id) },
            onDismiss = { confirmDelete = false },
        )
    }
}
