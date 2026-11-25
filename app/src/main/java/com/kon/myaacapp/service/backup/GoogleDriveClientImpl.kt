package com.kon.myaacapp.service.backup

import android.content.Context
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class GoogleDriveClientImpl(
    private val context: Context,
) : GoogleDriveClient {

    companion object {
        private const val TAG = "GoogleDriveClient"
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val DRIVE_API_BASE = "https://www.googleapis.com/drive/v3"
        private const val DRIVE_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"
        private const val BUFFER_SIZE = 32768
        private const val TIMEOUT_MS = 30000
    }

    private var lastToken: String? = null
    private var cachedEmail: String? = null

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun getAccountEmail(): String? = withContext(Dispatchers.IO) {
        val email = GoogleSignIn.getLastSignedInAccount(context)?.email ?: cachedEmail
        email
    }

    override suspend fun setAccountEmail(email: String?) {
        cachedEmail = email
    }

    override suspend fun listSnapshots(): Result<List<DriveSnapshotMetadata>> = withContext(Dispatchers.IO) {
        runCatching {
            val queryFields = URLEncoder.encode("files(id,name,size,createdTime,appProperties)", "UTF-8")
            val spaces = URLEncoder.encode("appDataFolder", "UTF-8")
            val urlString = "$DRIVE_API_BASE/files?spaces=$spaces&fields=$queryFields"

            val jsonText = executeWithAuth { token ->
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/json")
                }
                readResponse(connection)
            }

            parseSnapshotList(jsonText)
        }
    }

    override suspend fun uploadSnapshot(
        file: File,
        fileName: String,
        fingerprint: String,
        timestampEpochMs: Long,
    ): Result<DriveSnapshotMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.exists() || file.length() <= 0L) {
                throw IOException("Backup snapshot file to upload is missing or empty: ${file.name}")
            }

            val urlString = "$DRIVE_UPLOAD_BASE/files?uploadType=multipart"
            val boundary = "===Boundary_${System.currentTimeMillis()}==="

            val metadataJson = buildString {
                append("{\n")
                append("  \"name\": \"").append(escapeJson(fileName)).append("\",\n")
                append("  \"parents\": [\"appDataFolder\"],\n")
                append("  \"appProperties\": {\n")
                append("    \"fingerprint\": \"").append(escapeJson(fingerprint)).append("\",\n")
                append("    \"timestampEpochMs\": \"").append(timestampEpochMs).append("\"\n")
                append("  }\n")
                append("}")
            }

            val jsonText = executeWithAuth { token ->
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
                }

                BufferedOutputStream(connection.outputStream).use { out ->
                    val lineEnd = "\r\n"
                    val twoHyphens = "--"

                    // Part 1: Metadata JSON
                    out.write((twoHyphens + boundary + lineEnd).toByteArray(Charsets.UTF_8))
                    out.write(("Content-Type: application/json; charset=UTF-8" + lineEnd + lineEnd).toByteArray(Charsets.UTF_8))
                    out.write(metadataJson.toByteArray(Charsets.UTF_8))
                    out.write(lineEnd.toByteArray(Charsets.UTF_8))

                    // Part 2: Media ZIP binary
                    out.write((twoHyphens + boundary + lineEnd).toByteArray(Charsets.UTF_8))
                    out.write(("Content-Type: application/zip" + lineEnd + lineEnd).toByteArray(Charsets.UTF_8))
                    FileInputStream(file).use { fileIn ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var bytesRead: Int
                        while (fileIn.read(buffer).also { bytesRead = it } != -1) {
                            out.write(buffer, 0, bytesRead)
                        }
                    }
                    out.write(lineEnd.toByteArray(Charsets.UTF_8))

                    // Final boundary
                    out.write((twoHyphens + boundary + twoHyphens + lineEnd).toByteArray(Charsets.UTF_8))
                    out.flush()
                }

                readResponse(connection)
            }

            val parsedObj = json.parseToJsonElement(jsonText).jsonObject
            val id = parsedObj["id"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("Upload response missing file id")
            val name = parsedObj["name"]?.jsonPrimitive?.contentOrNull ?: fileName

            DriveSnapshotMetadata(
                fileId = id,
                fileName = name,
                fingerprint = fingerprint,
                timestampEpochMs = timestampEpochMs,
                sizeBytes = file.length(),
                createdTimeEpochMs = System.currentTimeMillis(),
            )
        }
    }

    override suspend fun downloadSnapshot(fileId: String, destinationFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val urlString = "$DRIVE_API_BASE/files/$fileId?alt=media"

            executeWithAuth { token ->
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("Authorization", "Bearer $token")
                }

                val responseCode = connection.responseCode
                if (responseCode == 401) {
                    return@executeWithAuth ResponseWrapper(statusCode = 401, body = "")
                }
                if (responseCode !in 200..299) {
                    val err = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    throw IOException("HTTP $responseCode downloading file $fileId: $err")
                }

                destinationFile.parentFile?.mkdirs()
                BufferedInputStream(connection.inputStream).use { input ->
                    BufferedOutputStream(FileOutputStream(destinationFile)).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var bytesRead: Int
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                        }
                        output.flush()
                    }
                }

                ResponseWrapper(statusCode = responseCode, body = "")
            }
            Unit
        }
    }

    override suspend fun deleteSnapshot(fileId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val urlString = "$DRIVE_API_BASE/files/$fileId"

            executeWithAuth { token ->
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "DELETE"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("Authorization", "Bearer $token")
                }
                val responseCode = connection.responseCode
                if (responseCode == 401) {
                    return@executeWithAuth ResponseWrapper(statusCode = 401, body = "")
                }
                if (responseCode !in 200..299 && responseCode != 404) {
                    val err = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    throw IOException("HTTP $responseCode deleting file $fileId: $err")
                }
                ResponseWrapper(statusCode = responseCode, body = "")
            }
            Unit
        }
    }

    override suspend fun signOut(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            lastToken?.let { token ->
                runCatching { GoogleAuthUtil.clearToken(context, token) }
            }
            lastToken = null
            cachedEmail = null
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).build()
            GoogleSignIn.getClient(context, gso).signOut()
            Unit
        }
    }

    private suspend fun getAccessToken(forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        val account = GoogleSignIn.getLastSignedInAccount(context)
            ?: throw IllegalStateException("No signed-in Google account")
        val androidAccount = account.account
            ?: throw IllegalStateException("Google account handle not found")

        val oauthScope = "oauth2:$DRIVE_APPDATA_SCOPE"
        if (forceRefresh && lastToken != null) {
            runCatching {
                GoogleAuthUtil.clearToken(context, lastToken!!)
            }
            lastToken = null
        }

        val token = GoogleAuthUtil.getToken(context, androidAccount, oauthScope)
        lastToken = token
        token
    }

    private suspend fun executeWithAuth(
        block: (token: String) -> ResponseWrapper,
    ): String {
        var token = getAccessToken(forceRefresh = false)
        var response = block(token)
        if (response.statusCode == 401) {
            Log.w(TAG, "Access token unauthorized (401). Refreshing token and retrying...")
            token = getAccessToken(forceRefresh = true)
            response = block(token)
        }
        if (response.statusCode !in 200..299) {
            throw IOException("Drive request failed with HTTP ${response.statusCode}: ${response.body}")
        }
        return response.body
    }

    private fun readResponse(connection: HttpURLConnection): ResponseWrapper {
        val statusCode = connection.responseCode
        val stream = if (statusCode in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        }
        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
        return ResponseWrapper(statusCode, body)
    }

    private fun parseSnapshotList(jsonText: String): List<DriveSnapshotMetadata> {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val filesArray = root["files"]?.jsonArray ?: return emptyList()

        return filesArray.mapNotNull { element ->
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
            val createdTimeStr = obj["createdTime"]?.jsonPrimitive?.contentOrNull
            val appProps = obj["appProperties"]?.jsonObject

            val fingerprint = appProps?.get("fingerprint")?.jsonPrimitive?.contentOrNull
            val propTimestamp = appProps?.get("timestampEpochMs")?.jsonPrimitive?.longOrNull
            val nameTimestamp = extractTimestampFromName(name)
            val createdTimeEpoch = createdTimeStr?.let(::parseIso8601) ?: 0L

            val resolvedTimestamp = propTimestamp ?: nameTimestamp ?: createdTimeEpoch

            DriveSnapshotMetadata(
                fileId = id,
                fileName = name,
                fingerprint = fingerprint,
                timestampEpochMs = resolvedTimestamp,
                sizeBytes = size,
                createdTimeEpochMs = createdTimeEpoch,
            )
        }.sortedByDescending { it.timestampEpochMs }
    }

    private fun extractTimestampFromName(fileName: String): Long? {
        val prefix = AutomaticBackupManager.SNAPSHOT_PREFIX
        val suffix = AutomaticBackupManager.SNAPSHOT_SUFFIX
        if (fileName.startsWith(prefix) && fileName.endsWith(suffix)) {
            val raw = fileName.removePrefix(prefix).removeSuffix(suffix)
            return raw.toLongOrNull()
        }
        return null
    }

    private fun parseIso8601(dateString: String): Long {
        return runCatching {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            format.parse(dateString)?.time ?: 0L
        }.recoverCatching {
            val fallback = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            fallback.parse(dateString)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")

    private data class ResponseWrapper(val statusCode: Int, val body: String)
}
