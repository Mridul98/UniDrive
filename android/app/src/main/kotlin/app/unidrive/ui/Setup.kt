package app.unidrive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.unidrive.AppModel
import app.unidrive.Proof
import app.unidrive.Stage

@Composable
private fun Step(n: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp).clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
    }
}

/** The mark acting out the wait, what UniDrive is doing, and (only while waiting for a sign-in) a way out. */
@Composable
private fun OpeningScreen(model: AppModel, working: Stage.Working) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        if (working.cancellable) WorkingMark(140.dp, description = null) else SealMark(150.dp, loop = true)
        Spacer(Modifier.height(28.dp))
        Text(
            if (working.cancellable) "Finish signing in with Google" else working.text,
            style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (working.cancellable) "Approve UniDrive on the Google page. You'll come straight back here." else "This takes a moment. Your files are never decrypted anywhere but on this phone.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        if (working.cancellable) {
            Spacer(Modifier.height(32.dp))
            OutlinedButton(onClick = model::cancelSetup, Modifier.fillMaxWidth()) { Text("Cancel") }
        }
    }
}

@Composable
fun SetupScreen(model: AppModel) {
    val working = model.stage as? Stage.Working
    if (working != null) { OpeningScreen(model, working); return }
    var guide by rememberSaveable { mutableStateOf(false) }
    var clientId by rememberSaveable { mutableStateOf("") }
    var secret by rememberSaveable { mutableStateOf("") }
    if (guide) {
        GoogleSetupGuide(onClose = { guide = false }) { client ->
            clientId = client.clientId; secret = client.clientSecret; guide = false
        }
        return
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating) {
        CreatePoolScreen(
            model, clientId, secret, { clientId = it }, { secret = it },
            onGuide = { guide = true }, onBack = { creating = false; model.message = null },
        )
        return
    }
    // The usual way in: just sign in with Google. Codes and your own client are for the other ways.
    var advanced by rememberSaveable { mutableStateOf(false) }
    if (model.builtInClient != null && !advanced) {
        GoogleFirstScreen(model, onOther = { model.message = null; advanced = true })
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (model.builtInClient != null) androidx.compose.material3.IconButton({ model.message = null; advanced = false }, Modifier.padding(start = 0.dp)) { Ic(app.unidrive.R.drawable.ic_back, description = "Back") }
        else AppIcon(64.dp)
        Text("Pair with your pool", style = MaterialTheme.typography.headlineMedium)
        Text(
            "You sign in to one Google account. UniDrive finds the others in your pool by itself, " +
                "so you don't sign in to each one.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))

        var byCode by rememberSaveable { mutableStateOf(true) }
        var code by rememberSaveable { mutableStateOf("") }
        var pass by rememberSaveable { mutableStateOf("") }

        // The usual way in comes first and alone; the other way is one tap away.
        if (byCode) {
            PairingCodeInput(code, { code = it })
            Expandable("Where do I get a code?") {
                Step(1, "On a computer where UniDrive is set up, open Settings and choose Pair another computer, then Show code. A QR code appears.")
                Step(2, "Tap Scan QR code here and point the camera at it. Or copy the code, send it to this phone and paste it above.")
                Step(3, "Sign in to one Google account from your pool. UniDrive connects the rest.")
            }
        } else {
            OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Passphrase") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Text(
                "A passphrase doesn't include your Google client, so enter it too (from your computer's guided setup, or create one here).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(clientId, { clientId = it }, Modifier.fillMaxWidth(), label = { Text("Google client ID") }, singleLine = true)
            OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(), label = { Text("Google client secret") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation())
            OutlinedButton({ guide = true }) { Text(if (clientId.isBlank()) "I don't have a client yet: walk me through it" else "Set up a different client") }
        }

        model.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Button(
            onClick = { model.connect(if (byCode) Proof.Code(code) else Proof.Passphrase(pass, clientId, secret)) },
            Modifier.fillMaxWidth(),
            enabled = if (byCode) code.isNotBlank() else pass.isNotBlank(),
        ) { Text("Sign in with Google") }
        androidx.compose.material3.TextButton({ byCode = !byCode }) { Text(if (byCode) "Use my passphrase instead" else "Use a pairing code instead") }
        androidx.compose.material3.TextButton({ model.message = null; creating = true }) { Text("New to UniDrive? Create a new pool") }
        Text(
            "Your files stay encrypted on your own Google drives. This phone keeps your key locked in its secure storage.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** First screen when the app has its own Google client: one button, no code. */
@Composable
private fun GoogleFirstScreen(model: AppModel, onOther: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        AppIcon(96.dp)
        Spacer(Modifier.height(8.dp))
        Text("All your Google drives, as one.", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Sign in with one account. UniDrive finds the rest of your pool, or helps you start one. You can add more accounts later.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        model.message?.let { Note(it, Tone.Bad, app.unidrive.R.drawable.ic_warn) }
        Spacer(Modifier.weight(1f).height(32.dp))
        Button(model::signInWithGoogle, Modifier.fillMaxWidth()) { Text("Continue with Google") }
        OutlinedButton(onOther, Modifier.fillMaxWidth()) { Text("I have a pairing code") }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Ic(app.unidrive.R.drawable.ic_lock, size = 18.dp, tint = LocalUni.current.okText)
            Text(
                "Files are encrypted on this phone before they reach your drives. Only you hold the key.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** After signing in: the passphrase that opens the account's pool, or that will protect a new one. */
@Composable
fun PassphraseScreen(model: AppModel, step: Stage.Passphrase) {
    var pass by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var makeNew by rememberSaveable { mutableStateOf(false) }
    var byCode by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    val opening = step.poolExists && !makeNew
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        androidx.compose.material3.IconButton(model::cancelPending) { Ic(app.unidrive.R.drawable.ic_back, description = "Back") }
        Text(if (opening) "Welcome back" else "Create your pool", style = MaterialTheme.typography.headlineMedium)
        Row(
            Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).padding(12.dp, 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { AccountDot(0); Text(step.email, style = MaterialTheme.typography.bodyMedium) }
        Text(
            if (opening) "Enter the passphrase you chose when you made this pool. If the account has several pools, the passphrase picks which one opens."
            else (if (step.poolExists) "This will start another pool on this account, with its own key. Choose a passphrase that is different from your other pools'. " else "This account has no UniDrive pool yet, so we'll start one. ") + "Choose a passphrase: it opens your pool on a new phone or computer. " +
                "Nobody can reset it for you, so write it down somewhere safe. Use at least 14 characters; four or five unrelated words work well.",
        )
        if (opening && byCode) {
            Text("Get the pairing code from a computer where UniDrive is set up: Settings, Pair another computer, Show code. Then scan the QR code or paste the code.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PairingCodeInput(code, { code = it })
            model.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button({ model.finishWithCode(code) }, Modifier.fillMaxWidth(), enabled = code.isNotBlank()) { Text("Open pool") }
            androidx.compose.material3.TextButton({ byCode = false; model.message = null }) { Text("Use my passphrase instead") }
            return@Column
        }
        OutlinedTextField(pass, { pass = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Passphrase") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (!opening && pass.isNotEmpty()) StrengthMeter(pass)
        if (!opening) {
            OutlinedTextField(again, { again = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Type it again") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        }
        if (!opening) Note("Write it down somewhere safe. Nobody, not even UniDrive, can reset it for you.", Tone.Warn, app.unidrive.R.drawable.ic_key)
        (problem ?: model.message)?.let { Note(it, Tone.Bad, app.unidrive.R.drawable.ic_warn) }
        Button(
            onClick = {
                problem = when {
                    opening -> null
                    pass != again -> "The two passphrases don't match."
                    else -> runCatching { app.unidrive.engine.PoolCreator.checkPassphrase(pass) }.exceptionOrNull()?.message
                }
                if (problem == null) model.finishWithPassphrase(pass, makeNew)
            },
            Modifier.fillMaxWidth(),
            enabled = pass.isNotBlank() && (opening || again.isNotBlank()),
        ) { Text(if (opening) "Open pool" else "Create pool") }
        if (opening) {
            androidx.compose.material3.TextButton({ byCode = true; model.message = null }) { Text("I don't have a passphrase: use a pairing code") }
        }
        if (step.poolExists) {
            androidx.compose.material3.TextButton({ makeNew = !makeNew; problem = null; model.message = null }) {
                Text(if (makeNew) "Open an existing pool instead" else "Create another pool on this account")
            }
        }
    }
}

/** A box for a pairing code, with a QR scanner and a paste button. */
@Composable
private fun PairingCodeInput(code: String, onCode: (String) -> Unit) {
    val clipboard = androidx.compose.ui.platform.LocalContext.current.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    OutlinedTextField(code, onCode, Modifier.fillMaxWidth(), label = { Text("Pairing code") }, minLines = 3, maxLines = 5)
    val context = androidx.compose.ui.platform.LocalContext.current
    var scanNote by rememberSaveable { mutableStateOf<String?>(null) }
    // The scanner is a Google Play services screen, so it needs no camera permission here.
    Button(
        onClick = {
            scanNote = null
            val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(context, options).startScan()
                .addOnSuccessListener { b -> b.rawValue?.trim()?.takeIf { it.startsWith("UD") }?.let(onCode) ?: run { scanNote = "That QR code is not a UniDrive pairing code." } }
                .addOnCanceledListener { }
                .addOnFailureListener { scanNote = "Scanning isn't available on this phone. Paste the code instead." }
        },
        Modifier.fillMaxWidth(),
    ) { Ic(app.unidrive.R.drawable.ic_scan, size = 18.dp); Spacer(Modifier.width(8.dp)); Text("Scan QR code") }
    scanNote?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    OutlinedButton({ clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.let { onCode(it.trim()) } }) {
        Ic(app.unidrive.R.drawable.ic_paste, size = 18.dp); Spacer(Modifier.width(8.dp)); Text("Or paste from clipboard")
    }
}

/** How strong a new passphrase is, in four steps, with a plain word for it. */
@Composable
fun StrengthMeter(pass: String) {
    val words = pass.trim().split(Regex("\\s+")).count { it.length >= 3 }
    val score = when {
        pass.length < 14 -> 1
        pass.length < 20 && words < 4 -> 2
        pass.length < 28 && words < 5 -> 3
        else -> 4
    }
    val (label, color) = when (score) {
        1 -> "Too short · use at least 14 characters" to MaterialTheme.colorScheme.error
        2 -> "Okay · a few more words would help" to LocalUni.current.warnText
        3 -> "Good" to LocalUni.current.okText
        else -> "Strong · four or more unrelated words" to LocalUni.current.okText
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(4) { i -> Box(Modifier.weight(1f).height(6.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(if (i < score) color else MaterialTheme.colorScheme.surfaceVariant)) }
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}
