package cinecloud.core

import java.text.Normalizer
import java.time.Year

sealed interface Parsed {
    /** [sure] est faux quand rien, dans le nom ou le dossier, n'indique vraiment un film. */
    data class Movie(val title: String, val year: Int?, val sure: Boolean) : Parsed
    data class Episode(val series: String, val season: Int, val episode: Int) : Parsed
}

/** Devine film / épisode à partir du chemin d'un fichier. */
object NameParser {
    private val videoExt = setOf("mkv", "mp4", "m4v", "avi", "mov", "wmv", "flv", "webm", "ts", "m2ts", "mts", "mpg", "mpeg", "vob", "ogv", "3gp", "divx")
    private val subtitleExt = setOf("srt", "ass", "ssa", "vtt", "sub")

    private val i = RegexOption.IGNORE_CASE
    private val sXeY = Regex("(?<![a-z0-9])s(\\d{1,2})[ ._-]*e(?:p)?[ ._-]*(\\d{1,4})(?!\\d)", i)
    private val nXm = Regex("(?<![a-z0-9])(\\d{1,2})x(\\d{2,3})(?![a-z0-9])", i)
    private val words = Regex("(?:saison|season)[ ._-]*(\\d{1,2}).*?(?:[ée]pisode|ep|e)[ ._-]*(\\d{1,4})(?!\\d)", i)
    private val episodeOnly = Regex("(?<![\\p{L}\\d])(?:[ée]pisode|ep|e)[ ._-]*(\\d{1,4})(?![\\p{L}\\d])", i)
    private val seasonFolder = Regex("(?<![\\p{L}\\d])(?:saison|season|s)[ ._-]*(\\d{1,2})(?!\\d)", i)
    private val leadingNumber = Regex("^\\s*(\\d{1,3})(?=$|[ ._-])")
    private val trailingNumber = Regex("[ ._-](\\d{1,3})\\s*$")

    private val strongTags = Regex("(\\d{3,4}[pi]|uhd|blu-?ray|brrip|bdrip|bdremux|web-?rip|web-?dl|hdtv|hdrip|dvdrip|dvdscr|hdlight|4klight|[xh]\\.?26[45]|hevc|xvid|divx|truefrench|vostfr|vff|vfq|vfi|vf2|vf|subfrench|remux|repack|hdr10\\+?|hdr|10bits?|aac|e?ac3|dts|ddp?5?|imax)", i)
    private val weakTags = Regex("(french|multi|vost|vo|web|4k|extended|unrated|proper|cam|dvd|final|integrale|intégrale|custom|directors?)", i)
    private val movieFolders = setOf("film", "films", "movie", "movies", "cinema")
    private val genericFolders = movieFolders + setOf("serie", "series", "tv", "video", "videos", "animes", "anime", "?", "mega", "telechargements", "downloads")
    private val genericNames = setOf("movie", "film", "video", "index", "")

    fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in videoExt
    fun isSubtitle(name: String) = name.substringAfterLast('.', "").lowercase() in subtitleExt

    /** Clé de comparaison : sans accents, casse ni ponctuation. */
    fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).filter { it.isLetterOrDigit() }

    fun parse(path: String): Parsed {
        val folders = path.split('/').dropLast(1)
        val name = path.substringAfterLast('/').substringBeforeLast('.').let(::stripPrefix)

        for (re in listOf(sXeY, nXm, words)) re.find(name)?.let { m ->
            return episode(name.substring(0, m.range.first), folders, m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        val season = folders.lastOrNull()?.let { seasonFolder.find(it) }?.groupValues?.get(1)?.toInt()
        episodeOnly.find(name)?.let { m ->
            return episode(name.substring(0, m.range.first), folders, season ?: 1, m.groupValues[1].toInt())
        }
        if (season != null) {
            leadingNumber.find(name)?.let { return episode("", folders, season, it.groupValues[1].toInt()) }
            trailingNumber.find(name)?.let { return episode(name.substring(0, it.range.first), folders, season, it.groupValues[1].toInt()) }
        }

        val inMovies = folders.any { normalize(it) in movieFolders }
        val own = title(name)
        if (normalize(own.title) in genericNames && folders.isNotEmpty() && normalize(folders.last()) !in genericFolders) {
            val f = title(stripPrefix(folders.last()))
            return Parsed.Movie(f.title, f.year, inMovies || f.year != null || f.tagged)
        }
        return Parsed.Movie(own.title.ifBlank { name }, own.year, inMovies || own.year != null || own.tagged)
    }

    private fun episode(before: String, folders: List<String>, season: Int, episode: Int): Parsed {
        val fromName = seriesTitle(before)
        val fromFolder = folders.asReversed().asSequence()
            .filter { normalize(it) !in genericFolders }.map(::seriesTitle).firstOrNull { it.isNotBlank() }
        return Parsed.Episode(fromName.ifBlank { fromFolder ?: "Série inconnue" }, season, episode)
    }

    private fun seriesTitle(raw: String): String {
        val cut = seasonFolder.find(raw)?.let { raw.substring(0, it.range.first) } ?: raw
        return title(stripPrefix(cut)).title
    }

    private fun stripPrefix(s: String) =
        s.replace(Regex("^\\s*\\[[^\\]]*]\\s*"), "").replace(Regex("^\\s*www\\.[^ ]+\\s*-\\s*", i), "")

    private class Title(val title: String, val year: Int?, val tagged: Boolean)

    private fun title(raw: String): Title {
        val tokens = raw.replace(Regex("[._()\\[\\]{}]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }
        val maxYear = Year.now().value + 1
        fun isTag(k: Int) = tokens.getOrNull(k)?.let { strongTags.matches(it.substringBefore('-')) || strongTags.matches(it) } == true
        fun isWeak(k: Int) = tokens.getOrNull(k)?.let { weakTags.matches(it) } == true
        val tag = tokens.indices.firstOrNull { k ->
            k > 0 && (isTag(k) || (isWeak(k) && (k == tokens.lastIndex || isTag(k + 1) || isWeak(k + 1))))
        }
        fun year(range: IntRange) = range.lastOrNull { k ->
            k > 0 && tokens[k].length == 4 && tokens[k].toIntOrNull()?.let { it in 1900..maxYear } == true
        }
        val yearAt = year(0 until (tag ?: tokens.size)) ?: tag?.let { year(it until tokens.size) }
        val end = minOf(yearAt ?: tokens.size, tag ?: tokens.size)
        val text = tokens.take(end).joinToString(" ").trim(' ', '-', '_', ',')
        return Title(text, yearAt?.let { tokens[it].toInt() }, tag != null)
    }
}
