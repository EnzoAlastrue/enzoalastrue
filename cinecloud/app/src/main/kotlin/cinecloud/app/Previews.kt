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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cinecloud.core.MegaFile
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

val LocalPreviews = staticCompositionLocalOf<Previews?> { null }

sealed interface Preview {
    data class Frames(val images: List<ImageBitmap>) : Preview
    data class Missing(val reason: String, val retry: Boolean = false) : Preview
}

/** Quelques images tirées de chaque vidéo, gardées chiffrées dans le cache de l'appli. */
class Previews(private val context: Context, private val vault: Vault, private val read: (MegaFile, Long, Int) -> ByteArray) {
    private val memory = LruCache<String, Preview>(24)
    private val oneAtATime = Mutex()

    suspend fun load(file: MegaFile): Preview = memory[file.handle] ?: withContext(Dispatchers.IO) {
        stored(file) ?: oneAtATime.withLock {
            stored(file) ?: if (context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)
                Preview.Missing("Aperçu en Wi-Fi seulement", retry = true)
            // Une fois commencé, on finit : sinon les données déjà chargées seraient perdues.
            else withContext(NonCancellable) { extract(file) }
        }
    }

    fun clear() { memory.evictAll(); vault.clear() }

    private fun stored(file: MegaFile): Preview? = vault.readBytes(file.handle)?.let { show(file, unpack(it)) }

    private fun show(file: MegaFile, jpegs: List<ByteArray>): Preview {
        val images = jpegs.mapNotNull { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        return (if (images.isEmpty()) Preview.Missing("Aperçu impossible") else Preview.Frames(images)).also { memory.put(file.handle, it) }
    }

    private fun extract(file: MegaFile): Preview {
        val source = Source(file)
        val jpegs = mutableListOf<ByteArray>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            for (percent in POINTS) {
                val frame = frame(retriever, ms * 1000 * percent / 100) ?: continue
                jpegs += ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
                if (source.failed || source.spent > BUDGET) break
            }
        } catch (_: RuntimeException) {
            // Format qu'Android ne sait pas ouvrir : le lecteur VLC, lui, peut y arriver.
        } finally {
            retriever.release()
        }
        // Panne de réseau ou quota : on ne retient pas l'échec, on réessaiera.
        if (source.failed && jpegs.isEmpty()) return Preview.Missing("Aperçu indisponible")
        runCatching { vault.writeBytes(file.handle, pack(jpegs)) }
        return show(file, jpegs)
    }

    private fun frame(r: MediaMetadataRetriever, us: Long): Bitmap? {
        val sync = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        if (Build.VERSION.SDK_INT >= 27) return r.getScaledFrameAtTime(us, sync, WIDTH, WIDTH)
        val full = r.getFrameAtTime(us, sync) ?: return null
        val scale = WIDTH.toFloat() / maxOf(full.width, full.height)
        return Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
    }

    /** Donne à Android un accès direct au fichier MEGA, par blocs, avec un plafond de données. */
    private inner class Source(private val file: MegaFile) : MediaDataSource() {
        var failed = false; private set
        var spent = 0L; private set
        private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>) = size > 24
        }

        @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= file.size) return -1
            val index = position / BLOCK
            val block = blocks[index] ?: run {
                if (failed || spent > BUDGET * 2) throw IOException("Aperçu trop coûteux")
                val data = try { read(file, index * BLOCK, BLOCK) } catch (e: IOException) { failed = true; throw e }
                spent += data.size
                data.also { blocks[index] = it }
            }
            val from = (position - index * BLOCK).toInt()
            val n = minOf(size, block.size - from)
            block.copyInto(buffer, offset, from, from + n)
            return n
        }

        override fun getSize() = file.size
        override fun close() = Unit
    }

    companion object {
        private val POINTS = listOf(10, 25, 40, 55, 70, 85)
        private const val WIDTH = 480
        private const val BLOCK = 256 * 1024
        private const val BUDGET = 20_000_000L

        fun pack(items: List<ByteArray>): ByteArray = ByteArrayOutputStream().also { b ->
            DataOutputStream(b).run { writeInt(items.size); items.forEach { writeInt(it.size); write(it) } }
        }.toByteArray()

        fun unpack(data: ByteArray): List<ByteArray> = DataInputStream(data.inputStream()).run {
            List(readInt()) { ByteArray(readInt()).also(::readFully) }
        }
    }
}

@Composable
fun VideoPreview(file: MegaFile, modifier: Modifier) {
    val previews = LocalPreviews.current
    val owner = LocalLifecycleOwner.current
    var preview by remember(file.handle) { mutableStateOf<Preview?>(null) }
    var index by remember(file.handle) { mutableIntStateOf(0) }
    LaunchedEffect(file.handle, previews) {
        // En pause pendant la lecture d'un film, pour lui laisser toute la connexion.
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (preview !is Preview.Frames) preview = previews?.load(file)
            while ((preview as? Preview.Missing)?.retry == true) { delay(10_000); preview = previews?.load(file) }
            val n = (preview as? Preview.Frames)?.images?.size ?: 0
            while (n > 1) { delay(900); index = (index + 1) % n }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        when (val p = preview) {
            is Preview.Frames -> Image(p.images[index % p.images.size], null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else -> Text(if (p is Preview.Missing) p.reason else "Aperçu…", Modifier.padding(8.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
