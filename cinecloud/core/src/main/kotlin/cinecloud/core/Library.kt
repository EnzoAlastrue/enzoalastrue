package cinecloud.core

import kotlinx.serialization.Serializable

/** Correction faite à la main. [season]/[episode] nuls = film. */
@Serializable
data class Override(val title: String, val year: Int? = null, val season: Int? = null, val episode: Int? = null)

data class Movie(val id: String, val title: String, val year: Int?, val files: List<MegaFile>)
data class Episode(val season: Int, val number: Int, val files: List<MegaFile>)
data class Series(val id: String, val title: String, val episodes: List<Episode>) {
    val seasons get() = episodes.map { it.season }.distinct()
    val files get() = episodes.flatMap { it.files }
}

/** La vidéothèque. Les `files` d'un film ou épisode sont ses versions, la plus lourde d'abord. */
class Library private constructor(
    val movies: List<Movie>, val series: List<Series>, val unsorted: List<MegaFile>, private val all: List<MegaFile>,
) {
    /** Vidéos ni film ni série, par dossier. */
    val videoFolders by lazy { Folder.tree(unsorted, { it.folder }) }
    val movieFolders by lazy {
        Folder.tree(movies, { it.files[0].folder }, flatten = { m, name ->
            val p = NameParser.parse("$name.mkv")
            p is Parsed.Movie && NameParser.normalize(p.title) == NameParser.normalize(m.title)
        })
    }

    /** La même vidéothèque, réduite à ce que les trois filtres gardent. */
    fun keep(movie: (Movie) -> Boolean, show: (Series) -> Boolean, video: (MegaFile) -> Boolean): Library {
        val m = movies.filter(movie)
        val s = series.filter(show)
        val u = unsorted.filter(video)
        val kept = (m.flatMap { it.files } + s.flatMap { it.files } + u).mapTo(HashSet()) { it.handle }
        return Library(m, s, u, all.filter { it.handle in kept || !NameParser.isVideo(it.name) })
    }

    fun next(series: Series, current: Episode): Episode? =
        series.episodes.getOrNull(series.episodes.indexOf(current) + 1)

    /** Toutes les vidéos, les plus récentes d'abord. */
    val videos by lazy { all.filter { NameParser.isVideo(it.name) }.sortedByDescending { it.added } }
    private val byHandle by lazy { all.associateBy { it.handle } }
    private val movieByHandle by lazy { movies.flatMap { m -> m.files.map { it.handle to m } }.toMap() }

    fun find(handle: String): MegaFile? = byHandle[handle]

    /** Série et épisode auxquels appartient un fichier. */
    fun episodeOf(handle: String): Pair<Series, Episode>? {
        for (s in series) for (e in s.episodes) if (e.files.any { it.handle == handle }) return s to e
        return null
    }

    fun movieOf(handle: String): Movie? = movieByHandle[handle]

    /** Sous-titres séparés : même dossier, même début de nom. */
    fun subtitles(video: MegaFile): List<MegaFile> {
        val base = video.name.substringBeforeLast('.')
        return all.filter {
            it.folder == video.folder && NameParser.isSubtitle(it.name) &&
                (it.name.substringBeforeLast('.') == base || it.name.startsWith("$base."))
        }
    }

    companion object {
        /** [knownMovies] : fichiers incertains que TMDB a reconnus comme films. */
        fun build(files: List<MegaFile>, overrides: Map<String, Override> = emptyMap(), knownMovies: Set<String> = emptySet()): Library {
            val movies = mutableListOf<Triple<String, Int?, MegaFile>>()
            val episodes = mutableListOf<Pair<Parsed.Episode, MegaFile>>()
            val unsorted = mutableListOf<MegaFile>()
            for (f in files.filter { NameParser.isVideo(it.name) }) {
                val o = overrides[f.handle]
                if (o != null) {
                    if (o.episode != null) episodes += Parsed.Episode(o.title, o.season ?: 1, o.episode) to f
                    else movies += Triple(o.title, o.year, f)
                    continue
                }
                when (val p = NameParser.parse(f.path)) {
                    is Parsed.Episode -> episodes += p to f
                    is Parsed.Movie ->
                        if (p.sure || f.handle in knownMovies) movies += Triple(p.title, p.year, f) else unsorted += f
                }
            }
            fun key(title: String) = NameParser.normalize(title).ifEmpty { title }
            fun versions(l: List<MegaFile>) = l.sortedByDescending { it.size }
            return Library(
                movies.groupBy { "m:${key(it.first)}:${it.second ?: ""}" }
                    .map { (id, l) -> Movie(id, l[0].first, l[0].second, versions(l.map { it.third })) }
                    .sortedBy { NameParser.normalize(it.title) },
                episodes.groupBy { "s:${key(it.first.series)}" }.map { (id, l) ->
                    Series(id, l[0].first.series, l.groupBy { it.first.season to it.first.episode }
                        .map { (k, v) -> Episode(k.first, k.second, versions(v.map { it.second })) }
                        // Saison 0 (bonus) à la fin.
                        .sortedWith(compareBy({ if (it.season == 0) Int.MAX_VALUE else it.season }, { it.number })))
                }.sortedBy { NameParser.normalize(it.title) },
                unsorted.sortedBy { it.name.lowercase() },
                files,
            )
        }
    }
}
