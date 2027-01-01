package cinecloud.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cinecloud.core.*
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data class MovieInfo(val id: String) : Screen
    data class SeriesInfo(val id: String) : Screen
    data class VideoFolder(val path: String) : Screen
    data class MovieFolder(val path: String) : Screen
    data object ReelGrid : Screen
    data object Lists : Screen
    /** [name] nul = les vidéos aimées. */
    data class ListOf(val name: String?) : Screen
    data object Search : Screen
    data object Settings : Screen
    data class Pin(val why: PinFor) : Screen
}

/** Fichiers à corriger, avec les valeurs de départ du formulaire. */
class Fix(val handles: List<String>, val name: String, val start: Override)

@Composable
fun Root(state: State, repo: Repo, profile: Profile? = null, leave: () -> Unit = {}, onPlay: (MegaFile) -> Unit) {
    when {
        !state.loaded -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        !state.loggedIn -> LoginScreen(state.message, profile, leave, repo::login)
        else -> MarksHost(state, repo) { Browser(state, repo, profile, leave, onPlay) }
    }
}

@Composable
fun LoginScreen(notice: String?, profile: Profile? = null, leave: () -> Unit = {}, login: suspend (String, String, String?) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var askCode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(notice) }
    val scope = rememberCoroutineScope()
    BackHandler(profile != null) { leave() }
    Box(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 420.dp).padding(top = 48.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("CinéCloud", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            Text(if (profile == null) "Connecte ton compte MEGA pour retrouver tes films et séries." else "Connecte le compte MEGA du profil « ${profile.name} ».")
            OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("E-mail MEGA") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Mot de passe") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            if (askCode) OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
                label = { Text("Code à 6 chiffres") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button({
                busy = true; error = null
                scope.launch {
                    try { login(email, password, code.ifBlank { null }) }
                    catch (e: CancellationException) { throw e }
                    catch (e: MegaException) { if (e.needsMfa) askCode = true; error = e.message }
                    catch (_: Exception) { error = "Connexion à MEGA impossible. Vérifie ton réseau." }
                    finally { busy = false }
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && email.isNotBlank() && password.isNotEmpty() && (!askCode || code.length == 6)) {
                Text(if (busy) "Connexion…" else "Se connecter")
            }
            if (profile != null) TextButton(leave, Modifier.align(Alignment.CenterHorizontally)) { Text("Changer de profil") }
            Text("Tes identifiants sont envoyés uniquement à MEGA. Le mot de passe n'est pas enregistré, et l'appli ne modifie jamais tes fichiers.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Browser(state: State, repo: Repo, profile: Profile?, leave: () -> Unit, onPlay: (MegaFile) -> Unit) {
    val stack = remember { mutableStateListOf<Screen>() }
    var tab by remember { mutableIntStateOf(0) }
    var fix by remember { mutableStateOf<Fix?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    val open: (Screen) -> Unit = { stack.add(it) }
    val back: () -> Unit = { stack.removeLastOrNull() }
    val unlock = { open(Screen.Pin(PinFor.UNLOCK)) }
    val previews = LocalPreviews.current
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(state.message) { state.message?.let { snack.showSnackbar(it); repo.say(null) } }
    // Garde la position dans les listes quand on ouvre un dossier puis qu'on revient.
    val places = rememberSaveableStateHolder()
    LaunchedEffect(state.locked) {
        // Rien de ce qui était ouvert ou cherché ne doit rester derrière le verrou.
        if (state.locked) { stack.clear(); fix = null; removing = null; places.removeState(Screen.Search.toString()) }
    }
    BackHandler(stack.isNotEmpty() || tab != 0) { if (stack.isNotEmpty()) back() else tab = 0 }

    val owner = LocalLifecycleOwner.current
    val ready = !state.refreshing && state.searching == 0
    val order = remember { ReelOrder() }
    val reels = remember(state.reels) { order.update(state.reels) }
    val watching = tab == 4 && stack.isEmpty() && reels.isNotEmpty()
    if (watching) LaunchedEffect(repo) { repo.streamErrors.collect { repo.say(it) } }
    val wanted = if (state.data.pin == null) state.needPreview else state.needLook
    LaunchedEffect(previews, ready, wanted, watching) {
        // Suspendu pendant la lecture d'un film ou des reels, pour leur laisser toute la connexion.
        if (previews != null && ready && !watching) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { previews.prepare(wanted) }
    }
    LaunchedEffect(previews, ready, state.needLook, watching) {
        if (previews != null && ready && !watching) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!previews.inspect(state.needLook.filterNot(repo::knowsLook), repo::setLook)) repo.say("L'analyse des images ne marche pas sur ce téléphone. Les vidéos inconnues restent cachées.")
        }
    }
    val preparing = previews?.preparing?.collectAsStateWithLifecycle()?.value
    var skipped by remember { mutableStateOf(false) }
    if (preparing?.firstTime == true && !skipped) {
        PreparingScreen(preparing, Modifier.safeDrawingPadding()) { skipped = true }
        return
    }

    val top = stack.lastOrNull()
    val movie = (top as? Screen.MovieInfo)?.let { s -> state.library.movies.firstOrNull { it.id == s.id } }
    val series = (top as? Screen.SeriesInfo)?.let { s -> state.library.series.firstOrNull { it.id == s.id } }
    val videos = (top as? Screen.VideoFolder)?.let { state.library.videoFolders.find(it.path) }
    val films = (top as? Screen.MovieFolder)?.let { state.library.movieFolders.find(it.path) }
    // Une correction peut faire disparaître la fiche ou le dossier ouvert.
    val gone = when (top) {
        is Screen.MovieInfo -> movie == null
        is Screen.SeriesInfo -> series == null
        is Screen.VideoFolder -> videos == null
        is Screen.MovieFolder -> films == null
        is Screen.ListOf -> top.name != null && top.name !in state.lists
        else -> false
    }
    LaunchedEffect(top, gone) { if (gone) back() }
    /** Ce que l'œil du haut montre ou cache sans le code : sa clé, son nom et ses vidéos. */
    val eye = remember(top, state.all) {
        when {
            movie != null -> Triple(movie.id, state.title(movie), movie.files)
            series != null -> Triple(series.id, state.title(series), series.files)
            videos != null -> Triple(Nsfw.folderKey(videos.path), videos.name, videos.everything())
            films != null -> Triple(Nsfw.folderKey(films.path), films.name, films.everything().flatMap { it.files })
            else -> null
        }
    }
    val fixFile: (MegaFile) -> Unit = { f ->
        val p = NameParser.parse(f.path) as? Parsed.Movie
        fix = Fix(listOf(f.handle), f.name, Override(p?.title ?: f.name, p?.year))
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            if (!watching) TopAppBar(
                title = { Text(when (top) { null -> "CinéCloud"; Screen.Search -> "Recherche"; Screen.Settings -> "Réglages"; is Screen.Pin -> "Code PIN"
                    is Screen.VideoFolder -> videos?.name.orEmpty(); is Screen.MovieFolder -> films?.name.orEmpty()
                    Screen.Lists -> "Mes listes"; Screen.ReelGrid -> "Reels"; is Screen.ListOf -> top.name ?: LIKES; else -> "" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (top != null) IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
                actions = {
                    if (top is Screen.ListOf && top.name != null) IconButton({ removing = top.name }) { Icon(Icons.Default.Delete, "Supprimer la catégorie") }
                    if (eye != null && state.data.pin != null && !state.locked) {
                        val (key, name, files) = eye
                        val shown = files.any { state.safe.find(it.handle) != null }
                        IconButton({
                            repo.setHidden(key, shown)
                            repo.say(if (shown) "« $name » sera caché sans le code." else "« $name » restera visible sans le code.")
                        }) { Icon(if (shown) Icons.Default.Visibility else Icons.Default.VisibilityOff, if (shown) "Cacher sans le code" else "Montrer sans le code") }
                    }
                    if (top == null) {
                        if (state.locked) IconButton(unlock) { Icon(Icons.Default.Lock, "Déverrouiller") }
                        else if (state.data.pin != null) IconButton(repo::lock) { Icon(Icons.Default.LockOpen, "Verrouiller") }
                        IconButton({ open(Screen.Lists) }) { Icon(Icons.Default.FavoriteBorder, "Mes listes") }
                        IconButton({ open(Screen.Search) }) { Icon(Icons.Default.Search, "Rechercher") }
                        IconButton({ open(Screen.Settings) }) { Icon(Icons.Default.Settings, "Réglages") }
                        if (profile != null) IconButton(leave, Modifier.semantics { contentDescription = "Changer de profil" }) { Avatar(profile, 28.dp) }
                    }
                },
            )
        },
        bottomBar = {
            if (top == null) NavigationBar {
                listOf("Accueil" to Icons.Default.Home, "Films" to Icons.Default.Movie, "Séries" to Icons.Default.Tv, "Vidéos" to Icons.Default.Folder, "Reels" to Icons.Default.Bolt)
                    .forEachIndexed { i, (label, icon) ->
                        NavigationBarItem(tab == i, { tab = i }, label = { Text(label) }, icon = { Icon(icon, null) })
                    }
            }
        },
    ) { pad ->
        if (preparing != null && !watching) LinearProgressIndicator({ preparing.done.toFloat() / preparing.total }, Modifier.padding(top = pad.calculateTopPadding()).fillMaxWidth())
        val body = Modifier.fillMaxSize().padding(pad).padding(top = if (preparing != null) 4.dp else 0.dp)
        places.SaveableStateProvider(top?.toString() ?: "onglet $tab") { when {
            movie != null -> MovieScreen(state, movie, body, onPlay) { fix = Fix(movie.files.map { it.handle }, movie.files[0].name, Override(movie.title, movie.year)) }
            series != null -> SeriesScreen(state, series, repo, body, onPlay) { e ->
                fix = Fix(e.files.map { it.handle }, e.files[0].name, Override(series.title, season = e.season, episode = e.number))
            }
            videos != null -> VideoFolderGrid(videos, body, open, onPlay, fixFile)
            films != null -> MovieFolderGrid(state, films, body, open)
            top == Screen.ReelGrid -> PosterGrid(body) {
                items(state.reels, key = { it.handle }) { f -> ReelCard(state, f) { order.current = it.handle; back() } }
            }
            top == Screen.Lists -> ListsScreen(state, body, open)
            top is Screen.ListOf -> ListScreen(state, top.name, body, open, onPlay)
            top == Screen.Search -> SearchScreen(state, body, open, onPlay)
            top is Screen.Pin -> PinScreen(top.why, state.data, repo, body, back)
            top == Screen.Settings -> SettingsScreen(state, repo, body, open, repo::setTmdbKey) { repo.logout(); previews?.clear() }
            watching -> ReelsFeed(state, reels, order, Modifier.fillMaxSize().padding(bottom = pad.calculateBottomPadding()), onPlay) { open(Screen.ReelGrid) }
            else -> PullToRefreshBox(state.refreshing, { repo.refresh() }, body) {
                val lib = state.library
                val empty = lib.movies.isEmpty() && lib.series.isEmpty() && lib.unsorted.isEmpty()
                @Composable fun none(text: String) = if (state.locked) LockedMessage(unlock) else Message(text)
                when {
                    empty -> none(if (state.refreshing) "Lecture de ton cloud MEGA…" else "Aucune vidéo trouvée. Tire vers le bas pour actualiser.")
                    tab == 0 -> HomeTab(state, open, onPlay, repo::dismiss)
                    tab == 1 -> if (lib.movies.isEmpty()) none("Aucun film reconnu.") else MovieFolderGrid(state, lib.movieFolders, Modifier.fillMaxSize(), open)
                    tab == 2 -> if (lib.series.isEmpty()) none("Aucune série reconnue.") else PosterGrid {
                        items(lib.series, key = { it.id }) { SeriesCard(state, it, open) }
                    }
                    tab == 4 -> none("Aucune vidéo de moins d'une minute pour l'instant. Les durées manquantes se complètent pendant la préparation des aperçus.")
                    else -> if (lib.unsorted.isEmpty()) none("Aucune autre vidéo.")
                        else VideoFolderGrid(lib.videoFolders, Modifier.fillMaxSize(), open, onPlay, fixFile)
                }
            }
        } }
    }
    removing?.let { name ->
        AlertDialog({ removing = null }, title = { Text("Supprimer « $name » ?") }, text = { Text("Seule la catégorie disparaît. Tes vidéos restent sur MEGA.") },
            confirmButton = { TextButton({ repo.deleteList(name); removing = null }) { Text("Supprimer") } },
            dismissButton = { TextButton({ removing = null }) { Text("Annuler") } })
    }
    fix?.let { f ->
        FixDialog(f, corrected = f.handles.any { it in state.data.overrides }, close = { fix = null }) { repo.setOverride(f.handles, it); fix = null }
    }
}

@Composable
private fun Message(text: String) = Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), Alignment.Center) {
    Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PosterGrid(modifier: Modifier = Modifier.fillMaxSize(), width: Dp = 110.dp, content: LazyGridScope.() -> Unit) = LazyVerticalGrid(
    GridCells.Adaptive(width), modifier, contentPadding = PaddingValues(16.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content,
)

@Composable
fun HomeTab(state: State, open: (Screen) -> Unit, onPlay: (MegaFile) -> Unit, onClose: (Resume) -> Unit) {
    val lib = state.library
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        if (state.resume.isNotEmpty()) item {
            Shelf("Reprendre la lecture") {
                items(state.resume, key = { it.id }) { r ->
                    val poster = state.data.metas[r.id]?.poster
                    Box(Modifier.animateItem()) {
                        Poster(poster, r.title, r.subtitle, Modifier.width(120.dp), r.fraction, preview = r.file.takeIf { poster == null }) { onPlay(r.file) }
                        IconButton({ onClose(r) }, Modifier.align(Alignment.TopEnd)) {
                            Icon(Icons.Default.Close, "Retirer ${r.title}", Modifier.background(Color.Black.copy(alpha = 0.7f), CircleShape).padding(4.dp), tint = Color.White)
                        }
                    }
                }
            }
        }
        if (state.data.likes.isNotEmpty() || state.lists.isNotEmpty()) item {
            Shelf("Mes listes") {
                items(listOf(null) + state.lists.keys, key = { it ?: "" }) { ListCard(state, it, open, Modifier.width(160.dp)) }
            }
        }
        if (lib.movies.isNotEmpty()) item {
            Shelf("Films ajoutés récemment") {
                items(lib.movies.sortedByDescending { m -> m.files.maxOf { it.added } }.take(20), key = { it.id }) { MovieCard(state, it, open, Modifier.width(120.dp)) }
            }
        }
        if (lib.series.isNotEmpty()) item {
            Shelf("Séries ajoutées récemment") {
                items(lib.series.sortedByDescending { s -> s.episodes.maxOf { e -> e.files.maxOf { it.added } } }.take(20), key = { it.id }) {
                    SeriesCard(state, it, open, Modifier.width(120.dp))
                }
            }
        }
        if (state.data.tmdbKey.isBlank()) item {
            Card({ open(Screen.Settings) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text("Ajoute une clé TMDB gratuite dans les réglages pour voir les affiches et les résumés.", Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun Shelf(title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) = Column {
    Text(title, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun MovieCard(state: State, m: Movie, open: (Screen) -> Unit, modifier: Modifier = Modifier) {
    val meta = state.data.metas[m.id]
    Poster(meta?.poster, state.title(m), (m.year ?: meta?.year)?.toString().orEmpty(), modifier, preview = m.files[0].takeIf { meta == null && m.id in state.data.metas }) { open(Screen.MovieInfo(m.id)) }
}

@Composable
private fun SeriesCard(state: State, s: Series, open: (Screen) -> Unit, modifier: Modifier = Modifier) {
    val n = s.seasons.size
    Poster(state.data.metas[s.id]?.poster, state.title(s), if (n > 1) "$n saisons" else "$n saison", modifier) { open(Screen.SeriesInfo(s.id)) }
}

@Composable
private fun Poster(path: String?, title: String, subtitle: String, modifier: Modifier, progress: Float = 0f, preview: MegaFile? = null, onClick: () -> Unit) {
    Column(modifier.clickable(onClickLabel = title, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (preview != null) VideoPreview(preview, Modifier.fillMaxSize())
            else if (path == null) Text(title, Modifier.align(Alignment.Center).padding(8.dp), textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            else AsyncImage(Tmdb.image(path, 342), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (progress > 0f) LinearProgressIndicator({ progress }, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
        }
        Text(title, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text(subtitle, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Header(meta: Meta?, title: String, year: Int?) {
    (meta?.backdrop ?: meta?.poster)?.let {
        AsyncImage(Tmdb.image(it, 780), null, Modifier.fillMaxWidth().heightIn(max = 320.dp).aspectRatio(16f / 9), contentScale = ContentScale.Crop)
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        val facts = listOfNotNull((year ?: meta?.year)?.toString(), meta?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) })
        if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurfaceVariant)
        meta?.overview?.takeIf { it.isNotBlank() }?.let { Text(it) }
    }
}

private fun gb(size: Long) = if (size >= 1_000_000_000) "%.1f Go".format(size / 1e9) else "${size / 1_000_000} Mo"

@Composable
private fun MovieScreen(state: State, m: Movie, modifier: Modifier, onPlay: (MegaFile) -> Unit, onFix: () -> Unit) {
    Column(modifier.verticalScroll(rememberScrollState())) {
        Header(state.data.metas[m.id], state.title(m), m.year)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            m.files.forEach { f ->
                // Fiche TMDB absente ou incertaine : les images de la vidéo disent mieux ce que c'est.
                if (state.data.metas[m.id]?.exact != true) VideoPreview(f, Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(MaterialTheme.shapes.medium))
                val p = state.data.progress[f.handle]
                Button({ onPlay(f) }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.PlayArrow, null)
                    Text(if (p?.started == true) "Reprendre à ${clock(p.position)}" else "Lire", Modifier.padding(start = 8.dp))
                }
                Text("${f.name} · ${gb(f.size)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row { LikeButton(state.mark(m)); SaveButton(state.mark(m)) }
            TextButton(onFix) { Icon(Icons.Default.Edit, null); Text("Corriger le classement", Modifier.padding(start = 8.dp)) }
        }
    }
}

@Composable
private fun SeriesScreen(state: State, s: Series, repo: Repo, modifier: Modifier, onPlay: (MegaFile) -> Unit, onFix: (Episode) -> Unit) {
    val current = state.resume.firstOrNull { it.id == s.id }
    val start = current?.let { state.library.episodeOf(it.file.handle)?.second } ?: s.episodes.first()
    var chosen by remember(s.id) { mutableIntStateOf(start.season) }
    val season = if (chosen in s.seasons) chosen else s.seasons.first()
    val meta = state.data.metas[s.id]
    LaunchedEffect(season, meta?.tmdbId) { repo.loadSeason(s, season) }
    val infos = state.data.seasons["${meta?.tmdbId}/$season"].orEmpty().associateBy { it.number }
    LazyColumn(modifier) {
        item {
            Header(meta, state.title(s), null)
            Button({ onPlay(current?.file ?: start.files[0]) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Icon(Icons.Default.PlayArrow, null)
                Text((if (current != null) "Continuer" else "Commencer") + " · S${start.season} É${start.number}", Modifier.padding(start = 8.dp))
            }
            Row(Modifier.padding(horizontal = 8.dp)) { LikeButton(state.mark(s)); SaveButton(state.mark(s)) }
            LazyRow(contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(s.seasons) { n -> FilterChip(n == season, { chosen = n }, { Text(if (n == 0) "Bonus" else "Saison $n") }) }
            }
        }
        items(s.episodes.filter { it.season == season }, key = { it.files[0].handle }) { e ->
            val info = infos[e.number]
            val p = state.data.progress[e.files[0].handle]
            Column(Modifier.clickable { onPlay(e.files[0]) }) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    leadingContent = { if (p?.finished == true) Icon(Icons.Default.CheckCircle, "Vu", tint = MaterialTheme.colorScheme.primary) else Text("${e.number}", style = MaterialTheme.typography.titleMedium) },
                    headlineContent = { Text(info?.title?.takeIf { it.isNotBlank() } ?: "Épisode ${e.number}") },
                    supportingContent = { Text(info?.overview?.takeIf { it.isNotBlank() } ?: e.files[0].name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = { IconButton({ onFix(e) }) { Icon(Icons.Default.Edit, "Corriger le classement") } },
                )
                if (p?.started == true) LinearProgressIndicator({ p.fraction }, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
        }
    }
}

@Composable
private fun FileCard(f: MegaFile, onPlay: (MegaFile) -> Unit, onFix: () -> Unit) = Column(Modifier.clickable { onPlay(f) }) {
    VideoPreview(f, Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(MaterialTheme.shapes.medium))
    Text(f.name, Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(gb(f.size), Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val mark = Mark(f.name, listOf(f.handle))
        LikeButton(mark, Modifier.size(40.dp))
        SaveButton(mark, Modifier.size(40.dp))
        IconButton(onFix, Modifier.size(40.dp)) { Icon(Icons.Default.Edit, "Classer en film ou série", Modifier.size(20.dp)) }
    }
}

@Composable
private fun VideoFolderGrid(folder: Folder<MegaFile>, modifier: Modifier, open: (Screen) -> Unit, onPlay: (MegaFile) -> Unit, onFix: (MegaFile) -> Unit) =
    PosterGrid(modifier, 160.dp) {
        items(folder.folders, key = { "d:" + it.path }) { VideoFolderCard(it, open) }
        items(folder.items, key = { it.handle }) { f -> FileCard(f, onPlay) { onFix(f) } }
    }

@Composable
private fun MovieFolderGrid(state: State, folder: Folder<Movie>, modifier: Modifier, open: (Screen) -> Unit) = PosterGrid(modifier) {
    items(folder.folders, key = { "d:" + it.path }) { MovieFolderCard(state, it, open) }
    items(folder.items, key = { it.id }) { MovieCard(state, it, open) }
}

@Composable
private fun VideoFolderCard(f: Folder<MegaFile>, open: (Screen) -> Unit) =
    FolderCard(f.name, if (f.count > 1) "${f.count} vidéos" else "1 vidéo", 16f / 9, { open(Screen.VideoFolder(f.path)) }) {
        VideoPreview(f.first, Modifier.fillMaxSize())
    }

@Composable
private fun MovieFolderCard(state: State, f: Folder<Movie>, open: (Screen) -> Unit) =
    FolderCard(f.name, if (f.count > 1) "${f.count} films" else "1 film", 2f / 3, { open(Screen.MovieFolder(f.path)) }) {
        val poster = state.data.metas[f.first.id]?.poster
        if (poster != null) AsyncImage(Tmdb.image(poster, 342), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else VideoPreview(f.first.files[0], Modifier.fillMaxSize())
    }

@Composable
private fun FolderCard(name: String, count: String, ratio: Float, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector = Icons.Default.Folder, cover: @Composable () -> Unit) = Column(modifier.clickable(onClick = onClick)) {
    Box(Modifier.fillMaxWidth().aspectRatio(ratio).clip(MaterialTheme.shapes.medium)) {
        cover()
        Icon(icon, null, Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color.Black.copy(alpha = 0.7f), CircleShape).padding(6.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
    }
    Text(name, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
    Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private const val LIKES = "J'aime"

/** Vidéo courte, en hauteur comme sur un téléphone. */
@Composable
private fun ReelCard(state: State, f: MegaFile, onPlay: (MegaFile) -> Unit) = Column(Modifier.clickable { onPlay(f) }) {
    val mark = remember(f, state.library) { state.mark(f) }
    Box(Modifier.fillMaxWidth().aspectRatio(9f / 16).clip(MaterialTheme.shapes.medium)) {
        VideoPreview(f, Modifier.fillMaxSize())
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.align(Alignment.BottomEnd)) { LikeButton(mark, shade = true); SaveButton(mark, shade = true) }
            val seconds = state.seconds(f)
            if (seconds > 0) Text(clock(seconds * 1000L), Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color.Black.copy(alpha = 0.6f), MaterialTheme.shapes.small).padding(horizontal = 6.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium)
        }
    }
    Text(f.name, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ListCard(state: State, name: String?, open: (Screen) -> Unit, modifier: Modifier = Modifier) {
    val ids = if (name == null) state.data.likes else state.lists[name].orEmpty()
    val entries = remember(ids, state.library) { state.entries(ids) }
    FolderCard(name ?: LIKES, "${entries.size}" + if (entries.size > 1) " éléments" else " élément", 16f / 9, { open(Screen.ListOf(name)) }, modifier,
        if (name == null) Icons.Default.Favorite else Icons.Default.Bookmark) {
        val first = entries.firstOrNull()
        val poster = first?.let { state.data.metas[it.key]?.poster }
        when {
            poster != null -> AsyncImage(Tmdb.image(poster, 342), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            first != null -> VideoPreview(first.cover, Modifier.fillMaxSize())
            else -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
        }
    }
}

@Composable
private fun ListsScreen(state: State, modifier: Modifier, open: (Screen) -> Unit) = PosterGrid(modifier, 160.dp) {
    items(listOf(null) + state.lists.keys, key = { it ?: "" }) { ListCard(state, it, open) }
    item(span = { GridItemSpan(maxLineSpan) }) {
        Text("Pour créer une catégorie, touche le marque-page d'une vidéo.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ListScreen(state: State, name: String?, modifier: Modifier, open: (Screen) -> Unit, onPlay: (MegaFile) -> Unit) {
    val ids = if (name == null) state.data.likes else state.lists[name].orEmpty()
    val entries = remember(ids, state.library) { state.entries(ids) }
    if (entries.isEmpty()) Box(modifier) { Message(if (name == null) "Touche le cœur d'une vidéo pour la retrouver ici." else "Cette catégorie est vide.") }
    else PosterGrid(modifier) {
        items(entries, key = { it.key }) { e ->
            when {
                e.series != null -> SeriesCard(state, e.series, open)
                e.movie != null -> MovieCard(state, e.movie, open)
                else -> ReelCard(state, e.file!!, onPlay)
            }
        }
    }
}

private class Hits(
    val videoFolders: List<Folder<MegaFile>>, val movieFolders: List<Folder<Movie>>,
    val series: List<Series>, val movies: List<Movie>, val files: List<MegaFile>,
) {
    val empty get() = videoFolders.isEmpty() && movieFolders.isEmpty() && series.isEmpty() && movies.isEmpty() && files.isEmpty()
}

@Composable
private fun SearchScreen(state: State, modifier: Modifier, open: (Screen) -> Unit, onPlay: (MegaFile) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf<Hits?>(null) }
    LaunchedEffect(q, state.library) {
        val n = NameParser.normalize(q)
        if (n.isEmpty()) { hits = null; return@LaunchedEffect }
        delay(200) // attend la fin de la frappe : il peut y avoir des milliers de vidéos
        hits = withContext(Dispatchers.Default) {
            fun hit(vararg t: String) = t.any { n in NameParser.normalize(it) }
            val lib = state.library
            Hits(
                lib.videoFolders.all().filter { hit(it.name) }.toList(), lib.movieFolders.all().filter { hit(it.name) }.toList(),
                lib.series.filter { hit(it.title, state.title(it)) }, lib.movies.filter { hit(it.title, state.title(it)) }, lib.unsorted.filter { hit(it.name) },
            )
        }
    }
    Column(modifier) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), placeholder = { Text("Titre ou nom de dossier") }, singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) })
        val h = hits ?: return@Column
        if (h.empty) Message("Aucun résultat pour « $q ».")
        else PosterGrid {
            items(h.videoFolders, key = { "v:" + it.path }) { VideoFolderCard(it, open) }
            items(h.movieFolders, key = { "f:" + it.path }) { MovieFolderCard(state, it, open) }
            items(h.series, key = { it.id }) { SeriesCard(state, it, open) }
            items(h.movies, key = { it.id }) { MovieCard(state, it, open) }
            items(h.files, key = { it.handle }) { f -> Poster(null, f.name, f.folder.substringAfterLast('/'), Modifier, preview = f) { onPlay(f) } }
        }
    }
}

@Composable
private fun BackupSection(repo: Repo) {
    val files = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    fun work(done: String, failed: String, job: () -> Boolean) = scope.launch {
        // Jusqu'au bout, même si on quitte les réglages.
        withContext(NonCancellable + Dispatchers.IO) { repo.say(if (runCatching(job).getOrDefault(false)) done else failed) }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) work("Sauvegarde enregistrée.", "La sauvegarde n'a pas pu être enregistrée.") {
            files.openOutputStream(uri, "wt")!!.use { it.write(repo.backup().toByteArray()) }
            true
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work("Tes listes sont de retour.", "Ce fichier n'est pas une sauvegarde CinéCloud.") {
            repo.restore(files.openInputStream(uri)!!.use { it.readBytes() }.decodeToString())
        }
    }
    Text("Mes listes", style = MaterialTheme.typography.titleLarge)
    Text("Mets à l'abri tes likes, tes catégories, ta progression et tes corrections dans un fichier. Tes vidéos n'y sont pas.")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button({ save.launch("cinecloud-sauvegarde.json") }) { Text("Sauvegarder") }
        OutlinedButton({ open.launch(arrayOf("*/*")) }) { Text("Restaurer") }
    }
}

@Composable
private fun SettingsScreen(state: State, repo: Repo, modifier: Modifier, open: (Screen) -> Unit, saveKey: (String) -> Unit, logout: () -> Unit) {
    var key by remember { mutableStateOf(state.data.tmdbKey) }
    var confirm by remember { mutableStateOf(false) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Affiches et résumés", style = MaterialTheme.typography.titleLarge)
        Text("Crée un compte gratuit sur themoviedb.org, puis copie ta clé depuis Paramètres > API.")
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Clé TMDB") }, singleLine = true)
        Button({ saveKey(key) }, enabled = key.trim() != state.data.tmdbKey) { Text("Enregistrer la clé") }
        Text("This product uses the TMDB API but is not endorsed or certified by TMDB.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        val on = state.data.pin != null
        val toggle = { open(Screen.Pin(if (on) PinFor.REMOVE else PinFor.CREATE)) }
        Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { toggle() }, verticalAlignment = Alignment.CenterVertically) {
            Text("Code PIN", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Switch(on, null)
        }
        Text("Sans le code, seules les vidéos tout public restent visibles. L'appli fait le tri toute seule en regardant les titres et les images, directement sur ton téléphone.")
        val left = remember(state.needLook, state.looks) { state.needLook.count { it.handle !in state.looks } }
        if (left > 0) Text("Analyse en cours, vidéos restantes : $left. Elles restent cachées en attendant. Garde l'appli ouverte.", color = MaterialTheme.colorScheme.primary)
        if (on) Text("Une erreur de tri ? Déverrouille, ouvre la fiche ou le dossier, puis touche l'œil en haut.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        BackupSection(repo)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("Compte MEGA", style = MaterialTheme.typography.titleLarge)
        OutlinedButton({ confirm = true }) { Text("Se déconnecter") }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("Se déconnecter ?") },
        text = { Text("Pour ce profil, ta progression, tes likes, tes catégories et tes corrections seront effacés de ce téléphone. Pour les garder, enregistre d'abord une sauvegarde. Tes fichiers MEGA ne changent pas.") },
        confirmButton = { TextButton(logout) { Text("Se déconnecter") } }, dismissButton = { TextButton({ confirm = false }) { Text("Annuler") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FixDialog(fix: Fix, corrected: Boolean, close: () -> Unit, save: (Override?) -> Unit) {
    var isSeries by remember { mutableStateOf(fix.start.episode != null) }
    var title by remember { mutableStateOf(fix.start.title) }
    var year by remember { mutableStateOf(fix.start.year?.toString().orEmpty()) }
    var season by remember { mutableStateOf((fix.start.season ?: 1).toString()) }
    var episode by remember { mutableStateOf(fix.start.episode?.toString().orEmpty()) }
    val result = when {
        title.isBlank() -> null
        !isSeries -> Override(title.trim(), year.toIntOrNull())
        else -> season.toIntOrNull()?.let { s -> episode.toIntOrNull()?.let { Override(title.trim(), season = s, episode = it) } }
    }
    @Composable fun number(value: String, label: String, modifier: Modifier, set: (String) -> Unit) = OutlinedTextField(
        value, { v -> set(v.filter(Char::isDigit).take(4)) }, modifier, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    AlertDialog(
        close, title = { Text("Classer ce fichier") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(fix.name, style = MaterialTheme.typography.bodySmall)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!isSeries, { isSeries = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Film") }
                    SegmentedButton(isSeries, { isSeries = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Série") }
                }
                OutlinedTextField(title, { title = it }, label = { Text(if (isSeries) "Titre de la série" else "Titre du film") }, singleLine = true)
                if (isSeries) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    number(season, "Saison", Modifier.weight(1f)) { season = it }
                    number(episode, "Épisode", Modifier.weight(1f)) { episode = it }
                } else number(year, "Année (facultatif)", Modifier.fillMaxWidth()) { year = it }
                if (corrected) TextButton({ save(null) }) { Text("Revenir au classement automatique") }
            }
        },
        confirmButton = { TextButton({ save(result) }, enabled = result != null) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}
