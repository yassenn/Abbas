package ai.alal.app.personal

import ai.alal.app.core.takeWhole
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.PersonalSource

/** One message inside a chat notification. [time] is 0 when the app does not say. */
internal data class ShownMessage(val sender: String?, val text: String, val time: Long)

/**
 * One item per message of a chat notification. Apps post the notification again for every new
 * message and repeat the earlier ones in it: the key is the message itself, so a repeated one
 * is recognised and stored once. Pure (no Android), unit tested.
 */
internal fun messageItems(
    notificationKey: String, postTime: Long, app: String, title: String?, messages: List<ShownMessage>
): List<IngestedItemEntity> = messages.mapNotNull { m ->
    val text = m.text.trim()
    if (text.isEmpty()) return@mapNotNull null
    val from = m.sender?.trim()?.takeIf { it.isNotEmpty() && it != title }
    IngestedItemEntity(
        source = PersonalSource.NOTIFICATION.name,
        sourceKey = "msg:$notificationKey:${m.time}:${"${from.orEmpty()}\n$text".hashCode()}",
        app = app,
        sender = title ?: from,
        title = title,
        body = (if (from != null && title != null) "$from: $text" else text).takeWhole(2_000),
        timestamp = if (m.time > 0) m.time else postTime
    )
}
