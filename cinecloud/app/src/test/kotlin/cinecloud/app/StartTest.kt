package cinecloud.app

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** Démarrage de la vraie application, sans aucune donnée. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "w400dp-h800dp")
class StartTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun `premiere ouverture`() {
        rule.waitUntil(5000) { rule.onAllNodesWithText("Nouveau profil").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Créer le profil").assertIsDisplayed()
    }

    @Test fun `lecteur relance sans profil ouvert`() {
        val player = Robolectric.buildActivity(PlayerActivity::class.java, Intent().putExtra("handle", "x")).create()
        assertEquals(true, player.get().isFinishing)
        player.destroy()
    }
}
