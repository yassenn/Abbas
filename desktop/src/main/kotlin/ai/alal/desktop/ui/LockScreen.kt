package ai.alal.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.PassphraseKey

/** Shown until the encrypted store is open: a short wait, the passphrase form, or why it cannot open. */
@Composable
fun LockScreen(lock: LockState?, busy: Boolean, onUnlock: (CharArray) -> Unit, onRetry: () -> Unit = {}, onUsePassphrase: () -> Unit = {}) {
    Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
        when (lock) {
            null, is LockState.Open -> CircularProgressIndicator()
            is LockState.Failed -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.m),
                modifier = Modifier.widthIn(max = 460.dp),
            ) {
                Icon(AlalIcons.Error, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(40.dp))
                Text("Alal's data can't be opened", style = MaterialTheme.typography.titleMedium)
                Text(lock.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            is LockState.KeyringLocked -> Column(
                verticalArrangement = Arrangement.spacedBy(Space.l),
                modifier = Modifier.widthIn(max = 460.dp),
            ) {
                Text("Your keyring is locked", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (lock.hasData) {
                        "The key that opens Alal's data is kept in your desktop keyring, and the keyring is locked. " +
                            "Unlock it (for example in Passwords and Keys, or by signing in to your desktop again), then try again."
                    } else {
                        "Alal keeps the key to its data in your desktop keyring, and the keyring is locked. " +
                            "Unlock it and try again, or protect Alal's data with a passphrase of its own instead."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    androidx.compose.material3.Button(onClick = onRetry, enabled = !busy) { Text("Try again") }
                    if (!lock.hasData) {
                        androidx.compose.material3.OutlinedButton(onClick = onUsePassphrase, enabled = !busy) { Text("Use a passphrase") }
                    }
                }
            }
            is LockState.NeedsPassphrase -> PassphraseForm(lock, busy, onUnlock)
        }
    }
}

@Composable
private fun PassphraseForm(lock: LockState.NeedsPassphrase, busy: Boolean, onUnlock: (CharArray) -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val tooShort = lock.create && passphrase.length < PassphraseKey.MIN_LENGTH
    val mismatch = lock.create && again.isNotEmpty() && again != passphrase
    val ready = !busy && passphrase.isNotEmpty() && (!lock.create || (!tooShort && again == passphrase))
    fun submit() {
        if (!ready) return
        onUnlock(passphrase.toCharArray())
        passphrase = ""
        again = ""
    }

    Column(verticalArrangement = Arrangement.spacedBy(Space.l), modifier = Modifier.width(420.dp)) {
        Text(if (lock.create) "Choose a passphrase" else "Unlock Alal", style = MaterialTheme.typography.headlineSmall)
        Text(
            if (lock.create) {
                "This computer has no keyring Alal can use, so your chats and settings are locked with a passphrase. " +
                    "It is not stored anywhere: if you forget it, they cannot be recovered."
            } else {
                "Your chats and settings are encrypted. Type your passphrase to open them."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text("Passphrase") },
            singleLine = true,
            enabled = !busy,
            isError = lock.error != null,
            supportingText = {
                when {
                    lock.error != null -> Text(lock.error)
                    lock.create -> Text("At least ${PassphraseKey.MIN_LENGTH} characters. A few unrelated words work well.")
                }
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (lock.create) ImeAction.Next else ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )
        if (lock.create) {
            OutlinedTextField(
                value = again,
                onValueChange = { again = it },
                label = { Text("Passphrase again") },
                singleLine = true,
                enabled = !busy,
                isError = mismatch,
                supportingText = { if (mismatch) Text("The two passphrases are different.") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = ::submit, enabled = ready) { Text(if (lock.create) "Create passphrase" else "Unlock") }
            if (busy) {
                Spacer(Modifier.width(Space.l))
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            }
        }
    }
}
