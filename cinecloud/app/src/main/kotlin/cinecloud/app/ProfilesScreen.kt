package cinecloud.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val COLORS = listOf(
    "Rouge" to Color(0xFFE5383B), "Bleu" to Color(0xFF2F7DE1), "Vert" to Color(0xFF2A9D5C),
    "Violet" to Color(0xFF8E4EC6), "Orange" to Color(0xFFD9661F), "Rose" to Color(0xFFD6408F),
)

@Composable
fun Avatar(p: Profile, size: Dp, modifier: Modifier = Modifier) = Box(
    modifier.size(size).background(COLORS[p.color.mod(COLORS.size)].second, RoundedCornerShape(size / 8)).clearAndSetSemantics {}, Alignment.Center,
) {
    Text(p.name.trim().take(1).uppercase(), color = Color.White, fontSize = (size.value * 0.5f).sp, fontWeight = FontWeight.Bold)
}

/** « Qui regarde ? » */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilesScreen(
    list: List<Profile>, open: (String) -> Unit, add: (String, Int) -> Unit, edit: (String, String, Int) -> Unit, remove: (String) -> Unit,
) {
    var managing by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf<Profile?>(null) }
    val new = Profile("", "", color = COLORS.indices.firstOrNull { c -> list.none { it.color == c } } ?: list.size)
    val shown = form ?: new.takeIf { list.isEmpty() }
    if (shown != null) {
        BackHandler(form != null) { form = null }
        ProfileForm(shown, cancel = { form = null }.takeIf { list.isNotEmpty() }, remove = { remove(shown.id); form = null }.takeIf { shown.id.isNotEmpty() }) { name, color ->
            if (shown.id.isEmpty()) add(name, color) else edit(shown.id, name, color)
            form = null
        }
        return
    }
    BackHandler(managing) { managing = false }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(24.dp),
        Arrangement.spacedBy(32.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Text(if (managing) "Gérer les profils" else "Qui regarde ?", style = MaterialTheme.typography.headlineMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            list.forEach { p ->
                Tile(p.name, { if (managing) form = p else open(p.id) }) {
                    Avatar(p, 112.dp)
                    if (managing) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.55f)), Alignment.Center) {
                        Icon(Icons.Default.Edit, "Modifier", tint = Color.White)
                    }
                }
            }
            if (!managing) Tile("Ajouter", { form = new }) {
                Box(Modifier.size(112.dp).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) { Icon(Icons.Default.Add, null, Modifier.size(48.dp)) }
            }
        }
        TextButton({ managing = !managing }) { Text(if (managing) "Terminé" else "Gérer les profils") }
    }
}

@Composable
private fun Tile(name: String, onClick: () -> Unit, picture: @Composable BoxScope.() -> Unit) =
    Column(Modifier.width(112.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.clip(RoundedCornerShape(14.dp)), content = picture)
        Text(name, Modifier.padding(top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }

@Composable
private fun ProfileForm(start: Profile, cancel: (() -> Unit)?, remove: (() -> Unit)?, save: (String, Int) -> Unit) {
    var name by remember { mutableStateOf(start.name) }
    var color by remember { mutableIntStateOf(start.color.mod(COLORS.size)) }
    var confirm by remember { mutableStateOf(false) }
    val new = start.id.isEmpty()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(24.dp),
        Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Text(if (new) "Nouveau profil" else "Modifier le profil", style = MaterialTheme.typography.headlineMedium)
        Avatar(Profile("", name.ifBlank { "?" }, color), 112.dp)
        OutlinedTextField(name, { name = it.take(20) }, Modifier.widthIn(max = 420.dp).fillMaxWidth(), label = { Text("Nom du profil") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            COLORS.forEachIndexed { i, (label, c) ->
                Box(Modifier.size(48.dp).selectable(i == color) { color = i }.semantics { contentDescription = label }, Alignment.Center) {
                    Box(Modifier.size(36.dp).background(c, CircleShape).then(if (i == color) Modifier.border(3.dp, Color.White, CircleShape) else Modifier))
                }
            }
        }
        if (new) Text("Tu connecteras son compte MEGA juste après.", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Button({ save(name.trim(), color) }, Modifier.widthIn(max = 420.dp).fillMaxWidth(), enabled = name.isNotBlank()) { Text(if (new) "Créer le profil" else "Enregistrer") }
        if (cancel != null) TextButton(cancel) { Text("Annuler") }
        if (remove != null) TextButton({ confirm = true }) { Text("Supprimer le profil", color = MaterialTheme.colorScheme.error) }
    }
    if (confirm && remove != null) AlertDialog({ confirm = false }, title = { Text("Supprimer « ${start.name} » ?") },
        text = { Text("Ses likes, ses catégories, sa progression et ses aperçus seront effacés de ce téléphone. Les fichiers sur MEGA ne changent pas.") },
        confirmButton = { TextButton({ confirm = false; remove() }) { Text("Supprimer") } }, dismissButton = { TextButton({ confirm = false }) { Text("Annuler") } })
}
