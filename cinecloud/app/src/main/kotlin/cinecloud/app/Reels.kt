package cinecloud.app

import android.content.Context
import android.net.ConnectivityManager
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import cinecloud.core.MegaFile
import kotlinx.coroutines.delay

/** Ordre du défilement : au hasard, mais stable tant que l'appli est ouverte. Les nouveaux reels vont à la fin. */
class ReelOrder {
    private var files = emptyList<MegaFile>()
    var current: String? = null

    fun update(now: List<MegaFile>): List<MegaFile> {
        val left = now.associateByTo(LinkedHashMap()) { it.handle }
        val kept = files.mapNotNull { left.remove(it.handle) }
        files = kept + left.values.shuffled()
        return files
    }
}

/** Une vidéo du défilement. Créée d'avance pour la suivante, qui attend en pause sur sa première image. */
interface ReelPlayer {
    val view: View
    val ui: ReelUi
    val fraction: Float
    fun play()
    fun pause()
    fun release()
}

class ReelUi {
    /** La première image est affichée. */
    var ready by mutableStateOf(false)
    /** Largeur / hauteur, 0 = pas encore connue. */
    var ratio by mutableFloatStateOf(0f)
    /** Arrêtée d'elle-même : assez de tours, casque débranché ou autre appli qui prend le son. */
    var stopped by mutableStateOf(false)
    var failed by mutableStateOf(false)
    /** L'échec vient de la connexion ou du quota, pas de la vidéo. */
    var offline by mutableStateOf(false)
}

val LocalReelPlayers = staticCompositionLocalOf<((MegaFile) -> ReelPlayer)?> { null }

@OptIn(UnstableApi::class)
class ExoReelPlayer(context: Context, url: String, size: Long) : ReelPlayer, Player.Listener {
    override val view = TextureView(context) // suit le doigt pendant le glissement
    override val ui = ReelUi()
    private var laps = 0
    /** Assez petite pour rester entière en mémoire : les tours suivants ne retéléchargent rien. */
    private val fits = size <= 48 * MB
    private val exo = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setLoadControl(
            DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 60_000, 500, 1000)
                .setTargetBufferBytes((if (fits) 64 else 32) * MB).setPrioritizeTimeOverSizeThresholds(false)
                .setBackBuffer(if (fits) 90_000 else 0, true).build()
        ).build().apply {
            addListener(this@ExoReelPlayer)
            setVideoTextureView(this@ExoReelPlayer.view)
            setMediaItem(MediaItem.fromUri(url))
            prepare()
        }

    override val fraction get() = if (exo.duration > 0) (exo.currentPosition.toFloat() / exo.duration).coerceIn(0f, 1f) else 0f

    override fun play() {
        if (ui.stopped) { ui.stopped = false; laps = 0 }
        if (ui.failed) { ui.failed = false; exo.prepare() }
        exo.play()
    }

    override fun pause() = exo.pause()

    override fun release() = exo.release()

    override fun onRenderedFirstFrame() { ui.ready = true }

    override fun onVideoSizeChanged(size: VideoSize) {
        if (size.height > 0) ui.ratio = size.width * size.pixelWidthHeightRatio / size.height
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (state != Player.STATE_ENDED) return
        // Pas REPEAT_MODE_ONE : il recharge la vidéo chez MEGA à chaque tour. Et on ne tourne pas toute la nuit.
        exo.seekTo(0)
        if (++laps >= 10) { exo.pause(); ui.stopped = true }
    }

    override fun onPlayWhenReadyChanged(play: Boolean, reason: Int) {
        if (!play && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) ui.stopped = true
    }

    override fun onPlayerError(error: PlaybackException) {
        ui.offline = error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        ui.failed = true
    }

    private companion object { const val MB = 1024 * 1024 }
}

