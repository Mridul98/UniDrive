package app.unidrive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.unidrive.AppModel
import app.unidrive.engine.PoolCreator

/**
 * Starts a new pool on this phone. It needs the person's Google client (made with the guide if
 * they have none yet) and a passphrase, which is the only way to open the pool on a new device.
 */
@Composable
fun CreatePoolScreen(
    model: AppModel,
    clientId: String, secret: String,
    onClientId: (String) -> Unit, onSecret: (String) -> Unit,
    onGuide: () -> Unit, onBack: () -> Unit,
) {
    var pass by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        androidx.compose.material3.IconButton(onBack) { Ic(app.unidrive.R.drawable.ic_back, description = "Back") }
        Text("Create a new pool", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Starts an encrypted pool with the Google account you sign in with. You can add more accounts afterwards. " +
                "Your files are encrypted on this phone before they are uploaded.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(4.dp))
        SectionLabel("1 · Your Google client")
        OutlinedTextField(clientId, onClientId, Modifier.fillMaxWidth(), label = { Text("Google client ID") }, singleLine = true)
        OutlinedTextField(secret, onSecret, Modifier.fillMaxWidth(), label = { Text("Google client secret") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        OutlinedButton(onGuide, Modifier.fillMaxWidth()) { Text(if (clientId.isBlank()) "I don't have a client yet: walk me through it" else "Set up a different client") }

        Spacer(Modifier.height(4.dp))
        SectionLabel("2 · Choose a passphrase")
        Text(
            "It opens your pool on a new phone or computer if you lose this one. " +
                "Use at least 14 characters; four or five unrelated words work well.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(pass, { pass = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Passphrase") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        if (pass.isNotEmpty()) StrengthMeter(pass)
        OutlinedTextField(again, { again = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Type it again") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        Note("Write it down somewhere safe. Nobody, not even UniDrive, can reset it for you.", Tone.Warn, app.unidrive.R.drawable.ic_key)

        (problem ?: model.message)?.let { Note(it, Tone.Bad, app.unidrive.R.drawable.ic_warn) }

        Button(
            onClick = {
                problem = when {
                    pass != again -> "The two passphrases don't match."
                    else -> runCatching { PoolCreator.checkPassphrase(pass) }.exceptionOrNull()?.message
                }
                if (problem == null) model.createPool(clientId, secret, pass)
            },
            Modifier.fillMaxWidth(),
            enabled = clientId.isNotBlank() && secret.isNotBlank() && pass.isNotBlank() && again.isNotBlank(),
        ) { Text("Create pool and sign in with Google") }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Ic(app.unidrive.R.drawable.ic_lock, size = 18.dp, tint = LocalUni.current.okText)
            Text(
                "You'll sign in to Google in your browser. Your passphrase never leaves this phone unprotected.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
