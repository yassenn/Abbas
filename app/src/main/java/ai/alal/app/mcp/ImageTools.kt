package ai.alal.app.mcp

import org.json.JSONArray
import org.json.JSONObject

/** One image to make. [seed] is always a concrete number by the time it reaches the backend. */
data class ImageRequest(
    val prompt: String,
    val negative: String = "",
    val width: Int = ImageLimits.DEFAULT_SIZE,
    val height: Int = ImageLimits.DEFAULT_SIZE,
    val steps: Int = ImageLimits.DEFAULT_STEPS,
    val guidance: Float = ImageLimits.DEFAULT_GUIDANCE,
    val seed: Long = 0
)

object ImageLimits {
    const val MIN_SIZE = 256
    const val MAX_SIZE = 768
    const val SIZE_STEP = 64
    const val DEFAULT_SIZE = 512
    const val MIN_STEPS = 1
    const val MAX_STEPS = 50
    const val DEFAULT_STEPS = 20
    const val DEFAULT_GUIDANCE = 7f
    const val MAX_GUIDANCE = 20f
    const val MAX_PROMPT = 1_000
    val MODEL_EXTENSIONS = setOf("gguf", "safetensors", "ckpt")

    /** Why [r] cannot be generated, or null when it can. */
    fun problem(r: ImageRequest): String? = when {
        r.prompt.isBlank() -> "'prompt' is required"
        r.prompt.length > MAX_PROMPT || r.negative.length > MAX_PROMPT -> "the prompt is too long (max $MAX_PROMPT characters)"
        !validSize(r.width) || !validSize(r.height) -> "width and height must be multiples of $SIZE_STEP from $MIN_SIZE to $MAX_SIZE"
        r.steps !in MIN_STEPS..MAX_STEPS -> "'steps' must be from $MIN_STEPS to $MAX_STEPS"
        r.guidance < 0f || r.guidance > MAX_GUIDANCE -> "'guidance' must be from 0 to ${MAX_GUIDANCE.toInt()}"
        else -> null
    }

    fun validSize(v: Int): Boolean = v in MIN_SIZE..MAX_SIZE && v % SIZE_STEP == 0

    /** A non-negative seed that fits what the native library and a JSON number both carry. */
    fun randomSeed(): Long = kotlin.random.Random.nextLong(0, Int.MAX_VALUE.toLong())
}

/** The local image model. Implemented over stable-diffusion.cpp; faked in tests. */
interface ImageBackend {
    /** Why no image can be generated right now (no model chosen, library missing), or null. */
    fun unavailable(): String?
    /** PNG bytes. Throws [McpArgException] with a short, content-free reason on failure. */
    suspend fun generatePng(request: ImageRequest): ByteArray
}

/**
 * Generates an image with the local model and saves it as a PNG in a workspace folder. A write
 * tool: the user sees the prompt, the size and the target file before anything runs.
 */
class GenerateImageTool(private val fs: WorkspaceFs, private val backend: ImageBackend) : McpTool {
    override val name = "generate_image"
    override val description =
        "Generate an image from a text prompt with the local image model and save it as a PNG in a workspace folder. Slow: can take minutes."
    override val risk = ToolRisk.WRITE
    override val inputSchema: JSONObject = JSONObject().put("type", "object")
        .put(
            "properties",
            JSONObject()
                .put("prompt", prop("string", "What the image should show, in English."))
                .put("folder", prop("string", "Workspace folder to save in, e.g. \"Pictures\"."))
                .put("name", prop("string", "File name without extension. Default: image."))
                .put("negative", prop("string", "Optional: what the image should not show."))
                .put("size", prop("integer", "Optional width and height in pixels: 256, 384, 512 (default) or 768."))
                .put("steps", prop("integer", "Optional sampling steps, 1 to 50. Default 20; use 1 to 4 for Turbo models."))
                .put("seed", prop("integer", "Optional seed to repeat an image."))
        )
        .put("required", JSONArray(listOf("prompt", "folder")))
        .put("additionalProperties", false)

