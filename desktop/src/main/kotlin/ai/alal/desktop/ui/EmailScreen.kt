package ai.alal.desktop.ui

import ai.alal.app.data.EmailAccount
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.mail.MailAccountRow
import ai.alal.desktop.mail.MailCenter
import ai.alal.desktop.mail.MailState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Which of the Email screen's dialogs is open. Kept outside the screen so it can be shown from code. */
class EmailUi {
    var adding by mutableStateOf(false)
    var removing by mutableStateOf<MailAccountRow?>(null)
}

private val WHEN: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm")

private fun at(millis: Long): String = WHEN.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

@Composable
fun EmailScreen(
    state: MailState, mail: MailCenter, ui: EmailUi,
    /** The network and Email switches are both on. */
    on: Boolean,
    canSummarize: Boolean, task: String?,
    onOpenSettings: () -> Unit, onViewSummary: (Long) -> Unit,
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(Space.l),
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xl).widthIn(max = 760.dp),
    ) {
        if (!on) item {
            SettingsGroup("Email is off") {
                Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Muted(
                        "When it is on, Alal reads new mail from accounts you add here, and only when you ask. It never changes anything " +
                            "on the server. Mail and passwords are kept encrypted on this computer, and one-time codes are not stored."
                    )
                    OutlinedButton(onClick = onOpenSettings) { Text("Open network settings") }
                }
            }
        }
        item {
            SettingsGroup("Accounts") {
                Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    if (state.accounts.isEmpty()) Muted("No account yet.")
                    state.accounts.forEach { account ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(account.email, style = MaterialTheme.typography.bodyLarge)
                                Muted(account.host)
                                account.problem?.let {
                                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                                }
                            }
                            TextButton(onClick = { ui.removing = account }, enabled = state.working == null) { Text("Remove account") }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        OutlinedButton(onClick = { ui.adding = true }, enabled = on && state.working == null) { Text("Add account") }
                        Button(onClick = mail::check, enabled = on && state.accounts.isNotEmpty() && state.working == null) { Text("Check for new mail") }
                    }
                }
            }
        }
        if (state.working != null || state.outlook != null) item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                Column(Modifier.weight(1f)) {
                    state.working?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    state.outlook?.code?.let { code ->
                        SelectionContainer {
                            Text("Open ${state.outlook.url} in your browser and enter the code $code", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                TextButton(onClick = mail::cancel) { Text("Cancel") }
            }
        }
        (state.problem ?: state.notice)?.let { text ->
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                        color = if (state.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                    state.newSummary?.let { id -> TextButton(onClick = { onViewSummary(id) }) { Text("View summary") } }
                    TextButton(onClick = mail::dismiss) { Text("Dismiss") }
                }
            }
        }
        if (state.items.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Column(Modifier.weight(1f)) {
                        Text("Mail on this computer", style = MaterialTheme.typography.titleSmall)
                        Muted(
                            when {
                                task != null -> "$task…"
                                state.unsummarized == 0 -> "All of it is in a summary."
                                !canSummarize -> "${state.unsummarized} not in a summary yet. Load a model to summarize them on this computer."
                                else -> "${state.unsummarized} not in a summary yet. The model on this computer writes it."
                            }
                        )
                    }
                    Button(onClick = mail::summarize, enabled = canSummarize && state.unsummarized > 0) { Text("Summarize new mail") }
                }
            }
            items(state.items, key = { it.id }) { MailRow(it) }
        }
    }

    if (ui.adding) AddAccount(state, mail) { ui.adding = false }
    ui.removing?.let { account ->
        AlertDialog(
            onDismissRequest = { ui.removing = null },
            title = { Text("Remove ${account.email}?") },
            text = { Text("Its password and the mail read from it are deleted from this computer. Nothing changes on the mail server, and summaries stay.") },
            confirmButton = {
                Button(
                    onClick = { mail.removeAccount(account.id); ui.removing = null },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Remove account") }
            },
            dismissButton = { TextButton(onClick = { ui.removing = null }) { Text("Keep account") } },
        )
    }
}

@Composable
private fun MailRow(item: IngestedItemEntity) {
    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Text(
                item.sender.orEmpty(), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(at(item.timestamp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(item.title.orEmpty(), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            item.body.removePrefix("Subject: ${item.title}. "), style = MaterialTheme.typography.bodySmall, maxLines = 2,
            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private enum class Kind(val label: String) { Gmail("Gmail"), Outlook("Outlook"), Other("Other (IMAP)") }

@Composable
private fun AddAccount(state: MailState, mail: MailCenter, close: () -> Unit) {
    var kind by remember { mutableStateOf(Kind.Gmail) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("993") }
    var clientId by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    // The code to enter, and what went wrong, are shown on the screen behind this dialog.
    LaunchedEffect(sent) { if (sent) close() }
    val number = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val ready = state.working == null && '@' in email && when (kind) {
        Kind.Gmail -> password.isNotBlank()
        Kind.Outlook -> clientId.isNotBlank()
        Kind.Other -> password.isNotBlank() && host.isNotBlank() && number != null
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add an email account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Kind.entries.forEach { FilterChip(selected = it == kind, onClick = { kind = it }, label = { Text(it.label) }) }
                }
                Muted(
                    when (kind) {
                        Kind.Gmail -> "Needs an app password, which Google makes at myaccount.google.com/apppasswords once 2-Step Verification is on."
                        Kind.Outlook -> "Microsoft only allows sign-in through its own page. Once, in the Azure portal, make an app registration for personal " +
                            "accounts with “Allow public client flows” on, and paste its Application (client) ID here. You then get a code to enter at Microsoft."
                        Kind.Other -> "The server has to offer IMAP over TLS, usually on port 993."
                    }
                )
                OutlinedTextField(email, { email = it }, label = { Text("Email address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (kind == Kind.Outlook) {
                    OutlinedTextField(clientId, { clientId = it }, label = { Text("Application (client) ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                } else {
                    OutlinedTextField(
                        password, { password = it }, label = { Text(if (kind == Kind.Gmail) "App password" else "Password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (kind == Kind.Other) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        OutlinedTextField(host, { host = it }, label = { Text("IMAP server") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(
                            port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
                            isError = number == null, modifier = Modifier.width(110.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = ready,
                onClick = {
                    when (kind) {
                        Kind.Gmail -> mail.addAccount(email, password, EmailAccount.GMAIL_HOST, 993)
                        Kind.Outlook -> mail.addOutlook(email, clientId)
                        Kind.Other -> mail.addAccount(email, password, host, number ?: 993)
                    }
                    sent = true
                },
            ) { Text(if (kind == Kind.Outlook) "Get sign-in code" else "Add account") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
