package cinecloud.app

import androidx.compose.material3.Surface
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
        State(loaded = true, loggedIn = true, library = lib, data = UserData(progress = p.toMap()))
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
        val s = State(loaded = true, loggedIn = true, library = Library.build(files))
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

    @Test fun `apercus seulement sans affiche sure`() {
        fun meta(exact: Boolean) = Meta(1, "Heat", 1995, "", "/p", null, 7.0, exact)
        val id = lib.movies.single().id
        fun need(metas: Map<String, Meta?>) = State(library = lib, data = UserData(metas = metas)).needPreview.map { it.handle }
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
