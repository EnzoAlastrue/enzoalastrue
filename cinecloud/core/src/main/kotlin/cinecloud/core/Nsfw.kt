package cinecloud.core

import kotlin.math.abs

/** Devine ce qui peut rester visible sans le code PIN, d'après les titres reconnus et les images. Dans le doute, on cache. */
object Nsfw {
    private val words = setOf(
        "xxx", "nsfw", "hentai", "milf", "jav", "onlyfans", "brazzers", "bangbros", "realitykings", "naughtyamerica", "blacked", "tushy",
        "xvideos", "xhamster", "xnxx", "chaturbate", "camgirl", "camgirls", "blowjob", "creampie", "gangbang",
    )
    private val split = Regex("[^\\p{L}\\d]+")

    /** Clé d'un dossier dans les choix faits à la main. */
    fun folderKey(path: String) = "d:$path"

    fun explicit(path: String) = path.lowercase().split(split).any { it in words || it.startsWith("porn") }

    /** Titre exact en plusieurs mots : TMDB suffit. Un prénom seul ressemble trop vite à un titre. */
    fun sure(title: String, meta: Meta?) = meta?.exact == true && ' ' in title.trim()

    /**
     * [metas] : fiches TMDB (nulle = inconnue de TMDB, qui ne montre pas les contenus pour adultes).
     * [looks] : nombre d'images NSFW vues par l'IA dans chaque vidéo ([MANY] au plus). Absente ou négative = pas encore vue.
     * [choices] : décisions prises à la main, vrai = caché. Une fiche passe avant son dossier, un sous-dossier avant son parent.
     */
    fun visible(lib: Library, metas: Map<String, Meta?>, looks: Map<String, Int>, choices: Map<String, Boolean>): Library {
        fun clean(f: MegaFile) = looks[f.handle] == 0
        /** Une image douteuse sur quatre arrive à des vidéos ordinaires : elle ne compte pas contre le dossier. */
        fun seenFine(f: MegaFile) = looks[f.handle].let { it != null && it in 0 until MANY }
        fun bad(f: MegaFile) = (looks[f.handle] ?: 0) >= MANY

        val total = HashMap<String, Int>()
        val fine = HashMap<String, Int>()
        fun count(f: MegaFile, ok: Boolean) { total.merge(f.folder, 1, Int::plus); if (ok) fine.merge(f.folder, 1, Int::plus) }
        lib.unsorted.forEach { count(it, seenFine(it)) }
        lib.movies.forEach { m -> m.files.forEach { count(it, seenFine(it) || (metas[m.id]?.exact == true && !bad(it))) } }
        lib.series.forEach { s -> s.files.forEach { count(it, !bad(it)) } }
        /** Dossiers sains à 90 % : une vidéo que l'IA croit sage au milieu de vidéos NSFW reste cachée. */
        fun tidy(files: List<MegaFile>) = files.map { it.folder }.distinct().let { d -> d.sumOf { fine[it] ?: 0 } * 10 >= d.sumOf { total[it] ?: 0 } * 9 }

        fun folderChoice(f: MegaFile) = generateSequence(f.folder) { p -> p.substringBeforeLast('/', "").ifEmpty { null } }
            .firstNotNullOfOrNull { choices[folderKey(it)] }
        fun shown(id: String, files: List<MegaFile>, guess: () -> Boolean): Boolean {
            val hidden = choices[id] ?: files.mapNotNull(::folderChoice).ifEmpty { null }?.any { it }
            return if (hidden != null) !hidden else guess() && files.none { explicit(it.path) }
        }
        return lib.keep(
            movie = { m ->
                val meta = metas[m.id]
                val found = meta?.year
                val known = meta?.exact == true && m.year != null && found != null && abs(m.year - found) <= 1
                shown(m.id, m.files) { known && sure(m.title, meta) || (m.files.all(::clean) || known && m.files.none(::bad)) && tidy(m.files) }
            },
            show = { s ->
                val meta = metas[s.id]
                shown(s.id, s.files) {
                    when {
                        sure(s.title, meta) -> true
                        s.files.any(::bad) -> false
                        s.files.any(::clean) -> meta?.exact == true || tidy(s.files)
                        else -> !(s.id in metas && meta == null) && tidy(s.files)
                    }
                }
            },
            video = { f -> shown(f.handle, listOf(f)) { clean(f) && tidy(listOf(f)) } },
        )
    }

    /** À partir de ce nombre d'images NSFW, le doute n'est plus permis. */
    const val MANY = 2
}
