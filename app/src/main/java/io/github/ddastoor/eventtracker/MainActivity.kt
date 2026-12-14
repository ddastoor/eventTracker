package io.github.ddastoor.eventtracker

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.ddastoor.eventtracker.ui.AppRoot
import io.github.ddastoor.eventtracker.ui.EventTrackerTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val incomingIntents = MutableStateFlow<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            incomingIntents.value = intent
        }
        enableEdgeToEdge()
        setContent {
            EventTrackerTheme {
                AppRoot(
                    incomingIntents = incomingIntents,
                    onIntentConsumed = { incomingIntents.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingIntents.value = intent
    }

    override fun onStart() {
        super.onStart()
        // Pull changes made elsewhere (Google Sheets, Calendar, Tasks) whenever the app is opened.
        val container = (application as EventTrackerApp).container
        container.repository.requestSync()
        container.requestExternalSchedulePull()
    }
}
