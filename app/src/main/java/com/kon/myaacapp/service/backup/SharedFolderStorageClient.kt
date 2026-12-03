package com.kon.myaacapp.service.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

data class SharedFolderEntry(
    val documentId: String,
    val documentUri: Uri,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

open class SharedFolderAccessRevokedException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

interface SharedFolderStorageClient {
    suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String>
    suspend fun takePersistableFolderPermission(treeUri: Uri, writeRequired: Boolean): Result<String> =
        takePersistableFolderPermission(treeUri)
    suspend fun hasPersistedPermission(treeUri: Uri): Boolean
    suspend fun hasPersistedPermission(treeUri: Uri, writeRequired: Boolean): Boolean =
        hasPersistedPermission(treeUri)
    suspend fun isSignInRequired(treeUri: Uri, writeRequired: Boolean = true): Boolean = false
    suspend fun getFolderDisplayName(treeUri: Uri): Result<String>
    suspend fun refreshFolder(treeUri: Uri): Boolean
    suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>>
    suspend fun writeFileFromLocal(
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        sourceFile: File,
    ): Result<SharedFolderEntry>
    suspend fun writeTextFile(
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        content: String,
    ): Result<SharedFolderEntry>
    suspend fun readFileToLocal(
        treeUri: Uri,
        fileName: String,
        destinationFile: File,
    ): Result<Unit>
    suspend fun readTextFile(
        treeUri: Uri,
        fileName: String,
    ): Result<String>
    suspend fun deleteFile(
        treeUri: Uri,
        fileName: String,
    ): Result<Boolean>
}

class SafSharedFolderStorageClient(
    private val context: Context,
) : SharedFolderStorageClient {

    private val resolver get() = context.contentResolver

    override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
        takePersistableFolderPermission(treeUri, writeRequired = true)

    override suspend fun takePersistableFolderPermission(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Result<String> = runCatching {
        val hadPriorWrite = resolver.persistedUriPermissions.any { perm ->
            perm.uri == treeUri && perm.isWritePermission
        }
        val takeFlags = if (writeRequired) {
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        } else {
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        try {
            resolver.takePersistableUriPermission(treeUri, takeFlags)
            if (!writeRequired && !hadPriorWrite) {
                runCatching {
                    resolver.releasePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
            }
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Failed to persist folder permission for $treeUri", se)
        }
        getFolderDisplayName(treeUri).getOrElse { treeUri.lastPathSegment ?: treeUri.toString() }
    }

    override suspend fun hasPersistedPermission(treeUri: Uri): Boolean =
        hasPersistedPermission(treeUri, writeRequired = true)

    override suspend fun hasPersistedPermission(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Boolean {
        val persisted = resolver.persistedUriPermissions
        return persisted.any { perm ->
            perm.uri == treeUri &&
                perm.isReadPermission &&
                (!writeRequired || perm.isWritePermission)
        }
    }

    override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> = runCatching {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        try {
            resolver.query(docUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        return@runCatching cursor.getString(idx)
                    }
                }
            }
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Folder permission revoked for $treeUri", se)
        }
        docId.substringAfterLast(':').ifBlank { treeUri.toString() }
    }

    override suspend fun refreshFolder(treeUri: Uri): Boolean {
        val folderUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        return resolver.refresh(folderUri, null, null)
    }

    override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
        val treeDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: IllegalArgumentException) {
            throw SharedFolderAccessRevokedException("Invalid folder tree URI: $treeUri", e)
        }

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        val entries = mutableListOf<SharedFolderEntry>()
        try {
            val cursor = resolver.query(childrenUri, projection, null, null, null)
                ?: throw IOException("Provider did not return a listing for $treeUri")
            cursor.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (c.moveToNext()) {
                    val docId = if (idIdx >= 0 && !c.isNull(idIdx)) c.getString(idIdx) else continue
                    val name = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else docId
                    val mime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else "application/octet-stream"
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                    val lastMod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    entries.add(
                        SharedFolderEntry(
                            documentId = docId,
                            documentUri = docUri,
                            displayName = name,
                            mimeType = mime,
                            sizeBytes = size,
                            lastModifiedEpochMs = lastMod,
                        )
                    )
                }
            }
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Access revoked when listing shared folder $treeUri", se)
        }
        entries
    }

    override suspend fun writeFileFromLocal(
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        sourceFile: File,
    ): Result<SharedFolderEntry> = runCatching {
        if (!sourceFile.exists()) {
            throw IOException("Source file does not exist: ${sourceFile.absolutePath}")
        }
        // Delete existing file with the same name if present to avoid provider auto-renaming (e.g. "file (1).zip")
        deleteFile(treeUri, fileName)

        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        val targetUri = try {
            DocumentsContract.createDocument(resolver, parentDocUri, mimeType, fileName)
                ?: throw IOException("DocumentsContract.createDocument returned null for $fileName")
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Access revoked when creating $fileName", se)
        }

        try {
            resolver.openOutputStream(targetUri, "wt")?.use { outStream ->
                FileInputStream(sourceFile).use { inStream ->
                    inStream.copyTo(outStream, bufferSize = 65536)
                }
                outStream.flush()
            } ?: resolver.openOutputStream(targetUri)?.use { outStream ->
                FileInputStream(sourceFile).use { inStream ->
                    inStream.copyTo(outStream, bufferSize = 65536)
                }
                outStream.flush()
            } ?: throw IOException("Failed to open output stream for $targetUri")
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Access revoked when writing $fileName", se)
        }

        val createdDocId = DocumentsContract.getDocumentId(targetUri)
        SharedFolderEntry(
            documentId = createdDocId,
            documentUri = targetUri,
            displayName = fileName,
            mimeType = mimeType,
            sizeBytes = sourceFile.length(),
            lastModifiedEpochMs = System.currentTimeMillis(),
        )
    }

    override suspend fun writeTextFile(
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        content: String,
    ): Result<SharedFolderEntry> = runCatching {
        deleteFile(treeUri, fileName)

        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        val targetUri = try {
            DocumentsContract.createDocument(resolver, parentDocUri, mimeType, fileName)
                ?: throw IOException("DocumentsContract.createDocument returned null for $fileName")
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Access revoked when creating $fileName", se)
        }

        val bytes = content.toByteArray(Charsets.UTF_8)
        try {
            resolver.openOutputStream(targetUri, "wt")?.use { outStream ->
                outStream.write(bytes)
                outStream.flush()
            } ?: resolver.openOutputStream(targetUri)?.use { outStream ->
                outStream.write(bytes)
                outStream.flush()
            } ?: throw IOException("Failed to open output stream for $targetUri")
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Access revoked when writing $fileName", se)
        }

        val createdDocId = DocumentsContract.getDocumentId(targetUri)
        SharedFolderEntry(
            documentId = createdDocId,
            documentUri = targetUri,
            displayName = fileName,
            mimeType = mimeType,
            sizeBytes = bytes.size.toLong(),
            lastModifiedEpochMs = System.currentTimeMillis(),
        )
    }

    override suspend fun readFileToLocal(
        treeUri: Uri,
        fileName: String,
        destinationFile: File,
    ): Result<Unit> = runCatching {
        val entries = listFiles(treeUri).getOrThrow()
        val entry = entries.firstOrNull { it.displayName == fileName }
            ?: throw IOException("File not found in shared folder: $fileName")

        destinationFile.parentFile?.mkdirs()
        try {
            resolver.openInputStream(entry.documentUri)?.use { inStream ->
                FileOutputStream(destinationFile).use { outStream ->
                    inStream.copyTo(outStream, bufferSize = 65536)
                    outStream.flush()
                }
            } ?: throw IOException("Failed to open input stream for ${entry.documentUri}")
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Access revoked when reading $fileName", se)
        }
    }

    override suspend fun readTextFile(
        treeUri: Uri,
        fileName: String,
    ): Result<String> = runCatching {
        val entries = listFiles(treeUri).getOrThrow()
        val entry = entries.firstOrNull { it.displayName == fileName }
            ?: throw IOException("File not found in shared folder: $fileName")

        try {
            resolver.openInputStream(entry.documentUri)?.use { inStream ->
                inStream.readBytes().toString(Charsets.UTF_8)
            } ?: throw IOException("Failed to open input stream for ${entry.documentUri}")
        } catch (se: SecurityException) {
            throw SharedFolderAccessRevokedException("Access revoked when reading $fileName", se)
        }
    }

    override suspend fun deleteFile(
        treeUri: Uri,
        fileName: String,
    ): Result<Boolean> = runCatching {
        val entries = listFiles(treeUri).getOrThrow()
        val matching = entries.filter { it.displayName == fileName }
        if (matching.isEmpty()) return@runCatching false

        var allDeleted = true
        for (entry in matching) {
            try {
                val deleted = DocumentsContract.deleteDocument(resolver, entry.documentUri)
                if (!deleted) allDeleted = false
            } catch (se: SecurityException) {
                throw SharedFolderAccessRevokedException("Access revoked when deleting $fileName", se)
            } catch (_: Exception) {
                allDeleted = false
            }
        }
        allDeleted
    }
}

