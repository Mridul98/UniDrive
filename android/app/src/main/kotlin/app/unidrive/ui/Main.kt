package app.unidrive.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.unidrive.AppModel
import app.unidrive.R
import app.unidrive.Stage
import app.unidrive.TransferState
import app.unidrive.engine.KeySlot

@Composable
fun UniDriveRoot(model: AppModel) {
    // The intro plays once per launch, over the system splash's ink, then hands over.
    var introDone by rememberSaveable { mutableStateOf(false) }
    val intro = !introDone || model.stage == Stage.Loading
    // The intro is always on ink, so it uses the dark theme (light status bar icons) whatever the setting.
    UniDriveTheme(if (intro) ThemeMode.Dark else model.theme) {
        if (intro) {
            Intro(onDone = { introDone = true })
            return@UniDriveTheme
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                when (val s = model.stage) {
                    Stage.Loading -> {}
                    Stage.Setup, is Stage.Working -> if (model.pool == null || s == Stage.Setup) SetupScreen(model) else Home(model)
                    is Stage.Passphrase -> PassphraseScreen(model, s)
                    Stage.Ready -> Home(model)
                }
            }
        }
    }
}

/** The splash animation: pieces arrive from each account, the key seals them, the name appears. */
@Composable
private fun Intro(onDone: () -> Unit) {
    var sealed by remember { mutableStateOf(false) }
    val words by animateFloatAsState(if (sealed) 1f else 0f, tween(350), label = "wordmark", finishedListener = { onDone() })
    Column(Modifier.fillMaxSize().background(Color(0xFF0E1525)), Arrangement.Center, Alignment.CenterHorizontally) {
        SealMark(168.dp, colors = MarkColors.onInk, dot = Color.White, description = "UniDrive") { sealed = true }
        Spacer(Modifier.height(28.dp))
        Column(Modifier.alpha(words), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("UniDrive", style = MaterialTheme.typography.displaySmall, color = Color.White)
            Text("Many drives. One key. Only yours.", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF9AA3B5))
        }
    }
}

private val tabs = listOf("Files" to R.drawable.ic_folder, "Storage" to R.drawable.ic_pie, "Accounts" to R.drawable.ic_people, "Settings" to R.drawable.ic_settings)

