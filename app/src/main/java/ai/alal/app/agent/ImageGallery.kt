package ai.alal.app.agent

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.security.crypto.EncryptedFile
import ai.alal.app.data.SecurityUtils
import java.io.File

/** One picture made in the Images tab. */
data class GalleryImage(val id: String, val createdAt: Long)

/**
 * Pictures made in the Images tab, kept in app storage and encrypted with the app's hardware-backed
 * key (like chats). They leave the app only when the user taps Save to Photos.
 */
object ImageGallery {
    private const val DIR = "image-gallery"
    private const val EXT = ".png.enc"
    private const val MAX = 200

    private fun dir(context: Context) = File(context.applicationContext.filesDir, DIR)

    private fun encrypted(context: Context, file: File): EncryptedFile =
        EncryptedFile.Builder(
            context.applicationContext, file, SecurityUtils.getMasterKey(context.applicationContext),
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
        ).build()

    /** Newest first. */
    fun list(context: Context): List<GalleryImage> =
        dir(context).listFiles { f -> f.name.endsWith(EXT) }.orEmpty()
            .map { GalleryImage(it.name.removeSuffix(EXT), it.lastModified()) }
            .sortedByDescending { it.createdAt }

    fun add(context: Context, png: ByteArray): GalleryImage {
        val folder = dir(context).apply { mkdirs() }
        var name = System.currentTimeMillis().toString()
        while (File(folder, name + EXT).exists()) name += "_"
        val file = File(folder, name + EXT)
        encrypted(context, file).openFileOutput().use { it.write(png) }
        // Keep storage in check: drop the oldest beyond the limit.
        list(context).drop(MAX).forEach { delete(context, it.id) }
        return GalleryImage(name, file.lastModified())
    }

    fun png(context: Context, id: String): ByteArray? {
        val file = File(dir(context), id + EXT)
        if (!file.exists()) return null
        return try {
            encrypted(context, file).openFileInput().use { it.readBytes() }
        } catch (e: Exception) {
            null
        }
    }

    /** A decoded picture, scaled down by [sample] (1 = full size). */
    fun bitmap(context: Context, id: String, sample: Int = 1): Bitmap? {
        val bytes = png(context, id) ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun delete(context: Context, id: String) {
        File(dir(context), id + EXT).delete()
    }

    /** Copies a picture to the phone's Photos (Pictures/Alal). Returns false when it could not. */
    fun saveToPhotos(context: Context, id: String): Boolean {
        val bytes = png(context, id) ?: return false
        val resolver = context.applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "alal_$id.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Alal")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } else {
            null
        }) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            true
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }
}
