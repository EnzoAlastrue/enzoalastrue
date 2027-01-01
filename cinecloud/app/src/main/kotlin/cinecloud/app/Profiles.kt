package cinecloud.app

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class Profile(val id: String, val name: String, val color: Int = 0)

/** Un profil ouvert : son compte MEGA, ses réglages et ses aperçus. */
class Opened(val id: String, val repo: Repo, val previews: Previews?)

data class ProfilesState(val loaded: Boolean = false, val list: List<Profile> = emptyList(), val current: Opened? = null)

/**
 * Les profils, chacun dans son dossier : rien n'est partagé entre deux comptes.
 * Le profil d'avant la version 1.6 ([FIRST]) garde ses fichiers à leur place, à la racine.
 */
class Profiles(
    private val root: File,
    private val vaultAt: (File) -> Vault,
    private val gateway: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val previewsFor: (File, Repo) -> Previews?,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val main = vaultAt(root)
    private val opened = HashMap<String, Opened>()
    private val _state = MutableStateFlow(ProfilesState())
    val state = _state.asStateFlow()

    init {
        scope.launch {
            val saved = main.read(LIST)?.let { runCatching { json.decodeFromString<List<Profile>>(it) }.getOrNull() }
            val list = saved ?: if (main.has("session") || main.has("data")) listOf(Profile(FIRST, "Moi")) else emptyList()
            // Une suppression interrompue ne doit rien laisser. Sans liste lisible, on ne touche à rien.
            if (saved != null) root.resolve(DIR).listFiles()?.filter { d -> list.none { it.id == d.name } }?.forEach { it.deleteRecursively() }
            _state.update { it.copy(loaded = true, list = list) }
            // Un seul profil : pas la peine de demander qui regarde.
            list.singleOrNull()?.let { open(it.id) }
        }
    }

    private fun dir(id: String) = if (id == FIRST) root else root.resolve(DIR).resolve(id)

    private fun session(id: String): Opened = synchronized(opened) {
        opened.getOrPut(id) {
            val dir = dir(id).apply { mkdirs() }
            val repo = Repo(vaultAt(dir), gateway)
            Opened(id, repo, previewsFor(dir, repo))
        }
    }

    fun open(id: String) {
        val known = synchronized(opened) { id in opened }
        val s = session(id)
        if (known) s.repo.refresh()
        _state.update { it.copy(current = s) }
    }

    /** Retour à « Qui regarde ? ». */
    fun leave() {
        _state.value.current?.run { previews?.rest(); repo.lock() }
        _state.update { it.copy(current = null) }
    }

    /** À l'ouverture de l'appli : on redemande qui regarde, sauf s'il n'y a qu'un profil. */
    fun restart() { if (_state.value.list.size > 1) leave() else lock() }

    /** Redemande le code PIN, s'il y en a un. */
    fun lock() { _state.value.current?.repo?.lock() }

    /** Crée le profil et l'ouvre : il reste à connecter son compte MEGA. */
    suspend fun add(name: String, color: Int) = withContext(scope.coroutineContext.minusKey(Job)) {
        val p = Profile(UUID.randomUUID().toString(), name, color)
        // La clé TMDB sert à tous les comptes : on évite de la redemander.
        val key = _state.value.list.firstNotNullOfOrNull { tmdbKey(it.id).ifBlank { null } }
        if (key != null) vaultAt(dir(p.id).apply { mkdirs() }).write("data", json.encodeToString(UserData(tmdbKey = key)))
        change { it + p }
        open(p.id)
    }

    fun edit(id: String, name: String, color: Int) {
        scope.launch { change { l -> l.map { if (it.id == id) Profile(id, name, color) else it } } }
    }

    /** Efface tout ce que ce profil a sur le téléphone. Rien ne change sur MEGA. */
    fun remove(id: String): Job = scope.launch {
        if (_state.value.current?.id == id) leave()
        change { l -> l.filter { it.id != id } }
        val s = session(id)
        s.repo.state.first { it.loaded }
        s.previews?.clear()
        s.repo.logout().join()
        s.repo.close()
        synchronized(opened) { opened.remove(id) }
        if (id == FIRST) main.delete("data") else dir(id).deleteRecursively()
    }

    private fun tmdbKey(id: String): String {
        synchronized(opened) { opened[id] }?.repo?.state?.value?.takeIf { it.loaded }?.let { return it.data.tmdbKey }
        return vaultAt(dir(id)).read("data")?.let { runCatching { json.decodeFromString<UserData>(it).tmdbKey }.getOrNull() }.orEmpty()
    }

    @Synchronized private fun change(edit: (List<Profile>) -> List<Profile>) {
        val list = edit(_state.value.list)
        main.write(LIST, json.encodeToString(list))
        _state.update { it.copy(list = list) }
    }

    companion object {
        const val FIRST = "premier"
        private const val DIR = "profils"
        private const val LIST = "liste-profils"
    }
}
