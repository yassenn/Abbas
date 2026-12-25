package ai.alal.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.app.ui.theme.hairline
import ai.alal.app.core.RustCore
import ai.alal.desktop.AppInfo
import ai.alal.desktop.chat.ChatController
import java.awt.Frame

/** The whole window: a navigation rail on the left and the selected section beside it. */
@Composable
fun AlalDesktopApp(controller: ChatController, window: Frame?) {
    val chat by controller.state.collectAsState()
    val pickModel = { pickModelFile(window)?.let(controller::loadModel); Unit }
    var theme by remember { mutableStateOf(ThemeChoice.System) }
    var current by remember { mutableStateOf(Destination.Chat) }

    AlalDesktopTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                    Spacer(Modifier.height(Space.s))
                    Destination.entries.forEach { destination ->
                        NavigationRailItem(
                            selected = destination == current,
                            onClick = { current = destination },
                            icon = { Icon(destination.icon, contentDescription = null) },
                            label = { Text(destination.label) },
                        )
                    }
                }
                Box(Modifier.fillMaxHeight().width(1.dp).background(MaterialTheme.colorScheme.hairline))
                Column(Modifier.fillMaxSize()) {
                    Text(
                        current.label,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.l),
                    )
                    when (current) {
                        Destination.Settings -> SettingsScreen(theme) { theme = it }
                        Destination.Chat -> ChatScreen(chat, controller, pickModel)
                        Destination.Models -> ModelsScreen(chat.model, chat.generating, pickModel)
                        else -> EmptyState(current)
                    }
                }
            }
        }
    }
}

/** A section with nothing in it yet: what will show up here, in the middle of the pane. */
@Composable
internal fun EmptyState(destination: Destination) {
    Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier.widthIn(max = 420.dp),
        ) {
            Icon(
                destination.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
            Text(destination.emptyTitle, style = MaterialTheme.typography.titleMedium)
            Text(
                destination.emptyBody,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SettingsScreen(theme: ThemeChoice, onTheme: (ThemeChoice) -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.xl),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl)
            .padding(bottom = Space.xl)
            .widthIn(max = 560.dp),
    ) {
        SettingsGroup("Appearance") {
            Column(Modifier.selectableGroup()) {
                ThemeChoice.entries.forEach { choice ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(Space.touch)
                            .selectable(
                                selected = choice == theme,
                                onClick = { onTheme(choice) },
                                role = Role.RadioButton,
                            )
                            .padding(horizontal = Space.l),
                    ) {
                        RadioButton(selected = choice == theme, onClick = null)
                        Spacer(Modifier.width(Space.m))
                        Text(choice.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        SettingsGroup("Privacy") {
            Text(
                "This version makes no network connections. Models run on this computer and chats are kept in memory only, until you close Alal.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(Space.l),
            )
        }
        SettingsGroup("Engine") {
            Text(
                if (RustCore.available) "Search and text tools run on the built-in Rust core."
                else "The Rust core is not available; search and text tools use their built-in fallback.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(Space.l),
            )
        }
        SettingsGroup("About") {
            Text(
                "${AppInfo.NAME} ${AppInfo.version}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(Space.l),
            )
        }
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) { content() }
    }
}
