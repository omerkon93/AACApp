package com.kon.myaacapp.service.backup.onedrive

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import com.kon.myaacapp.R
import com.kon.myaacapp.app.AppContainer
import com.kon.myaacapp.app.MyApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

/** Exposes OneDrive folders to the system picker. The app handles file access after selection. */
class OneDriveDocumentsProvider : DocumentsProvider() {
    private val container: AppContainer
        get() = (context?.applicationContext as? MyApplication)?.appContainer
            ?: throw FileNotFoundException()

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: rootColumns).apply {
            val session = activeSession() ?: return@apply
            newRow()
                .add(Root.COLUMN_ROOT_ID, ROOT_ID)
                .add(Root.COLUMN_DOCUMENT_ID, session.root.id)
                .add(Root.COLUMN_TITLE, context?.getString(R.string.onedrive_native_picker_source))
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD)
                .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val session = activeSession() ?: throw FileNotFoundException()
        val folder = session.find(documentId) ?: throw FileNotFoundException()
        return MatrixCursor(projection ?: documentColumns).apply { addFolder(folder, session.writeRequired) }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val session = activeSession() ?: throw FileNotFoundException()
        val parent = session.find(parentDocumentId) ?: throw FileNotFoundException()
        val cursor = MatrixCursor(projection ?: documentColumns)
        context?.let { cursor.setNotificationUri(it.contentResolver, childrenUri(it, parentDocumentId)) }
        try {
            val folders = withFolder(session, parent) { graph, token, folder ->
                val subfolders = graph.listSubfolders(token, folder)
                val connected = session.connectedFolder?.takeIf { parent == session.root }
                    ?: return@withFolder subfolders
                val sharedFolder = try {
                    graph.getFolderMetadata(token, connected).takeIf {
                        it.driveId == connected.driveId && it.itemId == connected.itemId
                    }
                } catch (error: IOException) {
                    if (error is OneDriveGraphHttpException && error.isUnauthorized) throw error
                    null
                }
                (listOfNotNull(sharedFolder) + subfolders).distinctBy { it.driveId to it.itemId }
            }
            if (activeSession() === session) {
                session.children(parent, folders).forEach { cursor.addFolder(it, session.writeRequired) }
            }
        } catch (_: Exception) {
            cursor.setExtras(Bundle().apply {
                putString(DocumentsContract.EXTRA_ERROR, context?.getString(R.string.onedrive_native_picker_error))
            })
        }
        return cursor
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val session = activeSession() ?: throw FileNotFoundException()
        if (!session.writeRequired) throw SecurityException("This OneDrive picker session is read-only")
        require(mimeType == Document.MIME_TYPE_DIR) { "Only folders can be created in this picker" }
        val parent = session.find(parentDocumentId) ?: throw FileNotFoundException()
        val created = try {
            withFolder(session, parent) { graph, token, folder ->
                graph.createSubfolder(token, folder, displayName)
            }
        } catch (error: IOException) {
            throw FileNotFoundException("Couldn't create the OneDrive folder").apply { initCause(error) }
        }
        val document = session.children(parent, listOf(created)).single()
        context?.let { it.contentResolver.notifyChange(childrenUri(it, parentDocumentId), null) }
        return document.id
    }

    private fun <T> withFolder(
        session: PickerSession,
        parent: PickerFolder,
        action: suspend (OneDriveGraphApi, String, OneDriveFolderItem) -> T,
    ): T = runBlocking {
        val auth = container.oneDriveAuthManager
        val graph = container.oneDriveGraphApi
        suspend fun call(token: String): T {
            val folder = parent.item ?: graph.getMyDriveRoot(token)
            return action(graph, token, folder)
        }
        try {
            call(auth.getValidAccessToken(writeRequired = session.writeRequired))
        } catch (error: OneDriveGraphHttpException) {
            if (!error.isUnauthorized) throw error
            call(auth.forceRefreshAccessToken(writeRequired = session.writeRequired))
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        activeSession()?.isDescendant(parentDocumentId, documentId) == true

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor = throw FileNotFoundException()

    private fun MatrixCursor.addFolder(folder: PickerFolder, writable: Boolean) {
        val selectionFlags = if (folder.item == null) Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE else 0
        val creationFlags = if (writable) Document.FLAG_DIR_SUPPORTS_CREATE else 0
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, folder.id)
            .add(Document.COLUMN_DISPLAY_NAME, folder.item?.name ?: context?.getString(R.string.onedrive_native_picker_source))
            .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
            .add(Document.COLUMN_FLAGS, selectionFlags or creationFlags)
    }

    private data class PickerFolder(
        val id: String = UUID.randomUUID().toString(),
        val item: OneDriveFolderItem? = null,
        val parentId: String? = null,
    )

    private class PickerSession(val writeRequired: Boolean, val connectedFolder: OneDriveFolderRef?) {
        val root = PickerFolder()
        val expiresAt = SystemClock.elapsedRealtime() + 30 * 60 * 1_000L
        private val folders = mutableMapOf(root.id to root)
        private val childIds = mutableMapOf<Triple<String, String, String>, String>()

        @Synchronized
        fun find(id: String): PickerFolder? = folders[id]

        @Synchronized
        fun children(parent: PickerFolder, items: List<OneDriveFolderItem>): List<PickerFolder> =
            items.map { item ->
                val key = Triple(parent.id, item.driveId, item.itemId)
                val id = childIds.getOrPut(key) { UUID.randomUUID().toString() }
                PickerFolder(id, item, parent.id).also { folders[id] = it }
            }

        @Synchronized
        fun isDescendant(parentId: String, id: String): Boolean {
            var currentId = folders[id]?.parentId
            while (currentId != null) {
                if (currentId == parentId) return true
                currentId = folders[currentId]?.parentId
            }
            return false
        }
    }

    companion object {
        private const val ROOT_ID = "onedrive"
        private const val AUTHORITY_SUFFIX = ".onedrive.documents"
        private val rootColumns = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_ICON,
        )
        private val documentColumns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS,
        )

        @Volatile
        private var pickerSession: PickerSession? = null

        private fun activeSession(): PickerSession? =
            pickerSession?.takeIf { SystemClock.elapsedRealtime() < it.expiresAt }

        suspend fun beginFolderSelection(context: Context, writeRequired: Boolean) {
            val container = (context.applicationContext as? MyApplication)?.appContainer
            val auth = container?.oneDriveAuthManager
            pickerSession = if (auth?.state?.value?.isConfigured == true &&
                auth.hasStoredSession(writeRequired = false)
            ) {
                val settings = container.settingsRepository
                val connectedFolder = if (!settings.childSharedFolderAccessRevokedFlow.first()) {
                    settings.childSharedFolderUriFlow.first()?.let(OneDriveFolderRef::fromUriString)
                } else {
                    null
                }
                PickerSession(writeRequired && auth.hasStoredSession(writeRequired = true), connectedFolder)
            } else null
            notifyRootsChanged(context)
        }

        fun finishFolderSelection(context: Context, treeUri: Uri?): Uri? {
            val session = activeSession()
            pickerSession = null
            notifyRootsChanged(context)
            if (treeUri?.authority != context.packageName + AUTHORITY_SUFFIX) return treeUri
            if (!DocumentsContract.isTreeUri(treeUri)) return null
            val folder = session?.find(DocumentsContract.getTreeDocumentId(treeUri))?.item ?: return null
            return OneDriveFolderRef(folder.driveId, folder.itemId, folder.name, folder.shareId).toUri()
        }

        fun isOneDrivePickerUri(context: Context, uri: Uri?): Boolean =
            uri?.authority == context.packageName + AUTHORITY_SUFFIX

        private fun childrenUri(context: Context, parentDocumentId: String): Uri =
            DocumentsContract.buildChildDocumentsUri(context.packageName + AUTHORITY_SUFFIX, parentDocumentId)

        private fun notifyRootsChanged(context: Context) {
            context.contentResolver.notifyChange(
                DocumentsContract.buildRootsUri(context.packageName + AUTHORITY_SUFFIX), null,
            )
        }
    }
}
