package cinecloud.core

/** Un dossier du cloud, réduit aux éléments qui nous intéressent. */
class Folder<T>(val path: String, val name: String, val folders: List<Folder<T>>, val items: List<T>) {
    val count: Int = items.size + folders.sumOf { it.count }

    /** Élément qui sert de couverture. */
    val first: T get() = items.firstOrNull() ?: folders.first().first

    fun find(path: String): Folder<T>? =
        if (path == this.path) this else folders.firstNotNullOfOrNull { it.find(path) }

    fun all(): Sequence<Folder<T>> = folders.asSequence().flatMap { sequenceOf(it) + it.all() }

    /** Ce dossier et tous ses sous-dossiers, à plat. */
    fun everything(): List<T> = items + folders.flatMap { it.everything() }

    companion object {
        /**
         * Range [items] selon leur dossier. Un dossier qui ne contient qu'un sous-dossier est sauté, pour arriver plus
         * vite aux vidéos. [flatten] : remonte un dossier ne contenant que cet élément (« Heat (1995)/Heat.mkv »).
         */
        fun <T> tree(items: List<T>, folderOf: (T) -> String, flatten: (T, String) -> Boolean = { _, _ -> false }): Folder<T> {
            fun build(path: String, name: String, inside: List<Pair<List<String>, T>>): Folder<T> {
                val here = inside.filter { it.first.isEmpty() }.map { it.second }.toMutableList()
                val folders = inside.filter { it.first.isNotEmpty() }.groupBy { it.first[0] }.mapNotNull { (n, l) ->
                    val f = build(if (path.isEmpty()) n else "$path/$n", n, l.map { it.first.drop(1) to it.second })
                    if (f.count == 1 && flatten(f.first, n)) { here += f.first; null } else f
                }.sortedBy { NameParser.normalize(it.name) }
                val only = folders.singleOrNull()
                return if (here.isEmpty() && only != null) Folder(path, name, only.folders, only.items) else Folder(path, name, folders, here)
            }
            return build("", "", items.map { i -> folderOf(i).split('/').filter { it.isNotEmpty() } to i })
        }
    }
}
