package dev.lewis.mobilebrowser

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import dev.lewis.mobilebrowser.ui.BrowserScreen

private const val HOME_URL = "https://news.google.com"

class MainActivity : ComponentActivity() {

    private val viewModel: BrowserViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface { BrowserScreen(viewModel) }
            }
        }

        // Only navigate on a fresh start; a config change or process restore
        // should keep whatever page the session is already showing.
        if (savedInstanceState == null) {
            viewModel.navigate(urlFromIntent(intent) ?: HOME_URL)
        }
    }

    /** launchMode is singleTask, so subsequent VIEW intents arrive here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        urlFromIntent(intent)?.let(viewModel::navigate)
    }

    /**
     * The activity is exported, so an explicit intent from any app arrives
     * here whatever the manifest filter says: only http and https are opened.
     */
    private fun urlFromIntent(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val scheme = intent.data?.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        return intent.dataString?.takeIf { it.isNotBlank() }
    }
}
