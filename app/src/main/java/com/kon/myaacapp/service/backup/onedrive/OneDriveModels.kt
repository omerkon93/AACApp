package com.kon.myaacapp.service.backup.onedrive

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import com.kon.myaacapp.service.backup.SharedFolderAccessRevokedException
import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

class OneDriveSignInRequiredException(
    message: String,
    cause: Throwable? = null,
) : SharedFolderAccessRevokedException(message, cause)

class OneDriveWritePermissionDeniedException(
    message: String,
    cause: Throwable? = null,
) : SharedFolderAccessRevokedException(message, cause)

enum class OneDrivePickerTarget {
    CAREGIVER_READ_WRITE,
    CHILD_READ_ONLY,
}

enum class OneDriveBrowseTab {
    MY_FILES,
    SHARED_WITH_ME,
    SHARED_LINK,
}

@Immutable
@Serializable
data class OneDriveFolderItem(
    val driveId: String,
    val itemId: String,
    val name: String,
    val shareId: String? = null,
    val isShared: Boolean = false,
)

@Serializable
data class OneDrivePersistedFolder(
    val uri: String,
    val driveId: String,
    val itemId: String,
    val displayName: String,
    val shareId: String? = null,
    val canWrite: Boolean = false,
)

data class OneDriveFileMetadata(
    val driveId: String,
    val itemId: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val isFolder: Boolean,
    val shareId: String? = null,
)

data class OneDriveFolderRef(
    val driveId: String,
    val itemId: String,
    val displayName: String? = null,
    val shareId: String? = null,
) {
    fun toUriString(): String {
        val base = buildString {
            append(SCHEME)
            append("://")
            append(AUTHORITY)
            append("/drives/")
            append(encodePathSegment(driveId))
            append("/items/")
            append(encodePathSegment(itemId))
        }
        val params = buildList {
            if (!displayName.isNullOrBlank()) {
                add("name=${encodeQueryParam(displayName)}")
            }
            if (!shareId.isNullOrBlank()) {
                add("shareId=${encodeQueryParam(shareId)}")
            }
        }
        return if (params.isEmpty()) base else "$base?${params.joinToString("&")}"
    }

    fun toUri(uriParser: (String) -> Uri = { it.toUri() }): Uri = uriParser(toUriString())

    companion object {
        const val SCHEME = "onedrive"
        const val AUTHORITY = "com.microsoft.graph"

        fun isOneDriveUri(uri: Uri?): Boolean {
            if (uri == null) return false
            return isOneDriveUriString(uri.toString())
        }

        fun isOneDriveUriString(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            return raw.trim().startsWith("$SCHEME://", ignoreCase = true)
        }

        fun fromUri(uri: Uri): OneDriveFolderRef? = fromUriString(uri.toString())

        fun fromUriString(raw: String): OneDriveFolderRef? {
            val trimmed = raw.trim()
            if (!isOneDriveUriString(trimmed)) return null
            val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!parsed.scheme.equals(SCHEME, ignoreCase = true)) return null
            if (!parsed.host.equals(AUTHORITY, ignoreCase = true)) return null

            val segments = (parsed.rawPath ?: "")
                .split('/')
                .filter { it.isNotBlank() }
                .map(::decodePathSegment)

            if (segments.size < 4 || segments[0] != "drives" || segments[2] != "items") {
                return null
            }
            val driveId = segments[1].takeIf { it.isNotBlank() } ?: return null
            val itemId = segments[3].takeIf { it.isNotBlank() } ?: return null

            val queryMap = parseQueryParams(parsed.rawQuery)
            return OneDriveFolderRef(
                driveId = driveId,
                itemId = itemId,
                displayName = queryMap["name"]?.takeIf { it.isNotBlank() },
                shareId = queryMap["shareId"]?.takeIf { it.isNotBlank() },
            )
        }

        fun encodeSharingUrlToShareId(sharingUrl: String): String {
            val cleaned = sharingUrl.trim()
            require(cleaned.startsWith("https://", ignoreCase = true) || cleaned.startsWith("http://", ignoreCase = true)) {
                "Invalid OneDrive sharing URL"
            }
            val encoded = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(cleaned.toByteArray(Charsets.UTF_8))
            return "u!$encoded"
        }

        internal fun encodePathSegment(segment: String): String {
            return URLEncoder.encode(segment, Charsets.UTF_8.name())
                .replace("+", "%20")
                .replace("%7E", "~")
        }

        internal fun encodeQueryParam(value: String): String {
            return URLEncoder.encode(value, Charsets.UTF_8.name())
                .replace("+", "%20")
        }

        internal fun parseQueryParams(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (pair in rawQuery.split('&')) {
                if (pair.isBlank()) continue
                val eqIdx = pair.indexOf('=')
                if (eqIdx < 0) {
                    result[decodeQueryComponent(pair)] = ""
                } else {
                    val key = decodeQueryComponent(pair.substring(0, eqIdx))
                    val value = decodeQueryComponent(pair.substring(eqIdx + 1))
                    result[key] = value
                }
            }
            return result
        }

        private fun decodePathSegment(encoded: String): String {
            return URLDecoder.decode(encoded.replace("+", "%2B"), Charsets.UTF_8.name())
        }

        private fun decodeQueryComponent(encoded: String): String {
            return URLDecoder.decode(encoded, Charsets.UTF_8.name())
        }
    }
}
