package app.discoapphooks

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.discoapphooks.ui.DiscoAppRoot

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            DiscoAppRoot(vm) { dark, bar ->
                // Status/navigation bar colours follow the active palette
                // (on Android < 6 icons stay light: a scrim keeps them legible).
                val style = if (dark) SystemBarStyle.dark(bar) else SystemBarStyle.light(bar, Color.argb(0x80, 0, 0, 0))
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        vm.onForeground() // live update checks while the app is visible
    }

    override fun onStop() {
        vm.flushNow()
        vm.onBackground()
        super.onStop()
    }

    /** Discohook links (VIEW) and shared text (SEND) open the import dialog. */
    private fun handleIntent(intent: Intent?) {
        // Back from Discord's login page (OAuth2 redirect with the token)
        val data = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && data?.scheme == "discoapphooks" && data.host == "oauth") {
            vm.completeAccountLogin(data.toString(), { vm.toast(it) }) {}
            vm.openProfile = true
            return
        }
        val text = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }
        if (!text.isNullOrBlank()) vm.pendingImport = text
    }
}
