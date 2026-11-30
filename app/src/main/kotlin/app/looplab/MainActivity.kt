package app.looplab

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModelProvider
import app.looplab.ui.AppTheme
import app.looplab.ui.MainScreen

class MainActivity : ComponentActivity() {
    private lateinit var model: MainViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        // The app is dark in both themes, so the system bars always get light icons.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        model = ViewModelProvider(this)[MainViewModel::class.java]
        if (savedInstanceState == null) openShared(intent)
        setContent { AppTheme { MainScreen(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openShared(intent)
    }

    /**
     * Opens what another app sent through the share sheet: a file, a link, or both. Browsers
     * send a still copy of an animation together with the page address, and the address is
     * what gets the real thing.
     */
    private fun openShared(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { model.loadMany(it) }
            return
        }
        if (intent.action != Intent.ACTION_SEND) return
        val file = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val link = intent.getStringExtra(Intent.EXTRA_TEXT)?.let(::firstLink)
        when {
            file != null -> model.load(file, link)
            link != null -> model.loadLink(link)
        }
    }
}
