package app.unidrive

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.unidrive.engine.AuthExpiredException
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
import app.unidrive.engine.PoolReader
import app.unidrive.engine.PoolScanner
import app.unidrive.engine.ScanResult
import app.unidrive.engine.UniDriveException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Where the person is in the app. */
sealed interface Stage {
    data object Loading : Stage
    data object Setup : Stage
    data class Working(val text: String) : Stage
    data object Ready : Stage
}

enum class TransferState { Running, Done, Failed, Cancelled }

class Transfer(val id: Int, val name: String, val total: Long) {
    var done by mutableStateOf(0L)
    var state by mutableStateOf(TransferState.Running)
    var error by mutableStateOf<String?>(null)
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
    var refreshing by mutableStateOf(false)
        private set
    val transfers = mutableStateListOf<Transfer>()
    private var nextTransfer = 1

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
        stage = Stage.Working("Waiting for you to sign in to Google in the browser…")
        val creds = OAuthLoopback(clientId, clientSecret, { url ->
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, http).signIn(cancelSignIn)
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
        read(connected)
        stage = Stage.Ready
    }

    private fun read(p: ConnectedPool) {
        val r = PoolScanner.scan(p.accounts, p.master) { stage = if (stage is Stage.Ready) stage else Stage.Working(it) }
        scan = r
        tree = FileTree.build(r.files, p.accounts.associate { it.id to it.label })
    }

    /** Looks at the drives again (other devices may have added or changed files). */
    fun refresh() {
        val p = pool ?: return
        if (refreshing) return
        refreshing = true
        scope.launch {
            try {
                keepAlive("Refreshing…") { read(p) }
            } catch (e: UniDriveException) {
                message = e.message
            } finally {
                refreshing = false
            }
        }
    }

    fun signOut() {
        vault.clear()
        pool = null; scan = null; tree = null; transfers.clear()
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

    fun cancel(t: Transfer) { if (t.state == TransferState.Running) t.state = TransferState.Cancelled }
    fun clearFinished() { transfers.removeAll { it.state != TransferState.Running } }
}
