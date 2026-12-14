package io.github.ddastoor.eventtracker.integrations

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ddastoor.eventtracker.EventTrackerApp
import io.github.ddastoor.eventtracker.MainActivity
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.reminders.ReminderNotifications
import io.github.ddastoor.eventtracker.ui.EventTrackerTheme
import io.github.ddastoor.eventtracker.ui.VersionBadge
import io.github.ddastoor.eventtracker.ui.composeColor
import io.github.ddastoor.eventtracker.ui.contentColorOn

/** Translucent bottom-sheet activity for one-tap event logging from Quick Settings or widgets. */
class QuickLogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as EventTrackerApp).container

        setContent {
            EventTrackerTheme {
                val snapshot by container.repository.snapshot.collectAsState()
                val presets = remember(snapshot.types) {
                    snapshot.types.filter { it.isPreset }.ifEmpty { snapshot.types }
                }

                QuickLogSheet(
                    presets = presets,
                    onLog = { type ->
                        val event = container.quickLogType(type.id)
                        if (event != null) {
                            ReminderNotifications.showQuickLogConfirmation(
                                this@QuickLogActivity,
                                type,
                                event,
                            )
                            Toast.makeText(
                                this@QuickLogActivity,
                                "Logged ${type.name}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        finish()
                    },
                    onOpenApp = {
                        startActivity(
                            Intent(this@QuickLogActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            },
                        )
                        finish()
                    },
                    onDismiss = { finish() },
                    checkDuplicateCooldownSeconds = { container.checkDuplicateCooldownSeconds(it) },
                )
            }
        }
    }
}

@Composable
internal fun QuickLogSheet(
    presets: List<EventType>,
    onLog: (EventType) -> Unit,
    onOpenApp: () -> Unit,
    onDismiss: () -> Unit,
    checkDuplicateCooldownSeconds: (String) -> Long? = { null },
) {
    var pendingDuplicate by remember { mutableStateOf<Pair<EventType, Long>?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            tonalElevation = 6.dp,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Quick log",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        VersionBadge()
                    }
                    IconButton(onClick = onOpenApp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "Open app",
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (presets.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "Sign in and add event presets in Event Tracker.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = onOpenApp) {
                            Text("Open Event Tracker")
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 136.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                    ) {
                        items(presets, key = { it.id }) { type ->
                            QuickLogPresetTile(
                                type = type,
                                onClick = {
                                    val elapsedSec = checkDuplicateCooldownSeconds(type.id)
                                    if (elapsedSec != null) {
                                        pendingDuplicate = type to elapsedSec
                                    } else {
                                        onLog(type)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDuplicate?.let { (type, elapsedSec) ->
        AlertDialog(
            onDismissRequest = { pendingDuplicate = null },
            title = { Text("Logged recently") },
            text = {
                Text("${type.name} was logged ${formatElapsed(elapsedSec)} ago. Log it again?")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDuplicate = null
                        onLog(type)
                    },
                ) {
                    Text("Log again")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDuplicate = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

private fun formatElapsed(seconds: Long): String {
    val clamped = seconds.coerceAtLeast(0L)
    return when {
        clamped < 60L -> "${clamped}s"
        clamped < 3600L -> "${clamped / 60L}m"
        else -> {
            val hours = clamped / 3600L
            val mins = (clamped % 3600L) / 60L
            if (mins == 0L) "${hours}h" else "${hours}h ${mins}m"
        }
    }
}

@Composable
private fun QuickLogPresetTile(
    type: EventType,
    onClick: () -> Unit,
) {
    val bg = type.composeColor
    val fg = contentColorOn(bg)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = bg,
        contentColor = fg,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (type.emoji.isNotBlank()) {
                Text(
                    text = type.emoji,
                    fontSize = 20.sp,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = type.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
