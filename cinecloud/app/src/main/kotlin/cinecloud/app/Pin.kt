package cinecloud.app

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

enum class PinFor { UNLOCK, CREATE, REMOVE }

private const val DIGITS = 4

/** Clavier à chiffres de l'appli : rien ne passe par le clavier du téléphone. */
@Composable
fun PinScreen(why: PinFor, data: UserData, repo: Repo, modifier: Modifier = Modifier, done: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(data.pinUntil) { do { now = System.currentTimeMillis(); delay(500) } while (data.pinWait(now) > 0) }
    val wait = data.pinWait(now)

    fun type(digit: Char) {
        error = null
        code += digit
        if (code.length < DIGITS) return
        val typed = code
        code = ""
        when {
            why != PinFor.CREATE -> if (if (why == PinFor.UNLOCK) repo.unlock(typed) else repo.removePin(typed)) done() else error = "Mauvais code."
            first == null -> first = typed
            first == typed -> { repo.createPin(typed); done() }
            else -> { first = null; error = "Les deux codes sont différents. Recommence." }
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(when { why != PinFor.CREATE -> "Entre ton code"; first == null -> "Choisis un code à 4 chiffres"; else -> "Retape le même code" },
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Row(Modifier.clearAndSetSemantics { contentDescription = "${code.length} chiffres sur $DIGITS" }, Arrangement.spacedBy(16.dp)) {
            repeat(DIGITS) { i ->
                Box(Modifier.size(16.dp).then(if (i < code.length) Modifier.background(MaterialTheme.colorScheme.primary, CircleShape)
                    else Modifier.border(2.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)))
            }
        }
        Text(if (wait > 0) "Trop d'essais. Réessaie dans ${(wait + 999) / 1000} s." else error.orEmpty(), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        listOf("123", "456", "789", " 0<").forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                row.forEach { k ->
                    when (k) {
                        ' ' -> Spacer(Modifier.size(72.dp))
                        '<' -> IconButton({ code = code.dropLast(1) }, Modifier.size(72.dp), enabled = code.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Backspace, "Effacer") }
                        else -> FilledTonalButton({ type(k) }, Modifier.size(72.dp), enabled = wait <= 0, shape = CircleShape, contentPadding = PaddingValues(0.dp)) {
                            Text("$k", style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
            }
        }
        if (why != PinFor.CREATE) Text("Code oublié ? Déconnecte-toi de MEGA dans les réglages, puis reconnecte-toi.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
}

/** À la place d'un onglet vidé par le code. */
@Composable
fun LockedMessage(unlock: () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Icon(Icons.Default.Lock, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Contenu verrouillé", style = MaterialTheme.typography.titleMedium)
    Button(unlock) { Text("Déverrouiller") }
}

/** Déverrouillée, l'appli ne laisse pas d'image dans la liste des applis récentes (Android 13 et plus). */
@Composable
fun Activity.HideFromRecents(state: State) {
    val hide = state.data.pin != null && !state.locked
    LaunchedEffect(hide) { if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide) }
}
