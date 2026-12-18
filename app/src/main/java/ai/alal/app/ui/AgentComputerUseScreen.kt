package ai.alal.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import ai.alal.app.ui.theme.AlalBlue
import ai.alal.app.viewmodel.AgentTaskViewModel
import ai.alal.app.viewmodel.ComputerApp

/**
 * Computer use: which apps the agent may operate through the accessibility service. Nothing is
 * allowed until the user ticks it; banking, payment, password and system apps cannot be ticked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComputerUsePane(vm: AgentTaskViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val apps by vm.computerApps.collectAsState()
    val allowed by vm.computerAllowed.collectAsState()
    val trusted by vm.computerTrusted.collectAsState()
    val serviceOn by vm.computerServiceOn.collectAsState()
    val notificationsOn by vm.computerNotificationsOn.collectAsState()
    var query by remember { mutableStateOf("") }
    var confirmTrust by remember { mutableStateOf<ComputerApp?>(null) }

    LaunchedEffect(Unit) { vm.loadComputerUse() }
    // Coming back from the phone's settings: the service may have been switched on or off.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refreshComputerStatus()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    confirmTrust?.let { app ->
        AlertDialog(
            onDismissRequest = { confirmTrust = null },
            title = { Text("Trust ${app.label}?") },
            text = { Text("The agent will tap, type and scroll in ${app.label} without asking you first. You can still stop it from the notification. Only trust apps where a wrong tap does no harm.") },
            confirmButton = { TextButton(onClick = { vm.setComputerTrusted(app.pkg, true); confirmTrust = null }) { Text("Trust this app") } },
            dismissButton = { TextButton(onClick = { confirmTrust = null }) { Text("Keep asking") } }
        )
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "The agent can read the screen and tap, type and scroll in the apps you allow below. It asks before every action unless you trust the app. Password fields are never touched. Banking, payment, password and system apps are always blocked.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (serviceOn) "Computer use is on" else "Computer use is off", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (serviceOn) "Switch \"Alal computer use\" off in Accessibility settings to disable it."
                        else "Switch \"Alal computer use\" on in Accessibility settings.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        // No such settings screen on this device.
                    }
                }) { Text("Open settings") }
            }
        }
        if (!notificationsOn) {
            Text(
                "Alal's notifications are off. Computer use will not run without them, because the Stop button lives in a notification.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error
            )
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it.take(40) }, label = { Text("Find an app") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        val shown = remember(apps, allowed, query) {
            apps.filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) }
                .sortedWith(compareBy<ComputerApp> { it.pkg !in allowed }.thenBy { it.label.lowercase() })
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (shown.isEmpty()) {
                item(key = "empty") { Text("No apps match.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 16.dp)) }
            }
            items(shown, key = { it.pkg }) { app ->
                val isAllowed = app.pkg in allowed
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (app.blocked) "Always blocked" else app.pkg,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (app.blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isAllowed && !app.blocked) {
                        val isTrusted = app.pkg in trusted
                        FilterChip(
                            selected = isTrusted,
                            onClick = { if (isTrusted) vm.setComputerTrusted(app.pkg, false) else confirmTrust = app },
                            label = { Text(if (isTrusted) "Trusted" else "Asks first") },
                            modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                    Switch(checked = isAllowed && !app.blocked, enabled = !app.blocked, onCheckedChange = { vm.setComputerAllowed(app.pkg, it) })
                }
            }
        }
        Text(
            "${allowed.size} allowed, ${trusted.size} trusted", style = MaterialTheme.typography.labelSmall,
            color = AlalBlue, modifier = Modifier.padding(bottom = 8.dp)
        )
    }
}
