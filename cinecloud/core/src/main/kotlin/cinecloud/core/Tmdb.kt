package cinecloud.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

@Serializable
data class Meta(
    val tmdbId: Int, val title: String, val year: Int?, val overview: String,
    val poster: String?, val backdrop: String?, val rating: Double, val exact: Boolean,
)

@Serializable
data class EpisodeMeta(val number: Int, val title: String, val overview: String, val still: String?)

/** Affiches et résumés en français. Accepte une clé v3 ou un jeton v4. */
class Tmdb(private val http: OkHttpClient, private val key: String, private val base: String = "https://api.themoviedb.org/3") {
    fun movie(title: String, year: Int?): Meta? =
        search("movie", title, year?.let { "primary_release_year" to it }) ?: year?.let { search("movie", title, null) }

    fun series(title: String): Meta? = search("tv", title, null)

    fun season(seriesId: Int, season: Int): List<EpisodeMeta> =
        get("tv/$seriesId/season/$season")["episodes"]?.jsonArray.orEmpty().map { it.jsonObject }.mapNotNull { e ->
            EpisodeMeta(e["episode_number"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
                e.str("name").orEmpty(), e.str("overview").orEmpty(), e.str("still_path"))
        }

    private fun search(kind: String, title: String, extra: Pair<String, Int>?): Meta? {
        val results = get("search/$kind", "query" to title, extra?.let { it.first to it.second.toString() })["results"]
            ?.jsonArray.orEmpty().map { it.jsonObject }
        val wanted = NameParser.normalize(title)
        fun exact(o: JsonObject) = listOf("title", "original_title", "name", "original_name")
            .any { k -> o.str(k)?.let(NameParser::normalize) == wanted }
        val o = results.firstOrNull(::exact) ?: results.firstOrNull() ?: return null
        return Meta(
            tmdbId = o["id"]!!.jsonPrimitive.int,
            title = o.str("title") ?: o.str("name") ?: title,
            year = (o.str("release_date") ?: o.str("first_air_date"))?.take(4)?.toIntOrNull(),
            overview = o.str("overview").orEmpty(), poster = o.str("poster_path"), backdrop = o.str("backdrop_path"),
            rating = o["vote_average"]?.jsonPrimitive?.doubleOrNull ?: 0.0, exact = exact(o),
        )
    }

    private fun get(path: String, vararg params: Pair<String, String>?): JsonObject {
        val v4 = key.startsWith("ey")
        val url = "$base/$path".toHttpUrl().newBuilder().addQueryParameter("language", "fr-FR").apply {
            params.filterNotNull().forEach { addQueryParameter(it.first, it.second) }
            if (!v4) addQueryParameter("api_key", key)
        }.build()
        val req = Request.Builder().url(url).apply { if (v4) header("Authorization", "Bearer $key") }.build()
        http.newCall(req).execute().use {
            if (it.code == 401) throw BadKey()
            if (!it.isSuccessful) throw IOException("TMDB répond ${it.code}")
            return Json.parseToJsonElement(it.body!!.string()).jsonObject
        }
    }

    class BadKey : IOException("Clé TMDB refusée.")

    companion object { fun image(path: String, width: Int) = "https://image.tmdb.org/t/p/w$width$path" }
}
