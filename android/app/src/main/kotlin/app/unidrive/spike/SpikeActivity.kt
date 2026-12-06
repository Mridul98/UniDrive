package app.unidrive.spike

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.unidrive.engine.Codes
import app.unidrive.engine.DriveBackend
import app.unidrive.engine.GoogleCredentials
import app.unidrive.engine.KeySlot
import app.unidrive.engine.Manifest
import app.unidrive.engine.OAuthLoopback
import app.unidrive.engine.Pairing
import kotlin.concurrent.thread

/**
 * Phase 0 spike, not the real app: answers the three risks in the plan on a real device.
 *  1. Does Google sign-in via a loopback redirect work from the phone with a Desktop client?
 *  2. Can the phone unlock a passphrase key slot (scrypt, about 256 MiB)?
 *  3. Can the phone read the pool manifest and so connect the other accounts?
 */
class SpikeActivity : ComponentActivity() {
    private val log = mutableStateListOf<String>()
    private var creds: GoogleCredentials? = null
    private var backend: DriveBackend? = null

    // Also written to Logcat (tag UniDriveSpike) so a developer can read it with `adb logcat`.
    // Only messages are logged, never the pairing code, keys or tokens.
    private fun say(line: String) {
        android.util.Log.i("UniDriveSpike", line)
        runOnUiThread { log.add(0, line) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Screen() } }
    }

    private fun bringToFront() = startActivity(
        Intent(this, SpikeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )

    @Composable
    private fun Screen() {
        var code by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        fun run(label: String, block: () -> Unit) {
            busy = true
            thread {
                try {
                    block()
                } catch (e: Throwable) {
                    // Show the whole chain: the first message alone hides why a network call failed.
                    val chain = generateSequence(e) { it.cause }.take(4)
                        .joinToString("\n   caused by ") { "${it::class.simpleName}: ${it.message}" }
                    say("✗ $label failed: $chain")
                } finally {
                    runOnUiThread { KeepAliveService.stop(this@SpikeActivity); busy = false }
                }
            }
        }
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("UniDrive Phase 0 spike", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(code, { code = it }, label = { Text("Pairing code (UD2-…, carries the Google client)") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
            OutlinedTextField(pass, { pass = it }, label = { Text("Passphrase (optional, for the key-slot test)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    run("Sign in") {
                        val p = Codes.parse(code)
                        // Keep the network alive while Chrome is in front (see KeepAliveService).
                        runOnUiThread { KeepAliveService.start(this@SpikeActivity, "Signing in to Google…") }
                        val id = p.clientId ?: error("This code has no Google client. Use a UD2- code.")
                        say("Opening Google sign-in in the browser…")
                        val t0 = SystemClock.elapsedRealtime()
                        val c = OAuthLoopback(id, p.clientSecret!!, { url ->
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }).signIn()
                        creds = c
                        val b = DriveBackend(c, "placeholderfolderid1")
                        val folder = b.findOrCreateAppFolder()
                        backend = DriveBackend(c, folder)
                        val (_, email) = backend!!.whoami()
                        bringToFront()
                        say("✓ Risk 1 OK: signed in as $email in ${(SystemClock.elapsedRealtime() - t0) / 1000}s (loopback redirect works)")
                        runOnUiThread { KeepAliveService.stop(this@SpikeActivity) }
                    }
                }) { Text("1. Sign in") }
                Button(enabled = !busy, onClick = {
                    run("Pool manifest") {
                        val b = backend ?: error("Sign in first.")
                        val p: Pairing = Codes.parse(code)
                        val objs = b.listObjects(mapOf("ud_kind" to "manifest")).toList()
                        say("Found ${objs.size} manifest file(s) in UniDrive's folder.")
                        val first = objs.firstOrNull() ?: error("No manifest here. Open UniDrive on a computer with this pool, press Refresh, then retry.")
                        val out = java.io.ByteArrayOutputStream()
                        b.download(first.remoteId, out)
                        val m = Manifest.open(out.toByteArray(), p.master)
                        val live = m.accounts.filter { !it.removed }
                        say("✓ Risk 3 OK: manifest lists ${live.size} account(s), ${m.devices.size} device(s):")
                        live.forEach { say("   • ${it.label.ifEmpty { it.externalId }}  (sign-in ${if (it.creds != null) "included" else "missing"})") }
                    }
                }) { Text("2. Read manifest") }
            }
            Button(enabled = !busy, onClick = {
                run("Key slot") {
                    val b = backend ?: error("Sign in first.")
                    val slots = b.listObjects(mapOf("ud_kind" to "keyslot")).toList()
                    val s = slots.firstOrNull() ?: error("No key slot here. Set a passphrase in the desktop app first.")
                    val out = java.io.ByteArrayOutputStream()
                    b.download(s.remoteId, out)
                    val rt = Runtime.getRuntime()
                    say("Unlocking key slot (scrypt, needs ~256 MiB). Heap limit ${rt.maxMemory() / 1048576} MiB…")
                    val t0 = SystemClock.elapsedRealtime()
                    val key = KeySlot.open(out.toByteArray(), pass)
                    val secs = (SystemClock.elapsedRealtime() - t0) / 1000.0
                    say(if (key != null) "✓ Risk 2 OK: key slot opened in ${"%.1f".format(secs)}s" else "✗ Key slot did not open in ${"%.1f".format(secs)}s (wrong passphrase, or it ran out of memory)")
                }
            }) { Text("3. Test passphrase unlock (memory)") }
            LazyColumn { items(log) { Text(it, style = MaterialTheme.typography.bodySmall) } }
        }
    }
}
