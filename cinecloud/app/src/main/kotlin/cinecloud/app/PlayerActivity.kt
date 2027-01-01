package cinecloud.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import cinecloud.core.MegaFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout

data class Track(val id: Int, val name: String)

/** Ce que l'écran du lecteur affiche. */
class PlayerUi {
    var file by mutableStateOf<MegaFile?>(null)
    var title by mutableStateOf("")
    var time by mutableLongStateOf(0L)
    var length by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var hasNext by mutableStateOf(false)
    var audio by mutableStateOf(listOf<Track>())
    var subtitles by mutableStateOf(listOf<Track>())
    var audioId by mutableIntStateOf(-1)
    var subtitleId by mutableIntStateOf(-1)
    var fill by mutableStateOf(false)
}

interface PlayerActions {
    fun toggle()
    fun seekTo(ms: Long)
    fun next()
    fun retry()
    fun pickAudio(t: Track)
    fun pickSubtitle(t: Track)
    fun toggleFill()
    fun close()
}

class PlayerActivity : ComponentActivity(), PlayerActions {
    private lateinit var repo: Repo
    private lateinit var vlc: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var video: VLCVideoLayout
    private lateinit var audioManager: AudioManager
    private lateinit var focus: AudioFocusRequest
    private val ui = PlayerUi()
    private var file: MegaFile? = null
    private var ready = false
    private var resumeOnFocus = false

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (player.isPlaying) player.pause() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Appli relancée par Android : on repasse par « Qui regarde ? ».
        repo = (application as App).profiles.state.value.current?.repo ?: return finish()
        // Appli toujours sombre : icônes système claires.
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        audioManager = getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_GAIN) { if (resumeOnFocus) player.play(); resumeOnFocus = false }
                else if (change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK && player.isPlaying) {
                    resumeOnFocus = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    player.pause()
                }
            }.build()
        ContextCompat.registerReceiver(this, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)

        vlc = LibVLC(this, arrayListOf("--network-caching=4000", "--audio-time-stretch").apply { if (BuildConfig.DEBUG) add("-vv") })
        player = MediaPlayer(vlc)
        player.setEventListener(::onEvent)
        video = VLCVideoLayout(this)
        setContent {
            AppTheme {
                val state by repo.state.collectAsStateWithLifecycle()
                HideFromRecents(state)
                MarksHost(state, repo) {
                    PlayerScreen(ui, this, video) {
                        val mark = remember(ui.file, state.library) { ui.file?.let(state::mark) }
                        if (mark != null) { LikeButton(mark, icon = 24.dp); SaveButton(mark, icon = 24.dp) }
                    }
                }
            }
        }

        lifecycleScope.launch {
            val state = repo.state.first { it.loaded }
            val handle = savedInstanceState?.getString("handle") ?: intent.getStringExtra("handle")
            val f = handle?.let(state.library::find)
            if (f == null) finish() else open(f)
        }
        lifecycleScope.launch { repo.streamErrors.collect { ui.error = it; ui.buffering = false } }
        // Verrouillé entre-temps : cette vidéo n'a plus le droit d'être à l'écran.
        lifecycleScope.launch { repo.state.collect { s -> if (s.locked && file?.let { s.library.find(it.handle) == null } == true) finish() } }
        lifecycleScope.launch { while (isActive) { delay(5000); if (player.isPlaying) save() } }
    }

    private fun open(f: MegaFile) {
        val state = repo.state.value
        file = f
        ready = false
        ui.file = f
        ui.title = state.label(f)
        ui.error = null; ui.buffering = true; ui.time = 0; ui.length = 0
        ui.audio = emptyList(); ui.subtitles = emptyList()
        ui.hasNext = following(f) != null
        val media = Media(vlc, Uri.parse(repo.url(f)))
        media.setHWDecoderEnabled(true, false)
        state.data.progress[f.handle]?.takeIf { it.started }?.let {
            media.addOption(":start-time=${(it.position / 1000 - 5).coerceAtLeast(0)}")
        }
        player.media = media
        media.release()
        audioManager.requestAudioFocus(focus)
        player.play()
    }

    private fun following(f: MegaFile): MegaFile? = repo.state.value.library.run {
        episodeOf(f.handle)?.let { (s, e) -> next(s, e) }?.files?.first()
    }

    private fun onEvent(e: MediaPlayer.Event) {
        when (e.type) {
            MediaPlayer.Event.Playing -> {
                ui.playing = true; ui.error = null
                if (!ready) firstPlay()
            }
            MediaPlayer.Event.Paused -> { ui.playing = false; save() }
            MediaPlayer.Event.Stopped -> ui.playing = false
            MediaPlayer.Event.Buffering -> ui.buffering = e.buffering < 100f
            MediaPlayer.Event.TimeChanged -> { ui.time = e.timeChanged; ui.buffering = false }
            MediaPlayer.Event.LengthChanged -> ui.length = e.lengthChanged
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> refreshTracks()
            MediaPlayer.Event.EndReached -> ended()
            MediaPlayer.Event.EncounteredError -> {
                ui.playing = false; ui.buffering = false
                if (ui.error == null) ui.error = "Lecture impossible. Ce fichier est peut-être abîmé."
            }
        }
    }

    private fun firstPlay() {
        ready = true
        val f = file ?: return
        repo.state.value.library.subtitles(f).forEach { player.addSlave(IMedia.Slave.Type.Subtitle, Uri.parse(repo.url(it)), false) }
        refreshTracks()
        // Reprend la langue choisie la dernière fois, si ce fichier la propose.
        val d = repo.state.value.data
        ui.audio.firstOrNull { it.name == d.audioTrack }?.let { player.audioTrack = it.id }
        ui.subtitles.firstOrNull { it.name == d.subtitleTrack }?.let { player.spuTrack = it.id }
        refreshTracks()
    }

    private fun refreshTracks() {
        fun map(t: Array<MediaPlayer.TrackDescription>?) =
            t.orEmpty().map { Track(it.id, if (it.id == -1) "Aucun" else it.name) }
        ui.audio = map(player.audioTracks).filter { it.id != -1 }
        ui.subtitles = map(player.spuTracks)
        ui.audioId = player.audioTrack
        ui.subtitleId = player.spuTrack
    }

    private fun ended() {
        val f = file ?: return
        // Une coupure (quota, réseau) ressemble à une fin de film : on ne marque « vu » que près de la fin.
        if (ui.error != null || ui.length <= 0 || ui.time < ui.length * 0.93) {
            save()
            ui.playing = false; ui.buffering = false
            if (ui.error == null) ui.error = "La lecture s'est interrompue."
            return
        }
        repo.setProgress(f.handle, ui.length, ui.length)
        val n = following(f)
        if (n != null) open(n) else finish()
    }

    private fun save() {
        val f = file ?: return
        if (ready && ui.time > 0) repo.setProgress(f.handle, ui.time, ui.length)
    }

    override fun toggle() {
        if (player.isPlaying) player.pause()
        else { audioManager.requestAudioFocus(focus); player.play() }
    }
    override fun seekTo(ms: Long) {
        if (ui.length <= 0) return
        ui.time = ms.coerceIn(0, (ui.length - 1000).coerceAtLeast(0))
        player.time = ui.time
    }
    override fun next() { val n = file?.let(::following) ?: return; save(); open(n) }
    override fun retry() { save(); file?.let(::open) }
    override fun pickAudio(t: Track) { player.audioTrack = t.id; refreshTracks(); remember() }
    override fun pickSubtitle(t: Track) { player.spuTrack = t.id; refreshTracks(); remember() }
    private fun remember() = repo.setTracks(
        ui.audio.firstOrNull { it.id == ui.audioId }?.name, ui.subtitles.firstOrNull { it.id == ui.subtitleId }?.name,
    )
    override fun toggleFill() {
        ui.fill = !ui.fill
        player.videoScale = if (ui.fill) MediaPlayer.ScaleType.SURFACE_FIT_SCREEN else MediaPlayer.ScaleType.SURFACE_BEST_FIT
    }
    override fun close() = finish()

    override fun onStart() {
        super.onStart()
        player.attachViews(video, null, true, false)
    }

    override fun onResume() {
        super.onResume()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onStop() {
        super.onStop()
        save()
        resumeOnFocus = false
        if (player.isPlaying) player.pause()
        player.detachViews()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("handle", file?.handle)
    }

    override fun onDestroy() {
        if (!::video.isInitialized) return super.onDestroy()
        unregisterReceiver(unplugged)
        audioManager.abandonAudioFocusRequest(focus)
        player.setEventListener(null)
        player.stop()
        player.release()
        vlc.release()
        super.onDestroy()
    }

    companion object {
        fun start(c: Context, f: MegaFile) =
            c.startActivity(Intent(c, PlayerActivity::class.java).putExtra("handle", f.handle))
    }
}
