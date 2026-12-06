package app.unidrive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.unidrive.AppModel
import app.unidrive.Stage

@Composable
fun UniDriveRoot(model: AppModel) {
    UniDriveTheme {
        Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), color = MaterialTheme.colorScheme.background) {
            when (model.stage) {
                Stage.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                Stage.Setup, is Stage.Working -> if (model.pool == null || model.stage == Stage.Setup) SetupScreen(model) else Home(model)
                Stage.Ready -> Home(model)
            }
        }
    }
}

private val tabs = listOf("Files", "Accounts", "Settings")

@Composable
private fun Home(model: AppModel) {
    var tab by remember { mutableIntStateOf(0) }
    if (model.shared.isNotEmpty()) {
        FolderPicker(model.tree?.folders() ?: listOf("/"), "Upload ${model.shared.size} file${if (model.shared.size == 1) "" else "s"} to…", { model.shared = emptyList() }) {
            model.upload(model.shared, it); model.shared = emptyList(); tab = 0
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("UniDrive", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            if (model.refreshing) CircularProgressIndicator(Modifier.padding(end = 12.dp), strokeWidth = 2.dp)
            OutlinedButton(model::refresh, enabled = !model.refreshing) { Text("Refresh") }
        }
        model.message?.let { Text(it, Modifier.padding(16.dp, 0.dp), color = MaterialTheme.colorScheme.error) }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> FilesScreen(model)
                1 -> AccountsScreen(model)
                else -> SettingsScreen(model)
            }
        }
        TransfersPanel(model)
        NavigationBar {
            tabs.forEachIndexed { i, name ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(listOf("🗂️", "👥", "⚙️")[i]) }, label = { Text(name) })
            }
        }
    }
}

@Composable
private fun AccountsScreen(model: AppModel) {
    val pool = model.pool ?: return
    val scan = model.scan
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text("${pool.accounts.size} account${if (pool.accounts.size == 1) "" else "s"} connected", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        }
        items(pool.accounts, key = { it.id }) { a ->
            Column(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
                Text(a.label, style = MaterialTheme.typography.bodyLarge)
                val files = scan?.files?.count { f -> f.copies.any { c -> c.any { it.accountId == a.id } } } ?: 0
                Text("Holds part of $files file${if (files == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
        if (pool.failures.isNotEmpty()) {
            item { Text("Couldn't connect", Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error) }
            items(pool.failures) { (label, why) ->
                Column(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                    Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        scan?.let { s ->
            val notes = buildList {
                if (s.unreachable.isNotEmpty()) add("Couldn't read ${s.unreachable.joinToString(", ")} just now. Their files are hidden until you refresh.")
                if (s.unreadable > 0) add("${s.unreadable} stored piece(s) can't be read with this key.")
                if (s.incomplete > 0) add("${s.incomplete} file(s) are incomplete on the drives.")
            }
            if (notes.isNotEmpty()) item {
                Column(Modifier.padding(16.dp, 20.dp)) { notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) } }
            }
        }
    }
}

@Composable
private fun SettingsScreen(model: AppModel) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("This phone", style = MaterialTheme.typography.titleMedium)
        Text(
            "Your key and Google sign-in are kept in this phone's secure storage. Signing out removes them from this phone only; your files and other computers are not affected.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(model::signOut) { Text("Sign out of this phone") }
        model.pool?.devices?.takeIf { it.isNotEmpty() }?.let { devs ->
            Text("Computers using this pool", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
            devs.forEach { Text("${it.name.ifEmpty { "Unnamed" }} (${it.platform})", style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
