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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Event as CalendarEventIcon
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import io.github.ddastoor.eventtracker.stats.DueCalculator
import kotlinx.coroutines.launch
import java.io.File

/** What the event editor starts from: a new event (id == null) or an existing one. */
data class EventDraft(
    val id: String?,
    val typeId: String?,
    val timestamp: Long,
    val note: String,
    val attachment: Attachment?,
    val shard: String = "",
) {
    companion object {
        fun new(typeId: String?) = EventDraft(null, typeId, nowEpochSeconds(), "", null)
        fun from(e: Event) = EventDraft(e.id, e.typeId, e.timestamp, e.note, e.attachment, e.shard)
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
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var typeId by remember { mutableStateOf(initial.typeId ?: types.singleOrNull()?.id) }
    var dateTime by remember { mutableStateOf(Fmt.local(initial.timestamp)) }
    val timestamp = Fmt.toEpoch(dateTime)
    val isFuture = CalendarHelper.isFutureEvent(timestamp)
    var addToCalendar by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf(initial.note) }
    var lastAutoTemplate by remember { mutableStateOf("") }
    var attachment by remember { mutableStateOf(initial.attachment) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var photoTarget by remember { mutableStateOf<Pair<Attachment, File>?>(null) }

    LaunchedEffect(isFuture) {
        if (!isFuture && addToCalendar) addToCalendar = false
    }

    val lastNote = remember(allEvents, typeId) {
        typeId?.let { DueCalculator.lastNoteForType(allEvents, it) }
    }

    // Auto-fill note template when creating a new event and switching to a type with a template.
    LaunchedEffect(typeId) {
        if (initial.id != null) return@LaunchedEffect
        val selectedType = types.firstOrNull { it.id == typeId } ?: return@LaunchedEffect
        val template = selectedType.noteTemplate
        if (note.isBlank() || note == lastAutoTemplate) {
            note = template
            lastAutoTemplate = template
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
        if (ok && target.second.length() > 0) setAttachment(target.first) else vm.discardLocalAttachment(target.first)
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
                            enabled = typeId != null && !importing,
                            onClick = {
                                val savedEvent = Event(
                                    id = initial.id ?: newId(),
                                    timestamp = timestamp,
                                    typeId = typeId!!,
                                    note = note.trim(),
                                    attachment = attachment,
                                    shard = initial.shard,
                                )
                                val selectedType = types.firstOrNull { it.id == savedEvent.typeId }
                                val shouldAddToCalendar = isFuture && addToCalendar && selectedType != null
                                onSave(savedEvent)
                                if (shouldAddToCalendar) {
                                    if (onAddToCalendar != null) {
                                        onAddToCalendar(savedEvent, selectedType)
                                    } else if (!CalendarHelper.openAddEvent(ctx, selectedType, savedEvent)) {
                                        Toast.makeText(ctx, "No calendar app available", Toast.LENGTH_SHORT).show()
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

                    if (isFuture) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = 1.dp,
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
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
                                        text = "Open Google Calendar after saving",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = addToCalendar,
                                    onCheckedChange = null,
                                )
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
        DatePickDialog(dateTime.toLocalDate(), onPicked = { d -> dateTime = dateTime.with(d) }, onDismiss = { pickDate = false })
    }
    if (pickTime) {
        TimePickDialog(dateTime.hour, dateTime.minute, onPicked = { h, m -> dateTime = dateTime.withHour(h).withMinute(m).withSecond(0) }, onDismiss = { pickTime = false })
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
