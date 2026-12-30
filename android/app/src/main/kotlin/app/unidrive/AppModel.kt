package app.unidrive

import app.unidrive.ui.ThemeMode

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.unidrive.engine.AlreadyExistsException
import app.unidrive.engine.AuthExpiredException
import app.unidrive.engine.FileSource
import app.unidrive.engine.KeySlot
import app.unidrive.engine.InvalidPathException
import app.unidrive.engine.Paths
import app.unidrive.engine.DeviceInfo
import app.unidrive.engine.ManifestDevice
import app.unidrive.engine.ManifestSync
import app.unidrive.engine.PoolAccount
import app.unidrive.engine.PoolEditor
import app.unidrive.engine.PoolUsage
import app.unidrive.engine.Usage
import app.unidrive.engine.CancelledException
import app.unidrive.engine.Codes
import app.unidrive.engine.ConnectedPool
import app.unidrive.engine.DriveBackend
import app.unidrive.engine.Entry
import app.unidrive.engine.FileTree
import app.unidrive.engine.GoogleCredentials
import app.unidrive.engine.InvalidInputException
import app.unidrive.engine.OAuthLoopback
import app.unidrive.engine.PoolConnector
import app.unidrive.engine.PoolCreator
import app.unidrive.engine.PoolReader
import app.unidrive.engine.PoolScanner
import app.unidrive.engine.ScanResult
import app.unidrive.engine.UniDriveException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Where the person is in the app. */
sealed interface Stage {
    data object Loading : Stage
    data object Setup : Stage
    /** Busy. [cancellable] is true only while waiting for the person to sign in. */
    data class Working(val text: String, val cancellable: Boolean = false) : Stage
    /** Signed in to Google; now asking for the passphrase that opens (or will lock) the pool on [email]. */
    data class Passphrase(val email: String, val poolExists: Boolean, val alias: String? = null) : Stage
    data object Ready : Stage
}

enum class TransferState { Waiting, Running, Done, Failed, Cancelled }

class Transfer(val id: Int, val name: String, total: Long, val upload: Boolean = false) {
    var total by mutableStateOf(total)
    var done by mutableStateOf(0L)
    var state by mutableStateOf(if (upload) TransferState.Waiting else TransferState.Running)
    var error by mutableStateOf<String?>(null)
    /** Puts a failed or cancelled transfer back in the queue (uploads only). */
    var retry: (() -> Unit)? = null
}

