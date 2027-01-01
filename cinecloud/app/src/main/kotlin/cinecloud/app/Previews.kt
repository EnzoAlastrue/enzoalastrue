package cinecloud.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cinecloud.core.BlockReader
import cinecloud.core.MegaFile
import cinecloud.core.Nsfw
import cinecloud.core.StreamServer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

val LocalPreviews = staticCompositionLocalOf<Previews?> { null }

sealed interface Preview {
    data class Frames(val images: List<ImageBitmap>) : Preview
    data class Missing(val reason: String, val retry: Boolean = false, val network: Boolean = false, val quota: Boolean = false) : Preview
}

data class Preparing(val done: Int, val total: Int, val firstTime: Boolean)

/** Quelques images tirées de chaque vidéo, préparées une fois et gardées chiffrées sur l'appareil. */
class Previews(
    private val context: Context,
    private val vault: Vault,
    private val oldVault: Vault?, // aperçus de la version 1.1
    private val read: (MegaFile, Long, Int) -> ByteArray,
    private val knowsDuration: (MegaFile) -> Boolean,
    private val foundDuration: (MegaFile, Int) -> Unit,
) {
    private val memory = object : LruCache<String, Preview>((Runtime.getRuntime().maxMemory() / 4096).toInt()) {
        override fun sizeOf(key: String, value: Preview) =
            1 + ((value as? Preview.Frames)?.images?.sumOf { it.width * it.height * 2 / 1024 } ?: 0)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = HashMap<String, Deferred<Preview>>()
    private val visible = Semaphore(1)
    @Volatile private var account = 0
    private val _preparing = MutableStateFlow<Preparing?>(null)
    val preparing = _preparing.asStateFlow()

    /** Pour une vidéo à l'écran : passe devant la préparation générale. */
    suspend fun load(file: MegaFile): Preview = memory[file.handle] ?: withContext(Dispatchers.IO) {
        stored(file) ?: if (metered()) Preview.Missing("Aperçu en Wi-Fi seulement", retry = true)
        else visible.withPermit { stored(file) ?: extractOnce(file) }
    }

    /** Aperçu déjà prêt, sans rien demander à MEGA. */
    suspend fun ready(file: MegaFile): Preview? = memory[file.handle] ?: withContext(Dispatchers.IO) { stored(file) }

    /** Prépare tout ce qui manque, [WORKERS] vidéos à la fois. S'arrête à la fin de la vidéo en cours si on l'annule. */
    suspend fun prepare(files: List<MegaFile>) = withContext(Dispatchers.IO) {
        val todo = files.filter { (!vault.has(it.handle) && !migrate(it)) || needsDuration(it) }
        if (todo.isEmpty()) return@withContext
        while (metered()) delay(10_000)
        val first = !vault.has(READY)
        val next = AtomicInteger()
        val done = AtomicInteger()
        val stop = AtomicBoolean()
        _preparing.value = Preparing(0, todo.size, first)
        try {
            coroutineScope {
                repeat(WORKERS) {
                    launch {
                        while (isActive && !stop.get() && !metered()) {
                            val file = todo.getOrNull(next.getAndIncrement()) ?: break
                            // Petite coupure : on attend et on réessaie. Au-delà, ou si le quota est atteint, on s'arrête.
                            for (wait in listOf(10_000L, 30_000L, 60_000L, 0L)) {
                                val result = when {
                                    !vault.has(file.handle) -> extractOnce(file)
                                    needsDuration(file) -> open(file) { _, _, _ -> null }
                                    else -> null
                                }
                                if ((result as? Preview.Missing)?.network != true) break
                                if (wait == 0L || result.quota) { stop.set(true); break }
                                delay(wait)
                            }
                            if (stop.get()) break
                            _preparing.value = Preparing(done.incrementAndGet(), todo.size, first)
                        }
                    }
                }
            }
            if (!stop.get()) runCatching { vault.writeBytes(READY, ByteArray(0)) }
        } finally {
            _preparing.value = null
        }
    }

    /**
     * Fait regarder par l'IA les aperçus déjà prêts, sans rien télécharger, et attend les suivants. [found] reçoit le
     * nombre d'images NSFW ([Nsfw.MANY] au plus), ou -1 si la vidéo n'a pas d'image. Faux si l'IA ne démarre pas ici.
     */
    suspend fun inspect(files: List<MegaFile>, found: (MegaFile, Int) -> Unit): Boolean = withContext(Dispatchers.Default) {
        if (files.isEmpty()) return@withContext true
        val eye = try { Eye(context) } catch (e: Exception) { return@withContext false } catch (e: LinkageError) { return@withContext false }
        eye.use {
            var left = files
            while (true) {
                left = left.filter { f ->
                    ensureActive()
                    if (!vault.has(f.handle)) return@filter true
                    val images = vault.readBytes(f.handle)?.let { runCatching { unpack(it) }.getOrNull() }.orEmpty()
                    found(f, if (images.isEmpty()) -1 else images.asSequence().filter(eye::nsfw).take(Nsfw.MANY).count())
                    false
                }
                if (left.isEmpty()) break
                delay(10_000)
            }
        }
        true
    }

    fun clear() { account++; memory.evictAll(); vault.clear(); oldVault?.clear() }

    /** Libère la mémoire quand un autre profil prend la place. */
    fun rest() = memory.evictAll()

    private fun metered() = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Aperçu fait avant la 1.4, dont on ignore la durée. Un gros fichier n'est pas un reel : inutile de l'ouvrir. */
    private fun needsDuration(file: MegaFile) = file.size < 400_000_000 && !knowsDuration(file)

    private fun migrate(file: MegaFile): Boolean {
        val old = oldVault?.readBytes(file.handle) ?: return false
        return runCatching { vault.writeBytes(file.handle, old); oldVault?.delete(file.handle) }.isSuccess
    }

    private fun stored(file: MegaFile): Preview? {
        if (!vault.has(file.handle)) migrate(file)
        return vault.readBytes(file.handle)?.let { show(file, unpack(it)) }
    }

    private fun show(file: MegaFile, jpegs: List<ByteArray>): Preview {
        val light = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val images = jpegs.mapNotNull { BitmapFactory.decodeByteArray(it, 0, it.size, light)?.asImageBitmap() }
        return (if (images.isEmpty()) Preview.Missing("Aperçu impossible") else Preview.Frames(images)).also { memory.put(file.handle, it) }
    }

    /** Une seule extraction par vidéo ; une fois commencée elle va au bout, pour ne pas perdre les données chargées. */
    private suspend fun extractOnce(file: MegaFile): Preview {
        val job = synchronized(running) {
            running.getOrPut(file.handle) {
                scope.async { try { extract(file) } finally { synchronized(running) { running.remove(file.handle) } } }
            }
        }
        return job.await()
    }

    private fun extract(file: MegaFile): Preview {
        val owner = account
        val jpegs = mutableListOf<ByteArray>()
        val failure = open(file) { retriever, ms, blocks ->
            for (percent in POINTS) {
                val frame = frame(retriever, ms * 1000 * percent / 100)
                if (blocks.error != null) break
                if (frame != null) jpegs += ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
                if (blocks.spent > BUDGET) break
            }
        }
        // Panne de réseau ou quota : on ne retient pas l'échec, on réessaiera.
        if (failure != null && jpegs.isEmpty()) return failure
        if (owner == account) runCatching { vault.writeBytes(file.handle, pack(jpegs)) }
        return show(file, jpegs)
    }

    /** Ouvre la vidéo, note sa durée puis lance [use]. Rend la panne de réseau éventuelle. */
    private fun open(file: MegaFile, use: (MediaMetadataRetriever, Long, BlockReader) -> Unit?): Preview.Missing? {
        val owner = account
        var seconds = 0
        val blocks = BlockReader(file.size, BUDGET * 2) { start, length -> read(file, start, length) }
        val source = object : MediaDataSource() {
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int) = blocks.readAt(position, buffer, offset, size)
            override fun getSize() = file.size
            override fun close() = Unit
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (ms > 0) seconds = maxOf(1, (ms / 1000).toInt())
            use(retriever, ms, blocks)
        } catch (_: RuntimeException) {
            // Format qu'Android ne sait pas ouvrir : le lecteur VLC, lui, peut y arriver.
        } finally {
            retriever.release()
        }
        val error = blocks.error
        if (owner == account && (seconds > 0 || error == null) && !knowsDuration(file)) foundDuration(file, seconds)
        return if (error == null) null
            else (error is StreamServer.QuotaException).let { Preview.Missing(if (it) "Quota MEGA atteint" else "Aperçu indisponible", network = true, quota = it) }
    }

    private fun frame(r: MediaMetadataRetriever, us: Long): Bitmap? {
        val sync = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        if (Build.VERSION.SDK_INT >= 27) return r.getScaledFrameAtTime(us, sync, WIDTH, WIDTH)
        val full = r.getFrameAtTime(us, sync) ?: return null
        val scale = WIDTH.toFloat() / maxOf(full.width, full.height)
        return Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
    }

    companion object {
        private val POINTS = listOf(15, 35, 60, 80)
        private const val WIDTH = 480
        private const val WORKERS = 3
        private const val READY = "pret"
        private const val BUDGET = 20_000_000L

        fun pack(items: List<ByteArray>): ByteArray = ByteArrayOutputStream().also { b ->
            DataOutputStream(b).run { writeInt(items.size); items.forEach { writeInt(it.size); write(it) } }
        }.toByteArray()

        fun unpack(data: ByteArray): List<ByteArray> = DataInputStream(data.inputStream()).run {
            List(readInt()) { ByteArray(readInt()).also(::readFully) }
        }
    }
}

