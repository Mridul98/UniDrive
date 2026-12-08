package app.unidrive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
        TextButton(onBack) { Text("Back") }
        Text("Create a new pool", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Text(
            "Starts an encrypted pool with the Google account you sign in with. You can add more accounts afterwards. " +
                "Your files are encrypted on this phone before they are uploaded.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text("1. Your Google client", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(clientId, onClientId, Modifier.fillMaxWidth(), label = { Text("Google client ID") }, singleLine = true)
        OutlinedTextField(secret, onSecret, Modifier.fillMaxWidth(), label = { Text("Google client secret") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        OutlinedButton(onGuide) { Text(if (clientId.isBlank()) "I don't have a client yet: walk me through it" else "Set up a different client") }

        Spacer(Modifier.height(4.dp))
        Text("2. Choose a passphrase", style = MaterialTheme.typography.titleMedium)
        Text(
            "It opens your pool on a new phone or computer if you lose this one. Nobody can reset it for you, " +
                "so write it down somewhere safe. Use at least 14 characters; four or five unrelated words work well.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(pass, { pass = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Passphrase") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        OutlinedTextField(again, { again = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Type it again") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())

        (problem ?: model.message)?.let { Text(it, color = MaterialTheme.colorScheme.error) }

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
        Text(
            "You'll sign in to Google in your browser. Your passphrase never leaves this phone unprotected.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
