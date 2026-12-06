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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.IconButton
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import app.unidrive.R
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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

private val tabs = listOf("Files", "Storage", "Accounts", "Settings")

@Composable
private fun Home(model: AppModel) {
    var tab by remember { mutableIntStateOf(0) }
    var showTransfers by remember { mutableStateOf(false) }
    if (showTransfers) TransfersSheet(model) { showTransfers = false }
    if (model.shared.isNotEmpty()) {
        FolderPicker(model.tree?.folders() ?: listOf("/"), "Upload ${model.shared.size} file${if (model.shared.size == 1) "" else "s"} to…", { model.shared = emptyList() }) {
            model.upload(model.shared, it); model.shared = emptyList(); tab = 0
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp, 8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.logo), null, Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
            Text("UniDrive", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            if (model.refreshing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            IconButton(model::refresh, enabled = !model.refreshing) { Ic(R.drawable.ic_refresh, description = "Refresh") }
        }
        model.message?.let { Text(it, Modifier.padding(16.dp, 0.dp), color = MaterialTheme.colorScheme.error) }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> FilesScreen(model)
                1 -> StorageScreen(model)
                2 -> AccountsScreen(model)
                else -> SettingsScreen(model)
            }
        }
        TransfersPanel(model) { showTransfers = true }
        // The bar's labels are short and must stay on one line, so text size there stops growing at 1.2x.
        val density = androidx.compose.ui.platform.LocalDensity.current
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, minOf(density.fontScale, 1.2f)),
        ) {
        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
            tabs.forEachIndexed { i, name ->
                NavigationBarItem(
                    selected = tab == i, onClick = { tab = i },
                    icon = { Ic(listOf(R.drawable.ic_folder, R.drawable.ic_pie, R.drawable.ic_people, R.drawable.ic_settings)[i]) },
                    label = { Text(name) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant, unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
            }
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
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${pool.accounts.size} account${if (pool.accounts.size == 1) "" else "s"} connected", style = MaterialTheme.typography.titleMedium)
                val work = model.accountWork
                if (work != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(work, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(model::cancelSetup) { Text("Cancel") }
                    }
                } else Button(model::addAccount) { Text("Add a Google account") }
            }
        }
        items(pool.accounts, key = { it.id }) { a ->
            var menu by remember { mutableStateOf(false) }
            var confirm by remember { mutableStateOf(false) }
            val isPaused = a.id in model.paused
            if (confirm) androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Disconnect ${a.label}?") },
                text = { Text("UniDrive stops using this account on all your devices. Nothing is deleted from it. Files that were only on this account are hidden until you connect it again.") },
                confirmButton = { androidx.compose.material3.TextButton({ confirm = false; model.disconnectAccount(a.id) }) { Text("Disconnect", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { androidx.compose.material3.TextButton({ confirm = false }) { Text("Cancel") } },
            )
            Column(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(a.label + if (isPaused) "  · paused" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Box {
                        IconButton({ menu = true }) { Ic(R.drawable.ic_more, description = "More", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                            androidx.compose.material3.DropdownMenuItem({ Text(if (isPaused) "Resume" else "Pause") }, { menu = false; model.setPaused(a.id, !isPaused) })
                            androidx.compose.material3.DropdownMenuItem({ Text("Disconnect", color = MaterialTheme.colorScheme.error) }, { menu = false; confirm = true })
                        }
                    }
                }
                if (isPaused) Text("New files won't be stored here from this phone. Existing files still open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val d = model.usage?.drives?.firstOrNull { it.id == a.id }
                if (d == null) Text("Reading…", style = MaterialTheme.typography.bodySmall)
                else {
                    if (d.status == "ok") DriveMeter(d, Modifier.padding(vertical = 6.dp))
                    else Text(d.message.ifEmpty { "Can't reach this drive right now." }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Text(
                        (if (d.status == "ok") (if (d.total == null) "${fmtBytes(d.used ?: 0)} used · " else "${fmtBytes(d.free ?: 0)} free · ") else "") +
                            "holds part of ${d.files} file${if (d.files == 1) "" else "s"}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (d.onlyHere > 0) Text(
                        "${d.onlyHere} file${if (d.onlyHere == 1) " exists" else "s exist"} only here: if this account is lost, ${if (d.onlyHere == 1) "it is" else "they are"} lost. Keep a second copy from the file's details.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
        if (pool.failures.isNotEmpty()) {
            item { Text("Couldn't connect", Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error) }
            items(pool.failures) { (label, why) ->
                Column(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                    Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    if (model.accountWork == null) OutlinedButton(model::addAccount) { Text("Sign in again") }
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
        PairingCodeCard(model)
        Button(model::signOut) { Text("Sign out of this phone") }
        model.pool?.devices?.takeIf { it.isNotEmpty() }?.let { devs ->
            Text("Computers using this pool", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
            devs.forEach { Text("${it.name.ifEmpty { "Unnamed" }} (${it.platform})", style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun PairingCodeCard(model: AppModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var code by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    Text("Set up another device", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    Text(
        "This code opens your pool on a new phone or computer. Anyone who has it can read your files, so only send it to yourself, and don't post it anywhere.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    model.keyFingerprint()?.let { Text("Key fingerprint: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (code == null) OutlinedButton({ code = model.pairingCode() }) { Text("Show pairing code") }
    else {
        androidx.compose.foundation.text.selection.SelectionContainer { Text(code!!, style = MaterialTheme.typography.bodyMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("UniDrive pairing code", code).apply {
                    // Keeps the code out of the clipboard preview and history where Android allows it.
                    description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                })
            }) { Text("Copy") }
            OutlinedButton({ code = null }) { Text("Hide") }
        }
    }
}
