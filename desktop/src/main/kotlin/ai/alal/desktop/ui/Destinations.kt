package ai.alal.desktop.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The sections of the app, in rail order. [emptyTitle] and [emptyBody] are what a section
 * shows while it has nothing in it yet.
 */
enum class Destination(
    val label: String,
    val icon: ImageVector,
    val emptyTitle: String,
    val emptyBody: String,
) {
    Chat(
        "Chat", Icons.AutoMirrored.Outlined.Chat,
        "No chats yet",
        "Chats with a model that runs on this computer will appear here. Nothing you write leaves it.",
    ),
    Models(
        "Models", Icons.Outlined.Memory,
        "No models installed",
        "Models you add to this computer will be listed here, with their size and how fast they run.",
    ),
    Documents(
        "Documents", Icons.Outlined.Description,
        "No documents added",
        "Files you add will be indexed on this computer so a chat can answer from them.",
    ),
    Images(
        "Images", Icons.Outlined.Image,
        "No images yet",
        "Pictures made by an image model on this computer will be kept here.",
    ),
    Agent(
        "Agent", Icons.Outlined.SmartToy,
        "No tasks yet",
        "Tasks you give the agent, and what it did for each one, will be listed here.",
    ),
    Voice(
        "Voice", Icons.Outlined.Mic,
        "No voices installed",
        "Speech recognition and spoken replies run on this computer once a voice pack is added.",
    ),
    Settings(
        "Settings", Icons.Outlined.Settings,
        "", "",
    ),
}
