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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.app.ui.theme.hairline
import ai.alal.desktop.data.ThemeChoice
import java.awt.Frame

/** The whole window: the lock screen until the encrypted store is open, then the app. */
@Composable
fun AlalDesktopApp(model: AppModel, window: Frame?) {
    val session = model.session
    val theme = session?.settings?.settings?.collectAsState()?.value?.theme ?: ThemeChoice.System
    AlalDesktopTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            if (session == null) LockScreen(model.lock, model.busy, model::unlock) else Sections(session, window)
        }
    }
}

/** A navigation rail on the left and the selected section beside it. */
@Composable
private fun Sections(session: Session, window: Frame?) {
    val chat by session.chat.state.collectAsState()
    val settings by session.settings.settings.collectAsState()
    val pickModel = { pickModelFile(window)?.let { session.chat.loadModel(it) }; Unit }
    var current by remember { mutableStateOf(Destination.Chat) }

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
        Divider()
        Column(Modifier.fillMaxSize()) {
            if (current != Destination.Chat) {
                Text(
                    current.label,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.l),
                )
            }
            when (current) {
                Destination.Chat -> ChatScreen(chat, session.chat, pickModel)
                Destination.Models -> ModelsScreen(
                    chat.model, chat.generating, settings.defaultModelPath, pickModel,
                    onMakeDefault = { path -> session.settings.update { it.copy(defaultModelPath = path) } },
                )
                Destination.Settings -> SettingsScreen(
                    settings, session.keyPlace,
                    update = session.settings::update,
                    pickDefaultModel = { pickModelFile(window)?.let { path -> session.settings.update { it.copy(defaultModelPath = path) } } },
                )
                else -> EmptyState(current)
            }
        }
    }
}

@Composable
internal fun Divider() {
    Box(Modifier.fillMaxHeight().width(1.dp).background(MaterialTheme.colorScheme.hairline))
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

/** A titled block of related settings or facts on a raised surface. */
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