/** [moving] faux : une image fixe, et seulement si elle est déjà prête (la vidéo elle-même est en train de charger). */
@Composable
fun VideoPreview(
    file: MegaFile, modifier: Modifier, scale: ContentScale = ContentScale.Crop,
    background: Color = MaterialTheme.colorScheme.surfaceVariant, moving: Boolean = true,
) {
    val previews = LocalPreviews.current
    val owner = LocalLifecycleOwner.current
    var preview by remember(file.handle) { mutableStateOf<Preview?>(null) }
    var index by remember(file.handle) { mutableIntStateOf(0) }
    LaunchedEffect(file.handle, previews) {
        if (!moving) { preview = previews?.ready(file); return@LaunchedEffect }
        // En pause pendant la lecture d'un film, pour lui laisser toute la connexion.
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (preview !is Preview.Frames) preview = previews?.load(file)
            while ((preview as? Preview.Missing)?.retry == true) { delay(10_000); preview = previews?.load(file) }
            val n = (preview as? Preview.Frames)?.images?.size ?: 0
            while (n > 1) { delay(900); index = (index + 1) % n }
        }
    }
    Box(modifier.background(background), Alignment.Center) {
        when (val p = preview) {
            is Preview.Frames -> Image(p.images[index % p.images.size], null, Modifier.fillMaxSize(), contentScale = scale)
            else -> if (moving) Text(if (p is Preview.Missing) p.reason else "Aperçu…", Modifier.padding(8.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Écran du tout premier chargement. On peut aussi le laisser continuer derrière. */
@Composable
fun PreparingScreen(p: Preparing, modifier: Modifier = Modifier, skip: () -> Unit) {
    val view = LocalView.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    Column(modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text("Préparation de tes aperçus", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        LinearProgressIndicator({ p.done.toFloat() / p.total }, Modifier.fillMaxWidth())
        Text("${p.done} sur ${p.total}")
        Text("Ce chargement ne se fait qu'une fois. Garde l'appli ouverte et reste en Wi-Fi.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(skip) { Text("Continuer pendant ce temps") }
    }
}
