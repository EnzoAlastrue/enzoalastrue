package cinecloud.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(
    darkColorScheme(
        primary = Color(0xFFFFB547), onPrimary = Color(0xFF2B1A00),
        secondaryContainer = Color(0xFF4A3713), onSecondaryContainer = Color(0xFFFFDDAE),
        background = Color(0xFF14161F), surface = Color(0xFF14161F), surfaceContainer = Color(0xFF1C1F2B),
        surfaceContainerHigh = Color(0xFF242837), surfaceVariant = Color(0xFF2A2E3E),
        onBackground = Color(0xFFECEDF3), onSurface = Color(0xFFECEDF3), onSurfaceVariant = Color(0xFFB4B8C9),
    ),
    content = content,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Appli toujours sombre : icônes système claires.
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        setContent {
            AppTheme {
                val state by repo.state.collectAsStateWithLifecycle()
                val app = application as App
                CompositionLocalProvider(
                    LocalPreviews provides app.previews,
                    LocalReelPlayers provides { ExoReelPlayer(this, repo.url(it), it.size) },
                ) {
                    Surface { Root(state, repo, onPlay = { PlayerActivity.start(this, it) }) }
                }
            }
        }
    }
}
