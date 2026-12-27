package cinecloud.app

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun PlayerScreen(ui: PlayerUi, actions: PlayerActions, video: View, marks: @Composable () -> Unit = {}) {
    var controls by remember { mutableStateOf(true) }
    var tracks by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var touched by remember { mutableIntStateOf(0) }
    // Respecte le réglage d'accessibilité « Temps pour agir ».
    val hideAfter = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(4000, containsControls = true) ?: 4000
    LaunchedEffect(controls, ui.playing, tracks, drag, touched) {
        if (controls && ui.playing && !tracks && drag == null) { delay(hideAfter); controls = false }
    }
    fun act(f: () -> Unit) { touched++; f() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ video }, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(
                onTap = { controls = !controls },
                onDoubleTap = { actions.seekTo(ui.time + if (it.x < size.width / 2) -10_000 else 10_000) },
            )
        })
        if (ui.buffering && ui.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center).size(72.dp))

        if (controls || ui.error != null) CompositionLocalProvider(LocalContentColor provides Color.White) {
            val shade = Color.Black.copy(alpha = 0.6f)
            Row(
                Modifier.fillMaxWidth().background(shade).displayCutoutPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(actions::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
                Text(ui.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                marks()
                IconButton({ act(actions::toggleFill) }) { Icon(Icons.Default.AspectRatio, "Remplir l'écran") }
                IconButton({ tracks = true }) { Icon(Icons.Default.Subtitles, "Langue et sous-titres") }
            }
            if (ui.error == null) Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                IconButton({ act { actions.seekTo(ui.time - 10_000) } }, Modifier.size(64.dp)) { Icon(Icons.Default.Replay10, "Reculer de 10 secondes", Modifier.size(44.dp)) }
                if (ui.buffering) Spacer(Modifier.size(64.dp)) else IconButton({ act(actions::toggle) }, Modifier.size(64.dp)) {
                    Icon(if (ui.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (ui.playing) "Pause" else "Lire", Modifier.size(60.dp))
                }
                IconButton({ act { actions.seekTo(ui.time + 10_000) } }, Modifier.size(64.dp)) { Icon(Icons.Default.Forward10, "Avancer de 10 secondes", Modifier.size(44.dp)) }
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(shade).displayCutoutPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val length = ui.length.coerceAtLeast(1)
                Text(clock(drag?.let { (it * length).toLong() } ?: ui.time))
                Slider(
                    drag ?: (ui.time.toFloat() / length).coerceIn(0f, 1f), { drag = it }, Modifier.weight(1f), enabled = ui.length > 0,
                    onValueChangeFinished = { drag?.let { actions.seekTo((it * length).toLong()) }; drag = null },
                )
                Text(clock(ui.length))
                if (ui.hasNext) IconButton({ act(actions::next) }) { Icon(Icons.Default.SkipNext, "Épisode suivant") }
            }
        }
        ui.error?.let {
            Column(Modifier.align(Alignment.Center).background(Color(0xE6202330), MaterialTheme.shapes.large).padding(24.dp).widthIn(max = 420.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(it, color = Color.White)
                Button(actions::retry) { Text("Réessayer") }
            }
        }
    }
    if (tracks) AlertDialog(
        onDismissRequest = { tracks = false },
        confirmButton = { TextButton({ tracks = false }) { Text("Fermer") } },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                TrackList("Audio", ui.audio, ui.audioId, actions::pickAudio, Modifier.weight(1f))
                TrackList("Sous-titres", ui.subtitles, ui.subtitleId, actions::pickSubtitle, Modifier.weight(1f))
            }
        },
    )
}

@Composable
private fun TrackList(title: String, items: List<Track>, current: Int, pick: (Track) -> Unit, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState())) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (items.isEmpty()) Text("Aucune piste", Modifier.padding(vertical = 12.dp))
        items.forEach { t ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(t.id == current, { pick(t) })
                Text(t.name)
            }
        }
    }
}
