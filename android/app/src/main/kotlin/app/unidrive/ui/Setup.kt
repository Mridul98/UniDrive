package app.unidrive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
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
import app.unidrive.Stage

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
    GoogleFirstScreen(model)
}

/** First screen: one button to sign in with Google, and the pools this phone already has. */
@Composable
private fun GoogleFirstScreen(model: AppModel) {
    val saved = model.pools.pools
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(if (saved.isEmpty()) 24.dp else 0.dp))
        AppIcon(if (saved.isEmpty()) 96.dp else 64.dp)
        Spacer(Modifier.height(8.dp))
        Text(if (saved.isEmpty()) "All your Google drives, as one." else "Open or add a pool", style = MaterialTheme.typography.headlineLarge)
        Text(
            if (saved.isEmpty()) "Sign in with one account and enter your pool's passphrase. UniDrive finds the rest of your pool, or helps you start one. You can add more accounts later."
            else "Sign in with a Google account to open another pool with its passphrase, or start a new one.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        model.message?.let { Note(it, Tone.Bad, app.unidrive.R.drawable.ic_warn) }
        if (saved.isNotEmpty()) {
            SectionLabel("On this phone", Modifier.padding(top = 6.dp))
            UniCard(PaddingValues(6.dp)) {
                saved.forEach { p ->
                    ListRow(
                        p.alias, subtitle = p.saved.label, leading = { Mark(size = 28.dp) },
                        onClick = { model.switchPool(p.id) }, onClickLabel = "Open ${p.alias}",
                    ) { Ic(app.unidrive.R.drawable.ic_chevron, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        Spacer(Modifier.weight(1f).height(32.dp))
        if (model.builtInClient == null) {
            Note("This copy of UniDrive was built without its Google sign-in, so it can't open a pool. Install UniDrive from its releases page.", Tone.Warn, app.unidrive.R.drawable.ic_warn)
        }
        Button(model::signInWithGoogle, Modifier.fillMaxWidth(), enabled = model.builtInClient != null) { Text("Continue with Google") }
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
    var alias by rememberSaveable(step.email) { mutableStateOf(step.alias ?: step.email) }
    var keep by rememberSaveable { mutableStateOf(true) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var makeNew by rememberSaveable { mutableStateOf(false) }
    val opening = step.poolExists && !makeNew
    val savedPhrases = model.savedPassphrases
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
            else (if (step.poolExists) "This will start another pool on this account, with its own key. Choose a passphrase that is different from your other pools'. " else "This account has no UniDrive pool yet, so we'll start one. ") + "Choose a passphrase: it is the only way to open your pool on a new phone or computer. " +
                "Nobody can reset it for you. Use at least 14 characters; four or five unrelated words work well.",
        )
        if (opening && savedPhrases.isNotEmpty()) {
            Text("Use a saved passphrase", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                savedPhrases.forEach { (name, phrase) ->
                    androidx.compose.material3.FilterChip(
                        selected = pass == phrase, onClick = { pass = phrase; problem = null },
                        label = { Text(name, maxLines = 1) },
                        leadingIcon = { Ic(app.unidrive.R.drawable.ic_key, size = 16.dp) },
                    )
                }
            }
        }
        OutlinedTextField(pass, { pass = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Passphrase") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (!opening && pass.isNotEmpty()) StrengthMeter(pass)
        if (!opening) {
            OutlinedTextField(again, { again = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Type it again") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        }
        OutlinedTextField(alias, { alias = it.take(60); problem = null }, Modifier.fillMaxWidth(), label = { Text("Name for this pool") }, singleLine = true,
            supportingText = { Text("Only on this phone. It helps you tell your pools apart.") })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Remember passphrase on this phone", style = MaterialTheme.typography.bodyLarge)
                Text("Kept locked in this phone's secure storage. You can view it later with your screen lock.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            androidx.compose.material3.Switch(keep, { keep = it })
        }
        if (!opening) Note("Write it down somewhere safe too. If you forget it and lose every device that has this pool, your files can't be opened.", Tone.Warn, app.unidrive.R.drawable.ic_key)
        (problem ?: model.message)?.let { Note(it, Tone.Bad, app.unidrive.R.drawable.ic_warn) }
        Button(
            onClick = {
                problem = when {
                    alias.isBlank() -> "Give the pool a name."
                    opening -> null
                    pass != again -> "The two passphrases don't match."
                    else -> runCatching { app.unidrive.engine.PoolCreator.checkPassphrase(pass) }.exceptionOrNull()?.message
                }
                if (problem == null) model.finishWithPassphrase(pass, alias, keep, makeNew)
            },
            Modifier.fillMaxWidth(),
            enabled = pass.isNotBlank() && (opening || again.isNotBlank()),
        ) { Text(if (opening) "Open pool" else "Create pool") }
        if (step.poolExists) {
            androidx.compose.material3.TextButton({ makeNew = !makeNew; problem = null; model.message = null }) {
                Text(if (makeNew) "Open an existing pool instead" else "Create another pool on this account")
            }
        }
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
