package ai.alal.desktop.data

import java.sql.Connection

/** A generated image as the gallery lists it. The picture itself is read with [DesktopImageDao.png]. */
data class StoredImage(
    val id: String,
    val createdAt: Long,
    val prompt: String,
    val negative: String,
    val width: Int,
    val height: Int,
    val steps: Int,
    val guidance: Float,
    val seed: Long,
    /** The name of the model file that drew it. */
    val model: String,
    val seconds: Float,
)

/**
 * Generated images and what they were made from, inside the encrypted database: the PNG
 * bytes and the prompts are never written anywhere else. (The Android app keeps its gallery
 * as encrypted files and has no table for it, so this table is the desktop's own.)
 */
class DesktopImageDao internal constructor(connection: Connection) {
    private val sql = Sql(connection)

    /** Newest first. */
    fun list(): List<StoredImage> = sql.query(
        "SELECT id, createdAt, prompt, negative, width, height, steps, guidance, seed, model, seconds FROM images ORDER BY createdAt DESC, id DESC",
    ) { r ->
        StoredImage(
            r.getString(1), r.getLong(2), r.getString(3), r.getString(4), r.getInt(5), r.getInt(6), r.getInt(7),
            r.getFloat(8), r.getLong(9), r.getString(10), r.getFloat(11),
        )
    }

    fun add(image: StoredImage, png: ByteArray) {
        sql.update(
            "INSERT INTO images (id, createdAt, prompt, negative, width, height, steps, guidance, seed, model, seconds, png) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            {
                setString(1, image.id)
                setLong(2, image.createdAt)
                setString(3, image.prompt)
                setString(4, image.negative)
                setInt(5, image.width)
                setInt(6, image.height)
                setInt(7, image.steps)
                setFloat(8, image.guidance)
                setLong(9, image.seed)
                setString(10, image.model)
                setFloat(11, image.seconds)
                setBytes(12, png)
            },
        )
    }

    fun png(id: String): ByteArray? =
        sql.query("SELECT png FROM images WHERE id = ?", { setString(1, id) }) { it.getBytes(1) }.firstOrNull()

    fun delete(id: String) {
        sql.update("DELETE FROM images WHERE id = ?", { setString(1, id) })
    }
}
