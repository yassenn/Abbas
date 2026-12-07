package ai.abbas.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    private val gb = 1_000_000_000L

    // ── RAM-fit badge ────────────────────────────────────────────────────────

    @Test
    fun fit_tooLarge_whenDeviceRamBelowRequirement() {
        assertEquals(ModelFit.TOO_LARGE, modelFit(3 * gb, 2 * gb))
    }

    @Test
    fun fit_maySlow_whenRamMeetsRequirementWithoutHeadroom() {
        assertEquals(ModelFit.MAY_BE_SLOW, modelFit(3 * gb, 3 * gb))
        assertEquals(ModelFit.MAY_BE_SLOW, modelFit(4 * gb, 5 * gb))
    }

    @Test
    fun fit_fits_withComfortableHeadroom() {
        assertEquals(ModelFit.FITS, modelFit(4 * gb, 8 * gb))
        assertEquals(ModelFit.FITS, modelFit(2 * gb, 3 * gb)) // exactly 1.5x
    }

    @Test
    fun fit_boundaries() {
        assertEquals(ModelFit.MAY_BE_SLOW, modelFit(2 * gb, 2 * gb))
        assertEquals(ModelFit.TOO_LARGE, modelFit(2 * gb, 2 * gb - 1))
        assertEquals(ModelFit.MAY_BE_SLOW, modelFit(2 * gb, 3 * gb - 1))
    }

    @Test
    fun fit_labels() {
        assertEquals("Fits your phone", ModelFit.FITS.label)
        assertEquals("May be slow", ModelFit.MAY_BE_SLOW.label)
        assertEquals("Too large", ModelFit.TOO_LARGE.label)
    }

    // ── Grouping ─────────────────────────────────────────────────────────────

    @Test
    fun grouping_coversEveryModelOnce_andKeepsCatalogOrder() {
        val groups = groupByProvider(availableModels)
        assertEquals(availableModels.size, groups.sumOf { it.second.size })
        assertEquals(groups.size, groups.map { it.first }.toSet().size)
        assertEquals(availableModels.first().provider, groups.first().first)
    }

    // ── Catalog integrity ────────────────────────────────────────────────────

    @Test
    fun catalog_idsAreUnique() {
        val ids = availableModels.map { it.id }
        assertEquals("duplicate ids: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}",
            ids.size, ids.toSet().size)
    }

    @Test
    fun catalog_noDuplicateDownloads() {
        val urls = availableModels.map { it.baseUrl + it.ggufFile }
        assertEquals(urls.size, urls.toSet().size)
    }

    @Test
    fun catalog_urlsAndFilesAreValid() {
        availableModels.forEach { m ->
            assertTrue("${m.id}: empty baseUrl", m.baseUrl.isNotBlank())
            assertTrue("${m.id}: baseUrl must be https and end with /",
                m.baseUrl.startsWith("https://") && m.baseUrl.endsWith("/"))
            assertTrue("${m.id}: ggufFile must end with .gguf", m.ggufFile.endsWith(".gguf"))
            assertEquals("${m.id}: failed custom validation", null, validateCustomModel(m))
        }
    }

    @Test
    fun catalog_sizesArePositive_andMetadataPresent() {
        availableModels.forEach { m ->
            assertTrue("${m.id}: fileSizeBytes must be > 0", m.fileSizeBytes > 0)
            assertTrue("${m.id}: estimatedRamBytes must be > 0", m.estimatedRamBytes > 0)
            assertTrue("${m.id}: contextSize must be > 0", m.contextSize > 0)
            assertTrue("${m.id}: provider missing", m.provider.isNotBlank() && m.provider != "Custom")
            assertTrue("${m.id}: params missing", m.params.isNotBlank())
            assertTrue("${m.id}: license missing", m.license.isNotBlank())
            assertTrue("${m.id}: description missing", m.description.isNotBlank())
            assertTrue("${m.id}: RAM estimate below file size", m.estimatedRamBytes >= m.fileSizeBytes)
        }
    }
}
