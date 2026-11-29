package com.kon.myaacapp.service.backup.onedrive

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

class OneDriveGraphHttpException(
    val statusCode: Int,
    val graphErrorCode: String?,
    message: String,
) : IOException(message) {
    val isUnauthorized: Boolean
        get() = statusCode == 401 || graphErrorCode.equals("InvalidAuthenticationToken", ignoreCase = true)
    val isForbidden: Boolean
        get() = statusCode == 403 || graphErrorCode.equals("accessDenied", ignoreCase = true)
    val isNotFound: Boolean
        get() = statusCode == 404 || graphErrorCode.equals("itemNotFound", ignoreCase = true)
}

interface OneDriveGraphApi {
    suspend fun getMyDriveRoot(accessToken: String): OneDriveFolderItem
    suspend fun getFolderMetadata(accessToken: String, ref: OneDriveFolderRef): OneDriveFolderItem
    suspend fun resolveShareLink(accessToken: String, shareUrl: String): OneDriveFolderItem
    suspend fun listSubfolders(accessToken: String, folder: OneDriveFolderItem): List<OneDriveFolderItem>
    suspend fun listSharedWithMeFolders(accessToken: String): List<OneDriveFolderItem>
    suspend fun createSubfolder(
        accessToken: String,
        parent: OneDriveFolderItem,
        folderName: String,
    ): OneDriveFolderItem
    suspend fun listChildren(
        accessToken: String,
        ref: OneDriveFolderRef,
    ): List<OneDriveFileMetadata>
    suspend fun uploadBytes(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): OneDriveFileMetadata
    suspend fun uploadFile(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
        mimeType: String,
        sourceFile: File,
    ): OneDriveFileMetadata
    suspend fun downloadFileToLocal(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
        destinationFile: File,
    )
    suspend fun downloadTextFile(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
    ): String
    suspend fun deleteChildFile(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
    ): Boolean
}

