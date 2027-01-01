package cinecloud.app

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import cinecloud.core.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp")
class AppTest {
    @get:Rule val rule = createComposeRule()

    private fun f(h: String, path: String) = MegaFile(h, path, 2_000_000_000, "")
    private val lib = Library.build(listOf(f("a", "Dark.S01E01.mkv"), f("b", "Dark.S01E02.mkv"), f("c", "Heat.1995.mkv"), f("d", "vacances.mp4")))
    private fun state(vararg p: Pair<String, Progress>) =
        State(loaded = true, loggedIn = true, all = lib, data = UserData(progress = p.toMap()))
    private fun vault() = Vault(Files.createTempDirectory("v").toFile()) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }

    @Test fun `reprendre propose le suivant apres un episode fini`() {
        val s = state("a" to Progress(95, 100, 2), "c" to Progress(600_000, 6_000_000, 1))
        assertEquals(listOf("b" to "S1 É2", "c" to ""), s.resume.map { it.file.handle to it.subtitle })
        assertEquals(emptyList(), state("b" to Progress(100, 100, 1)).resume)
    }

    @Test fun `coffre chiffre et tolere un fichier abime`() {
        val dir = Files.createTempDirectory("v").toFile()
        val v = Vault(dir) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        v.write("session", "secret-é")
        assertEquals("secret-é", v.read("session"))
        val raw = dir.resolve("session.bin")
        assertFalse("secret" in raw.readText(Charsets.ISO_8859_1))
        raw.writeBytes(ByteArray(5))
        assertNull(v.read("session"))
        assertNull(v.read("absent"))
    }

    @Test fun `dossiers, retour et recherche`() {
        val files = (1..40).flatMap { a -> (1..3).map { f("$a-$it", "Actrices/Nom %02d/video $it.mp4".format(a)) } } +
            listOf(f("m1", "Films/Anna/Scene.2020.1080p.mp4"), f("m2", "Films/Anna/Autre.2021.1080p.mp4"), f("m3", "Films/Heat.1995.mkv"))
        val s = State(loaded = true, loggedIn = true, all = Library.build(files))
        val played = mutableListOf<String>()
        rule.setContent { view = LocalView.current; AppTheme { Surface { Root(s, Repo(vault(), "http://127.0.0.1:1/")) { played += it.handle } } } }
        rule.onNodeWithText("Vidéos").performClick()
        shot("dossiers")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        rule.onNodeWithText("Nom 31").performClick()
        rule.onNodeWithText("video 2.mp4").performClick()
        assertEquals(listOf("31-2"), played)
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithText("Nom 31").assertIsDisplayed() // la position est gardée
        rule.onNodeWithText("Films").performClick()
        rule.onNodeWithText("2 films").assertIsDisplayed()
        shot("films")
        rule.onNodeWithText("Anna").performClick()
        rule.onAllNodesWithText("Scene")[0].assertIsDisplayed()
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithContentDescription("Rechercher").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("nom 12")
        rule.waitUntil(5000) { rule.onAllNodesWithText("Nom 12").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Nom 12").performClick()
        rule.onNodeWithText("video 1.mp4").assertIsDisplayed()
    }

    private var view: android.view.View? = null

    /** Image de l'écran dans build/captures, pour vérifier l'allure à l'œil. */
    private fun shot(name: String) = rule.runOnIdle {
        val v = view!!
        val image = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(image))
        val out = java.io.File("build/captures").apply { mkdirs() }.resolve("$name.png")
        out.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `croix de reprendre`() {
        val closed = mutableListOf<String>()
        val s = state("b" to Progress(40_000, 100_000, 5), "c" to Progress(600_000, 6_000_000, 1))
        rule.setContent { view = LocalView.current; AppTheme { Surface { HomeTab(s, {}, {}) { closed += it.id } } } }
        shot("accueil")
        rule.onNodeWithContentDescription("Retirer Heat").performClick()
        rule.onNodeWithContentDescription("Retirer Dark").performClick()
        assertEquals(listOf(lib.movies[0].id, lib.series[0].id), closed)
        // Une série retirée revient quand on la relance.
        val id = lib.series[0].id
        assertEquals(1, s.copy(data = s.data.copy(dismissed = mapOf(id to 5L))).resume.size)
        assertEquals(2, s.copy(data = s.data.copy(dismissed = mapOf(id to 4L))).resume.size)
    }

    @Test fun `reels, likes et categories`() {
        val short = (1..5).map { MegaFile("r$it", "Actrices/Anna/court $it.mp4", 9_000_000, "", added = it.toLong(), seconds = 10 * it) }
        val files = short + listOf(MegaFile("l", "long.mp4", 9, "", seconds = 60), f("p", "sonde.mp4"), f("x", "inconnue.mp4"), f("h", "Heat.1995.mkv"))
        val repo = Repo(vault(), "http://127.0.0.1:1/")
        val library = Library.build(files)
        rule.waitUntil(5000) { repo.state.value.loaded }
        rule.setContent {
            view = LocalView.current
            val real by repo.state.collectAsState()
            AppTheme { Surface { Root(real.copy(loaded = true, loggedIn = true, all = library, durations = mapOf("p" to 59, "x" to 0)), repo) {} } }
        }
        rule.onNodeWithText("Reels").performClick()
        rule.onNodeWithContentDescription("Voir tous les reels").performClick()
        rule.onNodeWithText("0:50").assertIsDisplayed()
        rule.onNodeWithText("sonde.mp4").assertExists()
        listOf("long.mp4", "inconnue.mp4").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        rule.onAllNodesWithContentDescription("J'aime")[0].performClick()
        rule.onAllNodesWithContentDescription("Je n'aime plus").assertCountEquals(1)
        assertEquals(setOf("r5"), repo.state.value.data.likes)
        val heat = State(all = library).mark(library.movies.single())
        rule.runOnIdle { repo.toggleInList(Mark("", listOf("r1")), "Été"); repo.toggleInList(heat, "Été") }
        shot("reels")
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithText("Accueil").performClick()
        rule.onNodeWithContentDescription("Mes listes").performClick()
        shot("listes")
        rule.onNodeWithText("2 éléments").assertIsDisplayed()
        rule.onNodeWithText("Été").performClick()
        rule.onNodeWithText("court 1.mp4").assertIsDisplayed()
        rule.onAllNodesWithText("Heat")[0].performClick()
        rule.onNodeWithContentDescription("J'aime").performClick()
        assertEquals(listOf("h", "r5"), repo.state.value.data.likes.toList())
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithContentDescription("Supprimer la catégorie").performClick()
        rule.onNodeWithText("Supprimer").performClick()
        rule.onNodeWithText("Été").assertDoesNotExist()
        rule.onNodeWithContentDescription("Retour").performClick()
        shot("accueil-listes")
        assertEquals(emptyMap(), repo.state.value.data.lists)
    }

    private class FakeReel(val file: MegaFile, override val view: android.view.View) : ReelPlayer {
        override val ui = ReelUi()
        override val fraction = 0f
        var playing = false
        var released = false
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun release() { released = true; playing = false }
    }

    @Test fun `reels defilent comme sur TikTok`() {
        val files = (1..6).map { MegaFile("r$it", "Actrices/Anna/court $it.mp4", 9_000_000, "", seconds = 9 * it) }
        val repo = Repo(vault(), "http://127.0.0.1:1/")
        rule.waitUntil(5000) { repo.state.value.loaded }
        val made = mutableListOf<FakeReel>()
        rule.setContent {
            view = LocalView.current
            val context = view!!.context
            val real by repo.state.collectAsState()
            CompositionLocalProvider(LocalReelPlayers provides { f -> FakeReel(f, android.view.View(context)).also { made += it } }) {
                AppTheme { Surface { Root(real.copy(loaded = true, loggedIn = true, all = Library.build(files)), repo) {} } }
            }
        }
        fun playing() = made.filter { it.playing }.map { it.file.handle }
        rule.onNodeWithText("Reels").performClick()
        rule.waitForIdle()
        val first = playing().single()
        shot("defilement")
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        rule.waitForIdle()
        val second = playing().single()
        assertEquals(false, first == second)
        assertEquals(true, made.first { it.file.handle == first }.released)
        // Une touche met en pause, une autre relance ; deux touches rapides aiment sans jamais retirer.
        val pager = rule.onNode(hasScrollToIndexAction())
        pager.performTouchInput { click(center) }
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(emptyList(), playing())
        pager.performTouchInput { click(center) }
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(listOf(second), playing())
        repeat(2) { pager.performTouchInput { doubleClick(center) }; rule.mainClock.advanceTimeBy(1000) }
        assertEquals(setOf(second), repo.state.value.data.likes)
        // Coupure de réseau : on peut réessayer sur place.
        val broken = made.last { it.playing }
        rule.runOnIdle { broken.ui.offline = true; broken.ui.failed = true; broken.playing = false }
        rule.onNodeWithText("Réessayer").performClick()
        rule.waitForIdle()
        assertEquals(listOf(second), playing())
        rule.runOnIdle { broken.ui.failed = false }
        // Choisir dans la grille lance cette vidéo-là, et changer d'onglet arrête tout.
        rule.onNodeWithContentDescription("Voir tous les reels").performClick()
        rule.waitForIdle()
        assertEquals(emptyList(), playing())
        rule.onNodeWithText("court 6.mp4").performClick()
        rule.waitForIdle()
        assertEquals(listOf("r6"), playing())
        rule.onNodeWithText("Accueil").performClick()
        rule.waitForIdle()
        assertEquals(true, made.all { it.released })
    }

    @Test fun `ordre des reels stable`() {
        val all = (1..30).map { f("$it", "$it.mp4") }
        val order = ReelOrder()
        val first = order.update(all.take(20))
        assertEquals(all.take(20).toSet(), first.toSet())
        val more = order.update(all.drop(1))
        assertEquals(first - all[0], more.take(19))
        assertEquals(all.drop(20).toSet(), more.drop(19).toSet())
    }

    @Test fun `likes et categories survivent au redemarrage`() {
        val dir = Files.createTempDirectory("v").toFile()
        fun open() = Repo(Vault(dir) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }, "http://127.0.0.1:1/").also { r -> rule.waitUntil(5000) { r.state.value.loaded } }
        val first = open()
        first.toggleLike(Mark("", listOf("a", "a2")))
        first.toggleInList(Mark("", listOf("b")), "À revoir")
        first.setDuration(f("a", "a.mp4"), 12)
        rule.waitUntil(8000) { dir.resolve("durees.bin").exists() }
        val again = open()
        assertEquals(setOf("a"), again.state.value.data.likes)
        assertEquals(mapOf("À revoir" to setOf("b")), again.state.value.data.lists)
        assertEquals(12, again.state.value.durations["a"])
        assertEquals(true, again.knowsDuration(f("a", "a.mp4")))
        again.toggleLike(Mark("", listOf("a2", "a"))) // une autre version du même film
        assertEquals(emptySet(), again.state.value.data.likes)
    }

    @Test fun `sauvegarde puis restauration`() {
        fun fresh() = Repo(vault(), "http://127.0.0.1:1/").also { r -> rule.waitUntil(5000) { r.state.value.loaded } }
        val old = fresh()
        old.setTmdbKey("cle-secrete")
        old.toggleLike(Mark("", listOf("a")))
        old.toggleInList(Mark("", listOf("a")), "Été")
        old.setOverride(listOf("x"), Override("Heat", 1995))
        old.setProgress("a", 50_000, 100_000)
        val text = old.backup()
        assertFalse("cle-secrete" in text)
        val new = fresh()
        new.toggleLike(Mark("", listOf("b")))
        new.toggleInList(Mark("", listOf("b")), "Été")
        assertEquals(true, new.restore(text))
        val d = new.state.value.data
        assertEquals(setOf("a", "b"), d.likes)
        assertEquals(mapOf("Été" to setOf("a", "b")), d.lists)
        assertEquals(Override("Heat", 1995), d.overrides["x"])
        assertEquals(50_000, d.progress["a"]?.position)
        for (bad in listOf("", "{}", "[1]", "n'importe quoi")) assertFalse(new.restore(bad))
        assertEquals(d, new.state.value.data)
    }

    @Test fun `reglages`() {
        rule.setContent { view = LocalView.current; AppTheme { Surface { Root(state(), Repo(vault(), "http://127.0.0.1:1/")) {} } } }
        rule.onNodeWithContentDescription("Réglages").performClick()
        rule.onNodeWithText("Sauvegarder").assertHasClickAction()
        rule.onNodeWithText("Restaurer").assertHasClickAction()
        shot("reglages")
    }

    private fun profiles(dir: java.io.File) = Profiles(dir, { d -> Vault(d) { SecretKeySpec(ByteArray(32) { 7 }, "AES") } }, "http://127.0.0.1:1/") { _, _ -> null }
        .also { p -> rule.waitUntil(5000) { p.state.value.loaded } }

    @Test fun `le compte d'avant devient le premier profil, les autres sont separes`() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("p").toFile()
        val old = Repo(Vault(dir) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }, "http://127.0.0.1:1/")
        rule.waitUntil(5000) { old.state.value.loaded }
        old.toggleLike(Mark("", listOf("a")))
        old.setTmdbKey("cle")
        rule.waitUntil(5000) { dir.resolve("data.bin").exists() }
        Thread.sleep(300)
        old.close()

        val all = profiles(dir)
        assertEquals(listOf(Profile(Profiles.FIRST, "Moi")), all.state.value.list)
        rule.waitUntil(5000) { all.state.value.current?.repo?.state?.value?.loaded == true } // seul : ouvert directement
        assertEquals(setOf("a"), all.state.value.current!!.repo.state.value.data.likes)

        all.add("Anna", 2)
        val anna = all.state.value.current!!
        rule.waitUntil(5000) { anna.repo.state.value.loaded }
        assertEquals("cle", anna.repo.state.value.data.tmdbKey)
        assertEquals(emptySet(), anna.repo.state.value.data.likes)
        anna.repo.toggleLike(Mark("", listOf("z")))
        assertEquals(setOf("a"), all.run { open(Profiles.FIRST); state.value.current!!.repo.state.value.data.likes })
        all.edit(Profiles.FIRST, "Enzo", 1)
        rule.waitUntil(5000) { all.state.value.list[0].name == "Enzo" && dir.resolve("profils/${anna.id}/data.bin").exists() }
        Thread.sleep(300)

        // Au lancement suivant : on demande qui regarde.
        dir.resolve("profils/orphelin").mkdirs()
        val again = profiles(dir)
        assertEquals(listOf("Enzo" to 1, "Anna" to 2), again.state.value.list.map { it.name to it.color })
        assertNull(again.state.value.current)
        assertFalse(dir.resolve("profils/orphelin").exists())
        again.open(anna.id)
        rule.waitUntil(5000) { again.state.value.current!!.repo.state.value.loaded }
        assertEquals(setOf("z"), again.state.value.current!!.repo.state.value.data.likes)
        again.restart()
        assertNull(again.state.value.current)

        // Supprimer l'un ne touche pas à l'autre, dans les deux sens.
        again.remove(anna.id).join()
        assertFalse(dir.resolve("profils/${anna.id}").exists())
        assertEquals(true, dir.resolve("data.bin").exists())
        again.add("Zoé", 0)
        again.remove(Profiles.FIRST).join()
        assertFalse(dir.resolve("data.bin").exists())
        assertEquals(listOf("Zoé"), profiles(dir).state.value.list.map { it.name })
    }

    @Test fun `qui regarde`() {
        var list by mutableStateOf(emptyList<Profile>())
        val done = mutableListOf<String>()
        rule.setContent {
            view = LocalView.current
            AppTheme { Surface { ProfilesScreen(list, { done += "ouvre $it" }, { n, c -> done += "crée $n $c" }, { id, n, c -> done += "change $id $n $c" }) { done += "supprime $it" } } }
        }
        rule.onNodeWithText("Créer le profil").assertIsNotEnabled()
        rule.onNodeWithText("Annuler").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performTextInput(" Moi ")
        rule.onNodeWithContentDescription("Violet").performClick()
        shot("profil-nouveau")
        rule.onNodeWithText("Créer le profil").performClick()
        list = listOf(Profile("1", "Moi", 0), Profile("2", "Anna", 1), Profile("3", "Lucas", 2))
        rule.onNodeWithText("Qui regarde ?").assertIsDisplayed()
        shot("profils")
        rule.onNodeWithText("Anna").performClick()
        rule.onNodeWithText("Gérer les profils").performClick()
        rule.onNodeWithText("Lucas").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("Léo")
        rule.onNodeWithText("Enregistrer").performClick()
        rule.onNodeWithText("Moi").performClick()
        rule.onNodeWithText("Supprimer le profil").performClick()
        rule.onNodeWithText("Supprimer").performClick()
        assertEquals(listOf("crée Moi 3", "ouvre 2", "change 3 Léo 2", "supprime 1"), done)
    }

    @Test fun `changer de profil depuis l'accueil et la connexion`() {
        var left = 0
        var s by mutableStateOf(state())
        rule.setContent { view = LocalView.current; AppTheme { Surface { Root(s, Repo(vault(), "http://127.0.0.1:1/"), Profile("2", "Anna", 1), { left++ }) {} } } }
        shot("accueil-profil")
        rule.onNodeWithContentDescription("Changer de profil").performClick()
        s = State(loaded = true)
        rule.onNodeWithText("Connecte le compte MEGA du profil « Anna ».").assertIsDisplayed()
        rule.onNodeWithText("Changer de profil").performScrollTo().performClick()
        assertEquals(2, left)
    }

    private fun pin(code: String) = code.forEach { rule.onNodeWithText("$it").performScrollTo().performClick() }

    @Test fun `code PIN, du reglage au verrou`() {
        val files = listOf(f("d1", "Séries/Dark/Dark.S01E01.mkv"), f("n1", "Actrices/Nom 01/a.mp4"), f("n2", "Actrices/Nom 01/b.mp4"), f("v", "Vacances/plage.mp4"), f("v2", "Vacances/mer.mp4"))
        val lib = Library.build(files)
        val repo = Repo(vault(), "http://127.0.0.1:1/")
        rule.waitUntil(5000) { repo.state.value.loaded }
        repo.toggleLike(Mark("", listOf("n1")))
        repo.toggleInList(Mark("", listOf("n1")), "Secret")
        repo.toggleInList(Mark("", listOf("d1")), "Soirée")
        rule.setContent {
            view = LocalView.current
            val real by repo.state.collectAsState()
            AppTheme { Surface { Root(real.with(all = lib, looks = mapOf("v" to 0, "v2" to 0, "n1" to 2, "n2" to 0)).copy(loaded = true, loggedIn = true), repo) {} } }
        }
        rule.onNodeWithContentDescription("Verrouiller").assertDoesNotExist()
        rule.onNodeWithContentDescription("Réglages").performClick()
        rule.onNodeWithText("Code PIN").performClick()
        pin("1234"); pin("1235")
        rule.onNodeWithText("Les deux codes sont différents. Recommence.").assertIsDisplayed()
        pin("12")
        shot("pin")
        pin("34"); pin("1234")
        shot("reglages-pin")
        rule.onNodeWithContentDescription("Retour").performClick()

        // Déverrouillé : tout est là, et l'œil dit ce qui sera caché.
        rule.onNodeWithText("Vidéos").performClick()
        rule.onNodeWithText("Actrices").performClick()
        rule.onNodeWithContentDescription("Montrer sans le code").assertIsDisplayed()
        shot("oeil")
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithText("Vacances").performClick()
        rule.onNodeWithContentDescription("Cacher sans le code").assertIsDisplayed()

        // Verrouillé depuis un dossier (retour d'une autre appli) : on repart de l'onglet, sans rien de caché.
        repo.lock()
        rule.onNodeWithText("Dark").assertDoesNotExist()
        rule.onNodeWithText("plage.mp4").assertIsDisplayed()
        rule.onNodeWithText("Nom 01").assertDoesNotExist()
        rule.onNodeWithText("Reels").performClick()
        rule.onNodeWithText("Contenu verrouillé").assertIsDisplayed()
        shot("verrouille")
        rule.onNodeWithContentDescription("Mes listes").performClick()
        rule.onNodeWithText("Soirée").assertIsDisplayed()
        rule.onNodeWithText("Secret").assertDoesNotExist()
        rule.onNodeWithText("0 élément").assertIsDisplayed()
        rule.onNodeWithContentDescription("Retour").performClick()

        rule.onAllNodesWithContentDescription("Déverrouiller")[0].performClick()
        pin("9999")
        rule.onNodeWithText("Mauvais code.").assertIsDisplayed()
        pin("1234")
        rule.onNodeWithText("Vidéos").performClick()

        // On corrige le tri : ce dossier restera visible, l'autre non.
        rule.onNodeWithText("Actrices").performClick()
        rule.onNodeWithContentDescription("Montrer sans le code").performClick()
        rule.onNodeWithContentDescription("Cacher sans le code").assertIsDisplayed()
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithText("Vacances").performClick()
        rule.onNodeWithContentDescription("Cacher sans le code").performClick()
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithContentDescription("Verrouiller").performClick()
        rule.onNodeWithText("a.mp4").assertIsDisplayed()
        rule.onNodeWithText("plage.mp4").assertDoesNotExist()

        // Pour le désactiver, il faut le code.
        rule.onNodeWithContentDescription("Réglages").performClick()
        rule.onNodeWithText("Code PIN").performClick()
        pin("1234")
        assertNull(repo.state.value.data.pin)
        assertFalse(repo.state.value.locked)
    }

    @Test fun `code PIN garde, essais comptes, efface a la deconnexion`() {
        val dir = Files.createTempDirectory("v").toFile()
        fun open() = Repo(Vault(dir) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }, "http://127.0.0.1:1/").also { r -> rule.waitUntil(5000) { r.state.value.loaded } }
        val first = open()
        first.lock()
        assertFalse(first.state.value.locked) // pas de code, pas de verrou
        first.createPin("1234")
        assertFalse(first.state.value.locked)
        first.setLook(f("v", "v.mp4"), 2)
        rule.waitUntil(8000) { dir.resolve("regards.bin").exists() && dir.resolve("data.bin").exists() }
        assertFalse("1234" in first.backup())
        kotlinx.coroutines.runBlocking { first.close() }

        val again = open()
        assertEquals(true, again.state.value.locked)
        assertEquals(mapOf("v" to 2), again.state.value.looks)
        repeat(4) { assertFalse(again.unlock("0000")) }
        assertEquals(true, again.unlock("1234"))
        again.lock()
        repeat(5) { assertFalse(again.unlock("0000")) }
        assertFalse(again.unlock("1234")) // bon code, mais il faut attendre
        assertFalse(again.removePin("1234"))
        val d = again.state.value.data
        val now = System.currentTimeMillis()
        assertEquals(true, d.pinWait(now) in 50_000..60_000)
        assertEquals(0, d.pinWait(now + 61_000))
        assertEquals(0, d.pinWait(now - 3_600_000)) // horloge reculée
        kotlinx.coroutines.runBlocking { again.logout().join() }
        assertNull(again.state.value.data.pin)
        assertFalse(again.state.value.locked)
        assertFalse(dir.resolve("regards.bin").exists())
    }

    @Test fun `formulaire de categorie`() {
        val asked = mutableListOf<String>()
        rule.setContent { AppTheme { Surface { SaveForm(Mark("v", listOf("a")), mapOf("Été" to setOf("a"), "Drôle" to emptySet())) { asked += it } } } }
        val field = rule.onNode(hasSetTextAction())
        fun create(name: String) { field.performTextInput(name); rule.onNodeWithContentDescription("Créer la catégorie").performClick() }
        rule.onNodeWithContentDescription("Créer la catégorie").assertIsNotEnabled()
        create(" Vacances "); create("été"); create("drôle")
        rule.onNodeWithText("Été").performClick()
        assertEquals(listOf("Vacances", "Drôle", "Été"), asked) // « été » la contient déjà : rien à faire
    }

    @Test fun `apercus seulement sans affiche sure`() {
        fun meta(exact: Boolean) = Meta(1, "Heat", 1995, "", "/p", null, 7.0, exact)
        val id = lib.movies.single().id
        fun need(metas: Map<String, Meta?>) = State(all = lib, data = UserData(metas = metas)).needPreview.map { it.handle }
        assertEquals(listOf("d"), need(emptyMap()))
        assertEquals(listOf("d"), need(mapOf(id to meta(true))))
        assertEquals(listOf("d", "c"), need(mapOf(id to meta(false))))
        assertEquals(listOf("d", "c"), need(mapOf(id to null)))
    }

    @Test fun `ecran de preparation`() {
        var skipped = false
        rule.setContent { AppTheme { PreparingScreen(Preparing(12, 80, true)) { skipped = true } } }
        rule.onNodeWithText("12 sur 80").assertIsDisplayed()
        rule.onNodeWithText("Continuer pendant ce temps").performClick()
        assertEquals(true, skipped)
    }

    @Test fun `images d'apercu gardees telles quelles`() {
        val items = listOf(byteArrayOf(1, 2, 3), ByteArray(0), ByteArray(70_000) { it.toByte() })
        assertEquals(items.map { it.toList() }, Previews.unpack(Previews.pack(items)).map { it.toList() })
        assertEquals(0, Previews.unpack(Previews.pack(emptyList())).size)
    }

    @Test fun `navigation et correction`() {
        val repo = Repo(vault(), "http://127.0.0.1:1/")
        val played = mutableListOf<String>()
        rule.setContent { AppTheme { Surface { Root(state("c" to Progress(600_000, 6_000_000, 1)), repo) { played += it.handle } } } }
        rule.onNodeWithText("Reprendre la lecture").assertIsDisplayed()
        rule.onNodeWithText("Séries").performClick()
        rule.onAllNodesWithText("Dark")[0].performClick()
        rule.onNodeWithText("Épisode 2").performClick()
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithText("Films").performClick()
        rule.onAllNodesWithText("Heat")[0].performClick()
        rule.onNodeWithText("Reprendre à 10:00").performClick()
        assertEquals(listOf("b", "c"), played)
        rule.onNodeWithContentDescription("Retour").performClick()
        rule.onNodeWithText("Vidéos").performClick()
        rule.onNodeWithText("vacances.mp4").assertIsDisplayed()
        // La fenêtre « Classer » n'est pas ouverte ici : un champ de texte dans une fenêtre boucle sous Robolectric.
        rule.onNodeWithContentDescription("Classer en film ou série").assertHasClickAction()
        repo.setOverride(listOf("d"), Override("vacances"))
        assertEquals(Override("vacances"), repo.state.value.data.overrides["d"])
        repo.setOverride(listOf("d"), null)
        assertEquals(emptyMap(), repo.state.value.data.overrides)
    }

    @Test fun `double authentification dans la connexion`() {
        val calls = mutableListOf<String?>()
        rule.setContent { AppTheme { Surface { LoginScreen(null) { _, _, mfa -> calls += mfa; if (mfa == null) throw MegaException(-26, "Code de double authentification requis.") } } } }
        rule.onNodeWithText("E-mail MEGA").performTextInput("a@b.fr")
        rule.onNodeWithText("Mot de passe").performTextInput("x")
        rule.onNodeWithText("Se connecter").performClick()
        rule.onNodeWithText("Code à 6 chiffres").performTextInput("123456")
        rule.onNodeWithText("Se connecter").performClick()
        rule.waitForIdle()
        assertEquals(listOf(null, "123456"), calls)
    }
}
