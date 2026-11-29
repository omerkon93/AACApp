package com.kon.myaacapp.service.backup.onedrive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class StoredOneDriveSession(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtEpochMs: Long,
    val grantedScopes: Set<String> = emptySet(),
    val accountEmail: String? = null,
    val accountDisplayName: String? = null,
)

@Serializable
data class PendingPkceAuthRequest(
    val state: String,
    val codeVerifier: String,
    val redirectUri: String,
    val requestedScopes: String,
    val writeRequested: Boolean,
    val createdAtEpochMs: Long,
)

@Serializable
private data class PersistedOneDriveStorePayload(
    val session: StoredOneDriveSession? = null,
    val pendingAuth: PendingPkceAuthRequest? = null,
    val persistedFolders: Map<String, OneDrivePersistedFolder> = emptyMap(),
)

interface OneDriveSessionStore {
    fun readSession(): StoredOneDriveSession?
    fun writeSession(session: StoredOneDriveSession?)
    fun readPendingAuthRequest(): PendingPkceAuthRequest?
    fun writePendingAuthRequest(request: PendingPkceAuthRequest?)
    fun getPersistedFolder(uri: String): OneDrivePersistedFolder?
    fun savePersistedFolder(folder: OneDrivePersistedFolder)
    fun removePersistedFolder(uri: String)
}

class InMemoryOneDriveSessionStore(
    initialSession: StoredOneDriveSession? = null,
) : OneDriveSessionStore {
    private val lock = Any()
    private var session: StoredOneDriveSession? = initialSession
    private var pendingAuth: PendingPkceAuthRequest? = null
    private val folders = LinkedHashMap<String, OneDrivePersistedFolder>()

    override fun readSession(): StoredOneDriveSession? = synchronized(lock) { session }

    override fun writeSession(session: StoredOneDriveSession?) = synchronized(lock) {
        this.session = session
    }

    override fun readPendingAuthRequest(): PendingPkceAuthRequest? = synchronized(lock) { pendingAuth }

    override fun writePendingAuthRequest(request: PendingPkceAuthRequest?) = synchronized(lock) {
        pendingAuth = request
    }

    override fun getPersistedFolder(uri: String): OneDrivePersistedFolder? = synchronized(lock) {
        folders[uri]
    }

    override fun savePersistedFolder(folder: OneDrivePersistedFolder) = synchronized(lock) {
        folders[folder.uri] = folder
    }

    override fun removePersistedFolder(uri: String) {
        synchronized(lock) {
            folders.remove(uri)
        }
    }
}

/**
 * Stores Microsoft OneDrive OAuth tokens and persisted folder metadata in [Context.getNoBackupFilesDir]
 * encrypted with an AES-256-GCM key backed by [KeyStore] ("AndroidKeyStore").
 */
class AndroidKeystoreOneDriveSessionStore(
    private val context: Context,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : OneDriveSessionStore {

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val storeFile: File
        get() = File(context.noBackupFilesDir, STORE_FILE_NAME)

    override fun readSession(): StoredOneDriveSession? = synchronized(lock) {
        readPayloadLocked().session
    }

    override fun writeSession(session: StoredOneDriveSession?) = synchronized(lock) {
        val current = readPayloadLocked()
        writePayloadLocked(current.copy(session = session))
    }

    override fun readPendingAuthRequest(): PendingPkceAuthRequest? = synchronized(lock) {
        readPayloadLocked().pendingAuth
    }

    override fun writePendingAuthRequest(request: PendingPkceAuthRequest?) = synchronized(lock) {
        val current = readPayloadLocked()
        writePayloadLocked(current.copy(pendingAuth = request))
    }

    override fun getPersistedFolder(uri: String): OneDrivePersistedFolder? = synchronized(lock) {
        readPayloadLocked().persistedFolders[uri]
    }

    override fun savePersistedFolder(folder: OneDrivePersistedFolder) = synchronized(lock) {
        val current = readPayloadLocked()
        val updated = current.persistedFolders.toMutableMap().apply {
            put(folder.uri, folder)
        }
        writePayloadLocked(current.copy(persistedFolders = updated))
    }

    override fun removePersistedFolder(uri: String) = synchronized(lock) {
        val current = readPayloadLocked()
        if (uri !in current.persistedFolders) return@synchronized
        val updated = current.persistedFolders.toMutableMap().apply {
            remove(uri)
        }
        writePayloadLocked(current.copy(persistedFolders = updated))
    }

    private fun readPayloadLocked(): PersistedOneDriveStorePayload {
        val file = storeFile
        if (!file.isFile) return PersistedOneDriveStorePayload()
        return runCatching {
            val raw = file.readBytes()
            require(raw.size > 4) { "Corrupt store header" }
            val buf = ByteBuffer.wrap(raw)
            val ivLen = buf.int
            require(ivLen in 12..32 && raw.size > 4 + ivLen) { "Invalid IV length" }
            val iv = ByteArray(ivLen)
            buf.get(iv)
            val cipherBytes = ByteArray(buf.remaining())
            buf.get(cipherBytes)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = cipher.doFinal(cipherBytes).toString(Charsets.UTF_8)
            json.decodeFromString<PersistedOneDriveStorePayload>(plain)
        }.getOrElse { err ->
            Log.w(TAG, "Unable to read encrypted OneDrive session store; resetting store", err)
            file.delete()
            PersistedOneDriveStorePayload()
        }
    }

    private fun writePayloadLocked(payload: PersistedOneDriveStorePayload) {
        val file = storeFile
        file.parentFile?.mkdirs()
        val tempFile = File(file.parentFile, "$STORE_FILE_NAME.tmp")
        runCatching {
            val plainBytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainBytes)

            val output = ByteBuffer.allocate(4 + iv.size + encrypted.size)
                .putInt(iv.size)
                .put(iv)
                .put(encrypted)
                .array()

            tempFile.writeBytes(output)
            if (file.exists()) {
                file.delete()
            }
            if (!tempFile.renameTo(file)) {
                file.writeBytes(output)
                tempFile.delete()
            }
        }.onFailure { err ->
            tempFile.delete()
            Log.e(TAG, "Failed writing encrypted OneDrive session store", err)
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val TAG = "OneDriveSessionStore"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "myaac_onedrive_session_key_v1"
        const val STORE_FILE_NAME = "onedrive_session_v1.bin"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
