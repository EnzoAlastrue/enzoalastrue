package cinecloud.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Likes et catégories, pour les boutons posés un peu partout. */
class Marks(val likes: Set<String>, val lists: Map<String, Set<String>>, val like: (Mark) -> Unit, val save: (Mark) -> Unit)

val LocalMarks = compositionLocalOf<Marks?> { null }

/** Fournit [LocalMarks] et ouvre la fenêtre des catégories. */
@Composable
fun MarksHost(state: State, repo: Repo, content: @Composable () -> Unit) {
    var saving by remember { mutableStateOf<Mark?>(null) }
    val marks = remember(state.data.likes, state.lists, repo) { Marks(state.data.likes, state.lists, repo::toggleLike) { saving = it } }
    LaunchedEffect(state.locked) { if (state.locked) saving = null }
    CompositionLocalProvider(LocalMarks provides marks, content = content)
    saving?.let { m ->
        AlertDialog({ saving = null }, title = { Text("Enregistrer dans…") },
            text = { SaveForm(m, state.lists) { repo.toggleInList(m, it) } },
            confirmButton = { TextButton({ saving = null }) { Text("Terminé") } })
    }
}

@Composable
fun SaveForm(mark: Mark, lists: Map<String, Set<String>>, toggle: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val wanted = name.trim()
    val existing = lists.keys.firstOrNull { it.equals(wanted, ignoreCase = true) }
    Column {
        Text(mark.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            lists.forEach { (list, ids) ->
                Row(Modifier.fillMaxWidth().clickable { toggle(list) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(mark.isIn(ids), { toggle(list) })
                    Text(list, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it.take(40) }, Modifier.weight(1f), label = { Text("Nouvelle catégorie") }, singleLine = true)
            IconButton({
                // Un nom déjà pris : on y range la vidéo, sans jamais l'en retirer.
                if (existing == null || !mark.isIn(lists.getValue(existing))) toggle(existing ?: wanted)
                name = ""
            }, enabled = wanted.isNotEmpty()) { Icon(Icons.Default.Add, "Créer la catégorie") }
        }
    }
}

@Composable
fun LikeButton(mark: Mark, modifier: Modifier = Modifier, shade: Boolean = false, icon: Dp = 22.dp) {
    val marks = LocalMarks.current ?: return
    val liked = mark.isIn(marks.likes)
    IconButton({ marks.like(mark) }, modifier) {
        Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (liked) "Je n'aime plus" else "J'aime",
            shaded(shade).size(icon), tint = if (liked) Color(0xFFFF5470) else LocalContentColor.current)
    }
}

@Composable
fun SaveButton(mark: Mark, modifier: Modifier = Modifier, shade: Boolean = false, icon: Dp = 22.dp) {
    val marks = LocalMarks.current ?: return
    val saved = marks.lists.values.any(mark::isIn)
    IconButton({ marks.save(mark) }, modifier) {
        Icon(if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, "Enregistrer dans une catégorie",
            shaded(shade).size(icon), tint = if (saved) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
}

/** Fond sombre, pour rester lisible par-dessus une image. */
private fun shaded(on: Boolean) = if (on) Modifier.background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(5.dp) else Modifier
