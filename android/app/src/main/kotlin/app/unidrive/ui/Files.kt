package app.unidrive.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.unidrive.AppModel
import app.unidrive.R
import app.unidrive.Transfer
import app.unidrive.TransferState
import app.unidrive.engine.Entry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(model: AppModel) {
    val tree = model.tree ?: return
    var path by remember { mutableStateOf(listOf<String>()) }
    var query by remember { mutableStateOf("") }
    var fabMenu by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Entry?>(null) }
    var pendingSave by remember { mutableStateOf<Entry?>(null) }

    var renaming by remember { mutableStateOf<Entry?>(null) }
    var moving by remember { mutableStateOf<Entry?>(null) }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    var creating by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var bulkMoving by remember { mutableStateOf(false) }
    var bulkDeleting by remember { mutableStateOf(false) }
    var placing by remember { mutableStateOf<Entry?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) model.upload(uris, "/" + path.joinToString("/"))
    }
    val saveContext = androidx.compose.ui.platform.LocalContext.current
    val saver = rememberLauncherForActivityResult(SaveAs) { uri: Uri? ->
        val e = pendingSave
        pendingSave = null
        if (uri != null && e != null) model.download(e, keepExtension(saveContext, uri, e.name))
    }

    val here = "/" + path.joinToString("/")
    val searching = query.isNotBlank()
    val entries = remember(tree, path, query) {
        if (searching) tree.search(query) else runCatching { tree.ls(here) }.getOrDefault(emptyList())
    }
    BackHandler(enabled = selected.isNotEmpty() || searching || path.isNotEmpty()) {
        if (selected.isNotEmpty()) selected = emptySet() else if (searching) query = "" else path = path.dropLast(1)
    }
    val chosen = entries.filter { it.path in selected }

    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(isRefreshing = model.refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
            // The title, search box and breadcrumbs scroll with the list, so a phone held sideways
            // (or set to large text) still has room to show the files.
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                item {
                    Column {
                        if (chosen.isNotEmpty()) SelectionBar(chosen.size, { selected = emptySet() }, { bulkMoving = true }, { bulkDeleting = true })
                        else if (path.isEmpty()) PoolTitle(model) { RefreshAction(model) }
                        else ScreenTitle(path.last()) { RefreshAction(model) }
                        SearchBox(query) { query = it }
                        if (!searching && path.isNotEmpty() && chosen.isEmpty()) Breadcrumbs(path) { path = path.take(it) }
                        if (searching) Text(
                            "${entries.size} result${if (entries.size == 1) "" else "s"} across all accounts",
                            Modifier.padding(20.dp, 4.dp, 20.dp, 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (entries.isEmpty()) item { EmptyFolder(searching, query, tree.fileCount == 0) }
                else items(entries, key = { it.path }) { e ->
                    EntryRow(
                        model, e, showPath = searching, selecting = selected.isNotEmpty(), isSelected = e.path in selected,
                        onRename = { renaming = e }, onMove = { moving = e }, onDelete = { deleting = e },
                        onLongClick = { selected = selected + e.path },
                    ) {
                        if (selected.isNotEmpty()) selected = if (e.path in selected) selected - e.path else selected + e.path
                        else if (e.isDir) { query = ""; path = e.path.split('/').filter { it.isNotEmpty() } } else picked = e
                    }
                }
            }
        }
        // One button; the choices behind it appear only when it is tapped.
        if (selected.isEmpty()) Box(Modifier.align(Alignment.BottomEnd).padding(20.dp)) {
            androidx.compose.material3.FloatingActionButton(
                { fabMenu = true }, Modifier.size(60.dp), shape = RoundedCornerShape(18.dp),
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            ) { Ic(R.drawable.ic_add, description = "Add files or a folder", size = 26.dp) }
            DropdownMenu(fabMenu, { fabMenu = false }, shape = RoundedCornerShape(16.dp)) {
                DropdownMenuItem({ Text("Upload files") }, { fabMenu = false; picker.launch(arrayOf("*/*")) }, leadingIcon = { Ic(R.drawable.ic_upload, size = 20.dp) })
                DropdownMenuItem({ Text("New folder") }, { fabMenu = false; creating = true }, leadingIcon = { Ic(R.drawable.ic_new_folder, size = 20.dp) })
            }
        }
    }

    if (creating) NameDialog("New folder", "Folder name", "", "Create", { creating = false }) { model.newFolder(here, it); creating = false }
    renaming?.let { e -> NameDialog("Rename", "New name", e.name, "Rename", { renaming = null }) { model.rename(e, it); renaming = null } }
    moving?.let { e ->
        FolderPicker(tree.folders().filterNot { f -> e.isDir && (f == e.path || f.startsWith(e.path + "/")) }, "Move “${e.name}”", "Move here", { moving = null }) {
            model.move(e, it); moving = null
        }
    }
    if (bulkMoving) FolderPicker(tree.folders().filterNot { f -> chosen.any { it.isDir && (f == it.path || f.startsWith(it.path + "/")) } }, "Move ${chosen.size} items", "Move here", { bulkMoving = false }) {
        model.moveMany(chosen, it); bulkMoving = false; selected = emptySet()
    }
    if (bulkDeleting) ConfirmDelete(
        "Delete ${chosen.size} items?",
        "They will be deleted from every account in your pool, with everything inside any folders. This can't be undone.",
        { bulkDeleting = false },
    ) { model.deleteMany(chosen); bulkDeleting = false; selected = emptySet() }
    placing?.let { e -> PlaceScreen(model, e) { placing = null } }
    deleting?.let { e ->
        ConfirmDelete(
            "Delete ${e.name}?",
            (if (e.isDir) "This folder and everything in it will be deleted" else "This file will be deleted") + " from every account in your pool, including extra copies. This can't be undone.",
            { deleting = null },
        ) { model.delete(e); deleting = null }
    }
    picked?.let { e ->
        FileSheet(model, e, onDismiss = { picked = null },
            onDownload = { pendingSave = e; picked = null; saver.launch(e.name) },
            onPlace = { placing = e; picked = null },
            onRename = { renaming = e; picked = null },
            onMove = { moving = e; picked = null },
            onDelete = { deleting = e; picked = null })
    }
}

@Composable
private fun SearchBox(query: String, onQuery: (String) -> Unit) {
    OutlinedTextField(
        query, onQuery, Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 8.dp), singleLine = true,
        shape = RoundedCornerShape(14.dp),
        placeholder = { Text("Search files and folders") },
        leadingIcon = { Ic(R.drawable.ic_search, size = 20.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery("") }) { Ic(R.drawable.ic_close, size = 20.dp, description = "Clear search") } },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedIndicatorColor = MaterialTheme.colorScheme.primary, unfocusedIndicatorColor = MaterialTheme.colorScheme.outlineVariant,
        ),
    )
}