/** Everything the screens show, and the work behind the buttons. */
class AppModel(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vault = Vault(app)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private val busy = AtomicInteger(0)
    private val cancelSignIn = AtomicBoolean(false)

    var stage by mutableStateOf<Stage>(Stage.Loading)
        private set
    var message by mutableStateOf<String?>(null)        // a problem to show on the current screen
    var pool by mutableStateOf<ConnectedPool?>(null)
        private set
    var scan by mutableStateOf<ScanResult?>(null)
        private set
    var tree by mutableStateOf<FileTree?>(null)
        private set
    var usage by mutableStateOf<PoolUsage?>(null)
        private set
    var refreshing by mutableStateOf(false)
        private set
    val transfers = mutableStateListOf<Transfer>()
    private var nextTransfer = 1

    // ------------------------------------------------------------------ look

    private val uiPrefs = app.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
    /** System, light or dark, chosen in Settings and kept on this phone. */
    var theme by mutableStateOf(runCatching { ThemeMode.valueOf(uiPrefs.getString("theme", null) ?: "System") }.getOrDefault(ThemeMode.System))
        private set
    fun chooseTheme(mode: ThemeMode) { theme = mode; uiPrefs.edit().putString("theme", mode.name).apply() }
    val version: String get() = BuildConfig.VERSION_NAME

    /** Where an account sits in the pool's list, which decides its colour on every screen. */
    fun accountIndex(label: String): Int = pool?.accounts?.indexOfFirst { it.label == label } ?: -1

    // ------------------------------------------------------------------ keeping the process alive

    /** Android cuts a background app's network, so any work that outlives the screen needs this. */
    private fun <T> keepAlive(text: String, block: () -> T): T {
        busy.incrementAndGet()
        KeepAliveService.start(app, text)
        try {
            return block()
        } finally {
            if (busy.decrementAndGet() == 0) KeepAliveService.stop(app)
        }
    }

    // ------------------------------------------------------------------ start up

    fun start() {
        if (stage != Stage.Loading) return
        pools = vault.load()
        val first = pools.current
        if (first == null) { stage = Stage.Setup; return }
        scope.launch { reconnect(first) }
    }

    private fun reconnect(entry: SavedPool) {
        val saved = entry.saved
        coverage = null   // another pool: its own accounts
        stage = Stage.Working("Opening ${entry.alias}…")
        try {
            keepAlive("Opening your pool…") {
                val creds = GoogleCredentials(saved.refreshToken, saved.clientId, saved.clientSecret)
                val backend = DriveBackend.connect(creds, saved.folderId, http)
                usePool(entry.id)
                open(Codes.masterOf(saved.keyText), creds, backend, saved.accountId, saved.label)
            }
        } catch (e: AuthExpiredException) {
            message = "Google sign-in for ${saved.label} expired. Sign in again, then enter the passphrase for ${entry.alias}."
            stage = Stage.Setup
        } catch (e: UniDriveException) {
            message = e.message
            // Keep what we have: the person can retry without losing their saved pool.
            stage = Stage.Setup
        } catch (e: Exception) {
            message = "Couldn't open ${entry.alias}: ${e.message}"
            stage = Stage.Setup
        }
    }

    // ------------------------------------------------------------------ several pools on one phone

    /** Every pool this phone has opened, by the name the person gave each. */
    var pools by mutableStateOf(Pools.Empty)
        private set

    /** The pool that is open (or was last open) on this phone. */
    val currentPool: SavedPool? get() = pools.current

    private fun anyTransferRunning() = transfers.any { it.state == TransferState.Running || it.state == TransferState.Waiting }

    /** Forgets what is on screen from the open pool, so another can be opened. Saved pools stay. */
    private fun closePool() {
        pool = null; scan = null; tree = null; usage = null; editor = null; shared = emptyList()
        transfers.clear()
        emptyFolders.clear()
    }

    /** Opens another saved pool. Refused while files are moving, because they belong to the open one. */
    fun switchPool(id: String) {
        val entry = pools.byId(id) ?: return
        if (pool != null && id == pools.active) return
        if (anyTransferRunning()) {
            message = "Wait for uploads and downloads to finish, or cancel them, before switching pools."
            return
        }
        message = null
        closePool()
        pools = pools.copy(active = id)
        vault.save(pools)
        scope.launch { reconnect(entry) }
    }

    /** Leaves the open pool (it stays saved) and goes back to Google sign-in to open or create another. */
    fun addPool() {
        if (anyTransferRunning()) {
            message = "Wait for uploads and downloads to finish, or cancel them, before adding a pool."
            return
        }
        message = null
        closePool()
        stage = Stage.Setup
    }

    fun renamePool(id: String, alias: String): String? {
        val name = cleanAlias(alias) ?: return "Give the pool a name of up to $MAX_ALIAS characters."
        pools = pools.copy(pools = pools.pools.map { if (it.id == id) it.copy(alias = name) else it })
        vault.save(pools)
        return null
    }

    /** Removes a pool from this phone only: its key, sign-in and saved passphrase. Nothing on the drives changes. */
    fun forgetPool(id: String) {
        val wasOpen = id == pools.current?.id && pool != null
        if (wasOpen && anyTransferRunning()) {
            message = "Wait for uploads and downloads to finish, or cancel them, before removing this pool."
            return
        }
        message = null
        folderPrefs.edit().remove(prefKey("empty", id)).remove(prefKey("paused", id)).apply()
        val rest = pools.pools.filter { it.id != id }
        val active = if (pools.active == id) rest.firstOrNull()?.id else pools.active
        pools = Pools(active, rest)
        vault.save(pools)
        if (wasOpen) {
            closePool()
            val next = pools.current
            if (next == null) stage = Stage.Setup else scope.launch { reconnect(next) }
        }
    }

    /** The passphrase saved for [id], or null. Only call this after the phone's screen lock was checked. */
    fun savedPassphrase(id: String): String? = pools.byId(id)?.passphrase

    /** Saved passphrases, by pool name, for filling in the passphrase box. */
    val savedPassphrases: List<Pair<String, String>> get() = pools.pools.mapNotNull { p -> p.passphrase?.let { p.alias to it } }

    /** Stops keeping the passphrase for [id] on this phone. */
    fun forgetPassphrase(id: String) {
        pools = pools.copy(pools = pools.pools.map { if (it.id == id) it.copy(passphrase = null) else it })
        vault.save(pools)
    }

    /** What the Settings screen is checking right now, or null. */
    var passphraseWork by mutableStateOf<String?>(null)
        private set

    /** Keeps [passphrase] for the open pool, after checking with the drives that it really opens this pool. */
    fun rememberPassphrase(passphrase: String, onDone: (String?) -> Unit) {
        val p = pool ?: return
        val entry = pools.current ?: return
        if (passphraseWork != null) return
        passphraseWork = "Checking your passphrase…"
        scope.launch {
            val problem = try {
                keepAlive("Checking your passphrase…") {
                    val key = p.accounts.firstNotNullOfOrNull { a -> runCatching { PoolConnector.unlockWithPassphrase(a.backend, passphrase) }.getOrNull() }
                    if (key == null || Codes.fingerprint(Codes.masterOf(key)) != Codes.fingerprint(p.master)) {
                        "That passphrase doesn't open ${entry.alias}. Check it and try again."
                    } else {
                        pools = pools.copy(pools = pools.pools.map { if (it.id == entry.id) it.copy(passphrase = passphrase) else it })
                        vault.save(pools)
                        null
                    }
                }
            } catch (e: Exception) {
                fail(e)
            } finally {
                passphraseWork = null
            }
            onDone(problem)
        }
    }

    /** Settings that belong to one pool are kept under its id (the first pool keeps the names from before). */
    private fun prefKey(base: String, id: String) = if (id == Vault.MIGRATED) base else "$base:$id"

    private var poolId: String = Vault.MIGRATED

    /** Reads the open pool's own settings: empty folders and paused accounts. */
    private fun usePool(id: String) {
        poolId = id
        emptyFolders.clear()
        folderPrefs.getStringSet(prefKey("empty", id), emptySet())?.forEach { runCatching { Paths.split(it) }.getOrNull()?.let(emptyFolders::add) }
        paused = folderPrefs.getStringSet(prefKey("paused", id), emptySet()) ?: emptySet()
    }

    private fun cleanAlias(alias: String): String? =
        alias.filter { !it.isISOControl() }.trim().takeIf { it.isNotEmpty() && it.length <= MAX_ALIAS }

    /** Adds the pool just opened (or updates it, if this phone already had it) and makes it the open one. */
    private fun remember(saved: Saved, alias: String, passphrase: String?) {
        val fp = Codes.fingerprint(Codes.masterOf(saved.keyText))
        val same = pools.pools.firstOrNull { Codes.fingerprint(Codes.masterOf(it.saved.keyText)) == fp }
        val name = cleanAlias(alias) ?: same?.alias ?: saved.label
        val entry = SavedPool(same?.id ?: poolId, name, passphrase, saved)
        pools = Pools(entry.id, if (same != null) pools.pools.map { if (it.id == same.id) entry else it } else pools.pools + entry)
        vault.save(pools)
    }

    /** The id the next pool opened will be saved under: an existing one if this phone already has its key. */
    private fun idFor(keyText: String): String {
        val fp = Codes.fingerprint(Codes.masterOf(keyText))
        return pools.pools.firstOrNull { Codes.fingerprint(Codes.masterOf(it.saved.keyText)) == fp }?.id
            ?: if (pools.pools.isEmpty() && !folderPrefs.contains("empty") && !folderPrefs.contains("paused")) Vault.MIGRATED else Pools.newId()
    }

    // ------------------------------------------------------------------ first-time setup

    fun cancelSetup() { cancelSignIn.set(true) }

    // ------------------------------------------------------------------ the Google sign-in page

    /** The screen the sign-in tab opens on top of. Weak, so it never keeps a closed screen alive. */
    var activity = WeakReference<Activity>(null)

    /** Sends the person to Google, waits for the answer, then brings them back to UniDrive. */
    private fun signInWithBrowser(clientId: String, clientSecret: String): GoogleCredentials {
        val creds = OAuthLoopback(clientId, clientSecret, ::openSignInPage, http)
        try {
            return creds.signIn(cancelSignIn)
        } finally {
            returnToApp()   // also after "Deny" or an error, where the message is in the app
        }
    }

    private fun openSignInPage(url: String) {
        val screen = activity.get()
        if (screen == null) {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            // A browser without tab support simply opens the page as before.
            screen.runOnUiThread { CustomTabsIntent.Builder().build().launchUrl(screen, Uri.parse(url)) }
        }
    }

    /** CLEAR_TOP closes the sign-in tab, which sits above the main screen in UniDrive's own task. */
    private fun returnToApp() {
        app.startActivity(
            Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }

    /** The Google client shipped inside the app, if this build has one. Then no code is needed to sign in. */
    val builtInClient: Pair<String, String>? =
        BuildConfig.GOOGLE_CLIENT_ID.takeIf { it.isNotBlank() }?.let { it to BuildConfig.GOOGLE_CLIENT_SECRET }

    /** A signed-in account waiting for its passphrase. */
    private class Pending(val creds: GoogleCredentials, val backend: DriveBackend, val id: String, val email: String, val exists: Boolean,
                          val clientId: String, val clientSecret: String)
    private var pending: Pending? = null

    /** Step 1 of the usual way in: sign in with Google, then see whether this account already has a pool. */
    fun signInWithGoogle() {
        val (clientId, clientSecret) = builtInClient ?: return
        message = null
        cancelSignIn.set(false)
        scope.launch {
            try {
                keepAlive("Signing in to Google…") {
                    stage = Stage.Working("Waiting for you to sign in to Google in the browser…", cancellable = true)
                    val creds = signInWithBrowser(clientId, clientSecret)
                    stage = Stage.Working("Looking for your pool…")
                    val backend = DriveBackend.connect(creds, null, http)
                    val (accountId, email) = backend.whoami()
                    val exists = backend.listObjects(mapOf("ud_kind" to "manifest")).any()
                    pending = Pending(creds, backend, accountId, email, exists, clientId, clientSecret)
                    stage = Stage.Passphrase(email, exists)
                }
            } catch (e: CancelledException) {
                message = "Sign-in was cancelled."; stage = Stage.Setup
            } catch (e: UniDriveException) {
                message = e.message; stage = Stage.Setup
            } catch (e: Exception) {
                message = "Something went wrong: ${e.message}"; stage = Stage.Setup
            }
        }
    }

    /**
     * Step 2: the passphrase opens the account's pool, or (if it has none, or [makeNew]) becomes the
     * new pool's passphrase. The pool is saved on this phone as [alias]; with [keep] the passphrase too.
     */
    fun finishWithPassphrase(passphrase: String, alias: String, keep: Boolean, makeNew: Boolean = false) {
        val p = pending ?: run { stage = Stage.Setup; return }
        message = null
        scope.launch {
            try {
                keepAlive("Opening your pool…") {
                    if (p.exists && !makeNew) {
                        stage = Stage.Working("Unlocking with your passphrase…")
                        val keyText = PoolConnector.unlockWithPassphrase(p.backend, passphrase)
                            ?: throw InvalidInputException(
                                if (p.backend.listObjects(mapOf("ud_kind" to "keyslot")).any())
                                    "That passphrase did not open a pool on this account. Check it and try again."
                                else
                                    "This account's pool has no passphrase yet. Open UniDrive on a computer that uses this pool and set one in Settings, then try again.")
                        val key = Codes.masterOf(keyText)
                        val saved = Saved(Codes.keyText(key), p.clientId, p.clientSecret, p.creds.refreshToken, p.id, p.email, p.backend.folderId)
                        usePool(idFor(saved.keyText))
                        open(key, p.creds, p.backend, p.id, p.email)
                        remember(saved, alias, passphrase.takeIf { keep })
                    } else {
                        PoolCreator.checkPassphrase(passphrase)
                        stage = Stage.Working("Setting up your pool…")
                        val created = PoolCreator.create(p.backend, p.id, p.email, p.creds, p.backend.folderId, passphrase, device(), allowExisting = p.exists)
                        val saved = Saved(created.keyText, p.clientId, p.clientSecret, p.creds.refreshToken, p.id, p.email, p.backend.folderId)
                        usePool(idFor(saved.keyText))
                        open(created.master, p.creds, p.backend, p.id, p.email)
                        remember(saved, alias, passphrase.takeIf { keep })
                    }
                    pending = null
                }
            } catch (e: UniDriveException) {
                closePool()
                message = e.message; stage = Stage.Passphrase(p.email, p.exists, alias)   // stay signed in; try again
            } catch (e: Exception) {
                closePool()
                message = "Something went wrong: ${e.message}"; stage = Stage.Passphrase(p.email, p.exists, alias)
            }
        }
    }

    /** Leaves the passphrase step and forgets the sign-in that was waiting. */
    fun cancelPending() { pending = null; message = null; stage = Stage.Setup }

    // ------------------------------------------------------------------ the pool

    /** Connects the rest of the pool from the manifest and reads every drive. */
    private fun open(master: ByteArray, creds: GoogleCredentials, first: DriveBackend, id: String, label: String) {
        val connected = PoolConnector.open(
            master, first, id, label,
            identityOf = { (it as DriveBackend).whoami().first },
            connect = { c, folder -> DriveBackend.connect(c, folder, http, create = false) },
            progress = { stage = Stage.Working(it) },
        )
        pool = connected
        editor = PoolEditor(connected.master, connected.accounts, paused = { paused })
        read(connected)
        syncManifest()
        stage = Stage.Ready
    }

    @Synchronized
    private fun read(p: ConnectedPool) {
        val r = PoolScanner.scan(p.accounts, p.master) { stage = if (stage is Stage.Ready) stage else Stage.Working(it) }
        scan = r
        usage = runCatching { Usage.compute(p.accounts, r) }.getOrNull()
        // A folder that now has files in it is a real folder: stop remembering it as empty.
        if (emptyFolders.removeAll { f -> r.files.any { it.path.size > f.size && it.path.subList(0, f.size) == f } }) saveFolders()
        tree = FileTree.build(r.files, p.accounts.associate { it.id to it.label }, emptyFolders)
    }

    /** Looks at the drives again (other devices may have added or changed files). */
    fun refresh() {
        val p = pool ?: return
        if (refreshing) return
        refreshing = true
        scope.launch {
            try {
                keepAlive("Refreshing…") { read(p); syncManifest() }
            } catch (e: UniDriveException) {
                message = e.message
            } finally {
                refreshing = false
            }
        }
    }

    // ------------------------------------------------------------------ downloads

    fun download(entry: Entry, target: Uri) {
        val p = pool ?: return
        val t = tree ?: return
        val file = t.file(entry.path)
        val transfer = Transfer(nextTransfer++, entry.name, file.size)
        transfers.add(0, transfer)
        scope.launch {
            val reader = PoolReader(p.master, p.accounts.associateBy { it.id })
            var last = 0L
            try {
                keepAlive("Downloading ${entry.name}…") {
                    reader.get(file, open = {
                        app.contentResolver.openOutputStream(target, "wt") ?: throw UniDriveException("Could not open the file to save into.")
                    }) { done, _ ->
                        val now = System.currentTimeMillis()
                        if (now - last > 150 || done == file.size) { last = now; transfer.done = done }
                        if (transfer.state == TransferState.Cancelled) throw CancelledException()
                    }
                }
                transfer.done = file.size
                transfer.state = TransferState.Done
            } catch (e: CancelledException) {
                transfer.state = TransferState.Cancelled
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, target) }
            } catch (e: Exception) {
                transfer.state = TransferState.Failed
                transfer.error = (e as? UniDriveException)?.message ?: "The download failed: ${e.message}"
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, target) }
            }
        }
    }

    fun cancel(t: Transfer) { if (t.state == TransferState.Running || t.state == TransferState.Waiting) t.state = TransferState.Cancelled }
    fun clearFinished() { transfers.removeAll { it.state != TransferState.Running && it.state != TransferState.Waiting } }

    // ------------------------------------------------------------------ changes to the pool

    /** Files shared into the app from another app, waiting for the person to pick a folder. */
    var shared by mutableStateOf<List<Uri>>(emptyList())

    private val uploads = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val pendingUploads = AtomicInteger(0)
    private val folderPrefs = app.getSharedPreferences("folders", android.content.Context.MODE_PRIVATE)
    private var editor: PoolEditor? = null

    /** Folders with nothing in them yet. The drives only know folders through files, so we remember these (per pool). */
    private val emptyFolders = linkedSetOf<List<String>>()

    private fun saveFolders() = folderPrefs.edit().putStringSet(prefKey("empty", poolId), emptyFolders.map { Paths.join(it) }.toSet()).apply()

    private fun rebuildTree() {
        val p = pool ?: return
        val r = scan ?: return
        tree = FileTree.build(r.files, p.accounts.associate { it.id to it.label }, emptyFolders)
    }

    private fun fail(e: Exception): String = (e as? UniDriveException)?.message ?: "Something went wrong: ${e.message}"

    fun newFolder(parent: String, name: String) {
        message = null
        try {
            val parts = Paths.split(parent) + Paths.validateName(name.trim())
            val t = tree ?: return
            if (t.exists(Paths.join(parts))) throw AlreadyExistsException("'${Paths.join(parts)}' already exists.")
            if (parts.size > 1 && !t.isDir(Paths.join(parts.dropLast(1)))) throw InvalidPathException("That location is a file.")
            emptyFolders += parts
            saveFolders()
            rebuildTree()
        } catch (e: UniDriveException) { message = e.message }
    }

    private fun displayInfo(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = -1L
        runCatching {
            app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        // A name the pool accepts: no slashes or control characters, no edge whitespace.
        name = name.replace(Regex("[/\\\u0000-\u001f\u007f]"), "_").trim().ifEmpty { "file" }
        if (name.toByteArray().size > Paths.MAX_NAME_BYTES) name = name.take(100)
        return name to size
    }

    /** "photo.jpg" -> "photo (1).jpg" until nothing is there. */
    private fun freeName(t: FileTree?, folder: List<String>, name: String): String {
        if (t == null) return name
        var n = name
        var i = 1
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        while (t.exists(Paths.join(folder + n))) n = name.substring(0, dot) + " (${i++})" + name.substring(dot)
        return n
    }

    /** Stores the chosen files in [folder]. They go one at a time; each shows in the transfers list. */
    fun upload(uris: List<Uri>, folder: String) {
        val p = pool ?: return
        val ed = editor ?: return
        message = null
        val dir = try { Paths.split(folder) } catch (e: UniDriveException) { message = e.message; return }
        val taken = mutableSetOf<String>()
        for (uri in uris) {
            val (raw, size) = displayInfo(uri)
            var name = freeName(tree, dir, raw)
            while (!taken.add(name)) name = freeName(tree, dir, name + "_")
            val t = Transfer(nextTransfer++, name, maxOf(size, 0L), upload = true)
            t.retry = { transfers.remove(t); upload(listOf(uri), folder) }
            transfers.add(0, t)
            pendingUploads.incrementAndGet()
            scope.launch(uploads) {
                try {
                    if (t.state == TransferState.Cancelled) return@launch
                    t.state = TransferState.Running
                    keepAlive("Uploading ${t.name}…") { uploadOne(ed, uri, dir + t.name, t) }
                    t.state = TransferState.Done
                } catch (e: CancelledException) {
                    t.state = TransferState.Cancelled
                } catch (e: Exception) {
                    t.state = TransferState.Failed
                    t.error = fail(e)
                } finally {
                    if (pendingUploads.decrementAndGet() == 0) {
                        // Every upload is done: look at the drives once, so the new files show up.
                        runCatching { keepAlive("Refreshing…") { read(p) } }
                    }
                }
            }
        }
    }

    private fun uploadOne(ed: PoolEditor, uri: Uri, dest: List<String>, t: Transfer) {
        // Copy first: a drive may ask for any part of a piece again after a hiccup, and a content
        // link can only be read once, front to back.
        val tmp = java.io.File(app.cacheDir, "up-${t.id}")
        try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (t.state == TransferState.Cancelled) throw CancelledException()
                    }
                }
            } ?: throw UniDriveException("Could not open this file.")
            FileSource(tmp).use { src ->
                t.total = src.size
                var last = 0L
                ed.put(dest, src) { done, total ->
                    val now = System.currentTimeMillis()
                    if (now - last > 150 || done == total) { last = now; t.done = done }
                    if (t.state == TransferState.Cancelled) throw CancelledException()
                }
            }
        } finally {
            tmp.delete()
        }
    }

    /** Moves or renames [entry]. [to] is its new full path, or an existing folder to move it into. */
    fun move(entry: Entry, to: String) = change("Moving ${entry.name}…") { ed, t ->
        val final = Paths.split(ed.move(t, entry.path, to))
        val old = Paths.split(entry.path)
        // Empty folders inside what moved go along with it.
        val moved = emptyFolders.filter { it.size >= old.size && it.subList(0, old.size) == old }
        emptyFolders.removeAll(moved.toSet())
        emptyFolders.addAll(moved.map { final + it.drop(old.size) })
        if (entry.isDir && t.filesUnder(entry.path).isEmpty()) emptyFolders += final
        saveFolders()
    }

    fun rename(entry: Entry, newName: String) {
        val parent = Paths.split(entry.path).dropLast(1)
        try { move(entry, Paths.join(parent + Paths.validateName(newName.trim()))) } catch (e: UniDriveException) { message = e.message }
    }

    fun delete(entry: Entry) = deleteMany(listOf(entry))

    fun deleteMany(entries: List<Entry>) = change(if (entries.size == 1) "Deleting ${entries[0].name}…" else "Deleting ${entries.size} items…") { ed, t ->
        for (e in entries) {
            ed.remove(t, e.path)
            val gone = Paths.split(e.path)
            emptyFolders.removeAll { it.size >= gone.size && it.subList(0, gone.size) == gone }
        }
        saveFolders()
    }

    /** Moves every one of [entries] into the folder [to]. */
    fun moveMany(entries: List<Entry>, to: String) = change("Moving ${entries.size} items…") { ed, t ->
        var tree = t
        for (e in entries) {
            val final = Paths.split(ed.move(tree, e.path, to))
            val old = Paths.split(e.path)
            val moved = emptyFolders.filter { it.size >= old.size && it.subList(0, old.size) == old }
            emptyFolders.removeAll(moved.toSet())
            emptyFolders.addAll(moved.map { final + it.drop(old.size) })
            if (e.isDir && tree.filesUnder(e.path).isEmpty()) emptyFolders += final
            // Later items must see what this move did, or two moves into one folder could clash unseen.
            val r = scan ?: continue
            tree = FileTree.build(r.files, pool!!.accounts.associate { it.id to it.label }, emptyFolders)
        }
        saveFolders()
    }

    /** Keeps one whole copy of the file on each of [accountIds], and nothing else. */
    fun setLocations(entry: Entry, accountIds: List<String>) {
        val p = pool ?: return
        val ed = editor ?: return
        val file = try { tree?.file(entry.path) ?: return } catch (e: UniDriveException) { message = e.message; return }
        val t = Transfer(nextTransfer++, "Copies of ${entry.name}", file.size, upload = true)
        transfers.add(0, t)
        message = null
        scope.launch(uploads) {
            t.state = TransferState.Running
            val tmp = java.io.File(app.cacheDir, "loc-${t.id}")
            try {
                keepAlive("Updating where ${entry.name} is stored…") {
                    ed.setLocations(file, accountIds, PoolReader(p.master, p.accounts.associateBy { it.id }), tmp,
                        bytes = { d, tot -> t.total = tot; t.done = d }) 
                    read(p)
                }
                t.state = TransferState.Done
            } catch (e: CancelledException) { t.state = TransferState.Cancelled
            } catch (e: Exception) { t.state = TransferState.Failed; t.error = fail(e) }
            finally { tmp.delete() }
        }
    }

    // ------------------------------------------------------------------ accounts and this device

    /** Accounts paused on this phone: nothing new is stored there. Reading still works. */
    var paused by mutableStateOf<Set<String>>(emptySet())
        private set

    /** What the account screen is doing right now ("Waiting for you to sign in…"), or null. */
    var accountWork by mutableStateOf<String?>(null)
        private set

    /** Which connected accounts can open this pool on a new device (by account id); null = not checked. */
    var coverage by mutableStateOf<Map<String, KeySlot.Coverage>?>(null)
        private set
    var coverageWork by mutableStateOf(false)
        private set

    /** Copies the pool's passphrase lock to every connected account that lacks it. */
    fun fixCoverage() {
        val p = pool ?: return
        if (coverageWork) return
        coverageWork = true
        message = null
        scope.launch {
            try {
                val states = KeySlot.fix(p.master, p.accounts)
                coverage = states
                if (states.values.any { it == KeySlot.Coverage.FULL }) message = "A Google Drive in this pool is full, so the passphrase lock couldn't be copied there. Free some space on it, then try again."
                else if (states.values.any { it != KeySlot.Coverage.OK }) message = "Some accounts couldn't be fixed. Check your connection and try again."
            } finally {
                coverageWork = false
            }
        }
    }

    fun setPaused(id: String, pause: Boolean) {
        paused = if (pause) paused + id else paused - id
        folderPrefs.edit().putStringSet(prefKey("paused", poolId), paused).apply()
    }

    private fun device(): DeviceInfo {
        val prefs = app.getSharedPreferences("device", android.content.Context.MODE_PRIVATE)
        val id = prefs.getString("id", null) ?: java.util.UUID.randomUUID().toString().replace("-", "").also { prefs.edit().putString("id", it).apply() }
        val name = (android.os.Build.MODEL ?: "Phone").filter { !it.isISOControl() }.trim().ifEmpty { "Phone" }
        return DeviceInfo(id, name, "android")
    }

    private fun deviceList(r: ManifestSync.Result): List<ManifestDevice> = r.devices.mapNotNull { o ->
        fun s(k: String) = o[k]?.jsonPrimitive?.content ?: ""
        fun n(k: String) = o[k]?.jsonPrimitive?.doubleOrNull ?: 0.0
        if (s("removed") == "true") null else ManifestDevice(s("id"), s("name"), s("platform"), n("added_at"), n("last_seen"), n("updated"))
    }

    /**
     * Makes the pool's account list the same on every drive, and lists this phone among the
     * computers. Best effort: a drive that can't be written to now is simply tried next time.
     */
    @Synchronized
    private fun syncManifest(changes: List<kotlinx.serialization.json.JsonObject> = emptyList()): ManifestSync.Result? {
        val p = pool ?: return null
        val r = scan ?: return null
        val writable = p.accounts.filter { it.label !in r.unreachable }
        val result = ManifestSync.reconcile(p.master, writable, r.manifests, device(), changes)
        pool = p.copy(devices = deviceList(result))
        // An account added later gets the passphrase slot too, so it can open the pool elsewhere.
        runCatching { coverage = KeySlot.fix(p.master, writable) }
        return result
    }

    /**
     * Signs in to another Google account and adds it to the pool for every device. With
     * [expectedId] it replaces the sign-in of that account instead (when it expired).
     */
    fun addAccount() {
        val p = pool ?: return
        val saved = pools.current?.saved ?: return
        if (accountWork != null) return
        message = null
        cancelSignIn.set(false)
        accountWork = "Waiting for you to sign in to Google in the browser…"
        scope.launch {
            try {
                keepAlive("Adding a Google account…") {
                    val creds = signInWithBrowser(saved.clientId, saved.clientSecret)
                    accountWork = "Setting up the new account…"
                    val backend = DriveBackend.connect(creds, null, http)
                    val (id, email) = backend.whoami()
                    if (p.accounts.any { it.id == id }) throw InvalidInputException("$email is already in this pool.")
                    val entry = ManifestSync.accountEntry(creds, id, email, backend.folderId, System.currentTimeMillis() / 1000.0)
                    val accounts = p.accounts + PoolAccount(id, email, backend)
                    val result = ManifestSync.reconcile(p.master, accounts, scan?.manifests ?: emptyList(), device(), listOf(entry))
                    pool = p.copy(accounts = accounts, failures = p.failures.filterNot { it.first == email }, devices = deviceList(result))
                    editor = PoolEditor(p.master, accounts, paused = { paused })
                    accountWork = "Reading your files…"
                    read(pool!!)
                    runCatching { coverage = KeySlot.fix(p.master, accounts) }
                }
            } catch (e: CancelledException) {
                message = "Sign-in was cancelled."
            } catch (e: Exception) {
                message = fail(e)
            } finally {
                accountWork = null
            }
        }
    }

    /**
     * Stops using an account on every device. Nothing is deleted from it: files that were only
     * there are hidden until it is connected again.
     */
    fun disconnectAccount(id: String) {
        val p = pool ?: return
        if (id == pools.current?.saved?.accountId) {
            message = "This phone opens your pool through that account, so it can't be disconnected here. Disconnect it from a computer, or remove this pool from this phone first."
            return
        }
        if (accountWork != null) return
        message = null
        accountWork = "Disconnecting…"
        scope.launch {
            try {
                keepAlive("Disconnecting an account…") {
                    val accounts = p.accounts.filter { it.id != id }
                    val result = ManifestSync.reconcile(p.master, accounts, scan?.manifests ?: emptyList(), device(),
                        listOf(ManifestSync.removal(id, System.currentTimeMillis() / 1000.0)))
                    if (result.failed.isNotEmpty()) message = "Disconnected, but couldn't tell ${result.failed.joinToString(", ")} yet. It will sync on the next refresh."
                    pool = p.copy(accounts = accounts, devices = deviceList(result))
                    editor = PoolEditor(p.master, accounts, paused = { paused })
                    setPaused(id, false)
                    read(pool!!)
                }
            } catch (e: Exception) {
                message = fail(e)
            } finally {
                accountWork = null
            }
        }
    }

    fun keyFingerprint(): String? = pool?.let { Codes.fingerprint(it.master) }

    private fun change(text: String, block: (PoolEditor, FileTree) -> Unit) {
        val p = pool ?: return
        val ed = editor ?: return
        val t = tree ?: return
        message = null
        scope.launch {
            try {
                keepAlive(text) { block(ed, t); read(p) }
            } catch (e: Exception) {
                message = fail(e)
                runCatching { keepAlive("Refreshing…") { read(p) } }   // show what really happened
            }
        }
    }

    private companion object { const val MAX_ALIAS = 60 }
}
