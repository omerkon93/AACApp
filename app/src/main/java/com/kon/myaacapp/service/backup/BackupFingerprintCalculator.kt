package com.kon.myaacapp.service.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Computes deterministic SHA-256 content fingerprints for backup ZIP archives.
 *
 * Ignores ZIP entry order, entry timestamps, and compression settings.
 * Normalizes only generated per-export fields in [BackupService.BACKUP_MANIFEST_FILE]
 * (`exportedAtEpochMs`) while hashing every restorable file path and uncompressed payload
 * with length-prefixed boundaries.
 */
object BackupFingerprintCalculator {
    private const val FINGERPRINT_DOMAIN = "MYAAC_BACKUP_FINGERPRINT_V1"
    private const val BUFFER_SIZE = 65536
    private const val MAX_MANIFEST_BYTES = 1024 * 1024 // 1 MiB

    private val canonicalJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    fun computeZipFingerprint(zipFile: File): String {
        val rootDigest = MessageDigest.getInstance("SHA-256")
        val domainBytes = FINGERPRINT_DOMAIN.toByteArray(Charsets.UTF_8)
        updateWithInt(rootDigest, domainBytes.size)
        rootDigest.update(domainBytes)

        ZipFile(zipFile).use { zip ->
            val fileEntries = mutableListOf<Pair<String, ZipEntry>>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val normalizedPath = normalizeEntryPath(entry.name)
                if (!entry.isDirectory && !normalizedPath.endsWith("/") && normalizedPath.isNotEmpty()) {
                    fileEntries.add(normalizedPath to entry)
                }
            }

            fileEntries.sortWith(compareBy<Pair<String, ZipEntry>> { it.first })
            updateWithInt(rootDigest, fileEntries.size)

            val buffer = ByteArray(BUFFER_SIZE)
            for ((normalizedPath, entry) in fileEntries) {
                val pathBytes = normalizedPath.toByteArray(Charsets.UTF_8)
                updateWithInt(rootDigest, pathBytes.size)
                rootDigest.update(pathBytes)

                val (contentLength, contentSha256) = if (normalizedPath == BackupService.BACKUP_MANIFEST_FILE) {
                    hashManifestEntry(zip, entry, buffer)
                } else {
                    hashStreamedEntry(zip, entry, buffer)
                }

                updateWithLong(rootDigest, contentLength)
                updateWithInt(rootDigest, contentSha256.size)
                rootDigest.update(contentSha256)
            }
        }

        return rootDigest.digest().toHexString()
    }

    internal fun normalizeEntryPath(rawName: String): String =
        rawName.replace('\\', '/').removePrefix("/")

    internal fun normalizeManifestBytes(rawBytes: ByteArray): ByteArray {
        val rawText = rawBytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val parsed = runCatching {
            canonicalJson.parseToJsonElement(rawText)
        }.getOrNull() ?: return rawBytes

        if (parsed !is JsonObject) {
            return rawBytes
        }

        val normalizedRoot = parsed.toMutableMap().apply {
            this["exportedAtEpochMs"] = JsonPrimitive(0L)
        }
        val canonicalRoot = canonicalizeJsonElement(JsonObject(normalizedRoot))
        return canonicalJson
            .encodeToString(JsonElement.serializer(), canonicalRoot)
            .toByteArray(Charsets.UTF_8)
    }

    private fun hashManifestEntry(
        zip: ZipFile,
        entry: ZipEntry,
        buffer: ByteArray,
    ): Pair<Long, ByteArray> {
        val boundedBytes = zip.getInputStream(entry).use { input ->
            readBoundedOrNull(input, MAX_MANIFEST_BYTES)
        } ?: return hashStreamedEntry(zip, entry, buffer)

        val normalizedBytes = normalizeManifestBytes(boundedBytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(normalizedBytes)
        return normalizedBytes.size.toLong() to digest
    }

    private fun hashStreamedEntry(
        zip: ZipFile,
        entry: ZipEntry,
        buffer: ByteArray,
    ): Pair<Long, ByteArray> {
        val entryDigest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        zip.getInputStream(entry).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    entryDigest.update(buffer, 0, read)
                    totalBytes += read
                }
            }
        }
        return totalBytes to entryDigest.digest()
    }

    private fun readBoundedOrNull(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                return null
            }
            if (read > 0) {
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun canonicalizeJsonElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.entries
                .sortedBy { it.key }
                .associate { (key, value) -> key to canonicalizeJsonElement(value) },
        )
        is JsonArray -> JsonArray(element.map(::canonicalizeJsonElement))
        is JsonPrimitive -> element
    }

    private fun updateWithInt(digest: MessageDigest, value: Int) {
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(value).array())
    }

    private fun updateWithLong(digest: MessageDigest, value: Long) {
        digest.update(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(value).array())
    }

    private fun ByteArray.toHexString(): String =
        joinToString(separator = "") { byte -> "%02x".format(byte) }
}