/** Défilement vertical plein écran. [files] ne doit pas être vide. */
@Composable
fun ReelsFeed(state: State, files: List<MegaFile>, order: ReelOrder, modifier: Modifier = Modifier, onPlay: (MegaFile) -> Unit, openGrid: () -> Unit) {
    val context = LocalContext.current
    val life by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val count by rememberUpdatedState(files.size)
    // Pas rememberPagerState : il restaurerait l'ancienne page après un choix dans la grille.
    val pager = remember { PagerState(files.indexOfFirst { it.handle == order.current }.coerceAtLeast(0)) { count } }
    var paused by remember { mutableStateOf(false) }
    LaunchedEffect(pager.currentPage, files) { order.current = files.getOrNull(pager.currentPage)?.handle }
    LaunchedEffect(pager.currentPage) { paused = false }
    val resumed = life.isAtLeast(Lifecycle.State.RESUMED)
    // En données mobiles, on ne charge pas d'avance.
    val ahead = remember(pager.currentPage) { if (context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) 0 else 1 }

    Box(modifier.background(Color.Black)) {
        VerticalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { files[it].handle }) { page ->
            ReelPage(
                state, files[page], load = life.isAtLeast(Lifecycle.State.STARTED) && page - pager.currentPage in 0..ahead,
                active = resumed && page == pager.currentPage, paused = paused, onPlay = onPlay,
            ) { paused = it }
        }
        IconButton(openGrid, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp)) {
            Icon(Icons.Default.GridView, "Voir tous les reels", tint = Color.White)
        }
    }
}

@Composable
private fun ReelPage(state: State, file: MegaFile, load: Boolean, active: Boolean, paused: Boolean, onPlay: (MegaFile) -> Unit, setPaused: (Boolean) -> Unit) {
    val make = LocalReelPlayers.current
    val marks = LocalMarks.current
    val mark = remember(file, state.library) { state.mark(file) }
    var player by remember { mutableStateOf<ReelPlayer?>(null) }
    DisposableEffect(file.handle, load) {
        val p = if (load) make?.invoke(file) else null
        player = p
        onDispose { player = null; p?.release() }
    }
    val ui = player?.ui
    val on = active && !paused
    var fraction by remember(player) { mutableFloatStateOf(0f) }
    LaunchedEffect(player, on) { player?.run { if (on) play() else pause() } }
    val stopped = ui?.stopped == true || ui?.failed == true
    if (on && !stopped) {
        LaunchedEffect(player) { while (true) { fraction = player?.fraction ?: 0f; delay(100) } }
        val view = LocalView.current
        DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    }
    val tap = { if (stopped) { player?.play(); setPaused(false) } else setPaused(!paused) }
    val currentTap by rememberUpdatedState(tap)
    val like by rememberUpdatedState { if (marks != null && !mark.isIn(marks.likes)) marks.like(mark) }

    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { like() }, onTap = { currentTap() }) }
            .semantics { onClick(if (paused || stopped) "Lire" else "Mettre en pause") { currentTap(); true } },
    ) {
        player?.let { p -> key(p) { AndroidView({ p.view }, Modifier.align(Alignment.Center).then(if (p.ui.ratio > 0) Modifier.aspectRatio(p.ui.ratio) else Modifier.fillMaxSize())) } }
        if (ui?.ready != true) VideoPreview(file, Modifier.fillMaxSize(), ContentScale.Fit, Color.Black, moving = false)
        if (active && ui != null && !ui.ready && !ui.failed && !paused) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        if (ui?.failed == true) Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.7f), MaterialTheme.shapes.large).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (ui.offline) "La vidéo ne charge pas. Vérifie ta connexion." else "Cette vidéo ne se lit pas ici.", color = Color.White, textAlign = TextAlign.Center)
            if (ui.offline) TextButton({ currentTap() }) { Text("Réessayer") }
            else TextButton({ onPlay(file) }) { Text("Ouvrir dans le lecteur") }
        }
        else if (active && (paused || stopped)) Icon(Icons.Default.PlayArrow, null, Modifier.align(Alignment.Center).size(88.dp), tint = Color.White.copy(alpha = 0.7f))

        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                    .padding(start = 16.dp, end = 8.dp, bottom = 16.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(Modifier.weight(1f).padding(end = 16.dp, top = 32.dp)) {
                    val folder = file.folder.substringAfterLast('/')
                    if (folder.isNotEmpty()) Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LikeButton(mark, Modifier.size(56.dp), icon = 36.dp)
                    SaveButton(mark, Modifier.size(56.dp), icon = 36.dp)
                }
            }
            if (ui != null) LinearProgressIndicator({ fraction }, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp), Color.White, Color.White.copy(alpha = 0.25f), drawStopIndicator = {})
        }
    }
}