class HttpOneDriveGraphApi(
    private val baseUrl: String = DEFAULT_GRAPH_BASE_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OneDriveGraphApi {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun getMyDriveRoot(accessToken: String): OneDriveFolderItem =
        withContext(ioDispatcher) {
            val rootObj = executeJsonRequest(
                method = "GET",
                url = "$baseUrl/me/drive/root",
                accessToken = accessToken,
            )
            val itemId = rootObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: throw IOException("OneDrive root response missing id")
            val driveId = rootObj["parentReference"]?.jsonObject
                ?.get("driveId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: run {
                    val driveObj = executeJsonRequest(
                        method = "GET",
                        url = "$baseUrl/me/drive?\$select=id",
                        accessToken = accessToken,
                    )
                    driveObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: throw IOException("OneDrive response missing driveId")
                }
            val name = rootObj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: "OneDrive"
            OneDriveFolderItem(
                driveId = driveId,
                itemId = itemId,
                name = name,
            )
        }

    override suspend fun getFolderMetadata(
        accessToken: String,
        ref: OneDriveFolderRef,
    ): OneDriveFolderItem = withContext(ioDispatcher) {
        val obj = try {
            executeJsonRequest(
                method = "GET",
                url = "$baseUrl/drives/${enc(ref.driveId)}/items/${enc(ref.itemId)}",
                accessToken = accessToken,
            )
        } catch (err: OneDriveGraphHttpException) {
            if (!ref.shareId.isNullOrBlank() && (err.isForbidden || err.isNotFound)) {
                executeJsonRequest(
                    method = "GET",
                    url = "$baseUrl/shares/${enc(ref.shareId)}/driveItem",
                    accessToken = accessToken,
                )
            } else {
                throw err
            }
        }
        parseFolderItem(obj, fallbackDriveId = ref.driveId, shareId = ref.shareId)
            ?: throw IOException("Selected OneDrive item is not a folder")
    }

    override suspend fun resolveShareLink(
        accessToken: String,
        shareUrl: String,
    ): OneDriveFolderItem = withContext(ioDispatcher) {
        val shareId = OneDriveFolderRef.encodeSharingUrlToShareId(shareUrl)
        val obj = executeJsonRequest(
            method = "GET",
            url = "$baseUrl/shares/${enc(shareId)}/driveItem",
            accessToken = accessToken,
        )
        parseFolderItem(obj, fallbackDriveId = null, shareId = shareId, forceShared = true)
            ?: throw IllegalArgumentException("The shared OneDrive link does not point to a folder.")
    }

    override suspend fun listSubfolders(
        accessToken: String,
        folder: OneDriveFolderItem,
    ): List<OneDriveFolderItem> = withContext(ioDispatcher) {
        val url = "$baseUrl/drives/${enc(folder.driveId)}/items/${enc(folder.itemId)}/children?\$top=200"
        val items = try {
            fetchPagedItems(url, accessToken)
        } catch (err: OneDriveGraphHttpException) {
            if (!folder.shareId.isNullOrBlank() && (err.isForbidden || err.isNotFound)) {
                fetchPagedItems("$baseUrl/shares/${enc(folder.shareId)}/driveItem/children?\$top=200", accessToken)
            } else {
                throw err
            }
        }
        items.mapNotNull { itemObj ->
            parseFolderItem(itemObj, fallbackDriveId = folder.driveId, shareId = null)
        }.sortedBy { it.name.lowercase() }
    }

    override suspend fun listSharedWithMeFolders(accessToken: String): List<OneDriveFolderItem> =
        withContext(ioDispatcher) {
            val url = "$baseUrl/me/drive/sharedWithMe?allowexternal=true"
            val items = fetchPagedItems(url, accessToken)
            items.mapNotNull { itemObj ->
                parseFolderItem(itemObj, fallbackDriveId = null, shareId = null, forceShared = true)
            }.sortedBy { it.name.lowercase() }
        }

    override suspend fun createSubfolder(
        accessToken: String,
        parent: OneDriveFolderItem,
        folderName: String,
    ): OneDriveFolderItem = withContext(ioDispatcher) {
        val trimmed = folderName.trim()
        require(trimmed.isNotEmpty()) { "Folder name must not be empty" }
        val payload = buildJsonObject {
            put("name", trimmed)
            put("folder", buildJsonObject {})
            put("@microsoft.graph.conflictBehavior", "fail")
        }.toString()

        try {
            val created = executeJsonRequest(
                method = "POST",
                url = "$baseUrl/drives/${enc(parent.driveId)}/items/${enc(parent.itemId)}/children",
                accessToken = accessToken,
                jsonBody = payload,
            )
            parseFolderItem(created, fallbackDriveId = parent.driveId, shareId = null)
                ?: throw IOException("Created OneDrive item was not a folder")
        } catch (err: OneDriveGraphHttpException) {
            if (err.statusCode == 409) {
                val existing = executeJsonRequest(
                    method = "GET",
                    url = "$baseUrl/drives/${enc(parent.driveId)}/items/${enc(parent.itemId)}:/${enc(trimmed)}:",
                    accessToken = accessToken,
                )
                parseFolderItem(existing, fallbackDriveId = parent.driveId, shareId = null)
                    ?: throw err
            } else {
                throw err
            }
        }
    }

    override suspend fun listChildren(
        accessToken: String,
        ref: OneDriveFolderRef,
    ): List<OneDriveFileMetadata> = withContext(ioDispatcher) {
        val primaryUrl = "$baseUrl/drives/${enc(ref.driveId)}/items/${enc(ref.itemId)}/children?\$top=200"
        val items = try {
            fetchPagedItems(primaryUrl, accessToken)
        } catch (err: OneDriveGraphHttpException) {
            if (!ref.shareId.isNullOrBlank() && (err.isForbidden || err.isNotFound)) {
                fetchPagedItems(
                    "$baseUrl/shares/${enc(ref.shareId)}/driveItem/children?\$top=200",
                    accessToken,
                )
            } else {
                throw err
            }
        }
        items.mapNotNull { itemObj ->
            parseFileMetadata(itemObj, fallbackDriveId = ref.driveId, shareId = ref.shareId)
        }
    }

    override suspend fun uploadBytes(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): OneDriveFileMetadata = withContext(ioDispatcher) {
        val url = "$baseUrl/drives/${enc(ref.driveId)}/items/${enc(ref.itemId)}:/${enc(fileName)}:/content"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", mimeType)
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            conn.outputStream.use { out ->
                out.write(bytes)
                out.flush()
            }
            val obj = readJsonResponseOrThrow(conn)
            parseFileMetadata(obj, fallbackDriveId = ref.driveId, shareId = ref.shareId)
                ?: throw IOException("Invalid upload response for $fileName")
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun uploadFile(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
        mimeType: String,
        sourceFile: File,
    ): OneDriveFileMetadata = withContext(ioDispatcher) {
        if (!sourceFile.isFile) {
            throw FileNotFoundException("Source file does not exist: ${sourceFile.absolutePath}")
        }
        val totalSize = sourceFile.length()
        if (totalSize <= SIMPLE_UPLOAD_MAX_BYTES) {
            val url = "$baseUrl/drives/${enc(ref.driveId)}/items/${enc(ref.itemId)}:/${enc(fileName)}:/content"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = 120_000
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", mimeType)
                setRequestProperty("Accept", "application/json")
                setFixedLengthStreamingMode(totalSize)
            }
            try {
                conn.outputStream.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, bufferSize = 65_536)
                    }
                    out.flush()
                }
                val obj = readJsonResponseOrThrow(conn)
                return@withContext parseFileMetadata(obj, fallbackDriveId = ref.driveId, shareId = ref.shareId)
                    ?: throw IOException("Invalid upload response for $fileName")
            } finally {
                conn.disconnect()
            }
        }

        // Resumable upload session for archives larger than 4 MiB
        val sessionBody = buildJsonObject {
            put(
                "item",
                buildJsonObject {
                    put("@microsoft.graph.conflictBehavior", "replace")
                    put("name", fileName)
                },
            )
        }.toString()

        val sessionObj = executeJsonRequest(
            method = "POST",
            url = "$baseUrl/drives/${enc(ref.driveId)}/items/${enc(ref.itemId)}:/${enc(fileName)}:/createUploadSession",
            accessToken = accessToken,
            jsonBody = sessionBody,
        )
        val uploadUrl = sessionObj["uploadUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("OneDrive createUploadSession missing uploadUrl")

        var completedItem: JsonObject? = null
        RandomAccessFile(sourceFile, "r").use { raf ->
            var offset = 0L
            val chunkBuf = ByteArray(RESUMABLE_CHUNK_SIZE_BYTES)
            while (offset < totalSize) {
                val remaining = totalSize - offset
                val chunkLen = minOf(RESUMABLE_CHUNK_SIZE_BYTES.toLong(), remaining).toInt()
                raf.seek(offset)
                var readTotal = 0
                while (readTotal < chunkLen) {
                    val r = raf.read(chunkBuf, readTotal, chunkLen - readTotal)
                    if (r < 0) break
                    readTotal += r
                }
                if (readTotal <= 0) {
                    throw IOException("Unexpected EOF reading $fileName at $offset")
                }
                val rangeEnd = offset + readTotal - 1
                // Do NOT attach Graph Authorization header to pre-authenticated uploadUrl
                val chunkConn = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    doOutput = true
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    setRequestProperty("Content-Length", readTotal.toString())
                    setRequestProperty("Content-Range", "bytes $offset-$rangeEnd/$totalSize")
                    setFixedLengthStreamingMode(readTotal)
                }
                try {
                    chunkConn.outputStream.use { out ->
                        out.write(chunkBuf, 0, readTotal)
                        out.flush()
                    }
                    val status = chunkConn.responseCode
                    val respText = (if (status in 200..299) chunkConn.inputStream else chunkConn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (status == 200 || status == 201) {
                        completedItem = json.parseToJsonElement(respText).jsonObject
                    } else if (status != 202) {
                        throw parseGraphError(status, respText)
                    }
                } finally {
                    chunkConn.disconnect()
                }
                offset += readTotal
            }
        }

        val finalObj = completedItem ?: throw IOException("Upload session completed without returning DriveItem")
        parseFileMetadata(finalObj, fallbackDriveId = ref.driveId, shareId = ref.shareId)
            ?: throw IOException("Invalid final DriveItem metadata for $fileName")
    }

    override suspend fun downloadFileToLocal(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
        destinationFile: File,
    ) = withContext(ioDispatcher) {
        destinationFile.parentFile?.mkdirs()
        streamChildContent(accessToken, ref, fileName) { inputStream ->
            FileOutputStream(destinationFile).use { out ->
                inputStream.copyTo(out, bufferSize = 65_536)
                out.flush()
            }
        }
    }

    override suspend fun downloadTextFile(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
    ): String = withContext(ioDispatcher) {
        var text = ""
        streamChildContent(accessToken, ref, fileName) { inputStream ->
            text = inputStream.readBytes().toString(Charsets.UTF_8)
        }
        text
    }

    override suspend fun deleteChildFile(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
    ): Boolean = withContext(ioDispatcher) {
        val url = "$baseUrl/drives/${enc(ref.driveId)}/items/${enc(ref.itemId)}:/${enc(fileName)}:"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        try {
            val code = conn.responseCode
            when {
                code in 200..299 -> true
                code == 404 -> false
                else -> {
                    val errBody = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw parseGraphError(code, errBody)
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun streamChildContent(
        accessToken: String,
        ref: OneDriveFolderRef,
        fileName: String,
        consumer: (java.io.InputStream) -> Unit,
    ) {
        val primaryUrl = "$baseUrl/drives/${enc(ref.driveId)}/items/${enc(ref.itemId)}:/${enc(fileName)}:/content"
        try {
            downloadFromGraphContentEndpoint(primaryUrl, accessToken, fileName, consumer)
        } catch (err: OneDriveGraphHttpException) {
            if (!ref.shareId.isNullOrBlank() && (err.isForbidden || err.isNotFound)) {
                val shareContentUrl =
                    "$baseUrl/shares/${enc(ref.shareId)}/driveItem:/${enc(fileName)}:/content"
                downloadFromGraphContentEndpoint(shareContentUrl, accessToken, fileName, consumer)
            } else {
                throw err
            }
        }
    }

    private fun downloadFromGraphContentEndpoint(
        contentUrl: String,
        accessToken: String,
        fileName: String,
        consumer: (java.io.InputStream) -> Unit,
    ) {
        // Disable automatic redirect following so the Graph Bearer token is NOT forwarded
        // to pre-authenticated OneDrive/Azure Storage download hosts on 302 Found.
        val conn = (URL(contentUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }

        val redirectLocation: String?
        try {
            val code = conn.responseCode
            when {
                code in 200..299 -> {
                    conn.inputStream.use(consumer)
                    return
                }
                code in setOf(301, 302, 303, 307, 308) -> {
                    redirectLocation = conn.getHeaderField("Location")
                        ?.takeIf { it.isNotBlank() }
                        ?: throw IOException("OneDrive content redirect missing Location header for $fileName")
                }
                code == 404 -> {
                    throw FileNotFoundException("File not found in OneDrive folder: $fileName")
                }
                else -> {
                    val errBody = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw parseGraphError(code, errBody)
                }
            }
        } finally {
            conn.disconnect()
        }

        val downloadConn = (URL(redirectLocation).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 120_000
        }
        try {
            val dlCode = downloadConn.responseCode
            if (dlCode in 200..299) {
                downloadConn.inputStream.use(consumer)
            } else {
                val errBody = downloadConn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IOException("OneDrive file download failed (HTTP $dlCode) for $fileName: $errBody")
            }
        } finally {
            downloadConn.disconnect()
        }
    }

    private fun fetchPagedItems(initialUrl: String, accessToken: String): List<JsonObject> {
        val results = mutableListOf<JsonObject>()
        var nextUrl: String? = initialUrl
        var pageSafety = 0
        while (!nextUrl.isNullOrBlank() && pageSafety < 25) {
            pageSafety++
            val pageObj = executeJsonRequest(
                method = "GET",
                url = nextUrl,
                accessToken = accessToken,
            )
            val arr = pageObj["value"]?.jsonArray
            if (arr != null) {
                for (elem in arr) {
                    results.add(elem.jsonObject)
                }
            }
            nextUrl = pageObj["@odata.nextLink"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }
        return results
    }

    private fun executeJsonRequest(
        method: String,
        url: String,
        accessToken: String,
        jsonBody: String? = null,
    ): JsonObject {
        val bodyBytes = jsonBody?.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
            if (bodyBytes != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(bodyBytes.size)
            }
        }
        try {
            if (bodyBytes != null) {
                conn.outputStream.use { out ->
                    out.write(bodyBytes)
                    out.flush()
                }
            }
            return readJsonResponseOrThrow(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun readJsonResponseOrThrow(conn: HttpURLConnection): JsonObject {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code in 200..299) {
            if (body.isBlank()) return buildJsonObject {}
            return json.parseToJsonElement(body).jsonObject
        }
        throw parseGraphError(code, body)
    }

    private fun parseGraphError(statusCode: Int, body: String): OneDriveGraphHttpException {
        val errObj = runCatching {
            json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
        }.getOrNull()
        val graphCode = errObj?.get("code")?.jsonPrimitive?.contentOrNull
        val graphMsg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
        val summary = buildString {
            append("Microsoft Graph HTTP ")
            append(statusCode)
            if (!graphCode.isNullOrBlank()) append(" (").append(graphCode).append(")")
            if (!graphMsg.isNullOrBlank()) append(": ").append(graphMsg)
        }
        return OneDriveGraphHttpException(
            statusCode = statusCode,
            graphErrorCode = graphCode,
            message = summary,
        )
    }

    private fun parseFolderItem(
        itemObj: JsonObject,
        fallbackDriveId: String?,
        shareId: String?,
        forceShared: Boolean = false,
    ): OneDriveFolderItem? {
        val remoteObj = itemObj["remoteItem"]?.jsonObject
        val hasFolderFacet = itemObj.containsKey("folder") || remoteObj?.containsKey("folder") == true
        if (!hasFolderFacet) return null

        val effectiveItemId = remoteObj?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: itemObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null

        val effectiveDriveId = remoteObj?.get("parentReference")?.jsonObject
            ?.get("driveId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: itemObj["parentReference"]?.jsonObject
                ?.get("driveId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: fallbackDriveId?.takeIf { it.isNotBlank() }
            ?: return null

        val name = itemObj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: remoteObj?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: effectiveItemId

        return OneDriveFolderItem(
            driveId = effectiveDriveId,
            itemId = effectiveItemId,
            name = name,
            shareId = shareId,
            isShared = forceShared || remoteObj != null || itemObj.containsKey("shared"),
        )
    }

    private fun parseFileMetadata(
        itemObj: JsonObject,
        fallbackDriveId: String?,
        shareId: String?,
    ): OneDriveFileMetadata? {
        val remoteObj = itemObj["remoteItem"]?.jsonObject
        val isFolder = itemObj.containsKey("folder") || remoteObj?.containsKey("folder") == true
        val effectiveItemId = remoteObj?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: itemObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null
        val effectiveDriveId = remoteObj?.get("parentReference")?.jsonObject
            ?.get("driveId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: itemObj["parentReference"]?.jsonObject
                ?.get("driveId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: fallbackDriveId?.takeIf { it.isNotBlank() }
            ?: return null
        val name = itemObj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: remoteObj?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: effectiveItemId
        val size = itemObj["size"]?.jsonPrimitive?.longOrNull
            ?: remoteObj?.get("size")?.jsonPrimitive?.longOrNull
            ?: 0L
        val mime = itemObj["file"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.contentOrNull
            ?: remoteObj?.get("file")?.jsonObject?.get("mimeType")?.jsonPrimitive?.contentOrNull
            ?: if (isFolder) "inode/directory" else "application/octet-stream"
        val lastModRaw = itemObj["lastModifiedDateTime"]?.jsonPrimitive?.contentOrNull
            ?: remoteObj?.get("lastModifiedDateTime")?.jsonPrimitive?.contentOrNull
        val lastModMs = lastModRaw?.let { raw ->
            runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
        } ?: 0L

        return OneDriveFileMetadata(
            driveId = effectiveDriveId,
            itemId = effectiveItemId,
            name = name,
            mimeType = mime,
            sizeBytes = size,
            lastModifiedEpochMs = lastModMs,
            isFolder = isFolder,
            shareId = shareId,
        )
    }

    private fun enc(segment: String): String = OneDriveFolderRef.encodePathSegment(segment)

    companion object {
        const val DEFAULT_GRAPH_BASE_URL = "https://graph.microsoft.com/v1.0"
        private const val SIMPLE_UPLOAD_MAX_BYTES = 4L * 1024L * 1024L
        // 10 * 320 KiB = 3,276,800 bytes (exact multiple of 320 KiB required by Microsoft Graph)
        private const val RESUMABLE_CHUNK_SIZE_BYTES = 10 * 320 * 1024
    }
}
