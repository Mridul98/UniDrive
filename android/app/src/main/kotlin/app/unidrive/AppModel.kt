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
    data class Passphrase(val email: String, val poolExists: Boolean) : Stage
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

/** How the person is proving they own the pool. */
sealed interface Proof {
    /** A pairing code that carries the key and the Google client (UD2-…). */
    data class Code(val code: String) : Proof

    /** The passphrase, plus the Google client (needed because a passphrase does not carry it). */
    data class Passphrase(val passphrase: String, val clientId: String, val clientSecret: String) : Proof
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
        val saved = vault.load()
        if (saved == null) { stage = Stage.Setup; return }
        scope.launch { reconnect(saved) }
    }

    private fun reconnect(saved: Saved) {
        stage = Stage.Working("Opening your pool…")
        try {
            keepAlive("Opening your pool…") {
                val creds = GoogleCredentials(saved.refreshToken, saved.clientId, saved.clientSecret)
                val backend = DriveBackend.connect(creds, saved.folderId, http)
                open(Codes.masterOf(saved.keyText), creds, backend, saved.accountId, saved.label)
            }
        } catch (e: AuthExpiredException) {
            message = "Google sign-in for ${saved.label} expired. Sign in again to keep using this pool."
            stage = Stage.Setup
        } catch (e: UniDriveException) {
            message = e.message
            // Keep what we have: the person can retry without losing their saved pool.
            stage = Stage.Setup
        }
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

    /** Step 2: the passphrase opens the account's pool, or (if it has none) becomes the new pool's passphrase. */
    fun finishWithPassphrase(passphrase: String, makeNew: Boolean = false) {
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
                                    "That passphrase did not open a pool on this account. Check it and try again, or use a pairing code."
                                else
                                    "This account's pool has no passphrase set. Use a pairing code from a computer (Settings, Pair another computer), or set a passphrase there first.")
                        val key = Codes.masterOf(keyText)
                        open(key, p.creds, p.backend, p.id, p.email)
                        vault.save(Saved(Codes.keyText(key), p.clientId, p.clientSecret, p.creds.refreshToken, p.id, p.email, p.backend.folderId))
                    } else {
                        PoolCreator.checkPassphrase(passphrase)
                        stage = Stage.Working("Setting up your pool…")
                        val created = PoolCreator.create(p.backend, p.id, p.email, p.creds, p.backend.folderId, passphrase, device(), allowExisting = p.exists)
                        open(created.master, p.creds, p.backend, p.id, p.email)
                        vault.save(Saved(created.keyText, p.clientId, p.clientSecret, p.creds.refreshToken, p.id, p.email, p.backend.folderId))
                    }
                    pending = null
                }
            } catch (e: UniDriveException) {
                message = e.message; stage = Stage.Passphrase(p.email, p.exists)   // stay signed in; try again
            } catch (e: Exception) {
                message = "Something went wrong: ${e.message}"; stage = Stage.Passphrase(p.email, p.exists)
            }
        }
    }

    /** Opens the signed-in account's pool with a pairing code instead of a passphrase. */
    fun finishWithCode(code: String) {
        val p = pending ?: run { stage = Stage.Setup; return }
        message = null
        scope.launch {
            try {
                keepAlive("Opening your pool…") {
                    val key = Codes.parse(code).master   // the client in a UD2 code is not needed: this phone already signed in
                    stage = Stage.Working("Opening your pool…")
                    open(key, p.creds, p.backend, p.id, p.email)
                    vault.save(Saved(Codes.keyText(key), p.clientId, p.clientSecret, p.creds.refreshToken, p.id, p.email, p.backend.folderId))
                    pending = null
                }
            } catch (e: UniDriveException) {
                message = e.message; stage = Stage.Passphrase(p.email, p.exists)
            } catch (e: Exception) {
                message = "Something went wrong: ${e.message}"; stage = Stage.Passphrase(p.email, p.exists)
            }
        }
    }

    /** Leaves the passphrase step and forgets the sign-in that was waiting. */
    fun cancelPending() { pending = null; message = null; stage = Stage.Setup }

    fun connect(proof: Proof) {
        message = null
        cancelSignIn.set(false)
        scope.launch {
            try {
                keepAlive("Signing in to Google…") { connectNew(proof) }
            } catch (e: CancelledException) {
                message = "Sign-in was cancelled."
                stage = Stage.Setup
            } catch (e: UniDriveException) {
                message = e.message
                stage = Stage.Setup
            } catch (e: Exception) {
                message = "Something went wrong: ${e.message}"
                stage = Stage.Setup
            }
        }
    }

    private fun connectNew(proof: Proof) {
        val (clientId, clientSecret, master) = when (proof) {
            is Proof.Code -> {
                val p = Codes.parse(proof.code)
                val id = p.clientId ?: throw InvalidInputException(
                    "This code has only the key. Use the longer pairing code that starts with UD2-, or sign in with your passphrase.")
                Triple(id, p.clientSecret!!, p.master)
            }
            is Proof.Passphrase -> {
                if (proof.clientId.isBlank() || proof.clientSecret.isBlank()) throw InvalidInputException("Enter the Google client ID and secret.")
                Triple(proof.clientId.trim(), proof.clientSecret.trim(), null)
            }
        }
        stage = Stage.Working("Waiting for you to sign in to Google in the browser…", cancellable = true)
        val creds = signInWithBrowser(clientId, clientSecret)
        stage = Stage.Working("Opening your pool…")
        val backend = DriveBackend.connect(creds, null, http)
        val (accountId, email) = backend.whoami()
        val key = master ?: run {
            stage = Stage.Working("Unlocking with your passphrase…")
            val keyText = PoolConnector.unlockWithPassphrase(backend, (proof as Proof.Passphrase).passphrase)
                ?: throw InvalidInputException("That passphrase did not open this pool. Check it, and that you signed in to an account that is part of the pool.")
            Codes.masterOf(keyText)
        }
        open(key, creds, backend, accountId, email)
        vault.save(Saved(Codes.keyText(key), clientId, clientSecret, creds.refreshToken, accountId, email, backend.folderId))
    }

    /**
     * Starts a brand-new pool from this phone: signs in to one Google account, makes a key, locks
     * it with [passphrase] on the drive, and writes the pool's first manifest.
     */
    fun createPool(clientId: String, clientSecret: String, passphrase: String) {
        message = null
        cancelSignIn.set(false)
        scope.launch {
            try {
                keepAlive("Creating your pool…") { createNew(clientId.trim(), clientSecret.trim(), passphrase) }
            } catch (e: CancelledException) {
                message = "Sign-in was cancelled."
                stage = Stage.Setup
            } catch (e: UniDriveException) {
                message = e.message
                stage = Stage.Setup
            } catch (e: Exception) {
                message = "Something went wrong: ${e.message}"
                stage = Stage.Setup
            }
        }
    }

    private fun createNew(clientId: String, clientSecret: String, passphrase: String) {
        if (clientId.isBlank() || clientSecret.isBlank()) throw InvalidInputException("Enter the Google client ID and secret.")
        PoolCreator.checkPassphrase(passphrase)   // before opening Google, so a typo costs nothing
        stage = Stage.Working("Waiting for you to sign in to Google in the browser…", cancellable = true)
        val creds = signInWithBrowser(clientId, clientSecret)
        stage = Stage.Working("Setting up your pool…")
        val backend = DriveBackend.connect(creds, null, http)
        val (accountId, email) = backend.whoami()
        stage = Stage.Working("Locking your pool with your passphrase…")
        val created = PoolCreator.create(backend, accountId, email, creds, backend.folderId, passphrase, device())
        open(created.master, creds, backend, accountId, email)
        vault.save(Saved(created.keyText, clientId, clientSecret, creds.refreshToken, accountId, email, backend.folderId))
    }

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

    fun signOut() {
        vault.clear()
        pool = null; scan = null; tree = null; usage = null; editor = null; transfers.clear(); shared = emptyList()
        emptyFolders.clear(); saveFolders()
        message = null
        stage = Stage.Setup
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

    /** Folders with nothing in them yet. The drives only know folders through files, so we remember these. */
    private val emptyFolders = linkedSetOf<List<String>>().apply {
        folderPrefs.getStringSet("empty", emptySet())?.forEach { runCatching { Paths.split(it) }.getOrNull()?.let(::add) }
    }

    private fun saveFolders() = folderPrefs.edit().putStringSet("empty", emptyFolders.map { Paths.join(it) }.toSet()).apply()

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
    var paused by mutableStateOf<Set<String>>(app.getSharedPreferences("folders", android.content.Context.MODE_PRIVATE).getStringSet("paused", emptySet()) ?: emptySet())
        private set

    /** What the account screen is doing right now ("Waiting for you to sign in…"), or null. */
    var accountWork by mutableStateOf<String?>(null)
        private set

    fun setPaused(id: String, pause: Boolean) {
        paused = if (pause) paused + id else paused - id
        folderPrefs.edit().putStringSet("paused", paused).apply()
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
        return result
    }

    /**
     * Signs in to another Google account and adds it to the pool for every device. With
     * [expectedId] it replaces the sign-in of that account instead (when it expired).
     */
    fun addAccount() {
        val p = pool ?: return
        val saved = vault.load() ?: return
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
        if (id == vault.load()?.accountId) {
            message = "This phone opens your pool through that account, so it can't be disconnected here. Disconnect it from a computer, or sign out of this phone first."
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

    /** The pairing code for another device. Only built when the person asks to see it. */
    fun pairingCode(): String? {
        val saved = vault.load() ?: return null
        return Codes.pairingCode(Codes.masterOf(saved.keyText), saved.clientId to saved.clientSecret)
    }

    fun keyFingerprint(): String? = vault.load()?.let { Codes.fingerprint(Codes.masterOf(it.keyText)) }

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
}
