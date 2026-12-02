package io.github.justoplane.dailyjournal.openai

import io.github.justoplane.dailyjournal.Config
import io.github.justoplane.dailyjournal.data.BlockedReason
import io.github.justoplane.dailyjournal.pipeline.BlockedException
import io.github.justoplane.dailyjournal.pipeline.EntryException
import io.github.justoplane.dailyjournal.pipeline.FormattedEntry
import io.github.justoplane.dailyjournal.pipeline.ProgressRequestBody
import io.github.justoplane.dailyjournal.pipeline.TransientException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException

class OpenAiClient(
    private val http: OkHttpClient,
    private val baseUrl: String = "https://api.openai.com/v1",
    private val apiKey: suspend () -> String?,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun key(): String =
        apiKey() ?: throw BlockedException(BlockedReason.OPENAI_KEY_MISSING)

    /** Cheap call that proves the key works and can see the transcription model. */
    suspend fun testKey(key: String): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/models/${Config.TRANSCRIBE_MODEL}")
                .header("Authorization", "Bearer $key")
                .get().build()
            http.newCall(req).execute().use { r ->
                if (r.isSuccessful) null else "HTTP ${r.code}: ${errorMessage(r.body.string())}"
            }
        } catch (e: IOException) {
            "Network error: ${e.message}"
        }
    }

    /**
     * Transcribes one audio file (≤ 25 MB). [previousText] is the tail of the previous
     * chunk, appended to the prompt for continuity across chunks.
     */
    suspend fun transcribe(
        audio: File,
        previousText: String?,
        onUploadProgress: ((written: Long, total: Long) -> Unit)? = null,
    ): String = withContext(Dispatchers.IO) {
        val prompt = buildString {
            append(Config.TRANSCRIBE_PROMPT)
            if (!previousText.isNullOrBlank()) append("\n\nPrevious part of this entry: ").append(previousText)
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart(
                "file", audio.name,
                audio.asRequestBody("audio/mp4".toMediaType()).let { body ->
                    if (onUploadProgress != null) ProgressRequestBody(body, onUploadProgress) else body
                },
            )
            .addFormDataPart("model", Config.TRANSCRIBE_MODEL)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("response_format", "json")
            .apply {
                Config.TRANSCRIBE_LANGUAGES.forEach { addFormDataPart("languages[]", it) }
                Config.TRANSCRIBE_KEYWORDS
                    .map { it.replace(Regex("[<>\\r\\n]"), " ").trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { addFormDataPart("keywords[]", it) }
            }
            .build()
        val req = Request.Builder()
            .url("$baseUrl/audio/transcriptions")
            .header("Authorization", "Bearer ${key()}")
            .post(body).build()
        val text = execute(req, "transcription")
        json.parseToJsonElement(text).jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: ""
    }

    /** Cleans a raw transcript into paragraphs and extracts metadata (Structured Outputs). */
    suspend fun format(transcript: String, recordedOn: String): FormattedEntry = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("model", Config.FORMAT_MODEL)
            putJsonObject("reasoning") { put("effort", Config.FORMAT_REASONING_EFFORT) }
            putJsonArray("input") {
                add(buildJsonObject { put("role", "system"); put("content", FORMAT_INSTRUCTIONS) })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", "Journal entry recorded on $recordedOn. Raw transcript:\n\n$transcript")
                })
            }
            putJsonObject("text") {
                putJsonObject("format") {
                    put("type", "json_schema")
                    put("name", "journal_entry")
                    put("strict", true)
                    put("schema", FORMAT_SCHEMA)
                }
            }
        }
        val req = Request.Builder()
            .url("$baseUrl/responses")
            .header("Authorization", "Bearer ${key()}")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val response = json.parseToJsonElement(execute(req, "formatting")).jsonObject
        val status = response["status"]?.jsonPrimitive?.contentOrNull
        if (status == "incomplete") throw EntryException("Formatting output was cut off (${response["incomplete_details"]})")
        val content = response["output"]?.jsonArray.orEmpty()
            .map { it.jsonObject }
            .filter { it["type"]?.jsonPrimitive?.contentOrNull == "message" }
            .flatMap { it["content"]?.jsonArray.orEmpty().map { c -> c.jsonObject } }
        content.firstOrNull { it["type"]?.jsonPrimitive?.contentOrNull == "refusal" }?.let {
            throw EntryException("Formatting model refused: ${it["refusal"]}")
        }
        val outputText = content.firstOrNull { it["type"]?.jsonPrimitive?.contentOrNull == "output_text" }
            ?.get("text")?.jsonPrimitive?.contentOrNull
            ?: throw EntryException("Formatting response had no output_text")
        try {
            json.decodeFromString(FormattedEntry.serializer(), outputText).normalized()
        } catch (e: Exception) {
            throw EntryException("Formatting output was not valid JSON", e)
        }
    }

    private fun execute(req: Request, what: String): String {
        val response: Response = try {
            http.newCall(req).execute()
        } catch (e: IOException) {
            throw TransientException("OpenAI $what: network error ${e.message}", e)
        }
        response.use { r ->
            val text = r.body.string()
            if (r.isSuccessful) return text
            val msg = "OpenAI $what HTTP ${r.code}: ${errorMessage(text)}"
            throw when {
                r.code == 401 -> BlockedException(BlockedReason.OPENAI_KEY_INVALID, msg)
                r.code == 403 -> BlockedException(BlockedReason.OPENAI_KEY_INVALID, msg)
                r.code == 429 && text.contains("insufficient_quota") -> BlockedException(BlockedReason.OPENAI_BILLING, msg)
                r.code == 429 || r.code == 408 || r.code >= 500 -> TransientException(msg)
                else -> EntryException(msg)
            }
        }
    }

    private fun errorMessage(body: String): String = runCatching {
        json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
    }.getOrNull() ?: body.take(200)

    companion object {
        val FORMAT_INSTRUCTIONS = """
            You clean up the transcript of a personal voice journal entry, spoken in the first person.

            Cleaning rules:
            - Fix punctuation, capitalization and obvious mis-transcriptions.
            - Remove filler words and false starts (um, uh, er, like, you know, I mean, sort of, kind of when used as filler) and verbal repetitions.
            - Keep the speaker's own wording, tone and meaning. Do not summarize, add anything, reorder events, interpret, or give advice. Keep it in the first person.

            Paragraph rules (the result must be easy to read):
            - One idea per paragraph. Start a new paragraph whenever the topic, event or train of thought changes.
            - Keep paragraphs short: usually two to five sentences. Split long stretches about one topic at natural turns.
            - Keep the ideas in the order they were spoken.
            - Output plain Markdown paragraphs separated by a blank line. No headings, bullet lists, bold or quotes.

            Metadata rules (extract only what was actually said; never guess):
            - mood: 1 to 3 short words for how the speaker said they felt. Empty array if not expressed.
            - energy: "low", "medium" or "high" only if the speaker indicated their energy level; otherwise null.
            - people: names of people mentioned (first names as spoken). Empty array if none.
            - places: specific places mentioned. Empty array if none.
            - tags: 2 to 4 lowercase single-word topic tags, without '#'.
            - grateful_for: short phrases for things the speaker said they were grateful or thankful for. Empty array if none.
        """.trimIndent()

        private fun stringArray() = buildJsonObject {
            put("type", "array")
            putJsonObject("items") { put("type", "string") }
        }

        val FORMAT_SCHEMA: JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("body") {
                    put("type", "string")
                    put("description", "Cleaned journal text as Markdown paragraphs separated by blank lines.")
                }
                put("mood", stringArray())
                putJsonObject("energy") {
                    put("type", JsonArray(listOf(JsonPrimitive("string"), JsonPrimitive("null"))))
                    put("enum", buildJsonArray { add("low"); add("medium"); add("high"); add(JsonPrimitive(null as String?)) })
                }
                put("people", stringArray())
                put("places", stringArray())
                put("tags", stringArray())
                put("grateful_for", stringArray())
            }
            putJsonArray("required") {
                listOf("body", "mood", "energy", "people", "places", "tags", "grateful_for").forEach { add(it) }
            }
            put("additionalProperties", false)
        }
    }
}
