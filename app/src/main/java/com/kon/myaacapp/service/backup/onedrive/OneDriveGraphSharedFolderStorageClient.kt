package com.kon.myaacapp.service.backup.onedrive

import android.net.Uri
import androidx.core.net.toUri
import com.kon.myaacapp.service.backup.SharedFolderAccessRevokedException
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * [SharedFolderStorageClient] implementation backed by Microsoft Graph v1.0 for `onedrive://` URIs.
 *
 * - Supports writable caregiver folders (`writeRequired = true`) and read-only shared folders
 *   on child devices (`writeRequired = false`).
 * - Persists selected folder metadata across app restarts in [OneDriveSessionStore].
 * - Automatically refreshes OAuth access tokens and surfaces [OneDriveSignInRequiredException]
 *   when sign-in is missing/expired or [SharedFolderAccessRevokedException] when folder access is revoked.
 */
class OneDriveGraphSharedFolderStorageClient(
    private val authManager: OneDriveAuthManager,
    private val sessionStore: OneDriveSessionStore,
    private val graphApi: OneDriveGraphApi = HttpOneDriveGraphApi(),
    private val uriParser: (String) -> Uri = { it.toUri() },
) : SharedFolderStorageClient {

    override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
        takePersistableFolderPermission(treeUri, writeRequired = true)

    override suspend fun takePersistableFolderPermission(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Result<String> = runCatching {
        val rawRef = resolveFolderRefOrThrow(treeUri)
        val folderMeta = withAuthorizedGraphCall(writeRequired = writeRequired) { token ->
            val meta = graphApi.getFolderMetadata(token, rawRef)
            val resolvedRef = OneDriveFolderRef(
                driveId = meta.driveId,
                itemId = meta.itemId,
                displayName = meta.name,
                shareId = rawRef.shareId ?: meta.shareId,
            )
            // Verify listing works (confirms read access for both caregiver and child read-only folders)
            graphApi.listChildren(token, resolvedRef)

            if (writeRequired) {
                // Verify write permission on the folder immediately so read-only shared folders
                // are rejected when configuring caregiver board publishing.
                val probePayload = "MYAAC_SAF_PROBE_${System.currentTimeMillis()}"
                try {
                    graphApi.uploadBytes(
                        accessToken = token,
                        ref = resolvedRef,
                        fileName = SharedFolderBackupManager.CAPABILITY_PROBE_FILE_NAME,
                        mimeType = "text/plain",
                        bytes = probePayload.toByteArray(Charsets.UTF_8),
                    )
                } catch (httpErr: OneDriveGraphHttpException) {
                    if (httpErr.isForbidden) {
                        throw OneDriveWritePermissionDeniedException(
                            "Write permission is required for this OneDrive folder.",
                            httpErr,
                        )
                    }
                    throw httpErr
                }
            }
            meta
        }

        val existing = sessionStore.getPersistedFolder(treeUri.toString())
        sessionStore.savePersistedFolder(
            OneDrivePersistedFolder(
                uri = treeUri.toString(),
                driveId = folderMeta.driveId,
                itemId = folderMeta.itemId,
                displayName = folderMeta.name,
                shareId = rawRef.shareId ?: folderMeta.shareId,
                canWrite = writeRequired || (existing?.canWrite == true),
            ),
        )
        folderMeta.name
    }

    override suspend fun hasPersistedPermission(treeUri: Uri): Boolean =
        hasPersistedPermission(treeUri, writeRequired = true)

    override suspend fun hasPersistedPermission(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Boolean {
        if (OneDriveFolderRef.fromUri(treeUri) == null) return false
        if (!authManager.hasStoredSession(writeRequired = writeRequired)) return false
        val persisted = sessionStore.getPersistedFolder(treeUri.toString()) ?: return false
        return !writeRequired || persisted.canWrite
    }

    override suspend fun isSignInRequired(
        treeUri: Uri,
        writeRequired: Boolean,
    ): Boolean {
        if (OneDriveFolderRef.fromUri(treeUri) == null) return false
        return !authManager.hasStoredSession(writeRequired = writeRequired)
    }

    override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> = runCatching {
        val ref = resolveEffectiveRef(treeUri)
        withAuthorizedGraphCall(writeRequired = false) { token ->
            graphApi.getFolderMetadata(token, ref).name
        }
    }

    override suspend fun refreshFolder(treeUri: Uri): Boolean {
        return OneDriveFolderRef.isOneDriveUri(treeUri)
    }

    override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
        val ref = resolveEffectiveRef(treeUri)
        val children = withAuthorizedGraphCall(writeRequired = false) { token ->
            graphApi.listChildren(token, ref)
        }
        children
            .filter { !it.isFolder }
            .map { file ->
                val itemUriStr = OneDriveFolderRef(
                    driveId = file.driveId,
                    itemId = file.itemId,
                    displayName = file.name,
                    shareId = file.shareId,
                ).toUriString()
                SharedFolderEntry(
                    documentId = file.itemId,
                    documentUri = uriParser(itemUriStr),
                    displayName = file.name,
                    mimeType = file.mimeType,
                    sizeBytes = file.sizeBytes,
                    lastModifiedEpochMs = file.lastModifiedEpochMs,
                )
            }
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
        val ref = resolveEffectiveRef(treeUri)
        val uploaded = withAuthorizedGraphCall(writeRequired = true) { token ->
            graphApi.uploadFile(
                accessToken = token,
                ref = ref,
                fileName = fileName,
                mimeType = mimeType,
                sourceFile = sourceFile,
            )
        }
        val itemUriStr = OneDriveFolderRef(
            driveId = uploaded.driveId,
            itemId = uploaded.itemId,
            displayName = uploaded.name,
            shareId = uploaded.shareId,
        ).toUriString()
        SharedFolderEntry(
            documentId = uploaded.itemId,
            documentUri = uriParser(itemUriStr),
            displayName = uploaded.name,
            mimeType = uploaded.mimeType,
            sizeBytes = uploaded.sizeBytes,
            lastModifiedEpochMs = uploaded.lastModifiedEpochMs,
        )
    }

    override suspend fun writeTextFile(
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        content: String,
    ): Result<SharedFolderEntry> = runCatching {
        val ref = resolveEffectiveRef(treeUri)
        val bytes = content.toByteArray(Charsets.UTF_8)
        val uploaded = withAuthorizedGraphCall(writeRequired = true) { token ->
            graphApi.uploadBytes(
                accessToken = token,
                ref = ref,
                fileName = fileName,
                mimeType = mimeType,
                bytes = bytes,
            )
        }
        val itemUriStr = OneDriveFolderRef(
            driveId = uploaded.driveId,
            itemId = uploaded.itemId,
            displayName = uploaded.name,
            shareId = uploaded.shareId,
        ).toUriString()
        SharedFolderEntry(
            documentId = uploaded.itemId,
            documentUri = uriParser(itemUriStr),
            displayName = uploaded.name,
            mimeType = uploaded.mimeType,
            sizeBytes = uploaded.sizeBytes,
            lastModifiedEpochMs = uploaded.lastModifiedEpochMs,
        )
    }

    override suspend fun readFileToLocal(
        treeUri: Uri,
        fileName: String,
        destinationFile: File,
    ): Result<Unit> = runCatching {
        val ref = resolveEffectiveRef(treeUri)
        withAuthorizedGraphCall(writeRequired = false, treatNotFoundAsRevoked = false) { token ->
            graphApi.downloadFileToLocal(
                accessToken = token,
                ref = ref,
                fileName = fileName,
                destinationFile = destinationFile,
            )
        }
    }

    override suspend fun readTextFile(
        treeUri: Uri,
        fileName: String,
    ): Result<String> = runCatching {
        val ref = resolveEffectiveRef(treeUri)
        withAuthorizedGraphCall(writeRequired = false, treatNotFoundAsRevoked = false) { token ->
            graphApi.downloadTextFile(
                accessToken = token,
                ref = ref,
                fileName = fileName,
            )
        }
    }

    override suspend fun deleteFile(
        treeUri: Uri,
        fileName: String,
    ): Result<Boolean> = runCatching {
        val ref = resolveEffectiveRef(treeUri)
        withAuthorizedGraphCall(writeRequired = true, treatNotFoundAsRevoked = false) { token ->
            graphApi.deleteChildFile(
                accessToken = token,
                ref = ref,
                fileName = fileName,
            )
        }
    }

    private fun resolveFolderRefOrThrow(treeUri: Uri): OneDriveFolderRef {
        return OneDriveFolderRef.fromUri(treeUri)
            ?: throw SharedFolderAccessRevokedException("Invalid OneDrive folder URI: $treeUri")
    }

    private fun resolveEffectiveRef(treeUri: Uri): OneDriveFolderRef {
        val parsed = resolveFolderRefOrThrow(treeUri)
        val persisted = sessionStore.getPersistedFolder(treeUri.toString())
        return if (persisted != null) {
            OneDriveFolderRef(
                driveId = persisted.driveId,
                itemId = persisted.itemId,
                displayName = persisted.displayName,
                shareId = persisted.shareId ?: parsed.shareId,
            )
        } else {
            parsed
        }
    }

    private suspend fun <T> withAuthorizedGraphCall(
        writeRequired: Boolean,
        treatNotFoundAsRevoked: Boolean = true,
        block: suspend (accessToken: String) -> T,
    ): T {
        val token = authManager.getValidAccessToken(writeRequired = writeRequired)
        return try {
            block(token)
        } catch (ce: CancellationException) {
            throw ce
        } catch (httpErr: OneDriveGraphHttpException) {
            if (httpErr.isUnauthorized) {
                val refreshedToken = try {
                    authManager.forceRefreshAccessToken(writeRequired = writeRequired)
                } catch (refreshErr: Throwable) {
                    if (refreshErr is OneDriveSignInRequiredException) throw refreshErr
                    throw OneDriveSignInRequiredException(
                        "Microsoft OneDrive sign-in is required.",
                        refreshErr,
                    )
                }
                try {
                    block(refreshedToken)
                } catch (retryHttpErr: OneDriveGraphHttpException) {
                    throw mapGraphException(retryHttpErr, treatNotFoundAsRevoked)
                }
            } else {
                throw mapGraphException(httpErr, treatNotFoundAsRevoked)
            }
        } catch (notFound: FileNotFoundException) {
            throw notFound
        }
    }

    private fun mapGraphException(
        err: OneDriveGraphHttpException,
        treatNotFoundAsRevoked: Boolean,
    ): IOException {
        return when {
            err.isUnauthorized ->
                OneDriveSignInRequiredException("Microsoft OneDrive sign-in is required.", err)
            err.isForbidden ->
                SharedFolderAccessRevokedException("OneDrive folder access was revoked or lacks permission.", err)
            err.isNotFound && treatNotFoundAsRevoked ->
                SharedFolderAccessRevokedException("OneDrive shared folder is no longer available.", err)
            else -> err
        }
    }
}
