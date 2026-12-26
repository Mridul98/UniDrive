package app.unidrive.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.unidrive.engine.GoogleClient
import app.unidrive.engine.GoogleClientFile
import app.unidrive.engine.UniDriveException

private const val CONSOLE = "https://console.cloud.google.com"
private const val SCOPE = "https://www.googleapis.com/auth/drive.file"

/** A value to type into Google's page, with a one-tap copy. */
@Composable
private fun CopyValue(label: String, value: String) {
    val context = LocalContext.current
    var done by rememberSaveable(value) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        TextButton(onClick = {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, value))
            done = true
        }) {
            Ic(if (done) app.unidrive.R.drawable.ic_check else app.unidrive.R.drawable.ic_copy, size = 16.dp, tint = MaterialTheme.colorScheme.primary)
            HSpace(6.dp); Text(if (done) "Copied" else "Copy")
        }
    }
}

@Composable
private fun Hint(text: androidx.compose.ui.text.AnnotatedString) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Hint(text: String) = Hint(androidx.compose.ui.text.AnnotatedString(text))

private fun bold(vararg parts: Pair<String, Boolean>): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        for ((t, b) in parts) {
            if (b) pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold))
            append(t)
            if (b) pop()
        }
    }

/**
 * Walks a first-time person through creating their own Google sign-in client, the same steps as
 * the desktop app. Google offers no way to do it automatically, so each step opens the right page
 * and gives the exact values to type; the last step takes the downloaded file and hands back the ID
 * and secret.
 */
@Composable
fun GoogleSetupGuide(onClose: () -> Unit, onClient: (GoogleClient) -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var step by rememberSaveable { mutableStateOf(0) }
    var company by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        error = try {
            // One byte more than the cap, so an oversized file is refused rather than cut short.
            val raw = context.contentResolver.openInputStream(uri)?.use { readUpTo(it, 16 * 1024 + 1) }   // not readNBytes: that needs Android 13
                ?: throw java.io.IOException("Could not open that file.")
            onClient(GoogleClientFile.parse(raw))
            null
        } catch (e: UniDriveException) {
            e.message
        } catch (e: java.io.IOException) {
            "Could not read that file."
        }
    }

    @Composable
    fun Open(label: String, url: String) {
        Button(onClick = { uriHandler.openUri(url) }, Modifier.fillMaxWidth()) { Text(label) }
    }

    val titles = listOf(
        "Create a project", "Turn on the Drive API", "Set up the consent screen",
        "Create the sign-in client", "Give the file to UniDrive",
    )

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Set up Google sign-in", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            androidx.compose.material3.IconButton(onClick = onClose) { Ic(app.unidrive.R.drawable.ic_close, description = "Close") }
        }
        Row(Modifier.semantics { contentDescription = "Step ${step + 1} of ${titles.size}" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            titles.indices.forEach { i ->
                Box(Modifier.size(width = 28.dp, height = 6.dp).clip(CircleShape).background(if (i <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
            }
        }
        Text("Step ${step + 1} of ${titles.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(titles[step], style = MaterialTheme.typography.headlineSmall)

        when (step) {
            0 -> {
                Hint("Google needs a place to register UniDrive. It is free and takes a minute. Sign in with the Google account you want to own the setup.")
                Open("Open “New project”", "$CONSOLE/projectcreate")
                CopyValue("Project name", "UniDrive")
                Hint(bold("Tap " to false, "Create" to true, ", then wait for the project to be selected." to false))
            }
            1 -> {
                Hint("This lets UniDrive store files in your Google Drive.")
                Open("Open “Google Drive API”", "$CONSOLE/apis/library/drive.googleapis.com")
                Hint(bold("Check that your " to false, "UniDrive" to true, " project is selected at the top, then tap " to false, "Enable" to true, ". Wait 2–3 minutes for it to take effect." to false))
            }
            2 -> {
                Hint("This is the screen Google shows when you sign in.")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(company, { company = it })
                    Text("This is a company Google Workspace account", style = MaterialTheme.typography.bodyMedium)
                }
                Open("Open “Google Auth Platform”", "$CONSOLE/auth/overview")
                Hint(bold("Tap " to false, "Get started" to true, " and fill in:" to false))
                CopyValue("App name", "UniDrive")
                Hint(
                    if (company) {
                        bold("User support email" to true, " and " to false, "Contact email" to true, ": your own address. " to false, "Audience" to true, ": choose " to false, "Internal" to true,
                            ". Only people in your company can sign in, with no test-user list and no 7-day expiry." to false)
                    } else {
                        bold("User support email" to true, " and " to false, "Contact email" to true, ": your own address. " to false, "Audience" to true, ": choose " to false, "External" to true, "." to false)
                    },
                )
                Hint(bold("Then open " to false, "Data Access → Add or remove scopes" to true, " and add:" to false))
                CopyValue("Scope", SCOPE)
                if (!company) {
                    Hint(bold("Under " to false, "Audience → Test users" to true, ", add " to false, "every Gmail address" to true, " you will connect to UniDrive, including your own." to false))
                }
            }
            3 -> {
                Hint("This is the one UniDrive uses to sign in to your accounts.")
                Open("Open “Create OAuth client”", "$CONSOLE/auth/clients/create")
                Hint(bold("Set " to false, "Application type" to true, " to " to false, "Desktop app" to true, " (not Web application), name it " to false, "UniDrive" to true,
                    ", tap " to false, "Create" to true, ", then tap " to false, "Download JSON" to true, ". It saves to your Downloads folder." to false))
            }
            else -> {
                Hint("Choose the file you just downloaded. UniDrive checks it and fills in your client ID and secret. The file stays on this phone.")
                Button(onClick = { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }, Modifier.fillMaxWidth()) {
                    Text("Choose client_secret….json")
                }
                error?.let { Note(it, Tone.Bad, app.unidrive.R.drawable.ic_warn) }
                Hint("Later, to stop sign-ins expiring every 7 days, open Audience in Google Auth Platform and tap Publish app.")
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { step -= 1 }, Modifier.weight(1f), enabled = step > 0) { Text("Back") }
            if (step < titles.lastIndex) Button(onClick = { step += 1 }, Modifier.weight(1f)) { Text("Done, next") }
        }
    }
}

/** Reads at most [max] bytes. (Not InputStream.readNBytes, which only exists on Android 13 and later.) */
private fun readUpTo(input: java.io.InputStream, max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(4096)
    while (out.size() < max) {
        val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
