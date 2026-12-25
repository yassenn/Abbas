package ai.alal.desktop

import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.MessageEntity
import ai.alal.app.personal.SummaryGenerator
import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.docs.DocumentImport
import ai.alal.desktop.docs.Summaries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Summaries of documents and conversations, with a stand-in for the model. */
class SummariesTest {
    private val dir = tempDir()

    private class FakeModel(override val charBudget: Int) : SummaryGenerator {
        val calls = mutableListOf<Pair<String, String>>()
        override suspend fun generate(system: String, prompt: String): String {
            calls += system to prompt
            return "- point ${calls.size}"
        }
    }

    @Test
    fun `a short document is summarized in one step and saved`() = runBlocking {
        AlalDatabase.open(File(dir, "a.db"), randomKey()).use { db ->
            val file = File(dir, "minutes.txt").apply { writeText("The committee agreed to repaint the hall in May.") }
            val docId = DocumentImport.add(db.knowledge, file, 1L)
            val model = FakeModel(charBudget = 8_000)
            val summaries = Summaries(db.summaries, db.knowledge, db.messages, clock = { 42L })

            val id = summaries.ofDocument(docId, model)

            val (system, prompt) = model.calls.single()
            assertTrue("the shared summary prompt is used", system.contains("text-processing tool"))
            assertTrue(system.contains("Summarize the text into one concise summary"))
            assertTrue("the document's text is given as data", prompt.contains("repaint the hall in May"))
            assertTrue(prompt.contains("<<<SUMMARY_DATA"))
            val saved = summaries.list().single()
            assertEquals(id, saved.id)
            assertEquals("- point 1", saved.summary)
            assertEquals("Summary of minutes.txt", saved.title)
            assertEquals("document:$docId", saved.sourceRef)
            assertEquals(42L, saved.createdAt)

            summaries.rename(id, "  Hall minutes ")
            assertEquals("Hall minutes", summaries.list().single().title)
            summaries.delete(id)
            assertTrue(summaries.list().isEmpty())
        }
    }

    @Test
    fun `a long document is summarized part by part and then merged`() = runBlocking {
        AlalDatabase.open(File(dir, "b.db"), randomKey()).use { db ->
            val file = File(dir, "long.txt").apply { writeText((1..1500).joinToString(" ") { "sentence$it" }) }
            val docId = DocumentImport.add(db.knowledge, file, 1L)
            val model = FakeModel(charBudget = 1_500)
            val summaries = Summaries(db.summaries, db.knowledge, db.messages)

            summaries.ofDocument(docId, model)

            assertTrue("several parts, then one merge", model.calls.size >= 3)
            val merge = model.calls.last().second
            assertTrue("the merge step gets the parts' summaries, not the text", merge.contains("- point 1") && !merge.contains("sentence1 "))
            assertEquals("- point ${model.calls.size}", summaries.list().single().summary)
        }
    }

    @Test
    fun `a conversation is summarized from its saved messages`() = runBlocking {
        AlalDatabase.open(File(dir, "c.db"), randomKey()).use { db ->
            db.messages.insertSession(ChatSessionEntity("s1", "Trip", "", 1L))
            db.messages.insertMessage(MessageEntity(id = "m1", sessionId = "s1", text = "Where do we meet?", isUser = true, timestamp = 1L))
            db.messages.insertMessage(MessageEntity(id = "m2", sessionId = "s1", text = "At the north gate at nine.", isUser = false, timestamp = 2L))
            val model = FakeModel(charBudget = 8_000)
            val summaries = Summaries(db.summaries, db.knowledge, db.messages)

            summaries.ofConversation("s1", "Trip", model)

            val prompt = model.calls.single().second
            assertTrue(prompt.contains("User: Where do we meet?"))
            assertTrue(prompt.contains("Assistant: At the north gate at nine."))
            val saved = summaries.list().single()
            assertEquals("Summary of Trip", saved.title)
            assertEquals("conversation:s1", saved.sourceRef)
        }
    }

    @Test
    fun `summaries are not readable in the file on disk`() = runBlocking {
        val file = File(dir, "d.db")
        AlalDatabase.open(file, randomKey()).use { db ->
            val source = File(dir, "s.txt").apply { writeText("Some text to summarize.") }
            val docId = DocumentImport.add(db.knowledge, source, 1L)
            val model = object : SummaryGenerator {
                override val charBudget = 8_000
                override suspend fun generate(system: String, prompt: String) = "SUMMARYMARKER" + "QZX"
            }
            Summaries(db.summaries, db.knowledge, db.messages).ofDocument(docId, model)
            assertNull(db.summaries.list().single().takeIf { it.summary.isEmpty() })
        }
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("SUMMARYMARKERQZX"))
    }
}
