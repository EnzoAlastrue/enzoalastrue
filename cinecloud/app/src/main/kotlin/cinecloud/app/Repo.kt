package cinecloud.app

import cinecloud.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

/** En dessous de cette durée (secondes), une vidéo va dans Reels. */
const val REEL = 60

@Serializable
data class Progress(val position: Long, val duration: Long, val at: Long) {
    val finished get() = duration > 0 && position >= duration * 0.93
    val started get() = position > 30_000 && duration >= REEL * 1000 && !finished
    val fraction get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
}

/** Ce que l'utilisateur a réglé ou fait, plus le cache TMDB (valeur nulle = cherché, pas trouvé). */
@Serializable
data class UserData(
    val tmdbKey: String = "",
    val overrides: Map<String, Override> = emptyMap(),
    val progress: Map<String, Progress> = emptyMap(),
    val metas: Map<String, Meta?> = emptyMap(),
    val seasons: Map<String, List<EpisodeMeta>> = emptyMap(),
    val audioTrack: String? = null,
    val subtitleTrack: String? = null,
    /** Séries retirées de « Reprendre » (et quand) ; elles reviennent si on les relance. */
    val dismissed: Map<String, Long> = emptyMap(),
    /** Fichiers (ou identifiants de séries) aimés, le dernier ajouté d'abord. */
    val likes: Set<String> = emptySet(),
    /** Catégories créées par l'utilisateur, même contenu que [likes]. */
    val lists: Map<String, Set<String>> = emptyMap(),
)

/** Ce qu'on peut mettre à l'abri dans un fichier : ni compte, ni clé, ni nom de vidéo. */
@Serializable
data class Backup(
    val app: String = "",
    val likes: Set<String> = emptySet(),
    val lists: Map<String, Set<String>> = emptyMap(),
    val overrides: Map<String, Override> = emptyMap(),
    val progress: Map<String, Progress> = emptyMap(),
)

/** Ce qu'on aime ou range : une vidéo, un film (toutes ses versions) ou une série. */
data class Mark(val name: String, val ids: List<String>) {
    fun isIn(set: Set<String>) = ids.any { it in set }
    fun toggleIn(set: Set<String>): Set<String> = if (isIn(set)) set - ids.toSet() else setOf(ids[0]) + set
}

/** Élément d'une liste : un seul des trois est rempli. */
data class Entry(val key: String, val series: Series? = null, val movie: Movie? = null, val file: MegaFile? = null) {
    val cover: MegaFile get() = file ?: movie?.files?.get(0) ?: series!!.episodes[0].files[0]
}

data class Resume(val file: MegaFile, val id: String, val title: String, val subtitle: String, val fraction: Float)

