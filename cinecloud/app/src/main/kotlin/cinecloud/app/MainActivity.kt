package cinecloud.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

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
        val profiles = (application as App).profiles
        if (savedInstanceState == null) profiles.restart()
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    val all by profiles.state.collectAsStateWithLifecycle()
                    val now = all.current
                    val scope = rememberCoroutineScope()
                    if (!all.loaded) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    else if (now == null) ProfilesScreen(all.list, profiles::open, { name, color -> scope.launch { profiles.add(name, color) } }, profiles::edit) { profiles.remove(it) }
                    // Rien de l'écran d'un profil ne doit survivre au changement.
                    else key(now.id) {
                        val state by now.repo.state.collectAsStateWithLifecycle()
                        HideFromRecents(state)
                        CompositionLocalProvider(
                            LocalPreviews provides now.previews,
                            LocalReelPlayers provides { ExoReelPlayer(this, now.repo.url(it), it.size) },
                        ) {
                            Root(state, now.repo, all.list.firstOrNull { it.id == now.id }, profiles::leave) { PlayerActivity.start(this, it) }
                        }
                    }
                }
            }
        }
    }
}