@Composable
private fun Home(model: AppModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showTransfers by remember { mutableStateOf(false) }
    if (showTransfers) TransfersSheet(model) { showTransfers = false }
    if (model.shared.isNotEmpty()) {
        FolderPicker(model.tree?.folders() ?: listOf("/"), "Upload ${model.shared.size} file${if (model.shared.size == 1) "" else "s"} to…", "Upload here", { model.shared = emptyList() }) {
            model.upload(model.shared, it); model.shared = emptyList(); tab = 0
        }
    }
    Column(Modifier.fillMaxSize()) {
        model.message?.let { Note(it, Tone.Bad, R.drawable.ic_warn, Modifier.padding(16.dp, 8.dp, 16.dp, 0.dp), onClick = { model.message = null }) }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> FilesScreen(model)
                1 -> StorageScreen(model)
                2 -> AccountsScreen(model)
                else -> SettingsScreen(model)
            }
        }
        TransfersStrip(model) { showTransfers = true }
        // The bar's labels are short and must stay on one line, so text size there stops growing at 1.2x.
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.2f))) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    tabs.forEachIndexed { i, (name, icon) ->
                        NavigationBarItem(
                            selected = tab == i, onClick = { tab = i },
                            icon = { Ic(icon) },
                            label = { Text(name, style = MaterialTheme.typography.labelSmall) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant, unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** A refresh button that turns into the working mark while the drives are being read. */
@Composable
fun RefreshAction(model: AppModel) {
    if (model.refreshing) Box(Modifier.size(48.dp), Alignment.Center) { WorkingMark(28.dp, description = "Refreshing") }
    else IconButton(model::refresh) { Ic(R.drawable.ic_refresh, description = "Refresh") }
}

/** The dark strip above the tabs while anything is moving: what, how far, and a way to see it all. */
@Composable
private fun TransfersStrip(model: AppModel, onOpen: () -> Unit) {
    if (model.transfers.isEmpty()) return
    val active = model.transfers.filter { it.state == TransferState.Running || it.state == TransferState.Waiting }
    val failed = model.transfers.count { it.state == TransferState.Failed }
    val running = active.firstOrNull { it.state == TransferState.Running }
    val up = active.count { it.upload }
    val down = active.size - up
    val title = when {
        active.isEmpty() && failed > 0 -> "$failed transfer${if (failed == 1) "" else "s"} failed"
        active.isEmpty() -> "All transfers finished"
        up > 0 && down == 0 -> "Uploading $up file${if (up == 1) "" else "s"}"
        down > 0 && up == 0 -> "Downloading $down file${if (down == 1) "" else "s"}"
        else -> "${active.size} transfers"
    }
    val detail = when {
        running == null -> if (active.isNotEmpty()) "Waiting…" else "Tap to see them"
        running.upload && running.done == 0L -> "Encrypting ${running.name}"
        running.total > 0 -> "${running.name} · ${(running.done * 100 / running.total).coerceIn(0, 100)}%"
        else -> running.name
    }
    val strip = if (LocalUni.current.dark) MaterialTheme.colorScheme.surfaceContainerHighest else Color(0xFF0E1525)
    Row(
        Modifier.padding(12.dp, 0.dp, 12.dp, 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(strip)
            .clickable(onClickLabel = "Show transfers", onClick = onOpen).padding(12.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (active.isNotEmpty()) TransferMark(34.dp, upload = up >= down, colors = MarkColors.onInk, dot = Color.White)
        else Mark(size = 34.dp, colors = MarkColors.onInk, dot = Color.White)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Color.White)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Color(0xFFC9CEDA), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("View", style = MaterialTheme.typography.labelLarge, color = Color(0xFF8FB0FF))
    }
}

// ------------------------------------------------------------------ accounts

@Composable
private fun AccountsScreen(model: AppModel) {
    val pool = model.pool ?: return
    val scan = model.scan
    val unprotected = scan?.files?.count { it.copies.size <= 1 } ?: 0
    var disconnecting by remember { mutableStateOf<app.unidrive.engine.PoolAccount?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle("Accounts", inset = 4.dp) { RefreshAction(model) } }
        if (unprotected > 0) item {
            var open by rememberSaveable { mutableStateOf(false) }
            Note(
                if (open) "Each is stored on one account only. If that account is lost, so are they. Open a file and choose where it's stored to keep a copy on a second account."
                else "Tap to see why this matters.",
                Tone.Warn, R.drawable.ic_warn,
                title = "$unprotected file${if (unprotected == 1) " has" else "s have"} no second copy",
                onClick = { open = !open },
            )
        }
        items(pool.accounts, key = { it.id }) { a ->
            AccountCard(model, a, pool.accounts.indexOf(a)) { disconnecting = a }
        }
        if (pool.failures.isNotEmpty()) items(pool.failures) { (label, why) ->
            UniCard(spacing = 10.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Badge("Couldn't connect", Tone.Bad)
                }
                Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (model.accountWork == null) SmallButton(model::addAccount, primary = true) { Text("Sign in again") }
            }
        }
        item {
            val work = model.accountWork
            if (work != null) UniCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    WorkingMark(32.dp)
                    Text(work, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    SmallButton(model::cancelSetup) { Text("Cancel") }
                }
            } else OutlinedButton(model::addAccount, Modifier.fillMaxWidth()) {
                Ic(R.drawable.ic_add, size = 20.dp, tint = MaterialTheme.colorScheme.primary); HSpace(8.dp); Text("Add a Google account")
            }
        }
        scan?.let { s ->
            val notes = buildList {
                if (s.unreachable.isNotEmpty()) add("Couldn't read ${s.unreachable.joinToString(", ")} just now. Their files are hidden until you refresh.")
                if (s.unreadable > 0) add("${s.unreadable} stored piece(s) can't be read with this key.")
                if (s.incomplete > 0) add("${s.incomplete} file(s) are incomplete on the drives.")
            }
            if (notes.isNotEmpty()) item {
                UniCard(PaddingValues(16.dp, 4.dp)) {
                    Expandable("${notes.size} thing${if (notes.size == 1) "" else "s"} to check") {
                        notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
    disconnecting?.let { a ->
        val only = model.usage?.drives?.firstOrNull { it.id == a.id }?.onlyHere ?: 0
        val idx = pool.accounts.indexOf(a)
        AlertDialog(
            onDismissRequest = { disconnecting = null },
            icon = {
                val base = if (LocalUni.current.dark) MarkColors.onInk else MarkColors.onLight
                Mark(size = 56.dp, colors = base.mapIndexed { i, c -> if (i == (idx % 3)) MaterialTheme.colorScheme.outline else c })
            },
            title = { Text("Disconnect ${a.label}?", textAlign = TextAlign.Center) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("UniDrive stops using this account on all your devices. Nothing is moved or deleted from it.")
                    if (only > 0) Note("They won't open until you connect it again.", Tone.Bad, R.drawable.ic_warn, title = "$only file${if (only == 1) " is" else "s are"} only on this account.")
                }
            },
            confirmButton = { Button({ disconnecting = null; model.disconnectAccount(a.id) }, danger = true) { Text("Disconnect") } },
            dismissButton = { TextButton({ disconnecting = null }) { Text("Keep it") } },
        )
    }
}

@Composable
private fun AccountCard(model: AppModel, a: app.unidrive.engine.PoolAccount, index: Int, onDisconnect: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var open by rememberSaveable(a.id) { mutableStateOf(false) }
    val isPaused = a.id in model.paused
    val d = model.usage?.drives?.firstOrNull { it.id == a.id }
    UniCard(PaddingValues(16.dp, 12.dp, 4.dp, 14.dp), 10.dp, Modifier.clip(MaterialTheme.shapes.medium).clickable(onClickLabel = if (open) "Hide details" else "Show details") { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AccountDot(index, 14.dp)
            Column(Modifier.weight(1f)) {
                Text("Account ${index + 1}", style = MaterialTheme.typography.titleMedium)
                Text(a.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            when {
                isPaused -> Badge("Paused", Tone.Warn)
                d == null -> Badge("Reading…")
                d.status == "auth_expired" -> Badge("Sign-in expired", Tone.Bad)
                d.status != "ok" -> Badge("Unreachable", Tone.Bad)
                else -> Badge("✓ Connected", Tone.Ok)
            }
            Box {
                IconButton({ menu = true }) { Ic(R.drawable.ic_more, description = "More actions for ${a.label}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(if (isPaused) "Resume" else "Pause") }, { menu = false; model.setPaused(a.id, !isPaused) })
                    DropdownMenuItem({ Text("Disconnect", color = MaterialTheme.colorScheme.error) }, { menu = false; onDisconnect() })
                }
            }
        }
        Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d != null && d.status == "ok") {
                val total = (d.total ?: ((d.used ?: 0) + 1)).coerceAtLeast(1).toFloat()
                val ours = d.unidriveBytes
                val other = ((d.used ?: 0) - ours).coerceAtLeast(0)
                Meter(listOf(ours / total to accountColor(index), other / total to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)), height = 8.dp)
                Row {
                    Text("UniDrive ${fmtBytes(ours)} · ${d.files} file${if (d.files == 1) "" else "s"}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (d.total == null) "${fmtBytes(d.used ?: 0)} used" else "${fmtBytes(d.free ?: 0)} free", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (d != null) Text(d.message.ifEmpty { "Can't reach this drive right now. Its files can't open until it's back." }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (isPaused) SmallButton({ model.setPaused(a.id, false) }) { Ic(R.drawable.ic_refresh, size = 18.dp); HSpace(6.dp); Text("Resume") }
            else if (d?.status == "auth_expired" && model.accountWork == null) SmallButton(model::addAccount, primary = true) { Text("Sign in again") }
            AnimatedVisibility(open) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (d != null && d.onlyHere > 0) Text("⚠ ${d.onlyHere} of its files exist only here.", style = MaterialTheme.typography.bodySmall, color = LocalUni.current.warnText)
                    if (isPaused) Text("Paused: new files won't be stored here from this phone. Existing files still open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (d?.total != null) Text("Google account: ${fmtBytes(d.used ?: 0)} of ${fmtBytes(d.total!!)} used.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ settings

@Composable
private fun SettingsScreen(model: AppModel) {
    val current = model.currentPool
    var confirmRemove by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var savingPhrase by remember { mutableStateOf(false) }
    var shownPhrase by remember { mutableStateOf<String?>(null) }
    var switching by remember { mutableStateOf(false) }
    var devicesOpen by rememberSaveable { mutableStateOf(false) }
    val devices = model.pool?.devices.orEmpty()
    val context = androidx.compose.ui.platform.LocalContext.current
    if (switching) PoolsSheet(model) { switching = false }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenTitle("Settings", inset = 4.dp)
        if (current != null) {
            SectionLabel("This pool")
            UniCard(PaddingValues(6.dp)) {
                ListRow("Name", subtitle = current.alias + " · only on this phone", leading = { RowIcon(R.drawable.ic_rename) }, onClick = { renaming = true }, onClickLabel = "Rename this pool") {
                    Ic(R.drawable.ic_chevron, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (current.passphrase != null) {
                    var menu by remember { mutableStateOf(false) }
                    ListRow("Passphrase", subtitle = "Saved on this phone", leading = { RowIcon(R.drawable.ic_key) }) {
                        SmallButton({
                            unlockWithScreenLock(context, "Show passphrase for ${current.alias}", onFail = { model.message = it }) {
                                shownPhrase = model.savedPassphrase(current.id)
                            }
                        }) { Text("Show") }
                        Box {
                            IconButton({ menu = true }) { Ic(R.drawable.ic_more, description = "More passphrase actions", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Don't keep it on this phone") }, { menu = false; model.forgetPassphrase(current.id) })
                            }
                        }
                    }
                } else {
                    ListRow(
                        "Passphrase", subtitle = if (model.passphraseWork != null) model.passphraseWork else "Not saved on this phone",
                        leading = { RowIcon(R.drawable.ic_key) },
                    ) { if (model.passphraseWork == null) SmallButton({ savingPhrase = true }) { Text("Save") } else WorkingMark(28.dp) }
                }
                OpensWith(model)
                ListRow(
                    "Switch pool", subtitle = "${model.pools.pools.size} on this phone · add another",
                    leading = { RowIcon(R.drawable.ic_people) }, onClick = { switching = true },
                ) { Ic(R.drawable.ic_chevron, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (devices.isNotEmpty()) {
                    ListRow(
                        "Devices using this pool", subtitle = "${devices.size} " + (if (devices.size == 1) "device" else "devices") + " · " + devices.map { it.name.ifEmpty { "Unnamed" } }.distinct().joinToString(", "),
                        leading = { RowIcon(R.drawable.ic_laptop) }, onClick = { devicesOpen = !devicesOpen }, onClickLabel = if (devicesOpen) "Hide devices" else "Show devices",
                    ) { Ic(R.drawable.ic_chevron, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    AnimatedVisibility(devicesOpen) {
                        Column(Modifier.padding(start = 46.dp, bottom = 6.dp)) {
                            devices.forEach { dv ->
                                val phone = dv.platform.contains("android", true) || dv.platform.contains("ios", true)
                                ListRow(dv.name.ifEmpty { "Unnamed" }, subtitle = dv.platform, leading = { RowIcon(if (phone) R.drawable.ic_phone else R.drawable.ic_laptop) })
                            }
                        }
                    }
                }
                ListRow(
                    "Remove this pool from this phone", subtitle = "Your files stay on your drives",
                    titleColor = MaterialTheme.colorScheme.error, leading = { RowIcon(R.drawable.ic_logout, MaterialTheme.colorScheme.error) }, onClick = { confirmRemove = true },
                )
            }
            Text(
                "To open this pool on another phone or computer, sign in with one of its Google accounts and enter its passphrase.",
                Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SectionLabel("This phone", Modifier.padding(top = 6.dp))
        UniCard(PaddingValues(6.dp)) {
            ListRow("Theme", leading = { RowIcon(R.drawable.ic_moon) }) {
                Segmented(listOf(ThemeMode.System to "System", ThemeMode.Light to "Light", ThemeMode.Dark to "Dark"), model.theme, model::chooseTheme)
            }
            ListRow("About UniDrive", subtitle = "Version ${model.version} · Many Google drives. One key.", leading = { RowIcon(R.drawable.ic_info) })
        }
        model.keyFingerprint()?.let {
            Row(Modifier.padding(horizontal = 4.dp)) {
                Text("Key fingerprint", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            "Your keys, Google sign-ins and saved passphrases are kept in this phone's secure storage.",
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (current == null) return
    if (renaming) NameDialog("Rename pool", "Name", current.alias, "Rename", { renaming = false }) { name ->
        val problem = model.renamePool(current.id, name)
        if (problem != null) model.message = problem
        renaming = false
    }
    if (savingPhrase) SavePassphraseDialog(model, current.alias) { savingPhrase = false }
    shownPhrase?.let { phrase ->
        AlertDialog(
            onDismissRequest = { shownPhrase = null },
            title = { Text("Passphrase for ${current.alias}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(phrase, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    Note("Anyone who has it and gets into one of your Google accounts can open every file. Never send it in a chat or email.", Tone.Warn, R.drawable.ic_shield)
                }
            },
            confirmButton = { TextButton({ shownPhrase = null }) { Text("Hide") } },
        )
    }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text("Remove ${current.alias} from this phone?") },
        text = {
            Text(
                "This removes the pool's key, sign-in" + (if (current.passphrase != null) " and saved passphrase" else "") +
                    " from this phone only. Your files and your other devices are not affected. To open it here again you'll need its passphrase.",
            )
        },
        confirmButton = { Button({ confirmRemove = false; model.forgetPool(current.id) }, danger = true) { Text("Remove") } },
        dismissButton = { TextButton({ confirmRemove = false }) { Text("Cancel") } },
    )
}

/**
 * Each Google account in the pool, and whether signing in with it (plus the passphrase) opens
 * the pool on a new device. Fix copies the stored lock as it is: no passphrase, files untouched.
 */
@Composable
private fun OpensWith(model: AppModel) {
    val p = model.pool ?: return
    val states = model.coverage
    var open by rememberSaveable { mutableStateOf(false) }
    val needs = p.accounts.count { states?.get(it.id) != null && states[it.id] != KeySlot.Coverage.OK } + p.failures.size
    val subtitle = when {
        model.coverageWork -> "Fixing…"
        states == null -> "Checks on the next refresh"
        needs == 0 -> "All ${p.accounts.size} can open it on a new device"
        else -> "$needs need a fix"
    }
    ListRow(
        "Accounts that can open this pool", subtitle = subtitle,
        leading = { RowIcon(if (needs == 0) R.drawable.ic_shield else R.drawable.ic_warn, if (needs == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) },
        onClick = { open = !open }, onClickLabel = if (open) "Hide accounts" else "Show accounts",
    ) { Ic(R.drawable.ic_chevron, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    AnimatedVisibility(open) {
        Column(Modifier.padding(start = 46.dp, bottom = 6.dp)) {
            p.accounts.forEach { a ->
                val s = states?.get(a.id)
                val (text, canFix) = when (s) {
                    KeySlot.Coverage.OK -> "Can open this pool" to false
                    KeySlot.Coverage.MISSING -> "Can't open it yet: the passphrase lock hasn't been copied here" to true
                    KeySlot.Coverage.FULL -> "Its Google Drive is full. Free some space, then fix" to true
                    KeySlot.Coverage.SIGNIN -> "Its Google sign-in has expired" to false
                    KeySlot.Coverage.ERROR -> "Couldn't check it. Try again" to true
                    null -> "Not checked yet" to false
                }
                ListRow(a.label, subtitle = text, leading = { RowIcon(if (s == KeySlot.Coverage.OK) R.drawable.ic_check else R.drawable.ic_warn) }) {
                    if (canFix) {
                        if (model.coverageWork) WorkingMark(28.dp) else SmallButton({ model.fixCoverage() }) { Text("Fix") }
                    }
                }
            }
            p.failures.forEach { (label, _) ->
                ListRow(label, subtitle = "Its Google sign-in has expired. Sign in to it again to fix", leading = { RowIcon(R.drawable.ic_warn) }) {
                    if (model.accountWork != null) WorkingMark(28.dp) else SmallButton({ model.addAccount() }) { Text("Sign in & fix") }
                }
            }
            if (needs > 0) Text(
                "Fix copies the pool's passphrase lock to that account. It doesn't need your passphrase and doesn't touch your files.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Asks for the open pool's passphrase and keeps it once the drives confirm it opens this pool. */
@Composable
private fun SavePassphraseDialog(model: AppModel, alias: String, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    val busy = model.passphraseWork != null
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Save passphrase") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Enter the passphrase for $alias. UniDrive checks it with your drives, then keeps it locked in this phone's secure storage.")
                androidx.compose.material3.OutlinedTextField(
                    text, { text = it; problem = null }, label = { Text("Passphrase") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    shape = RoundedCornerShape(14.dp),
                )
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button({ model.rememberPassphrase(text) { p -> if (p == null) onDismiss() else problem = p } }, enabled = text.isNotBlank() && !busy) {
                Text(if (busy) "Checking…" else "Save")
            }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

/** The open pool's name as the Files title. Tapping it lists the other pools on this phone. */
@Composable
fun PoolTitle(model: AppModel, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    if (open) PoolsSheet(model) { open = false }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Switch pool") { open = true }.padding(8.dp, 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(model.currentPool?.alias ?: "My drive", Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineMedium)
                Ic(R.drawable.ic_chevron, Modifier.rotate(90f), size = 20.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        actions()
    }
}

/** Every pool on this phone by its name, with the open one ticked, and a way to add another. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PoolsSheet(model: AppModel, onDismiss: () -> Unit) {
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(20.dp, 0.dp, 20.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Your pools", style = MaterialTheme.typography.titleLarge)
            Text("Each pool has its own passphrase and Google accounts. Switching keeps every pool saved here.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            val active = model.currentPool?.id
            model.pools.pools.forEach { p ->
                ListRow(
                    p.alias, subtitle = p.saved.label, leading = { Mark(size = 28.dp) },
                    onClick = { onDismiss(); model.switchPool(p.id) }, onClickLabel = "Open ${p.alias}",
                ) { if (p.id == active) Ic(R.drawable.ic_check, size = 20.dp, tint = MaterialTheme.colorScheme.primary, description = "Open now") }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
            ListRow(
                "Add another pool", subtitle = "Sign in with Google, then enter its passphrase",
                titleColor = MaterialTheme.colorScheme.primary, leading = { RowIcon(R.drawable.ic_add, MaterialTheme.colorScheme.primary) },
                onClick = { onDismiss(); model.addPool() },
            )
        }
    }
}

/**
 * Runs [onOk] after the person proves it's them with the phone's screen lock (fingerprint, face,
 * PIN, pattern or password). With no screen lock set, it refuses and says why.
 */
private fun unlockWithScreenLock(context: android.content.Context, title: String, onFail: (String) -> Unit, onOk: () -> Unit) {
    val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<androidx.fragment.app.FragmentActivity>().firstOrNull() ?: return onFail("Couldn't ask for your screen lock here.")
    val allowed = androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
    if (androidx.biometric.BiometricManager.from(activity).canAuthenticate(allowed) != androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS) {
        return onFail("Set a screen lock on this phone first (Settings, Security). UniDrive only shows a saved passphrase after you unlock.")
    }
    val prompt = androidx.biometric.BiometricPrompt(
        activity, androidx.core.content.ContextCompat.getMainExecutor(activity),
        object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) = onOk()
        },
    )
    prompt.authenticate(
        androidx.biometric.BiometricPrompt.PromptInfo.Builder().setTitle(title)
            .setSubtitle("Confirm it's you").setAllowedAuthenticators(allowed).build(),
    )
}