@Composable
private fun SelectionBar(count: Int, onClear: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(8.dp, 12.dp, 8.dp, 4.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClear) { Ic(R.drawable.ic_close, description = "Clear selection") }
        Text("$count selected", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        IconButton(onMove) { Ic(R.drawable.ic_move, description = "Move") }
        IconButton(onDelete) { Ic(R.drawable.ic_trash, description = "Delete", tint = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun EmptyFolder(searching: Boolean, query: String, poolEmpty: Boolean) {
    Column(Modifier.fillMaxWidth().padding(32.dp, 56.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Mark(size = 96.dp, colors = List(3) { MaterialTheme.colorScheme.outlineVariant }, dot = null)
        Spacer(Modifier.height(20.dp))
        Text(
            when {
                searching -> "Nothing matches “$query”"
                poolEmpty -> "Your pool is ready for files"
                else -> "This folder is empty"
            },
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
        )
        if (!searching) Text(
            "Tap + to add photos, videos or documents, or share them to UniDrive from another app. They're encrypted before they leave this phone.",
            Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Breadcrumbs(path: List<String>, go: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ go(0) }) { Text("My drive", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        path.forEachIndexed { i, p ->
            Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ go(i + 1) }) {
                Text(p, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (i == path.lastIndex) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Small coloured squares: which accounts hold this file. */
@Composable
private fun AccountDots(model: AppModel, labels: List<String>) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { labels.take(5).forEach { AccountDot(model.accountIndex(it), 8.dp) } }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(model: AppModel, e: Entry, showPath: Boolean, selecting: Boolean, isSelected: Boolean, onRename: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit, onLongClick: () -> Unit, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp).clip(RoundedCornerShape(14.dp))
            .semantics(mergeDescendants = true) { selected = isSelected }
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .let { if (isSelected) it.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp)) else it }
            .combinedClickable(onClick = onClick, onClickLabel = if (e.isDir) "Open folder" else "Show details", onLongClick = onLongClick, onLongClickLabel = "Select")
            .padding(12.dp, 9.dp, 4.dp, 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        KindTile(e.isDir, e.name, e.category)
        Column(Modifier.weight(1f)) {
            Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val sub = buildString {
                    if (showPath) append(e.path.substringBeforeLast('/').removePrefix("/").ifEmpty { "My drive" }).append(" · ")
                    append(fmtBytes(e.size))
                    when {
                        e.isDir -> {}
                        e.copies.size > 1 -> append(" · ${e.copies.size} copies")
                        e.locations.size > 1 -> append(" · split across ${e.locations.size}")
                        else -> fmtDate(e.modified).takeIf { it.isNotEmpty() }?.let { append(" · ").append(it) }
                    }
                }
                Text(sub, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!e.isDir) AccountDots(model, e.locations)
            }
        }
        if (selecting) Box(Modifier.padding(end = 10.dp)) { TickBox(isSelected) }
        else Box {
            IconButton({ menu = true }) { Ic(R.drawable.ic_more, description = "More actions for ${e.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(16.dp)) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; onRename() }, leadingIcon = { Ic(R.drawable.ic_rename, size = 20.dp) })
                DropdownMenuItem({ Text("Move to…") }, { menu = false; onMove() }, leadingIcon = { Ic(R.drawable.ic_move, size = 20.dp) })
                DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menu = false; onDelete() }, leadingIcon = { Ic(R.drawable.ic_trash, size = 20.dp, tint = MaterialTheme.colorScheme.error) })
            }
        }
    }
}

/** A file's details: what it is, a download button, and where its pieces live. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileSheet(model: AppModel, e: Entry, onDismiss: () -> Unit, onDownload: () -> Unit, onPlace: () -> Unit, onRename: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp, 0.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                KindTile(false, e.name, e.category, 52.dp)
                Column(Modifier.weight(1f)) {
                    Text(e.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(fmtBytes(e.size), e.category ?: "", fmtDate(e.modified)).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Button(onDownload, Modifier.fillMaxWidth().padding(top = 10.dp)) { Ic(R.drawable.ic_download, size = 20.dp); HSpace(8.dp); Text("Download") }
            WhereCard(model, e)
            ListRow("Choose where it's stored", leading = { RowIcon(R.drawable.ic_pin, MaterialTheme.colorScheme.onSurface) }, onClick = onPlace) {
                Ic(R.drawable.ic_chevron, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ListRow("Rename", leading = { RowIcon(R.drawable.ic_rename, MaterialTheme.colorScheme.onSurface) }, onClick = onRename)
            ListRow("Move to…", leading = { RowIcon(R.drawable.ic_move, MaterialTheme.colorScheme.onSurface) }, onClick = onMove)
            HorizontalDivider(Modifier.padding(horizontal = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
            ListRow("Delete from every account", titleColor = MaterialTheme.colorScheme.error, leading = { RowIcon(R.drawable.ic_trash, MaterialTheme.colorScheme.error) }, onClick = onDelete)
        }
    }
}

/** The mark, coloured by the accounts that really hold this file, with a plain sentence. */
@Composable
private fun WhereCard(model: AppModel, e: Entry) {
    val idx = e.locations.map { model.accountIndex(it) }
    val grey = MaterialTheme.colorScheme.outline
    val colors = List(3) { i -> idx.getOrNull(i)?.let { accountColor(it) } ?: grey }
    val (title, text) = when {
        e.copies.size > 1 -> "${e.copies.size} full copies" to "Kept whole on ${e.copies.joinToString(" and ") { it.joinToString(" + ") }}. Losing one account loses nothing."
        e.locations.size > 1 -> "Split across ${e.locations.size} accounts" to "${e.locations.joinToString(" and ")} each hold encrypted pieces. Neither has the whole file."
        else -> "On one account" to "Stored once, on ${e.locations.firstOrNull() ?: "one account"}. Add a second account to keep a backup copy."
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.background).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Mark(size = 44.dp, colors = colors)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ConfirmDelete(title: String, text: String, onDismiss: () -> Unit, onDelete: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    icon = { Ic(R.drawable.ic_trash, size = 28.dp, tint = MaterialTheme.colorScheme.error) },
    title = { Text(title, textAlign = TextAlign.Center) },
    text = { Text(text) },
    confirmButton = { Button(onDelete, danger = true) { Text("Delete") } },
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
)

/** A full screen over everything else: for pickers that need room. */
@Composable
private fun FullScreen(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.statusBarsPadding().navigationBarsPadding()) { content() }
        }
    }
}

/** Tick the accounts that should each keep a whole copy. Two or more means a backup. */
@Composable
private fun PlaceScreen(model: AppModel, e: Entry, onDismiss: () -> Unit) {
    val accounts = model.pool?.accounts ?: return
    val whole = remember(e) { e.copies.filter { it.size == 1 }.map { it[0] }.toSet() }
    var chosen by remember { mutableStateOf(accounts.filter { it.label in whole }.map { it.id }.toSet()) }
    val free = model.usage?.drives.orEmpty().associateBy { it.id }
    FullScreen(onDismiss) {
        Column(Modifier.fillMaxSize()) {
            ScreenTitle("Where it's stored", onBack = onDismiss)
            Column(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    "Tick the accounts that should keep ${e.name}. Each ticked account keeps a full encrypted copy, so the file survives if one account goes away.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                UniCard(PaddingValues(4.dp)) {
                    accounts.forEachIndexed { i, a ->
                        val paused = a.id in model.paused
                        TickRow(
                            a.id in chosen, { on -> chosen = if (on) chosen + a.id else chosen - a.id },
                            "Account ${i + 1}",
                            subtitle = if (paused) "Resume it to store files here" else a.label + (free[a.id]?.free?.let { " · ${fmtBytes(it)} free" } ?: ""),
                            enabled = !paused || a.id in chosen,
                            leading = { AccountDot(i, 12.dp) },
                            badge = if (paused) ({ Badge("Paused", Tone.Warn) }) else null,
                        )
                    }
                }
                if (e.locations.size > 1 && e.copies.size <= 1) Note(
                    "Right now it's split into pieces across ${e.locations.size} accounts. Ticking accounts keeps a full copy on each, which uses more space.",
                    Tone.Info, R.drawable.ic_info,
                )
            }
            Column(Modifier.padding(20.dp, 8.dp, 20.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button({ model.setLocations(e, accounts.map { it.id }.filter { it in chosen }); onDismiss() }, Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty()) { Text("Apply") }
                TextButton(onDismiss, Modifier.fillMaxWidth()) { Text("Cancel") }
            }
        }
    }
}

/** Choose a folder, shown as a tree, for moving things or placing shared files. */
@Composable
fun FolderPicker(folders: List<String>, title: String, action: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var target by remember { mutableStateOf(folders.firstOrNull() ?: "/") }
    FullScreen(onDismiss) {
        Column(Modifier.fillMaxSize()) {
            ScreenTitle(title, onBack = onDismiss)
            LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                items(folders.sorted()) { f ->
                    val depth = if (f == "/") 0 else f.count { it == '/' }
                    val on = f == target
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 1.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .let { if (on) it.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else it }
                            .clickable(onClickLabel = "Choose") { target = f }.padding(start = (12 + depth * 20).dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Ic(R.drawable.ic_folder, size = 22.dp, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (f == "/") "My drive" else f.substringAfterLast('/'), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium)
                        if (on) Ic(R.drawable.ic_check, size = 20.dp, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.background(MaterialTheme.colorScheme.surface).padding(20.dp, 14.dp, 20.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "To ${if (target == "/") "My drive" else "My drive › " + target.removePrefix("/").replace("/", " › ")}. Files stay on the same accounts; only the folder changes.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button({ onPick(target) }, Modifier.fillMaxWidth()) { Text(action) }
            }
        }
    }
}

/** Every transfer, with the ones that failed or were cancelled kept so they can be tried again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersSheet(model: AppModel, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(20.dp, 0.dp, 20.dp, 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Transfers", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (model.transfers.any { it.state != TransferState.Running && it.state != TransferState.Waiting }) TextButton(model::clearFinished) { Text("Clear finished") }
            }
            if (model.transfers.isEmpty()) Text("Nothing is uploading or downloading.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(model.transfers, key = { it.id }) { t -> TransferRow(t, model) }
            }
        }
    }
}

@Composable
private fun TransferRow(t: Transfer, model: AppModel) {
    val uni = LocalUni.current
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        val (bg, icon, tint) = when (t.state) {
            TransferState.Failed -> Triple(uni.badBg, R.drawable.ic_warn, uni.badText)
            TransferState.Done -> Triple(uni.okBg, R.drawable.ic_check, uni.okText)
            TransferState.Cancelled, TransferState.Waiting -> Triple(MaterialTheme.colorScheme.surfaceVariant, R.drawable.ic_pause, MaterialTheme.colorScheme.onSurfaceVariant)
            TransferState.Running -> Triple(MaterialTheme.colorScheme.primaryContainer, if (t.upload) R.drawable.ic_upload else R.drawable.ic_download, MaterialTheme.colorScheme.primary)
        }
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).background(bg), Alignment.Center) { Ic(icon, size = 20.dp, tint = tint) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            when (t.state) {
                TransferState.Waiting -> Text("Waiting · starts after the current one", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TransferState.Running -> {
                    LinearProgressIndicator(
                        progress = { if (t.total > 0) (t.done.toFloat() / t.total).coerceIn(0f, 1f) else 0f },
                        Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        color = if (t.upload) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant, drawStopIndicator = {},
                    )
                    Text(
                        if (t.upload && t.done == 0L) "Encrypting…" else "${if (t.upload) "Uploading" else "Downloading"} · ${fmtBytes(t.done)} of ${fmtBytes(t.total)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TransferState.Done -> Text(if (t.upload) "Encrypted and stored" else "Saved", style = MaterialTheme.typography.bodySmall, color = uni.okText)
                TransferState.Cancelled -> Text("Cancelled", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TransferState.Failed -> Text(t.error ?: "Failed", style = MaterialTheme.typography.bodySmall, color = uni.badText)
            }
        }
        if (t.state == TransferState.Running || t.state == TransferState.Waiting) IconButton({ model.cancel(t) }) { Ic(R.drawable.ic_close, size = 20.dp, description = "Cancel ${t.name}") }
        val again = t.retry
        if (again != null && (t.state == TransferState.Failed || t.state == TransferState.Cancelled)) SmallButton(again) { Text("Retry") }
    }
}

@Composable
fun NameDialog(title: String, label: String, initial: String, action: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = true, shape = RoundedCornerShape(14.dp)) },
        confirmButton = { Button({ onDone(text) }, enabled = text.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/**
 * Makes sure the saved file still ends in the original extension. For types Android doesn't
 * know (drone .LRF/.SRT, .insv, ...) the picker saves a second copy as "clip.LRF (1)" and a
 * renamed one may lose its extension, and then no app opens it. Renames to "clip (1).LRF".
 * If the storage app doesn't allow renaming, the file is saved under the name it chose.
 */
private fun keepExtension(context: android.content.Context, uri: Uri, original: String): Uri {
    val ext = original.substringAfterLast('.', "")
    if (ext.isEmpty() || ext.length > 10) return uri
    return runCatching {
        val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: return uri
        if (name.endsWith(".$ext", ignoreCase = true)) return uri
        // "clip.LRF (1)" -> "clip (1).LRF"; "clip" -> "clip.LRF"
        val moved = Regex("^(.*)\\.${Regex.escape(ext)}( \\(\\d+\\))$", RegexOption.IGNORE_CASE).matchEntire(name)
        val fixed = moved?.let { "${it.groupValues[1]}${it.groupValues[2]}.$ext" } ?: "$name.$ext"
        android.provider.DocumentsContract.renameDocument(context.contentResolver, uri, fixed) ?: uri
    }.getOrDefault(uri)
}

/**
 * "Save as" with the file's real type. With a generic type Android renames a second download of
 * the same file to "name.mp4 (1)", which no app will open.
 */
private object SaveAs : androidx.activity.result.contract.ActivityResultContract<String, Uri?>() {
    override fun createIntent(context: android.content.Context, input: String) =
        android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE)
            .setType(
                android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(input.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream",
            )
            .putExtra(android.content.Intent.EXTRA_TITLE, input)

    override fun parseResult(resultCode: Int, intent: android.content.Intent?): Uri? =
        intent.takeIf { resultCode == android.app.Activity.RESULT_OK }?.data
}