data class State(
    val loaded: Boolean = false,
    val loggedIn: Boolean = false,
    val refreshing: Boolean = false,
    /** Recherches TMDB en cours. */
    val searching: Int = 0,
    val library: Library = Library.build(emptyList()),
    val data: UserData = UserData(),
    val message: String? = null,
    /** Durées lues dans les vidéos quand MEGA ne les donne pas (secondes, 0 = illisible). */
    val durations: Map<String, Int> = emptyMap(),
) {
    val reels: List<MegaFile> by lazy { library.videos.filter { seconds(it) in 1 until REEL } }

    /** 0 = inconnue. */
    fun seconds(f: MegaFile): Int = f.seconds.takeIf { it > 0 } ?: durations[f.handle]?.takeIf { it > 0 }
        ?: data.progress[f.handle]?.let { maxOf(1, (it.duration / 1000).toInt()) } ?: 0

    /** Contenu d'une liste ; ce qui n'existe plus sur MEGA est ignoré. */
    fun entries(ids: Set<String>): List<Entry> = ids.mapNotNull { id ->
        library.series.firstOrNull { it.id == id }?.let { Entry(id, series = it) }
            ?: library.movieOf(id)?.let { Entry(it.id, movie = it) }
            ?: library.find(id)?.let { Entry(id, file = it) }
    }.distinctBy { it.key }

    fun mark(m: Movie) = Mark(title(m), m.files.map { it.handle })
    fun mark(s: Series) = Mark(title(s), listOf(s.id))
    fun mark(f: MegaFile) = library.movieOf(f.handle)?.let(::mark) ?: library.episodeOf(f.handle)?.let { mark(it.first) } ?: Mark(f.name, listOf(f.handle))

    /** Films entamés et, par série, l'épisode en cours ou le suivant. */
    val resume: List<Resume> by lazy {
        val seen = mutableSetOf<String>()
        data.progress.entries.sortedByDescending { it.value.at }.mapNotNull { (handle, p) ->
            val file = library.find(handle) ?: return@mapNotNull null
            library.movieOf(handle)?.let { m ->
                return@mapNotNull if (p.started && seen.add(m.id)) Resume(file, m.id, title(m), "", p.fraction) else null
            }
            val (s, e) = library.episodeOf(handle)
                ?: return@mapNotNull if (p.started) Resume(file, handle, file.name, "", p.fraction) else null
            if (!seen.add(s.id) || p.at <= (data.dismissed[s.id] ?: 0)) return@mapNotNull null
            if (p.finished) library.next(s, e)?.let { n ->
                Resume(n.files[0], s.id, title(s), "S${n.season} É${n.number}", data.progress[n.files[0].handle]?.fraction ?: 0f)
            } else Resume(file, s.id, title(s), "S${e.season} É${e.number}", p.fraction)
        }
    }

    /** Vidéos montrées par leurs images, faute d'affiche sûre. */
    val needPreview: List<MegaFile> by lazy {
        library.unsorted + library.movies.filter { it.id in data.metas && data.metas[it.id]?.exact != true }.flatMap { it.files }
    }

    fun title(m: Movie) = data.metas[m.id]?.title ?: m.title
    fun title(s: Series) = data.metas[s.id]?.title ?: s.title

    /** Titre affiché dans le lecteur. */
    fun label(file: MegaFile): String =
        library.movieOf(file.handle)?.let(::title)
            ?: library.episodeOf(file.handle)?.let { (s, e) -> "${title(s)} · S${e.season} É${e.number}" }
            ?: file.name
}

