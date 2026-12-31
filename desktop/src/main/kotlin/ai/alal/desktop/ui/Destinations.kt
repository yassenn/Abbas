package ai.alal.desktop.ui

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
        "Chat", AlalIcons.Chat,
        "No chats yet",
        "Chats with a model that runs on this computer will appear here. Nothing you write leaves it.",
    ),
    Models(
        "Models", AlalIcons.Models,
        "No models installed",
        "Models you add to this computer will be listed here, with their size and how fast they run.",
    ),
    Documents(
        "Documents", AlalIcons.Documents,
        "No documents added",
        "Add PDF, text, Markdown or Word files, or drop them on this window. They are read and kept encrypted on this computer, so a chat can answer from them.",
    ),
    Images(
        "Images", AlalIcons.Images,
        "No images yet",
        "Pictures made by an image model on this computer will be kept here.",
    ),
    Agent(
        "Agent", AlalIcons.Agent,
        "No tasks yet",
        "Tasks you give the agent, and what it did for each one, will be listed here.",
    ),
    Control(
        "Control", AlalIcons.Control,
        "", "",
    ),
    Voice(
        "Voice", AlalIcons.Voice,
        "No voices installed",
        "Speech recognition and spoken replies run on this computer once a voice pack is added.",
    ),
    Email("Email", AlalIcons.Mail, "", ""),
    Settings(
        "Settings", AlalIcons.Settings,
        "", "",
    ),
}
