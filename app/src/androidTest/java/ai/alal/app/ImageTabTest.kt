package ai.alal.app

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.alal.app.agent.ImageGallery
import ai.alal.app.agent.ImageGenerator
import ai.alal.app.agent.ImageModelStore
import ai.alal.app.mcp.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Images tab's flow without any screen input: download the built-in model through the app
 * (skipped when it is already there), make two pictures with the model kept open, store one in
 * the encrypted gallery, release. Reports timings only (tag AlalBench); the prompt is fixed text.
 */
@RunWith(AndroidJUnit4::class)
class ImageTabTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun report(key: String, value: Any) {
        Log.i("AlalBench", "$key=$value")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value.toString()) })
    }

    @Test
    fun downloadGenerateRelease() = runBlocking {
        if (ImageGenerator.model(context)?.let { ImageModelStore.isBuiltin(it) } != true) {
            val t0 = System.nanoTime()
            ImageModelStore.download(context)
            delay(500)
            while (ImageModelStore.state.value.running) delay(1000)
            assertNull(ImageModelStore.state.value.error)
            report("image_download_s", (System.nanoTime() - t0) / 1_000_000_000)
        }
        val file = ImageGenerator.model(context)
        assertNotNull(file)
        assertTrue(ImageModelStore.isBuiltin(file!!))
        val p = ImageGenerator.preset(file)
        val request = ImageRequest("a red fox in a snowy forest, golden hour", "", p.size, p.size, p.steps, p.guidance, 42)

        var t = System.nanoTime()
        val first = ImageGenerator.generate(context, request, keepOpen = true)
        report("image_first_ms", (System.nanoTime() - t) / 1_000_000)
        t = System.nanoTime()
        val second = ImageGenerator.generate(context, request.copy(seed = 7), keepOpen = true)
        report("image_warm_ms", (System.nanoTime() - t) / 1_000_000)
        assertEquals(512, first.width)
        assertEquals(512, second.height)
        // Not a flat picture: the pixels vary.
        val distinct = first.rgb.asList().chunked(3).take(5000).toSet().size
        report("image_distinct_colours", distinct)
        assertTrue(distinct > 200)

        val png = ImageGenerator.png(ImageGenerator.bitmap(first))
        val saved = ImageGallery.add(context, png)
        val back = ImageGallery.png(context, saved.id)
        assertTrue(back != null && back.contentEquals(png))
        ImageGallery.delete(context, saved.id)

        t = System.nanoTime()
        ImageGenerator.release(context)
        report("image_release_ms", (System.nanoTime() - t) / 1_000_000)
    }
}
