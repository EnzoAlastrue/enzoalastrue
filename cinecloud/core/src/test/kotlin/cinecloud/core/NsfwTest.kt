package cinecloud.core

import kotlin.test.*

class NsfwTest {
    private fun f(path: String) = MegaFile(path, path, 1, "")
    private fun meta(title: String, year: Int? = null, exact: Boolean = true) = Meta(1, title, year, "", null, null, 0.0, exact)

    /** Chemins encore visibles sans le code. */
    private fun seen(paths: List<String>, metas: Map<String, Meta?> = emptyMap(), looks: Map<String, Int> = emptyMap(), choices: Map<String, Boolean> = emptyMap()) =
        Nsfw.visible(Library.build(paths.map(::f)), metas, looks, choices).videos.map { it.path }.toSet()

    @Test fun `avant l'analyse, seules les series rangees sont visibles`() {
        val shows = listOf("Séries/Dark/Dark.S01E01.mkv", "Animes/Naruto/[Team] Naruto - Ep 03.mp4")
        val rest = listOf("Actrices/Anna/video 1.mp4", "Actrices/Anna/video 2.mp4", "vrac.mp4", "clip 1080p.mp4")
        assertEquals(shows.toSet(), seen(shows + rest))
        assertEquals(shows.toSet(), seen(shows + rest, mapOf("s:dark" to meta("Dark"), "s:naruto" to meta("ナルト", exact = false))))
        // Une image douteuse ne suffit ni à montrer ni à condamner une série.
        assertEquals(shows.toSet(), seen(shows + rest, looks = mapOf(shows[1] to 1, rest[0] to -1, rest[2] to 1)))
    }

    @Test fun `l'IA montre les videos sages, meme inconnues de TMDB`() {
        val kids = (1..10).map { "Dessins animés/film $it.mp4" }
        val acts = (1..10).map { "Actrices/Anna/$it.mp4" }
        val looks = kids.associateWith { 0 } + acts.associateWith { 2 }
        assertEquals(kids.toSet(), seen(kids + acts, looks = looks))
        // Une seule vidéo signalée par erreur ne cache pas tout le dossier…
        assertEquals(kids.drop(1).toSet(), seen(kids + acts, looks = looks + (kids[0] to 2)))
        // Image douteuse par-ci par-là : ces vidéos-là sont cachées, pas leurs voisines.
        assertEquals(kids.drop(3).toSet(), seen(kids + acts, looks = looks + kids.take(3).associateWith { 1 }))
        // … et une seule crue sage ne sort pas du sien.
        assertEquals(kids.toSet(), seen(kids + acts, looks = looks + (acts[0] to 0)))
        // Animé sans fiche TMDB.
        val odd = listOf("A/Truc.S01E01.mkv", "A/Truc.S01E02.mkv")
        assertEquals(emptySet(), seen(odd, mapOf("s:truc" to null)))
        assertEquals(odd.toSet(), seen(odd, mapOf("s:truc" to null), mapOf(odd[0] to 0)))
        assertEquals(emptySet(), seen(odd, looks = mapOf(odd[0] to 2)))
    }

    @Test fun `mot explicite ou faux episode`() {
        val bad = listOf("Hentai/Truc/Truc.S01E01.mkv", "B/Dark.XXX.S01E01.mkv", "PornHub/Dark.S01E02.mkv")
        assertEquals(emptySet(), seen(bad, looks = bad.associateWith { 0 }))
        // Un « épisode » au milieu de vidéos NSFW, même si une série porte ce prénom.
        val mixed = listOf("Actrices/Anna/Anna ep 2.mp4", "Actrices/Anna/a.mp4", "Actrices/Anna/b.mp4")
        assertEquals(emptySet(), seen(mixed, mapOf("s:anna" to meta("Anna"))))
        assertEquals(emptySet(), seen(mixed, mapOf("s:anna" to meta("Anna")), mixed.associateWith { 2 }))
        // Un titre exact en plusieurs mots suffit, même en vrac ou avec des scènes osées.
        val loose = listOf("Breaking.Bad.S01E01.mkv", "a.mp4", "b.mp4")
        assertEquals(setOf(loose[0]), seen(loose, mapOf("s:breakingbad" to meta("Breaking Bad")), loose.associateWith { 2 }))
    }

    @Test fun `films si titre et annee collent, sinon l'IA decide`() {
        val p = listOf("Films/Heat.1995.mkv")
        val heat = "m:heat:1995"
        assertEquals(p.toSet(), seen(p, mapOf(heat to meta("Heat", 1995))))
        assertEquals(emptySet(), seen(p, mapOf(heat to meta("Heat", 1995)), mapOf(p[0] to 2)))
        for (m in listOf(emptyMap(), mapOf(heat to meta("Heat", 2013)), mapOf(heat to meta("Heat 2", 1995, exact = false)))) {
            assertEquals(emptySet(), seen(p, m))
            assertEquals(p.toSet(), seen(p, m, mapOf(p[0] to 0)))
        }
        assertEquals(emptySet(), seen(listOf("Films/Anna.1080p.mkv"), mapOf("m:anna:" to meta("Anna", 2019))))
    }

    @Test fun `choix a la main`() {
        val p = listOf("Perso/Vacances/mer.mp4", "Perso/Autre/x.mp4", "Séries/Dark/Dark.S01E01.mkv")
        assertEquals(p.toSet(), seen(p, choices = mapOf("d:Perso" to false)))
        assertEquals(setOf(p[0], p[2]), seen(p, choices = mapOf("d:Perso" to false, "d:Perso/Autre" to true)))
        assertEquals(emptySet(), seen(p, choices = mapOf("s:dark" to true)))
        assertEquals(setOf(p[2]), seen(p, mapOf("s:dark" to null), choices = mapOf("d:Séries" to true, "s:dark" to false)))
        assertEquals(setOf(p[2]), seen(p, choices = mapOf("d:Per" to false))) // « Per » n'est pas « Perso »
    }

    @Test fun `les sous-titres d'une serie visible restent trouvables`() {
        val lib = Nsfw.visible(Library.build(listOf(f("D/Dark.S01E01.mkv"), f("D/Dark.S01E01.fr.srt"), f("X/a.mp4"))), emptyMap(), emptyMap(), emptyMap())
        assertEquals(listOf("D/Dark.S01E01.fr.srt"), lib.subtitles(lib.videos.single()).map { it.path })
        assertNull(lib.find("X/a.mp4"))
    }
}