    private fun prop(type: String, description: String) = JSONObject().put("type", type).put("description", description)

    private class Plan(val request: ImageRequest, val folder: WsPath, val base: String)

    private fun int(args: JSONObject, key: String, default: Int): Int {
        if (!args.has(key) || args.isNull(key)) return default
        return when (val v = args.get(key)) {
            is Int -> v
            is Long -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        } ?: throw McpArgException("'$key' must be a whole number")
    }

    private fun text(args: JSONObject, key: String): String? =
        if (args.has(key) && !args.isNull(key)) args.get(key) as? String ?: throw McpArgException("'$key' must be text") else null

    private fun plan(args: JSONObject): Plan {
        McpArgs.rejectUnknown(args, setOf("prompt", "folder", "name", "negative", "size", "steps", "seed"))
        backend.unavailable()?.let { throw McpArgException(it) }
        val size = int(args, "size", ImageLimits.DEFAULT_SIZE)
        val seed = if (args.has("seed") && !args.isNull("seed")) {
            (args.get("seed") as? Number)?.toLong()?.takeIf { it >= 0 } ?: throw McpArgException("'seed' must be a number, 0 or more")
        } else ImageLimits.randomSeed()
        val request = ImageRequest(
            prompt = text(args, "prompt")?.trim().orEmpty(), negative = text(args, "negative")?.trim().orEmpty(),
            width = size, height = size, steps = int(args, "steps", ImageLimits.DEFAULT_STEPS), seed = seed
        )
        ImageLimits.problem(request)?.let { throw McpArgException(it) }
        val folder = WsPath.parse(text(args, "folder") ?: throw McpArgException("'folder' is required"))
        if (folder.isTop) throw McpArgException("'folder' must name a workspace folder")
        val raw = (text(args, "name")?.trim()?.takeIf { it.isNotEmpty() } ?: "image").removeSuffix(".png")
        if (raw.contains('/')) throw McpArgException("'name' is a file name, not a path; put the folder in 'folder'")
        folder.childOrNull("$raw.png") ?: throw McpArgException("'name' is not a usable file name")
        return Plan(request, folder, raw)
    }

    /** The first free name: image.png, image-2.png, ... Nothing is ever overwritten. */
    private suspend fun target(pl: Plan): WsPath {
        if (fs.stat(WsPath.parse(pl.folder.segments.first())) == null) {
            throw McpArgException("'${pl.folder.segments.first()}' is not a granted folder; call list_dir with no path to see them")
        }
        val existing = fs.stat(pl.folder)
        if (existing != null && !existing.isDir) throw McpArgException("${pl.folder} is a file, not a folder")
        var path = pl.folder.child("${pl.base}.png")
        var n = 2
        while (existing != null && fs.stat(path) != null) {
            if (n > 99) throw McpArgException("too many images named ${pl.base} in ${pl.folder}; choose another name")
            path = pl.folder.child("${pl.base}-$n.png")
            n++
        }
        return path
    }

    override suspend fun preview(args: JSONObject): String = try {
        val pl = plan(args)
        val r = pl.request
        "Generate a ${r.width}x${r.height} image (${r.steps} steps) and save it as ${target(pl)}. This can take minutes and pauses the chat model.\n  " +
            r.prompt.replace("\n", "\n  ") + if (r.negative.isNotEmpty()) "\nWithout: ${r.negative}" else ""
    } catch (e: WsException) {
        throw McpArgException(e.message ?: "the folder could not be read")
    }

    override suspend fun call(args: JSONObject): String {
        val pl = plan(args)
        return try {
            val path = target(pl)
            val png = backend.generatePng(pl.request)
            val saved = fs.write(path, png)
            "Saved image ${path.parent.child(saved)} (${pl.request.width}x${pl.request.height}, seed ${pl.request.seed})."
        } catch (e: WsException) {
            "error: " + e.message
        }
    }
}
