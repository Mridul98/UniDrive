package app.unidrive.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import app.unidrive.R
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.unidrive.AppModel
import app.unidrive.Transfer
import app.unidrive.TransferState
import app.unidrive.engine.Entry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(model: AppModel) {
    val tree = model.tree ?: return
    var path by remember { mutableStateOf(listOf<String>()) }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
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

    val saver = rememberLauncherForActivityResult(SaveAs) { uri: Uri? ->
        val e = pendingSave
        pendingSave = null
        if (uri != null && e != null) model.download(e, uri)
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

    // The search box, buttons and breadcrumbs scroll with the list, so a phone held sideways
    // (or set to large text) still has room to show the files.
    Box(Modifier.fillMaxSize()) {
    PullToRefreshBox(isRefreshing = model.refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column {
        if (chosen.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(12.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${chosen.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                OutlinedButton({ bulkMoving = true }) { Text("Move") }
                OutlinedButton({ bulkDeleting = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton({ selected = emptySet() }) { Text("Cancel") }
            }
        } else Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (searching) Text("${entries.size} result${if (entries.size == 1) "" else "s"}", Modifier.padding(16.dp, 12.dp), style = MaterialTheme.typography.labelMedium)
                else Breadcrumbs(path) { path = path.take(it) }
            }
            IconButton({ searchOpen = !searchOpen; if (!searchOpen) query = "" }) { Ic(R.drawable.ic_search, description = if (searchOpen) "Close search" else "Search", tint = if (searchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        // Search stays out of the way until asked for.
        if (searchOpen || searching) {
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth().padding(12.dp, 0.dp, 12.dp, 8.dp).focusRequester(focus), singleLine = true,
                shape = RoundedCornerShape(10.dp),
                placeholder = { Text("Search files and folders") },
                trailingIcon = { if (searching) TextButton({ query = "" }) { Text("Clear") } },
            )
        }
        HorizontalDivider()
                }
            }
            if (entries.isEmpty()) {
                item {
            Column(Modifier.fillMaxWidth().padding(32.dp, 48.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Ic(if (searching) R.drawable.ic_search else R.drawable.ic_folder, size = 48.dp, tint = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(12.dp))
                Text(
                    when {
                        searching -> "Nothing matches “$query”."
                        tree.fileCount == 0 -> "No files in this pool yet."
                        else -> "This folder is empty."
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!searching) Text(
                    "Tap + to add files, or share them to UniDrive from another app.",
                    Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
                }
            } else {
                items(entries, key = { it.path }) { e ->
                    EntryRow(
                        e, showPath = searching, selecting = selected.isNotEmpty(), isSelected = e.path in selected,
                        onRename = { renaming = e }, onMove = { moving = e }, onDelete = { deleting = e },
                        onLongClick = { selected = selected + e.path },
                    ) {
                        if (selected.isNotEmpty()) selected = if (e.path in selected) selected - e.path else selected + e.path
                        else if (e.isDir) { query = ""; path = e.path.split('/').filter { it.isNotEmpty() } } else picked = e
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
    // One round button; the choices behind it appear only when it is tapped.
    if (selected.isEmpty()) Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
        androidx.compose.material3.FloatingActionButton({ fabMenu = true }, shape = RoundedCornerShape(14.dp), containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
            Ic(R.drawable.ic_add, description = "Add files or a folder", tint = MaterialTheme.colorScheme.onPrimary)
        }
        DropdownMenu(fabMenu, { fabMenu = false }) {
            DropdownMenuItem({ Text("Upload files") }, { fabMenu = false; picker.launch(arrayOf("*/*")) }, leadingIcon = { Ic(R.drawable.ic_upload, size = 20.dp) })
            DropdownMenuItem({ Text("New folder") }, { fabMenu = false; creating = true }, leadingIcon = { Ic(R.drawable.ic_new_folder, size = 20.dp) })
        }
    }
    }

    if (creating) NameDialog("New folder", "Folder name", "", "Create", { creating = false }) { model.newFolder(here, it); creating = false }
    renaming?.let { e -> NameDialog("Rename", "New name", e.name, "Rename", { renaming = null }) { model.rename(e, it); renaming = null } }
    moving?.let { e ->
        FolderPicker(tree.folders().filterNot { f -> e.isDir && (f == e.path || f.startsWith(e.path + "/")) }, "Move “${e.name}” to…", { moving = null }) {
            model.move(e, it); moving = null
        }
    }
    if (bulkMoving) FolderPicker(tree.folders().filterNot { f -> chosen.any { it.isDir && (f == it.path || f.startsWith(it.path + "/")) } }, "Move ${chosen.size} items to…", { bulkMoving = false }) {
        model.moveMany(chosen, it); bulkMoving = false; selected = emptySet()
    }
    if (bulkDeleting) AlertDialog(
        onDismissRequest = { bulkDeleting = false },
        title = { Text("Delete ${chosen.size} items?") },
        text = { Text("They will be deleted from your drives, with everything inside any folders. This can't be undone.") },
        confirmButton = { TextButton({ model.deleteMany(chosen); bulkDeleting = false; selected = emptySet() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ bulkDeleting = false }) { Text("Cancel") } },
    )
    placing?.let { e -> PlaceDialog(model, e) { placing = null } }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${e.name}?") },
            text = { Text(if (e.isDir) "This folder and everything in it will be deleted from your drives. This can't be undone." else "This file will be deleted from your drives. This can't be undone.") },
            confirmButton = { TextButton({ model.delete(e); deleting = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }

    picked?.let { e ->
        ModalBottomSheet(onDismissRequest = { picked = null }) {
            Column(Modifier.padding(24.dp, 0.dp, 24.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(e.name, style = MaterialTheme.typography.titleLarge)
                Text("${fmtBytes(e.size)} · ${e.category ?: ""} · ${fmtDate(e.modified)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ pendingSave = e; picked = null; saver.launch(e.name) }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Download") }
                // Where the pieces live is only needed now and then.
                Expandable(
                    "Where it's stored",
                    summary = when {
                        e.copies.size > 1 -> "${e.copies.size} full copies"
                        e.locations.size > 1 -> "Split across ${e.locations.size} drives"
                        else -> "On ${e.locations.firstOrNull() ?: "one drive"}"
                    },
                ) {
                    e.copies.forEachIndexed { i, labels ->
                        Text((if (e.copies.size > 1) "Copy ${i + 1}: " else "") + labels.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        if (e.copies.size > 1) "Each copy is a full backup." else if (e.locations.size > 1) "This file is split across these drives. Losing one loses the file." else "There is one copy. Add another drive to keep a backup.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton({ placing = e; picked = null }, Modifier.fillMaxWidth()) { Text("Choose where it's stored") }
                }
            }
        }
    }
}

@Composable
private fun Breadcrumbs(path: List<String>, go: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(8.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ go(0) }) { Text("My drive") }
        path.forEachIndexed { i, p ->
            Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ go(i + 1) }) { Text(p, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(e: Entry, showPath: Boolean, selecting: Boolean, isSelected: Boolean, onRename: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit, onLongClick: () -> Unit, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { selected = isSelected }.background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onClickLabel = if (e.isDir) "Open folder" else "Show details", onLongClick = onLongClick, onLongClickLabel = "Select").padding(16.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val color = if (e.isDir) MaterialTheme.colorScheme.primary else LocalCategoryColors.current.let { it[e.category] ?: it.getValue("Other") }
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(color.copy(alpha = 0.15f)), Alignment.Center) {
            Ic(if (e.isDir) R.drawable.ic_folder else fileIcon(e.category), tint = color, size = 22.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            val sub = buildString {
                if (showPath) append(e.path.substringBeforeLast('/').ifEmpty { "/" }).append(" · ")
                append(fmtBytes(e.size))
                val d = fmtDate(e.modified); if (d.isNotEmpty()) append(" · ").append(d)
            }
            Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!e.isDir && e.locations.size > 1) {
            Text("${e.locations.size} drives", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selecting) Ic(if (isSelected) R.drawable.ic_check_on else R.drawable.ic_check_off, description = if (isSelected) "Selected" else "Not selected", tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        else Box {
            IconButton({ menu = true }) { Ic(R.drawable.ic_more, description = "More actions for ${e.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; onRename() })
                DropdownMenuItem({ Text("Move to…") }, { menu = false; onMove() })
                DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menu = false; onDelete() })
            }
        }
    }
}

private fun fileIcon(category: String?) = when (category) {
    "Videos" -> R.drawable.ic_video
    "Images" -> R.drawable.ic_image
    "Audio" -> R.drawable.ic_audio
    "Archives" -> R.drawable.ic_archive
    "Code" -> R.drawable.ic_code
    else -> R.drawable.ic_file
}

@Composable
fun TransfersPanel(model: AppModel, onOpen: () -> Unit) {
    if (model.transfers.isEmpty()) return
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onOpen).padding(12.dp, 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Transfers", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            if (model.transfers.any { it.state != TransferState.Running && it.state != TransferState.Waiting }) TextButton(model::clearFinished) { Text("Clear finished") }
        }
        model.transfers.take(3).forEach { TransferRow(it, model) }
        if (model.transfers.size > 3) Text("+ ${model.transfers.size - 3} more · tap to see all", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}

/** Every transfer, with the ones that failed or were cancelled kept so they can be tried again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersSheet(model: AppModel, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(16.dp, 0.dp, 16.dp, 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Transfers", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (model.transfers.any { it.state != TransferState.Running && it.state != TransferState.Waiting }) TextButton(model::clearFinished) { Text("Clear finished") }
            }
            if (model.transfers.isEmpty()) Text("Nothing is uploading or downloading.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(model.transfers, key = { it.id }) { t -> TransferRow(t, model); HorizontalDivider(color = MaterialTheme.colorScheme.outline) }
            }
        }
    }
}

@Composable
private fun TransferRow(t: Transfer, model: AppModel) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            if (t.state == TransferState.Running || t.state == TransferState.Waiting) TextButton({ model.cancel(t) }) { Text("Cancel") }
            val again = t.retry
            if (again != null && (t.state == TransferState.Failed || t.state == TransferState.Cancelled)) TextButton(again) { Ic(R.drawable.ic_retry, size = 18.dp); Spacer(Modifier.width(6.dp)); Text("Try again") }
        }
        when (t.state) {
            TransferState.Waiting -> Text("Waiting…", style = MaterialTheme.typography.bodySmall)
            TransferState.Running -> {
                LinearProgressIndicator(progress = { if (t.total > 0) (t.done.toFloat() / t.total).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth())
                Text(if (t.upload && t.done == 0L) "Preparing…" else "${fmtBytes(t.done)} of ${fmtBytes(t.total)}", style = MaterialTheme.typography.bodySmall)
            }
            TransferState.Done -> Text(if (t.upload) "Uploaded" else "Saved", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            TransferState.Cancelled -> Text("Cancelled", style = MaterialTheme.typography.bodySmall)
            TransferState.Failed -> Text(t.error ?: "Failed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun NameDialog(title: String, label: String, initial: String, action: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = true) },
        confirmButton = { TextButton({ onDone(text) }, enabled = text.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** A list of folders to choose from, for moving things or placing shared files. */
@Composable
fun FolderPicker(folders: List<String>, title: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(folders) { f ->
                    Text(
                        if (f == "/") "My drive" else f.removePrefix("/"),
                        Modifier.fillMaxWidth().clickable { onPick(f) }.padding(vertical = 12.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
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

/** Pick the drives that should each hold a whole copy. Two or more drives means a backup. */
@Composable
private fun PlaceDialog(model: AppModel, e: Entry, onDismiss: () -> Unit) {
    val accounts = model.pool?.accounts ?: return
    val whole = remember(e) { e.copies.filter { it.size == 1 }.map { it[0] }.toSet() }
    var chosen by remember { mutableStateOf(accounts.filter { it.label in whole }.map { it.id }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Where is ${e.name} stored?") },
        text = {
            Column {
                Text("Tick the drives that should each keep a full copy. With two or more, losing one drive loses nothing.", style = MaterialTheme.typography.bodySmall)
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                accounts.forEach { a ->
                    Row(Modifier.fillMaxWidth().clickable { chosen = if (a.id in chosen) chosen - a.id else chosen + a.id }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Ic(if (a.id in chosen) R.drawable.ic_check_on else R.drawable.ic_check_off, tint = if (a.id in chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton({ model.setLocations(e, accounts.map { it.id }.filter { it in chosen }); onDismiss() }, enabled = chosen.isNotEmpty()) { Text("Apply") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
