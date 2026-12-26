package ai.alal.desktop.ui

import ai.alal.app.data.ModelConfig
import ai.alal.app.voice.neural.VoicePacks
import ai.alal.app.voice.stt.SttPacks
import ai.alal.desktop.images.ImageChoice
import ai.alal.desktop.images.ImageModels
import ai.alal.desktop.models.ChatModels
import ai.alal.desktop.net.NetFeature
import ai.alal.desktop.net.Remote
import ai.alal.desktop.voice.PackDownload
import java.io.File

/** Something a feature needs that Alal can download: what a person sees before choosing it, and its files. */
data class Offer(
    val id: String,
    val name: String,
    val note: String,
    val licence: String,
    /** The page it comes from. Opened only when clicked, in the browser. */
    val page: String,
    val items: List<Remote>,
    val recommended: Boolean = false,
) {
    /** 0 when a size is not known beforehand. */
    val sizeBytes: Long = if (items.any { it.sizeBytes <= 0 }) 0L else items.sumOf { it.sizeBytes }
}

/** Every download Alal offers, and where its files go inside [dataDir]. */
class Offers(private val dataDir: File) {
    /** The lists' file names are plain names; taking the last part again keeps it so. */
    fun modelFile(entry: ModelConfig) = File(File(dataDir, "models"), File(entry.ggufFile).name)

    fun imageFile(choice: ImageChoice) = File(File(dataDir, "image-models"), File(choice.file).name)

    /** Where a pack's files wait until they are installed. */
    fun packDir(id: String) = File(File(dataDir, "downloads"), File(id).name)

    fun chat(entry: ModelConfig): Offer {
        val facts = ChatModels.facts(entry)
        return Offer(
            "model:${entry.id}", entry.name,
            listOfNotNull(facts?.purpose?.ifEmpty { null }?.let { "$it." }, entry.note.takeIf { entry in ChatModels.extra }).joinToString(" ").ifEmpty { entry.note.orEmpty() },
            facts?.licence ?: "Licence: see its page", ChatModels.page(entry),
            listOf(Remote(NetFeature.ModelDownloads, entry.baseUrl + entry.ggufFile, entry.sha256.orEmpty(), facts?.sizeBytes ?: 0L, modelFile(entry))),
            entry.id == ChatModels.RECOMMENDED,
        )
    }

    fun image(choice: ImageChoice) = Offer(
        "image:${choice.id}", choice.name, choice.note, choice.licence, choice.page,
        listOf(Remote(NetFeature.ImageDownload, choice.url, choice.sha256, choice.sizeBytes, imageFile(choice))),
        choice.id == ImageModels.RECOMMENDED,
    )

    fun pack(pack: PackDownload) = Offer(
        "pack:${pack.id}", pack.name, pack.note, pack.licence, pack.page,
        pack.files.map { Remote(NetFeature.VoiceDownloads, it.url, it.sha256, it.sizeBytes, File(packDir(pack.id), File(it.name).name)) },
        pack.recommended,
    )

    /** Everything on offer, installed or not. */
    fun all(): List<Offer> = ChatModels.offered.map(::chat) + ImageModels.choices.map(::image) + packs().map(::pack)

    fun packs(): List<PackDownload> =
        VoicePacks.all.filter { !it.retired && it.id !in PackDownload.WITHDRAWN }.map(PackDownload::of) + listOf(SttPacks.english, SttPacks.darija).map(PackDownload::of)
}
