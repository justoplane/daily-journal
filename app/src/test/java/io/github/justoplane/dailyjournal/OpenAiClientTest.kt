package io.github.justoplane.dailyjournal

import io.github.justoplane.dailyjournal.data.BlockedReason
import io.github.justoplane.dailyjournal.openai.OpenAiClient
import io.github.justoplane.dailyjournal.pipeline.BlockedException
import io.github.justoplane.dailyjournal.pipeline.EntryException
import io.github.justoplane.dailyjournal.pipeline.TransientException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File

class OpenAiClientTest {
    private val server = MockWebServer()
    private lateinit var client: OpenAiClient

    @Before
    fun setUp() {
        server.start()
        client = OpenAiClient(OkHttpClient(), server.url("/v1").toString().trimEnd('/')) { "sk-test" }
    }

    @After
    fun tearDown() = server.close()

    private fun respond(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    @Test
    fun transcribeSendsMultipartWithLanguagesArray() = runTest {
        respond(200, """{"text":"Hello there.","languages":[{"code":"en"}]}""")
        val audio = File.createTempFile("audio", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val text = client.transcribe(audio, previousText = "earlier words")
        assertEquals("Hello there.", text)
        val req = server.takeRequest()
        assertEquals("/v1/audio/transcriptions", req.url.encodedPath)
        assertEquals("Bearer sk-test", req.headers["Authorization"])
        val body = req.body!!.utf8()
        assertTrue(body.contains("name=\"model\"\r\n\r\ngpt-transcribe"))
        assertTrue(body.contains("name=\"languages[]\"\r\n\r\nen"))
        assertTrue(body.contains("Previous part of this entry: earlier words"))
        assertTrue(body.contains("filename=\"${audio.name}\""))
    }

    @Test
    fun formatParsesStructuredOutput() = runTest {
        val inner = """{"body":"Para one.\n\nPara two.","mood":["calm"],"energy":null,"people":[],"places":[],"tags":["Work","#rest"],"grateful_for":[]}"""
        val escaped = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive(inner))
        respond(
            200,
            """{"status":"completed","output":[{"type":"reasoning","summary":[]},{"type":"message","role":"assistant","content":[{"type":"output_text","text":$escaped}]}]}""",
        )
        val f = client.format("um so para one uh para two", "2026-12-01")
        assertEquals("Para one.\n\nPara two.", f.body)
        assertEquals(listOf("calm"), f.mood)
        assertEquals(listOf("work", "rest"), f.tags)
        assertEquals(null, f.energy)

        val sent = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals(Config.FORMAT_MODEL, sent["model"]!!.jsonPrimitive.content)
        val format = sent["text"]!!.jsonObject["format"]!!.jsonObject
        assertEquals("json_schema", format["type"]!!.jsonPrimitive.content)
        assertEquals("true", format["strict"]!!.jsonPrimitive.content)
    }

    @Test
    fun errorClassification() = runTest {
        suspend fun expect(code: Int, body: String, check: (Exception) -> Unit) {
            respond(code, body)
            try {
                client.format("text", "2026-12-01")
                fail("expected exception for $code")
            } catch (e: Exception) {
                check(e)
            }
        }
        expect(401, """{"error":{"message":"Incorrect API key"}}""") {
            assertEquals(BlockedReason.OPENAI_KEY_INVALID, (it as BlockedException).reason)
        }
        expect(429, """{"error":{"code":"insufficient_quota","message":"quota"}}""") {
            assertEquals(BlockedReason.OPENAI_BILLING, (it as BlockedException).reason)
        }
        expect(429, """{"error":{"code":"rate_limit_exceeded"}}""") { assertTrue(it is TransientException) }
        expect(503, "oops") { assertTrue(it is TransientException) }
        expect(400, """{"error":{"message":"bad"}}""") { assertTrue(it is EntryException) }
    }

    @Test
    fun refusalIsEntryError() = runTest {
        respond(200, """{"status":"completed","output":[{"type":"message","content":[{"type":"refusal","refusal":"no"}]}]}""")
        try {
            client.format("text", "2026-12-01")
            fail()
        } catch (e: EntryException) {
            assertTrue(e.message!!.contains("refused"))
        }
    }
}
