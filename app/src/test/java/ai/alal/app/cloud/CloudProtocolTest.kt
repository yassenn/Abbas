package ai.alal.app.cloud

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudProtocolTest {

    @Test
    fun everyProviderIsHttpsWithAUniqueId() {
        assertTrue(CloudProviders.all.all { it.baseUrl.startsWith("https://") && !it.baseUrl.endsWith("/") })
        assertEquals(CloudProviders.all.size, CloudProviders.all.map { it.id }.distinct().size)
        assertNull(CloudProviders.byId("nope"))
    }

    @Test
    fun requestBodyOrdersSystemHistoryThenPrompt() {
        val body = JSONObject(
            CloudProtocol.requestBody("m1", "be brief", listOf("user" to "hi", "assistant" to "hello"), "why?", 0.5f, 0.9f, 256)
        )
        assertEquals("m1", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertEquals(256, body.getInt("max_tokens"))
        val messages = body.getJSONArray("messages")
        assertEquals(4, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("be brief", messages.getJSONObject(0).getString("content"))
        assertEquals("assistant", messages.getJSONObject(2).getString("role"))
        assertEquals("why?", messages.getJSONObject(3).getString("content"))
    }

    @Test
    fun requestBodySkipsBlankSystemAndCapsHistory() {
        val history = (1..30).map { (if (it % 2 == 1) "user" else "assistant") to "m$it" }
        val messages = JSONObject(CloudProtocol.requestBody("m", " ", history, "last", 0.7f, 0.9f, 10)).getJSONArray("messages")
        assertEquals(CloudProtocol.MAX_HISTORY + 1, messages.length())
        assertEquals("m11", messages.getJSONObject(0).getString("content"))
    }

    @Test
    fun parsesContentDeltas() {
        val line = """data: {"choices":[{"delta":{"content":"Hel\nlo"}}]}"""
        assertEquals(CloudProtocol.Event.Text("Hel\nlo"), CloudProtocol.parseLine(line))
    }

    @Test
    fun ignoresCommentsRoleOnlyAndNullContent() {
        assertNull(CloudProtocol.parseLine(": OPENROUTER PROCESSING"))
        assertNull(CloudProtocol.parseLine(""))
        assertNull(CloudProtocol.parseLine("""data: {"choices":[{"delta":{"role":"assistant"}}]}"""))
        assertNull(CloudProtocol.parseLine("""data: {"choices":[{"delta":{"content":null,"reasoning_content":"hm"}}]}"""))
        assertNull(CloudProtocol.parseLine("""data: {"choices":[]}"""))
        assertNull(CloudProtocol.parseLine("data: not json"))
    }

    @Test
    fun recognisesDoneAndMidStreamErrors() {
        assertEquals(CloudProtocol.Event.Done, CloudProtocol.parseLine("data: [DONE]"))
        val failure = CloudProtocol.parseLine("""data: {"error":{"message":"Provider   overloaded"}}""")
        assertEquals(CloudProtocol.Event.Failure("Provider overloaded"), failure)
    }

    @Test
    fun errorMessagesExplainTheCode() {
        assertTrue(CloudProtocol.errorMessage("Groq", 401, """{"error":{"message":"Invalid API Key"}}""").startsWith("Groq: the key was refused (401). Invalid API Key"))
        assertTrue(CloudProtocol.errorMessage("OpenRouter", 402, "").contains("out of credit"))
        assertTrue(CloudProtocol.errorMessage("Mistral", 429, "<html>").contains("rate limit"))
        assertTrue(CloudProtocol.errorMessage("DeepSeek", 503, """{"error":"down"}""").endsWith("(503). down"))
    }

    @Test
    fun errorMessagesNeverRepeatAKey() {
        val body = """{"error":{"message":"Incorrect API key provided: sk-or-v1-abcdef0123456789abcdef. Check it."}}"""
        val message = CloudProtocol.errorMessage("OpenRouter", 401, body)
        assertFalse(message.contains("abcdef0123456789"))
        assertTrue(message.contains("[key]"))
    }

    @Test
    fun parsesAndSortsModelIds() {
        val body = """{"data":[{"id":"models/gemini-b"},{"id":"alpha"},{"id":""},{"id":"alpha"}]}"""
        assertEquals(listOf("alpha", "gemini-b"), CloudProtocol.parseModels(body))
        assertEquals(emptyList<String>(), CloudProtocol.parseModels("oops"))
    }

    @Test
    fun targetNeverPrintsItsKey() {
        val target = CloudTarget(CloudProviders.all.first(), "some/model", "sk-secret-secret-secret")
        assertFalse(target.toString().contains("secret"))
        assertFalse(target.label.contains("secret"))
    }
}
