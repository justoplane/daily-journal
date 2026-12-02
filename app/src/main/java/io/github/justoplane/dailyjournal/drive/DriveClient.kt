package io.github.justoplane.dailyjournal.drive

import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.data.BlockedReason
import io.github.justoplane.dailyjournal.pipeline.BlockedException
import io.github.justoplane.dailyjournal.pipeline.EntryException
import io.github.justoplane.dailyjournal.pipeline.ProgressRequestBody
import io.github.justoplane.dailyjournal.pipeline.TransientException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

@Serializable
data class DriveFile(
    val id: String,
    val name: String = "",
    val mimeType: String = "",
    val trashed: Boolean = false,
    val webViewLink: String? = null,
)

@Serializable
private data class FileList(val files: List<DriveFile> = emptyList(), val nextPageToken: String? = null)

@Serializable
private data class About(val user: User) {
    @Serializable
    data class User(val emailAddress: String? = null, val displayName: String? = null)
}

/** Minimal Drive v3 REST client. */
class DriveClient(
    private val http: OkHttpClient,
    private val token: suspend () -> String,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val api = "https://www.googleapis.com/drive/v3"
    private val upload = "https://www.googleapis.com/upload/drive/v3"

    /** Thrown for 404 so callers can treat "gone" specially. */
    class NotFound(message: String) : Exception(message)

    private suspend fun send(what: String, build: (Request.Builder) -> Request.Builder): okhttp3.Response {
        var attempt = 0
        while (true) {
            val t = token()
            val req = build(Request.Builder()).header("Authorization", "Bearer $t").build()
            val r = try {
                withContext(Dispatchers.IO) { http.newCall(req).execute() }
            } catch (e: IOException) {
                throw TransientException("Drive $what: network error ${e.message}", e)
            }
            if (r.isSuccessful) return r
            val body = r.body.string()
            r.close()
            val msg = "Drive $what HTTP ${r.code}: ${body.take(300)}"
            when {
                r.code == 401 && attempt == 0 -> {
                    Graph.googleAuth.clearToken(t)
                    attempt++
                    continue
                }
                r.code == 401 -> throw BlockedException(BlockedReason.GOOGLE_NEEDS_CONSENT, msg)
                r.code == 404 -> throw NotFound(msg)
                r.code == 403 && (body.contains("rateLimitExceeded") || body.contains("userRateLimitExceeded")) ->
                    throw TransientException(msg)
                r.code == 403 && (body.contains("insufficientPermissions") || body.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT")) ->
                    throw BlockedException(BlockedReason.GOOGLE_NEEDS_CONSENT, msg)
                r.code == 403 && body.contains("storageQuotaExceeded") ->
                    throw BlockedException(BlockedReason.DRIVE_FOLDER_MISSING, "Google Drive is full. $msg")
                r.code == 429 || r.code == 408 || r.code >= 500 -> throw TransientException(msg)
                else -> throw EntryException(msg)
            }
        }
    }

    private suspend fun getString(what: String, url: HttpUrl): String =
        send(what) { it.url(url).get() }.use { withContext(Dispatchers.IO) { it.body.string() } }

    private fun url(path: String, vararg params: Pair<String, String>): HttpUrl =
        "$api$path".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
            addQueryParameter("supportsAllDrives", "true")
        }.build()

    private fun q(value: String) = value.replace("\\", "\\\\").replace("'", "\\'")

    suspend fun accountEmail(): String? =
        json.decodeFromString(About.serializer(), getString("about", url("/about", "fields" to "user(emailAddress,displayName)")))
            .user.emailAddress

    private suspend fun list(query: String, fields: String = "files(id,name,mimeType,trashed,webViewLink),nextPageToken"): List<DriveFile> {
        val all = mutableListOf<DriveFile>()
        var page: String? = null
        do {
            val params = mutableListOf(
                "q" to query, "fields" to fields, "pageSize" to "1000", "orderBy" to "name",
                "includeItemsFromAllDrives" to "true", "spaces" to "drive",
            )
            page?.let { params += "pageToken" to it }
            val result = json.decodeFromString(FileList.serializer(), getString("list", url("/files", *params.toTypedArray())))
            all += result.files
            page = result.nextPageToken
        } while (page != null)
        return all
    }

    suspend fun listFolders(parentId: String): List<DriveFile> =
        list("mimeType='$FOLDER_MIME' and '${q(parentId)}' in parents and trashed=false")

    suspend fun findChild(parentId: String, name: String, mimeType: String? = null): DriveFile? =
        list(
            "name='${q(name)}' and '${q(parentId)}' in parents and trashed=false" +
                (mimeType?.let { " and mimeType='$it'" } ?: "")
        ).firstOrNull()

    suspend fun findByAppProperty(key: String, value: String): DriveFile? =
        list("appProperties has { key='${q(key)}' and value='${q(value)}' } and trashed=false").firstOrNull()

    /** Metadata for [id], or null if it no longer exists. */
    suspend fun getFile(id: String): DriveFile? = try {
        json.decodeFromString(
            DriveFile.serializer(),
            getString("get", url("/files/${id}", "fields" to "id,name,mimeType,trashed,webViewLink")),
        )
    } catch (_: NotFound) {
        null
    }

    suspend fun createFolder(name: String, parentId: String): DriveFile {
        val meta = buildJsonObject {
            put("name", name)
            put("mimeType", FOLDER_MIME)
            putJsonArray("parents") { add(parentId) }
        }
        val text = send("create folder") {
            it.url(url("/files", "fields" to "id,name,mimeType,trashed,webViewLink"))
                .post(meta.toString().toRequestBody(JSON))
        }.use { withContext(Dispatchers.IO) { it.body.string() } }
        return json.decodeFromString(DriveFile.serializer(), text)
    }

    suspend fun createTextFile(name: String, parentId: String, content: String, mimeType: String): DriveFile {
        val meta = buildJsonObject {
            put("name", name)
            put("mimeType", mimeType)
            putJsonArray("parents") { add(parentId) }
        }
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(JSON))
            .addPart(content.toRequestBody(mimeType.toMediaType()))
            .build()
        val u = "$upload/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id,name,mimeType,trashed,webViewLink")
            .addQueryParameter("supportsAllDrives", "true").build()
        val text = send("create file") { it.url(u).post(body) }.use { withContext(Dispatchers.IO) { it.body.string() } }
        return json.decodeFromString(DriveFile.serializer(), text)
    }

    /** Resumable upload (one session, whole file) with app properties for idempotency. */
    suspend fun uploadFile(
        file: File,
        name: String,
        mimeType: String,
        parentId: String,
        appProperties: Map<String, String>,
        onProgress: ((written: Long, total: Long) -> Unit)? = null,
    ): DriveFile {
        val meta = buildJsonObject {
            put("name", name)
            put("mimeType", mimeType)
            putJsonArray("parents") { add(parentId) }
            putJsonObject("appProperties") { appProperties.forEach { (k, v) -> put(k, v) } }
        }
        val start = "$upload/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", "id,name,mimeType,trashed,webViewLink")
            .addQueryParameter("supportsAllDrives", "true").build()
        val session = send("start upload") {
            it.url(start)
                .header("X-Upload-Content-Type", mimeType)
                .header("X-Upload-Content-Length", file.length().toString())
                .post(meta.toString().toRequestBody(JSON))
        }.use { it.header("Location") } ?: throw TransientException("Drive upload: no session URI")
        val text = send("upload") {
            val body = file.asRequestBody(mimeType.toMediaType())
            it.url(session).put(if (onProgress != null) ProgressRequestBody(body, onProgress) else body)
        }.use { withContext(Dispatchers.IO) { it.body.string() } }
        return json.decodeFromString(DriveFile.serializer(), text)
    }

    suspend fun downloadText(id: String): String =
        getString("download", url("/files/$id", "alt" to "media"))

    suspend fun updateText(id: String, content: String, mimeType: String) {
        val u = "$upload/files/$id".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "media")
            .addQueryParameter("supportsAllDrives", "true").build()
        send("update") { it.url(u).patch(content.toRequestBody(mimeType.toMediaType())) }.close()
    }

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private val JSON = "application/json; charset=UTF-8".toMediaType()
    }
}
