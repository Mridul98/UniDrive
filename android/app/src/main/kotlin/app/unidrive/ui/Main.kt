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
    var pairing by rememberSaveable { mutableStateOf(false) }
    if (pairing) { PairScreen(model) { pairing = false }; return }
    var confirmOut by remember { mutableStateOf(false) }
    var devicesOpen by rememberSaveable { mutableStateOf(false) }
    val devices = model.pool?.devices.orEmpty()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenTitle("Settings", inset = 4.dp)
        SectionLabel("Your key")
        UniCard(PaddingValues(6.dp)) {
            ListRow("Set up another device", subtitle = "Show a pairing code or QR code", leading = { RowIcon(R.drawable.ic_qr) }, onClick = { pairing = true }) {
                Ic(R.drawable.ic_chevron, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
        }
        SectionLabel("This phone", Modifier.padding(top = 6.dp))
        UniCard(PaddingValues(6.dp)) {
            ListRow("Theme", leading = { RowIcon(R.drawable.ic_moon) }) {
                Segmented(listOf(ThemeMode.System to "System", ThemeMode.Light to "Light", ThemeMode.Dark to "Dark"), model.theme, model::chooseTheme)
            }
            ListRow("About UniDrive", subtitle = "Version ${model.version} · Many Google drives. One key.", leading = { RowIcon(R.drawable.ic_info) })
            ListRow(
                "Sign out of this phone", subtitle = "Your files stay on your drives",
                titleColor = MaterialTheme.colorScheme.error, leading = { RowIcon(R.drawable.ic_logout, MaterialTheme.colorScheme.error) }, onClick = { confirmOut = true },
            )
        }
        Text(
            "Your key and Google sign-in are kept in this phone's secure storage.",
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (confirmOut) AlertDialog(
        onDismissRequest = { confirmOut = false },
        title = { Text("Sign out of this phone?") },
        text = { Text("This removes your key and sign-in from this phone only. Your files and your other devices are not affected.") },
        confirmButton = { Button({ confirmOut = false; model.signOut() }, danger = true) { Text("Sign out") } },
        dismissButton = { TextButton({ confirmOut = false }) { Text("Cancel") } },
    )
}

/** Shows this pool's pairing code (and its QR code) only when asked, with a plain warning. */
@Composable
private fun PairScreen(model: AppModel, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val context = androidx.compose.ui.platform.LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("Set up another device", onBack = onBack)
        Column(Modifier.padding(20.dp, 4.dp, 20.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                "On the other phone or computer, choose “I have a pairing code” and scan this, or paste the code.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(
                Modifier.align(Alignment.CenterHorizontally).clip(RoundedCornerShape(24.dp)).background(Color.White)
                    .padding(18.dp).size(220.dp),
                Alignment.Center,
            ) {
                val c = code
                if (c == null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Ic(R.drawable.ic_lock, size = 36.dp, tint = Color(0xFF5B6475))
                    Text("Hidden until you\nchoose to show it", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = Color(0xFF5B6475))
                } else {
                    QrCode(c, Modifier.fillMaxSize())
                }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp, 6.dp, 6.dp, 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    code?.let { if (it.length > 22) it.take(20) + "…" else it } ?: "UD2-••••-••••",
                    Modifier.weight(1f), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1,
                )
                TextButton({ code = if (code == null) model.pairingCode() else null }) { Text(if (code == null) "Show" else "Hide") }
                if (code != null) TextButton({
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("UniDrive pairing code", code).apply {
                        // Keeps the code out of the clipboard preview and history where Android allows it.
                        description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    })
                }) { Text("Copy") }
            }
            model.keyFingerprint()?.let {
                Row(Modifier.padding(horizontal = 4.dp)) {
                    Text("Key fingerprint", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontWeight = FontWeight.Medium)
                }
            }
            Note("Anyone who has this code can open every file. Never send it in a chat or email, and don't post it anywhere.", Tone.Warn, R.drawable.ic_shield, title = "This code is a copy of your key")
        }
    }
}

/** A QR code drawn from [text]. */
@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        runCatching {
            com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0, com.google.zxing.EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M))
        }.getOrNull()
    }
    androidx.compose.foundation.Canvas(modifier) {
        val m = matrix ?: return@Canvas
        val cell = size.minDimension / m.width
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y)) {
            drawRect(Color(0xFF0E1525), androidx.compose.ui.geometry.Offset(x * cell, y * cell), androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