class Repo(
    private val vault: Vault,
    gateway: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val mega = MegaClient(http.newBuilder().readTimeout(120, TimeUnit.SECONDS).build(), gateway)
    private val lazyServer = lazy { StreamServer(http, { mega.downloadUrl(it) }) { streamErrors.tryEmit(explain(it)) } }
    private val server by lazyServer

    val streamErrors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()

    private var files: List<MegaFile> = emptyList()
    private val refreshLock = Mutex()
    private val saves = MutableStateFlow<UserData?>(null)
    private var metaJob: Job? = null
    private val durations = MutableStateFlow<Map<String, Int>>(emptyMap())

    init {
        scope.launch {
            val data = load<UserData>("data") ?: UserData()
            mega.session = load<MegaSession>("session")
            files = load<List<MegaFile>>("files") ?: emptyList()
            durations.value = load<Map<String, Int>>("durees") ?: emptyMap()
            _state.update { it.copy(durations = durations.value, loaded = true, loggedIn = mega.session != null, data = data, library = build(data)) }
            if (mega.session != null) refresh()
        }
        // Par paquets : pendant la préparation il en arrive des milliers.
        scope.launch {
            durations.collect {
                delay(3000)
                val latest = durations.value
                if (latest.isEmpty() || latest == _state.value.durations) return@collect
                _state.update { it.copy(durations = latest) }
                runCatching { vault.write("durees", json.encodeToString(latest)) }
            }
        }
        // Un seul écrivain, toujours la dernière version.
        scope.launch { saves.filterNotNull().collect { runCatching { vault.write("data", json.encodeToString(it)) } } }
    }

    private inline fun <reified T> load(name: String): T? =
        vault.read(name)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }

    /** Lève [MegaException] ; `needsMfa` demande le code à 6 chiffres. */
    suspend fun login(email: String, password: String, mfa: String?) = withContext(Dispatchers.IO) {
        val session = mega.login(email, password, mfa)
        vault.write("session", json.encodeToString(session))
        _state.update { it.copy(loggedIn = true) }
        refresh()
    }

    /** Rend la main tout de suite ; la tâche rendue finit quand tout est effacé et MEGA prévenu. */
    fun logout(): Job {
        metaJob?.cancel()
        files = emptyList()
        durations.value = emptyMap()
        // Hors ligne aussi, les clés doivent disparaître : on efface avant de prévenir MEGA.
        _state.update { State(loaded = true, data = UserData(tmdbKey = it.data.tmdbKey)) }
        saves.value = _state.value.data
        return scope.launch { vault.delete("session"); vault.delete("files"); vault.delete("durees"); mega.logout() }
    }

    /** Arrête tout : plus rien ne sera écrit. */
    suspend fun close() {
        scope.coroutineContext.job.cancelAndJoin()
        if (lazyServer.isInitialized()) server.close()
    }

    fun refresh(): Job = scope.launch {
        if (!refreshLock.tryLock()) return@launch
        try {
            val session = mega.session ?: return@launch
            _state.update { it.copy(refreshing = true) }
            val list = mega.listFiles().filter { NameParser.isVideo(it.name) || NameParser.isSubtitle(it.name) }
            if (mega.session != session) return@launch // déconnecté entre-temps
            files = list
            vault.write("files", json.encodeToString(list))
            rebuild()
            fetchMetas()
        } catch (e: MegaException) {
            if (e.sessionExpired) {
                mega.session = null
                vault.delete("session")
                _state.update { it.copy(loggedIn = false) }
            }
            say(explain(e))
        } catch (e: IOException) {
            say(explain(e))
        } finally {
            _state.update { it.copy(refreshing = false) }
            refreshLock.unlock()
        }
    }

    private fun build(data: UserData): Library {
        val known = data.metas.filter { (k, v) -> k.startsWith("u:") && v?.exact == true }.keys.map { it.drop(2) }.toSet()
        return Library.build(files, data.overrides, known)
    }

    private fun rebuild() = _state.update { it.copy(library = build(it.data)) }

    private fun edit(change: (UserData) -> UserData) {
        saves.value = _state.updateAndGet { it.copy(data = change(it.data)) }.data
    }

    fun setOverride(handles: List<String>, o: Override?) {
        edit { d -> d.copy(overrides = if (o == null) d.overrides - handles.toSet() else d.overrides + handles.map { it to o }) }
        rebuild()
        fetchMetas()
    }

    fun setTmdbKey(key: String) {
        edit { d -> d.copy(tmdbKey = key.trim(), metas = d.metas.filterValues { it != null }) }
        fetchMetas()
    }

    fun setProgress(handle: String, position: Long, duration: Long) {
        if (duration <= 0) return
        edit { it.copy(progress = it.progress + (handle to Progress(position, duration, System.currentTimeMillis()))) }
    }

    /** Croix de « Reprendre ». Une série garde ses épisodes marqués « vu ». */
    fun dismiss(r: Resume) = edit { d ->
        if (state.value.library.series.any { it.id == r.id }) d.copy(dismissed = d.dismissed + (r.id to System.currentTimeMillis()))
        else {
            val files = state.value.library.movieOf(r.file.handle)?.files.orEmpty() + r.file
            d.copy(progress = d.progress - files.map { it.handle }.toSet())
        }
    }

    fun toggleLike(m: Mark) = edit { it.copy(likes = m.toggleIn(it.likes)) }

    /** Ajoute ou retire [m] de la catégorie, créée au besoin. */
    fun toggleInList(m: Mark, name: String) = edit { d -> d.copy(lists = d.lists + (name to m.toggleIn(d.lists[name].orEmpty()))) }

    fun deleteList(name: String) = edit { it.copy(lists = it.lists - name) }

    fun backup(): String = state.value.data.run { json.encodeToString(Backup("cinecloud", likes, lists, overrides, progress)) }

    /** Ajoute une sauvegarde à ce qui existe déjà, sans rien effacer. Faux si ce n'en est pas une. */
    fun restore(text: String): Boolean {
        val b = runCatching { json.decodeFromString<Backup>(text) }.getOrNull()?.takeIf { it.app == "cinecloud" } ?: return false
        edit { d ->
            d.copy(
                likes = d.likes + b.likes,
                lists = d.lists + b.lists.mapValues { (name, ids) -> d.lists[name].orEmpty() + ids },
                overrides = b.overrides + d.overrides,
                progress = d.progress + b.progress.filter { (h, p) -> p.at > (d.progress[h]?.at ?: -1) },
            )
        }
        rebuild()
        fetchMetas()
        return true
    }

    fun knowsDuration(f: MegaFile) = f.seconds > 0 || f.handle in durations.value
    fun setDuration(f: MegaFile, seconds: Int) = durations.update { it + (f.handle to seconds) }

    fun setTracks(audio: String?, subtitle: String?) = edit { it.copy(audioTrack = audio, subtitleTrack = subtitle) }

    private fun fetchMetas() {
        metaJob?.cancel()
        metaJob = scope.launch {
            val s = state.value
            if (s.data.tmdbKey.isBlank()) return@launch
            val tmdb = Tmdb(http, s.data.tmdbKey)
            val gate = Semaphore(4)
            val jobs = buildList<Pair<String, () -> Meta?>> {
                s.library.movies.forEach { m -> add(m.id to { tmdb.movie(m.title, m.year) }) }
                s.library.series.forEach { x -> add(x.id to { tmdb.series(x.title) }) }
                s.library.unsorted.forEach { f ->
                    (NameParser.parse(f.path) as? Parsed.Movie)?.let { p -> add("u:${f.handle}" to { tmdb.movie(p.title, null) }) }
                }
            }.filter { it.first !in s.data.metas }
            _state.update { it.copy(searching = it.searching + 1) }
            try {
                jobs.chunked(20).forEach { chunk ->
                    val found = coroutineScope {
                        chunk.map { (id, get) -> async { gate.withPermit { id to runInterruptible { get() } } } }.awaitAll()
                    }
                    edit { it.copy(metas = it.metas + found) }
                    if (found.any { (id, m) -> id.startsWith("u:") && m?.exact == true }) {
                        rebuild()
                        // Le film reconnu réutilise la fiche déjà trouvée.
                        val lib = state.value.library
                        edit { d -> d.copy(metas = d.metas + found.mapNotNull { (id, m) ->
                            if (id.startsWith("u:") && m?.exact == true) lib.movieOf(id.drop(2))?.let { it.id to m } else null
                        }) }
                    }
                }
            } catch (e: Tmdb.BadKey) {
                say("La clé TMDB est refusée : vérifie-la dans les réglages.")
            } catch (_: IOException) {
                // Pas grave : on réessaiera au prochain rafraîchissement.
            } finally {
                _state.update { it.copy(searching = maxOf(0, it.searching - 1)) }
            }
        }
    }

    suspend fun loadSeason(series: Series, season: Int) = withContext(Dispatchers.IO) {
        val d = state.value.data
        val id = d.metas[series.id]?.tmdbId ?: return@withContext
        val key = "$id/$season"
        if (key in d.seasons || d.tmdbKey.isBlank()) return@withContext
        val eps = try { Tmdb(http, d.tmdbKey).season(id, season) } catch (_: IOException) { return@withContext }
        edit { it.copy(seasons = it.seasons + (key to eps)) }
    }

    fun url(file: MegaFile) = server.urlFor(file)

    fun read(file: MegaFile, start: Long, length: Int) = server.read(file, start, length)

    fun say(text: String?) = _state.update { it.copy(message = text) }

    private fun explain(e: Throwable): String = when (e) {
        is StreamServer.QuotaException -> {
            val s = e.waitSeconds
            "Quota de transfert MEGA atteint." + if (s != null && s > 0)
                " Réessaie dans " + (if (s >= 3600) "${s / 3600} h ${s % 3600 / 60} min." else "${s / 60 + 1} min.") else " Réessaie plus tard."
        }
        is MegaException -> e.message!!
        else -> "Connexion à MEGA impossible. Vérifie ton réseau."
    }
}
