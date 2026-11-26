package com.kon.myaacapp.data.billing

import com.kon.myaacapp.domain.entitlement.FamilySeatBackendClient
import com.kon.myaacapp.domain.entitlement.FamilySeatStatus
import com.kon.myaacapp.domain.entitlement.LinkPlayPurchaseRequest
import com.kon.myaacapp.domain.entitlement.SeatBackendErrorCode
import com.kon.myaacapp.domain.entitlement.SeatBackendException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

@Serializable
private data class CaregiverEmailPayload(
    val email: String,
)

@Serializable
private data class BackendErrorPayload(
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * HTTPS JSON client for the Family Plus seat-management backend.
 *
 * When `FAMILY_SEAT_BACKEND_URL` is blank (until a production backend is provisioned),
 * [isConfigured] is `false` and no fake/mock entitlements are ever returned.
 */
class HttpFamilySeatBackendClient(
    baseUrl: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : FamilySeatBackendClient {

    private val normalizedBaseUrl = baseUrl.trim().trimEnd('/')

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val isConfigured: Boolean
        get() = normalizedBaseUrl.isNotEmpty()

    override suspend fun verifyAndLinkPlayPurchase(
        idToken: String,
        request: LinkPlayPurchaseRequest,
    ): Result<FamilySeatStatus> = executeRequest(
        method = "POST",
        path = "/v1/family-seats/play-purchase:link",
        idToken = idToken,
        requestBody = json.encodeToString(request),
    )

    override suspend fun fetchSeatStatus(
        idToken: String,
    ): Result<FamilySeatStatus> = executeRequest(
        method = "GET",
        path = "/v1/family-seats/status",
        idToken = idToken,
        requestBody = null,
    )

    override suspend fun claimInvitedSeat(
        idToken: String,
    ): Result<FamilySeatStatus> = executeRequest(
        method = "POST",
        path = "/v1/family-seats/invite:claim",
        idToken = idToken,
        requestBody = "{}",
    )

    override suspend fun inviteSecondCaregiver(
        idToken: String,
        email: String,
    ): Result<FamilySeatStatus> = executeRequest(
        method = "POST",
        path = "/v1/family-seats/invite",
        idToken = idToken,
        requestBody = json.encodeToString(CaregiverEmailPayload(email = email.trim().lowercase())),
    )

    override suspend fun replaceSecondCaregiver(
        idToken: String,
        newEmail: String,
    ): Result<FamilySeatStatus> = executeRequest(
        method = "PUT",
        path = "/v1/family-seats/invite",
        idToken = idToken,
        requestBody = json.encodeToString(CaregiverEmailPayload(email = newEmail.trim().lowercase())),
    )

    override suspend fun removeSecondCaregiver(
        idToken: String,
    ): Result<FamilySeatStatus> = executeRequest(
        method = "DELETE",
        path = "/v1/family-seats/invite",
        idToken = idToken,
        requestBody = null,
    )

    private suspend fun executeRequest(
        method: String,
        path: String,
        idToken: String,
        requestBody: String?,
    ): Result<FamilySeatStatus> = withContext(ioDispatcher) {
        runCatching {
            if (!isConfigured) {
                throw SeatBackendException(
                    code = SeatBackendErrorCode.BACKEND_NOT_CONFIGURED,
                    message = "Family seat backend URL is not configured",
                )
            }
            if (idToken.isBlank()) {
                throw SeatBackendException(
                    code = SeatBackendErrorCode.NOT_SIGNED_IN,
                    message = "Missing caregiver authentication token",
                )
            }

            val url = URL("$normalizedBaseUrl$path")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $idToken")
                setRequestProperty("Accept", "application/json")
                if (requestBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
            }

            try {
                if (requestBody != null) {
                    connection.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                        writer.write(requestBody)
                        writer.flush()
                    }
                }

                val statusCode = connection.responseCode
                if (statusCode in 200..299) {
                    val responseText = connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                        it.readText()
                    }
                    json.decodeFromString<FamilySeatStatus>(responseText)
                } else {
                    val errorText = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    }.orEmpty()
                    throw mapHttpError(statusCode, errorText)
                }
            } catch (e: SeatBackendException) {
                throw e
            } catch (io: IOException) {
                throw SeatBackendException(
                    code = SeatBackendErrorCode.NETWORK_ERROR,
                    message = io.message ?: "Network error communicating with seat backend",
                    cause = io,
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun mapHttpError(
        statusCode: Int,
        errorBody: String,
    ): SeatBackendException {
        val parsed = runCatching {
            json.decodeFromString<BackendErrorPayload>(errorBody)
        }.getOrNull()

        val mappedCode = parsed?.errorCode?.let { raw ->
            runCatching { SeatBackendErrorCode.valueOf(raw) }.getOrNull()
        } ?: when (statusCode) {
            401 -> SeatBackendErrorCode.UNAUTHORIZED
            403 -> SeatBackendErrorCode.NOT_SUBSCRIPTION_OWNER
            404 -> SeatBackendErrorCode.INVITE_NOT_FOUND
            409 -> SeatBackendErrorCode.SEAT_LIMIT_REACHED
            422 -> SeatBackendErrorCode.INVALID_EMAIL
            in 500..599 -> SeatBackendErrorCode.SERVER_ERROR
            else -> SeatBackendErrorCode.SERVER_ERROR
        }

        val message = parsed?.message?.takeIf { it.isNotBlank() }
            ?: "Seat backend returned HTTP $statusCode"
        return SeatBackendException(code = mappedCode, message = message)
    }

    private companion object {
        const val TIMEOUT_MS = 20_000
    }
}
