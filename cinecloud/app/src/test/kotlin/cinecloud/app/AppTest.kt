package cinecloud.app

import androidx.compose.material3.Surface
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
        rule.onNodeWithText("À classer").performClick()
        rule.onNodeWithText("vacances.mp4").assertIsDisplayed()
        // La fenêtre « Classer » n'est pas ouverte ici : un champ de texte dans une fenêtre boucle sous Robolectric.
        rule.onNodeWithText("Classer").assertHasClickAction()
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
