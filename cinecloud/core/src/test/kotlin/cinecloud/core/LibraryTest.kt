package cinecloud.core

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import kotlin.test.*

class LibraryTest {
    private fun ep(s: String, a: Int, b: Int) = Parsed.Episode(s, a, b)
    private fun film(t: String, y: Int?, sure: Boolean = true) = Parsed.Movie(t, y, sure)

    @Test fun noms() {
        val cases = mapOf(
            "Dark.S01E03.mkv" to ep("Dark", 1, 3),
            "Séries/Dark (2017)/Saison 2/Dark.2x05.FRENCH.720p.mkv" to ep("Dark", 2, 5),
            "Breaking Bad/Saison 1/03 - Titre.mkv" to ep("Breaking Bad", 1, 3),
            "Breaking Bad/S02/Breaking Bad - 07.mkv" to ep("Breaking Bad", 2, 7),
            "Séries/Lupin/Épisode 4.mp4" to ep("Lupin", 1, 4),
            "Kaamelott Saison 3 Episode 12.avi" to ep("Kaamelott", 3, 12),
            "One Piece/[Fansub] One Piece E1071 VOSTFR 1080p.mkv" to ep("One Piece", 1, 1071),
            "The.Office.US.S03E10-E11.1080p.WEB-DL.mkv" to ep("The Office US", 3, 10),
            "Friends.S01.MULTI.1080p/S01E02.mkv" to ep("Friends", 1, 2),
            "Inception.2010.1080p.BluRay.x264-GRP.mkv" to film("Inception", 2010),
            "1917.2019.MULTi.1080p.mkv" to film("1917", 2019),
            "1917.1080p.mkv" to film("1917", null),
            "Blade.Runner.2049.2017.UHD.mkv" to film("Blade Runner 2049", 2017),
            "2012 (2009).avi" to film("2012", 2009),
            "The French Dispatch (2021).mkv" to film("The French Dispatch", 2021),
            "Le Dîner de Cons FRENCH DVDRip.avi" to film("Le Dîner de Cons", null),
            "[ Torrent ] Matrix.1999.1920x1080.mkv" to film("Matrix", 1999),
            "Films/Amélie.mp4" to film("Amélie", null),
            "Films/Alien (1979)/movie.mkv" to film("Alien", 1979),
            "Spider-Man.No.Way.Home.2021.TRUEFRENCH.mkv" to film("Spider-Man No Way Home", 2021),
            "vacances.mp4" to film("vacances", null, sure = false),
            "Se7en.1995.mkv" to film("Se7en", 1995),
            "E.T. (1982).mkv" to film("E T", 1982),
        )
        for ((path, expected) in cases) assertEquals(expected, NameParser.parse(path), path)
    }

    private fun f(h: String, path: String, size: Long = 1) = MegaFile(h, path, size, "")

    @Test fun videotheque() {
        val files = listOf(
            f("a", "Dark.S01E10.mkv"), f("b", "dark/Dark.S01E02.mkv"), f("c", "DARK S02E01.mkv"), f("d", "Dark.S00E01.mkv"),
            f("e", "Heat.1995.720p.mkv", 5), f("g", "HD/Heat (1995).mkv", 9), f("h", "vacances.mp4"), f("i", "notes.txt"),
            f("j", "Dark.S01E10.fr.srt"), f("k", "Dark.S01E10.srt"), f("l", "Dark.S01E1.srt"),
        )
        val lib = Library.build(files)
        val dark = lib.series.single()
        assertEquals(listOf(1 to 2, 1 to 10, 2 to 1, 0 to 1), dark.episodes.map { it.season to it.number })
        assertEquals("c", lib.next(dark, dark.episodes[1])!!.files[0].handle)
        assertNull(lib.next(dark, dark.episodes.last()))
        assertEquals(listOf("g", "e"), lib.movies.single().files.map { it.handle })
        assertEquals(listOf("h"), lib.unsorted.map { it.handle })
        assertEquals(setOf("j", "k"), lib.subtitles(files[0]).map { it.handle }.toSet())

        val fixed = Library.build(files, mapOf("h" to Override("Dark", season = 2, episode = 2)))
        assertTrue(fixed.unsorted.isEmpty())
        assertEquals(5, fixed.series.single().episodes.size)
        assertEquals(1, Library.build(files, knownMovies = setOf("h")).movies.count { it.title == "vacances" })
    }

    @Test fun `dossiers par actrice`() {
        val lib = Library.build(listOf(
            f("a", "Videos/Actrices/Zoé/un.mp4"), f("b", "Videos/Actrices/Zoé/HD/deux.mp4"), f("c", "Videos/Actrices/Anna/HD/trois.mp4"),
            f("d", "Videos/Actrices/Anna/HD/quatre.mp4"), f("e", "Dark/Dark.S01E01.mkv"),
            f("m1", "Films/Heat (1995)/Heat.1995.mkv"), f("m2", "Films/Anna/Scene.2020.1080p.mp4"), f("m3", "Films/Alien.1979.mkv"),
        ))
        val v = lib.videoFolders
        assertEquals(listOf("Anna" to 2, "Zoé" to 2), v.folders.map { it.name to it.count })
        assertEquals(listOf("d", "c"), v.folders[0].items.map { it.handle }) // « HD » seul est sauté
        assertEquals(listOf("HD"), v.folders[1].folders.map { it.name })
        assertEquals("b", v.find("Videos/Actrices/Zoé/HD")!!.first.handle)
        assertEquals(3, v.all().count())
        val m = lib.movieFolders
        assertEquals(listOf("Anna"), m.folders.map { it.name })
        assertEquals(setOf("Heat", "Alien"), m.items.map { it.title }.toSet())
        assertEquals(0, Library.build(emptyList()).videoFolders.count)
    }

    @Test fun tmdb() {
        val urls = mutableListOf<String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { x ->
                urls += x.requestURI.toString()
                val body = if ("primary_release_year" in x.requestURI.query) """{"results":[]}""" else
                    """{"results":[{"id":1,"title":"Autre","overview":""},{"id":2,"title":"Le Fabuleux Destin d'Amélie Poulain","original_title":"Amelie","overview":"Résumé","poster_path":"/p.jpg","backdrop_path":null,"vote_average":7.9,"release_date":"2001-04-25"}]}"""
                val b = body.toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) }
            }
            start()
        }
        val m = Tmdb(OkHttpClient(), "cle", "http://127.0.0.1:${s.address.port}").movie("Amélie", 2002)!!
        s.stop(0)
        assertEquals(Meta(2, "Le Fabuleux Destin d'Amélie Poulain", 2001, "Résumé", "/p.jpg", null, 7.9, true), m)
        assertEquals(2, urls.size)
        assertTrue(urls.all { "language=fr-FR" in it && "api_key=cle" in it })
    }
}
