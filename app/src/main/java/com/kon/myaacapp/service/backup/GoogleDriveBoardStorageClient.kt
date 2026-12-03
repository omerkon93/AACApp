package com.kon.myaacapp.service.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest.ResourceParameter
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class GoogleDriveBoardAuthorizationRequired : IOException()
class GoogleDriveBoardFolderNotWritable : IOException()

/** Uses only the Drive files approved for this app through Google Picker. */
class GoogleDriveBoardStorageClient(context: Context) : SharedFolderStorageClient {
    private val authorization = Identity.getAuthorizationClient(context.applicationContext)
    @Volatile private var verifiedAccount: Pair<String, String>? = null

    suspend fun createFolderPicker() = withContext(Dispatchers.IO) {
        val request = requestBuilder()
            .setPrompt(AuthorizationRequest.Prompt.CONSENT or AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            .addResourceParameter(ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
            .addResourceParameter(ResourceParameter.PICKER_ALLOW_FOLDER_SELECTION, "true")
            .addResourceParameter(ResourceParameter.PICKER_MIMETYPES, FOLDER_MIME_TYPE)
            .build()
        Tasks.await(authorization.authorize(request), 30, TimeUnit.SECONDS).pendingIntent
            ?: throw GoogleDriveBoardAuthorizationRequired()
    }

    suspend fun selectedFolder(data: Intent): Uri = withContext(Dispatchers.IO) {
        val result = authorization.getAuthorizationResultFromIntent(data)
        val token = result.accessToken ?: throw GoogleDriveBoardAuthorizationRequired()
        val id = result.tokenResponseParams?.getString("picked_file_ids")?.trim()
            ?.takeIf { it.matches(DRIVE_ID) } ?: throw GoogleDriveBoardFolderNotWritable()
        val item = jsonRequest(token, "$API/files/$id?fields=id,name,mimeType,capabilities(canAddChildren)&supportsAllDrives=true")
        if (item.string("mimeType") != FOLDER_MIME_TYPE ||
            item["capabilities"]?.jsonObject?.get("canAddChildren")?.jsonPrimitive?.booleanOrNull != true
        ) throw GoogleDriveBoardFolderNotWritable()
        Uri.Builder().scheme(SCHEME).authority("folder").appendPath(id)
            .appendQueryParameter("name", item.string("name") ?: "Google Drive")
            .appendQueryParameter("account", accountId(token)).build()
    }

    override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
        getFolderDisplayName(treeUri)

    override suspend fun hasPersistedPermission(treeUri: Uri): Boolean =
        isDirectFolder(treeUri) && treeUri.getQueryParameter("account") != null

    override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> =
        Result.success(treeUri.getQueryParameter("name") ?: "Google Drive")

    override suspend fun refreshFolder(treeUri: Uri): Boolean = false

    override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> =
        withFolder(treeUri) { token, folderId -> list(token, folderId) }

    override suspend fun writeFileFromLocal(
        treeUri: Uri, fileName: String, mimeType: String, sourceFile: File,
    ): Result<SharedFolderEntry> = withFolder(treeUri) { token, folderId ->
        upload(token, folderId, fileName, mimeType, sourceFile.length()) { output ->
            sourceFile.inputStream().use { it.copyTo(output) }
        }
    }

    override suspend fun writeTextFile(
        treeUri: Uri, fileName: String, mimeType: String, content: String,
    ): Result<SharedFolderEntry> = withFolder(treeUri) { token, folderId ->
        val bytes = content.toByteArray()
        upload(token, folderId, fileName, mimeType, bytes.size.toLong()) { it.write(bytes) }
    }

    override suspend fun readFileToLocal(treeUri: Uri, fileName: String, destinationFile: File): Result<Unit> =
        withFolder(treeUri) { token, folderId ->
            read(token, folderId, fileName) { response ->
                destinationFile.outputStream().use { response.inputStream.use { input -> input.copyTo(it) } }
            }
            Unit
        }

    override suspend fun readTextFile(treeUri: Uri, fileName: String): Result<String> =
        withFolder(treeUri) { token, folderId ->
            read(token, folderId, fileName) { it.inputStream.bufferedReader().use { reader -> reader.readText() } }
        }

    override suspend fun deleteFile(treeUri: Uri, fileName: String): Result<Boolean> =
        withFolder(treeUri) { token, folderId ->
            val entry = list(token, folderId, fileName).singleOrNull() ?: return@withFolder false
            request(token, "$API/files/${entry.documentId}?supportsAllDrives=true", "DELETE") { }
            true
        }

    private suspend fun <T> withFolder(treeUri: Uri, block: (String, String) -> T): Result<T> =
        withContext(Dispatchers.IO) {
            try {
                val folder = treeUri.lastPathSegment?.takeIf { it.matches(DRIVE_ID) }
                    ?: throw GoogleDriveBoardAuthorizationRequired()
                val result = Tasks.await(authorization.authorize(requestBuilder().build()), 30, TimeUnit.SECONDS)
                val token = result.accessToken ?: throw GoogleDriveBoardAuthorizationRequired()
                if (accountId(token) != treeUri.getQueryParameter("account")) {
                    throw GoogleDriveBoardAuthorizationRequired()
                }
                Result.success(block(token, folder))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
        }

    private fun requestBuilder() = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
        .setOptOutIncludingGrantedScopes(true)

    private fun accountId(token: String): String {
        verifiedAccount?.let { (verifiedToken, id) ->
            if (token == verifiedToken) return id
        }
        val account = jsonRequest(token, "$API/about?fields=user(permissionId)")["user"]
            ?.jsonObject?.string("permissionId") ?: throw GoogleDriveBoardAuthorizationRequired()
        verifiedAccount = token to account
        return account
    }

    private fun list(token: String, folder: String, name: String? = null): List<SharedFolderEntry> {
        val query = buildString {
            append("'$folder' in parents and trashed = false")
            if (name != null) append(" and name = '${name.replace("\\", "\\\\").replace("'", "\\'")}'")
        }
        val base = "$API/files?q=${Uri.encode(query)}&fields=nextPageToken,files($FILE_FIELDS)" +
            "&pageSize=1000&supportsAllDrives=true&includeItemsFromAllDrives=true"
        return buildList {
            var page: String? = null
            do {
                val data = jsonRequest(token, base + (page?.let { "&pageToken=${Uri.encode(it)}" } ?: ""))
                data["files"]?.jsonArray?.forEach { add(entry(it.jsonObject)) }
                page = data.string("nextPageToken")
            } while (page != null)
        }
    }

    private fun <T> read(token: String, folder: String, name: String, block: (HttpURLConnection) -> T): T {
        val file = list(token, folder, name).singleOrNull() ?: throw IOException("Board file is unavailable")
        return request(token, "$API/files/${file.documentId}?alt=media&supportsAllDrives=true", "GET", block)
    }

    private fun upload(
        token: String, folder: String, name: String, type: String, length: Long, write: (OutputStream) -> Unit,
    ): SharedFolderEntry {
        val matches = list(token, folder, name)
        if (matches.size > 1) throw IOException("Google Drive contains multiple board files with that name")
        val existing = matches.singleOrNull()
        val path = existing?.let { "/${it.documentId}" } ?: ""
        val method = if (existing == null) "POST" else "PATCH"
        val metadata = buildJsonObject {
            put("name", name)
            if (existing == null) putJsonArray("parents") { add(JsonPrimitive(folder)) }
        }.toString().toByteArray()
        val startUrl = "$UPLOAD/files$path?uploadType=resumable&supportsAllDrives=true&fields=$FILE_FIELDS"
        val session = request(token, startUrl, method, setup = { connection ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.setRequestProperty("X-Upload-Content-Type", type)
            connection.setRequestProperty("X-Upload-Content-Length", length.toString())
            connection.outputStream.use { it.write(metadata) }
        }) { it.getHeaderField("Location") ?: throw IOException("Missing Google Drive upload session") }
        val uploadUrl = URL(session)
        if (uploadUrl.protocol != "https" || uploadUrl.host != "www.googleapis.com") {
            throw IOException("Invalid Google Drive upload session")
        }
        val result = request(token, session, "PUT", setup = { connection ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", type)
            connection.setFixedLengthStreamingMode(length)
            connection.outputStream.buffered().use(write)
        }) { parse(it) }
        return entry(result)
    }

    private fun entry(data: JsonObject): SharedFolderEntry {
        val id = data.string("id")?.takeIf { it.matches(DRIVE_ID) } ?: throw IOException("Missing Drive file ID")
        return SharedFolderEntry(
            documentId = id,
            documentUri = "$SCHEME://file/$id".toUri(),
            displayName = data.string("name").orEmpty(),
            mimeType = data.string("mimeType").orEmpty(),
            sizeBytes = data["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            lastModifiedEpochMs = 0L,
        )
    }

    private fun jsonRequest(token: String, url: String): JsonObject = request(token, url, "GET", ::parse)

    private fun parse(response: HttpURLConnection): JsonObject =
        response.inputStream.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }

    private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    private fun <T> request(token: String, url: String, method: String, read: (HttpURLConnection) -> T): T =
        request(token, url, method, {}, read)

    private fun <T> request(
        token: String, url: String, method: String, setup: (HttpURLConnection) -> Unit,
        read: (HttpURLConnection) -> T,
    ): T {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 30_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
        }
        return try {
            setup(connection)
            val status = connection.responseCode
            if (status == 401 || status == 403 || status == 404) throw GoogleDriveBoardAuthorizationRequired()
            if (status !in 200..299) throw IOException("Google Drive request failed ($status)")
            read(connection)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        private const val SCHEME = "myaac-googledrive"
        private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private const val FILE_FIELDS = "id,name,mimeType,size"
        private val DRIVE_ID = Regex("[A-Za-z0-9_-]+")

        fun isDirectFolder(uri: Uri): Boolean = uri.scheme == SCHEME && uri.authority == "folder"
    }
}