/**
 * Routes `onedrive://` URIs to [oneDriveClient] (Microsoft Graph) while keeping Android SAF
 * (`content://`) folder operations backed by [safClient].
 */
class CompositeSharedFolderStorageClient(
    private val safClient: SharedFolderStorageClient,
    private val oneDriveClient: SharedFolderStorageClient,
    private val googleDriveBoardClient: GoogleDriveBoardStorageClient? = null,
) : SharedFolderStorageClient {

    private fun delegateFor(treeUri: Uri): SharedFolderStorageClient = when {
        googleDriveBoardClient != null && GoogleDriveBoardStorageClient.isDirectFolder(treeUri) -> googleDriveBoardClient
        com.kon.myaacapp.service.backup.onedrive.OneDriveFolderRef.isOneDriveUri(treeUri) -> oneDriveClient
        else -> safClient
    }

    override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
        delegateFor(treeUri).takePersistableFolderPermission(treeUri)

    override suspend fun takePersistableFolderPermission(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Result<String> = delegateFor(treeUri).takePersistableFolderPermission(treeUri, writeRequired)

    override suspend fun hasPersistedPermission(treeUri: Uri): Boolean =
        delegateFor(treeUri).hasPersistedPermission(treeUri)

    override suspend fun hasPersistedPermission(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Boolean = delegateFor(treeUri).hasPersistedPermission(treeUri, writeRequired)

    override suspend fun isSignInRequired(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Boolean = delegateFor(treeUri).isSignInRequired(treeUri, writeRequired)

    override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> =
        delegateFor(treeUri).getFolderDisplayName(treeUri)

    override suspend fun refreshFolder(treeUri: Uri): Boolean =
        delegateFor(treeUri).refreshFolder(treeUri)

    override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> =
        delegateFor(treeUri).listFiles(treeUri)

    override suspend fun writeFileFromLocal(
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        sourceFile: File,
    ): Result<SharedFolderEntry> =
        delegateFor(treeUri).writeFileFromLocal(treeUri, fileName, mimeType, sourceFile)

    override suspend fun writeTextFile(
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        content: String,
    ): Result<SharedFolderEntry> =
        delegateFor(treeUri).writeTextFile(treeUri, fileName, mimeType, content)

    override suspend fun readFileToLocal(
        treeUri: Uri,
        fileName: String,
        destinationFile: File,
    ): Result<Unit> =
        delegateFor(treeUri).readFileToLocal(treeUri, fileName, destinationFile)

    override suspend fun readTextFile(
        treeUri: Uri,
        fileName: String,
    ): Result<String> =
        delegateFor(treeUri).readTextFile(treeUri, fileName)

    override suspend fun deleteFile(
        treeUri: Uri,
        fileName: String,
    ): Result<Boolean> =
        delegateFor(treeUri).deleteFile(treeUri, fileName)
}
