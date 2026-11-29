package com.kon.myaacapp.service.backup.onedrive

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.kon.myaacapp.BuildConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class OneDriveAppConfig(
    val clientId: String,
    val tenantId: String = "common",
    val redirectUri: String,
    val signatureHashBase64: String? = null,
) {
    val isConfigured: Boolean
        get() = clientId.isNotBlank()

    companion object {
        fun fromContext(context: Context): OneDriveAppConfig {
            val sigHash = computePackageSignatureHashBase64(context)
            val defaultRedirectUri = if (!sigHash.isNullOrBlank()) {
                val encodedSig = URLEncoder.encode(sigHash, Charsets.UTF_8.name())
                "msauth://${context.packageName}/$encodedSig"
            } else {
                "${context.packageName}://oauth/microsoft"
            }
            val configuredRedirect = BuildConfig.MICROSOFT_REDIRECT_URI.trim()
                .takeIf { it.isNotEmpty() }
                ?: defaultRedirectUri

            return OneDriveAppConfig(
                clientId = BuildConfig.MICROSOFT_CLIENT_ID.trim(),
                tenantId = BuildConfig.MICROSOFT_TENANT_ID.trim().ifEmpty { "common" },
                redirectUri = configuredRedirect,
                signatureHashBase64 = sigHash,
            )
        }

        fun computePackageSignatureHashBase64(context: Context): String? {
            return runCatching {
                val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val info = context.packageManager.getPackageInfo(
                        context.packageName,
                        PackageManager.GET_SIGNING_CERTIFICATES,
                    )
                    val signingInfo = info.signingInfo ?: return@runCatching null
                    val sigs = if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                    sigs?.firstOrNull()?.toByteArray()
                } else {
                    @Suppress("DEPRECATION")
                    val info = context.packageManager.getPackageInfo(
                        context.packageName,
                        PackageManager.GET_SIGNATURES,
                    )
                    @Suppress("DEPRECATION")
                    info.signatures?.firstOrNull()?.toByteArray()
                } ?: return@runCatching null

                val sha1 = MessageDigest.getInstance("SHA-1").digest(certBytes)
                Base64.getEncoder().encodeToString(sha1)
            }.getOrNull()
        }
    }
}

data class OneDriveTokenResponse(
    val accessToken: String,
    val refreshToken: String?,
    val expiresInSeconds: Long,
    val scope: String?,
    val idToken: String? = null,
)

class OneDriveOAuthException(
    val errorCode: String,
    val errorDescription: String?,
    val isInvalidGrantOrConsentRevoked: Boolean,
) : IOException(
    if (!errorDescription.isNullOrBlank()) "$errorCode: $errorDescription" else errorCode,
)

interface OneDriveOAuthTokenClient {
    suspend fun exchangeAuthorizationCode(
        tenantId: String,
        clientId: String,
        code: String,
        redirectUri: String,
        codeVerifier: String,
        scope: String,
    ): OneDriveTokenResponse

    suspend fun refreshAccessToken(
        tenantId: String,
        clientId: String,
        refreshToken: String,
        scope: String,
    ): OneDriveTokenResponse

    suspend fun fetchAccountIdentity(accessToken: String): Pair<String?, String?>
}

class HttpOneDriveOAuthTokenClient(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OneDriveOAuthTokenClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun exchangeAuthorizationCode(
        tenantId: String,
        clientId: String,
        code: String,
        redirectUri: String,
        codeVerifier: String,
        scope: String,
    ): OneDriveTokenResponse = withContext(ioDispatcher) {
        postTokenForm(
            tenantId = tenantId,
            params = mapOf(
                "client_id" to clientId,
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to redirectUri,
                "code_verifier" to codeVerifier,
                "scope" to scope,
            ),
        )
    }

    override suspend fun refreshAccessToken(
        tenantId: String,
        clientId: String,
        refreshToken: String,
        scope: String,
    ): OneDriveTokenResponse = withContext(ioDispatcher) {
        postTokenForm(
            tenantId = tenantId,
            params = mapOf(
                "client_id" to clientId,
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "scope" to scope,
            ),
        )
    }

    override suspend fun fetchAccountIdentity(accessToken: String): Pair<String?, String?> =
        withContext(ioDispatcher) {
            runCatching {
                val url = URL("https://graph.microsoft.com/v1.0/me?\$select=displayName,mail,userPrincipalName")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    setRequestProperty("Authorization", "Bearer $accessToken")
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val obj = json.parseToJsonElement(body).jsonObject
                        val email = obj["mail"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                            ?: obj["userPrincipalName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        val name = obj["displayName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        email to name
                    } else {
                        null to null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(null to null)
        }

    private fun postTokenForm(
        tenantId: String,
        params: Map<String, String>,
    ): OneDriveTokenResponse {
        val url = URL("https://login.microsoftonline.com/$tenantId/oauth2/v2.0/token")
        // Public client PKCE token exchange: never send a client_secret or Origin header.
        val formBody = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, Charsets.UTF_8.name())}=${URLEncoder.encode(v, Charsets.UTF_8.name())}"
        }.toByteArray(Charsets.UTF_8)

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(formBody.size)
        }

        try {
            conn.outputStream.use { out ->
                out.write(formBody)
                out.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (code in 200..299) {
                val obj = json.parseToJsonElement(responseText).jsonObject
                val accessToken = obj["access_token"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Microsoft token response missing access_token")
                val refreshToken = obj["refresh_token"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                val expiresIn = obj["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L
                val scope = obj["scope"]?.jsonPrimitive?.contentOrNull
                val idToken = obj["id_token"]?.jsonPrimitive?.contentOrNull
                return OneDriveTokenResponse(
                    accessToken = accessToken,
                    refreshToken = refreshToken,
                    expiresInSeconds = expiresIn,
                    scope = scope,
                    idToken = idToken,
                )
            }

            val parsedError = runCatching { json.parseToJsonElement(responseText).jsonObject }.getOrNull()
            val errCode = parsedError?.get("error")?.jsonPrimitive?.contentOrNull ?: "http_$code"
            val errDesc = parsedError?.get("error_description")?.jsonPrimitive?.contentOrNull
            val isRevoked = errCode in setOf(
                "invalid_grant",
                "interaction_required",
                "consent_required",
                "login_required",
                "unauthorized_client",
                "invalid_client",
            )
            if (code in 400..499 && code != 429) {
                throw OneDriveOAuthException(
                    errorCode = errCode,
                    errorDescription = errDesc,
                    isInvalidGrantOrConsentRevoked = isRevoked,
                )
            }
            throw IOException("Microsoft token endpoint HTTP $code: ${errDesc ?: errCode}")
        } finally {
            conn.disconnect()
        }
    }
}

data class OneDriveAuthState(
    val isConfigured: Boolean = false,
    val isSignedIn: Boolean = false,
    val hasWriteScope: Boolean = false,
    val accountEmail: String? = null,
    val accountDisplayName: String? = null,
    val isAuthenticating: Boolean = false,
    val redirectUri: String = "",
    val signatureHashBase64: String? = null,
    val errorMessage: String? = null,
)

class OneDriveAuthManager(
    val appConfig: OneDriveAppConfig,
    private val sessionStore: OneDriveSessionStore,
    private val tokenClient: OneDriveOAuthTokenClient = HttpOneDriveOAuthTokenClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val tokenMutex = Mutex()
    private val secureRandom = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(buildStateFromStore())
    val state: StateFlow<OneDriveAuthState> = _state.asStateFlow()

    private fun buildStateFromStore(
        isAuthenticating: Boolean = false,
        errorMessage: String? = null,
    ): OneDriveAuthState {
        val stored = sessionStore.readSession()
        val signedIn = stored != null &&
            (stored.accessToken.isNotBlank() || !stored.refreshToken.isNullOrBlank())
        val hasWrite = stored != null && hasWriteScope(stored.grantedScopes)
        return OneDriveAuthState(
            isConfigured = appConfig.isConfigured,
            isSignedIn = signedIn,
            hasWriteScope = hasWrite,
            accountEmail = stored?.accountEmail,
            accountDisplayName = stored?.accountDisplayName,
            isAuthenticating = isAuthenticating,
            redirectUri = appConfig.redirectUri,
            signatureHashBase64 = appConfig.signatureHashBase64,
            errorMessage = errorMessage,
        )
    }

    fun hasStoredSession(writeRequired: Boolean): Boolean {
        val stored = sessionStore.readSession() ?: return false
        val hasTokens = stored.accessToken.isNotBlank() || !stored.refreshToken.isNullOrBlank()
        if (!hasTokens) return false
        return !writeRequired || hasWriteScope(stored.grantedScopes)
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun refreshStateFromStore() {
        _state.update { current ->
            buildStateFromStore(
                isAuthenticating = current.isAuthenticating,
                errorMessage = current.errorMessage,
            )
        }
    }

    fun beginAuthorization(writeRequired: Boolean): Result<String> = runCatching {
        check(appConfig.isConfigured) {
            "Microsoft Entra Client ID is not configured for com.kon.myaacapp"
        }
        val verifier = generatePkceCodeVerifier(secureRandom)
        val challenge = computePkceCodeChallengeS256(verifier)
        val oauthState = generateRandomUrlSafeToken(secureRandom, 24)
        val scopes = if (writeRequired) CAREGIVER_SCOPES else CHILD_READ_ONLY_SCOPES

        sessionStore.writePendingAuthRequest(
            PendingPkceAuthRequest(
                state = oauthState,
                codeVerifier = verifier,
                redirectUri = appConfig.redirectUri,
                requestedScopes = scopes,
                writeRequested = writeRequired,
                createdAtEpochMs = nowEpochMsProvider(),
            ),
        )
        _state.update { it.copy(errorMessage = null) }

        val query = linkedMapOf(
            "client_id" to appConfig.clientId,
            "response_type" to "code",
            "redirect_uri" to appConfig.redirectUri,
            "response_mode" to "query",
            "scope" to scopes,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "state" to oauthState,
            "prompt" to "select_account",
        ).entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, Charsets.UTF_8.name())}=${URLEncoder.encode(v, Charsets.UTF_8.name())}"
        }

        "https://login.microsoftonline.com/${appConfig.tenantId}/oauth2/v2.0/authorize?$query"
    }

    suspend fun handleAuthorizationRedirect(callbackUriString: String): Result<OneDriveAuthState> =
        withContext(ioDispatcher) {
            tokenMutex.withLock {
                runCatching {
                    val parsed = runCatching { URI(callbackUriString.trim()) }.getOrNull()
                        ?: throw IllegalArgumentException("Invalid OAuth redirect URI")
                    val params = OneDriveFolderRef.parseQueryParams(parsed.rawQuery)

                    val pending = sessionStore.readPendingAuthRequest()
                    sessionStore.writePendingAuthRequest(null)

                    val returnedError = params["error"]
                    if (!returnedError.isNullOrBlank()) {
                        val desc = params["error_description"] ?: returnedError
                        val msg = if (returnedError.equals("access_denied", ignoreCase = true)) {
                            "Microsoft sign-in was cancelled."
                        } else {
                            desc
                        }
                        _state.update { it.copy(isAuthenticating = false, errorMessage = msg) }
                        throw OneDriveOAuthException(
                            errorCode = returnedError,
                            errorDescription = desc,
                            isInvalidGrantOrConsentRevoked = true,
                        )
                    }

                    if (pending == null) {
                        val msg = "No pending Microsoft sign-in session was found. Please try again."
                        _state.update { it.copy(isAuthenticating = false, errorMessage = msg) }
                        throw IllegalStateException(msg)
                    }

                    val returnedState = params["state"]
                    if (returnedState != pending.state) {
                        val msg = "Microsoft sign-in state verification failed. Please try again."
                        _state.update { it.copy(isAuthenticating = false, errorMessage = msg) }
                        throw SecurityException(msg)
                    }

                    val code = params["code"]?.takeIf { it.isNotBlank() }
                        ?: throw IllegalStateException("Microsoft redirect did not contain an authorization code.")

                    _state.update { it.copy(isAuthenticating = true, errorMessage = null) }

                    val tokenResp = tokenClient.exchangeAuthorizationCode(
                        tenantId = appConfig.tenantId,
                        clientId = appConfig.clientId,
                        code = code,
                        redirectUri = pending.redirectUri,
                        codeVerifier = pending.codeVerifier,
                        scope = pending.requestedScopes,
                    )

                    val parsedScopes = parseScopes(tokenResp.scope ?: pending.requestedScopes)
                    val (graphEmail, graphName) = tokenClient.fetchAccountIdentity(tokenResp.accessToken)
                    val idTokenClaims = extractIdTokenClaims(tokenResp.idToken)
                    val email = graphEmail ?: idTokenClaims.first
                    val displayName = graphName ?: idTokenClaims.second

                    val session = StoredOneDriveSession(
                        accessToken = tokenResp.accessToken,
                        refreshToken = tokenResp.refreshToken,
                        expiresAtEpochMs = nowEpochMsProvider() + (tokenResp.expiresInSeconds * 1_000L),
                        grantedScopes = parsedScopes,
                        accountEmail = email,
                        accountDisplayName = displayName,
                    )
                    sessionStore.writeSession(session)

                    val updatedState = buildStateFromStore(isAuthenticating = false, errorMessage = null)
                    _state.value = updatedState
                    updatedState
                }.onFailure { err ->
                    Log.w(TAG, "Microsoft OAuth callback handling failed", err)
                    _state.update { current ->
                        current.copy(
                            isAuthenticating = false,
                            errorMessage = current.errorMessage ?: err.message,
                        )
                    }
                }
            }
        }

    suspend fun getValidAccessToken(writeRequired: Boolean): String = withContext(ioDispatcher) {
        tokenMutex.withLock {
            getOrRefreshTokenLocked(writeRequired = writeRequired, forceRefresh = false)
        }
    }

    suspend fun forceRefreshAccessToken(writeRequired: Boolean): String = withContext(ioDispatcher) {
        tokenMutex.withLock {
            getOrRefreshTokenLocked(writeRequired = writeRequired, forceRefresh = true)
        }
    }

    private suspend fun getOrRefreshTokenLocked(
        writeRequired: Boolean,
        forceRefresh: Boolean,
    ): String {
        val existing = sessionStore.readSession()
            ?: throw OneDriveSignInRequiredException("Microsoft OneDrive sign-in is required.")

        if (writeRequired && !hasWriteScope(existing.grantedScopes)) {
            throw OneDriveSignInRequiredException(
                "OneDrive edit permission is required to publish boards.",
            )
        }

        val now = nowEpochMsProvider()
        val isStillFresh = !forceRefresh &&
            existing.accessToken.isNotBlank() &&
            existing.expiresAtEpochMs > now + TOKEN_EXPIRY_BUFFER_MS
        if (isStillFresh) {
            return existing.accessToken
        }

        val refreshToken = existing.refreshToken?.takeIf { it.isNotBlank() }
        if (refreshToken == null) {
            sessionStore.writeSession(null)
            _state.value = buildStateFromStore()
            throw OneDriveSignInRequiredException("OneDrive session expired. Please sign in again.")
        }

        if (!appConfig.isConfigured) {
            throw OneDriveSignInRequiredException("Microsoft Entra Client ID is not configured.")
        }

        val requestedScope = if (hasWriteScope(existing.grantedScopes)) {
            CAREGIVER_SCOPES
        } else {
            CHILD_READ_ONLY_SCOPES
        }

        try {
            val refreshed = tokenClient.refreshAccessToken(
                tenantId = appConfig.tenantId,
                clientId = appConfig.clientId,
                refreshToken = refreshToken,
                scope = requestedScope,
            )
            val mergedScopes = if (!refreshed.scope.isNullOrBlank()) {
                parseScopes(refreshed.scope)
            } else {
                existing.grantedScopes
            }
            val updatedSession = existing.copy(
                accessToken = refreshed.accessToken,
                refreshToken = refreshed.refreshToken ?: existing.refreshToken,
                expiresAtEpochMs = nowEpochMsProvider() + (refreshed.expiresInSeconds * 1_000L),
                grantedScopes = mergedScopes,
            )
            sessionStore.writeSession(updatedSession)
            _state.value = buildStateFromStore()
            return updatedSession.accessToken
        } catch (oauthErr: OneDriveOAuthException) {
            if (oauthErr.isInvalidGrantOrConsentRevoked) {
                sessionStore.writeSession(null)
                _state.value = buildStateFromStore()
                throw OneDriveSignInRequiredException(
                    "Microsoft OneDrive session expired or access was revoked. Please sign in again.",
                    oauthErr,
                )
            }
            throw oauthErr
        }
    }

    fun signOut() {
        sessionStore.writePendingAuthRequest(null)
        sessionStore.writeSession(null)
        _state.value = buildStateFromStore()
    }

    private fun extractIdTokenClaims(idToken: String?): Pair<String?, String?> {
        if (idToken.isNullOrBlank()) return null to null
        return runCatching {
            val parts = idToken.split('.')
            if (parts.size < 2) return@runCatching null to null
            val payloadJson = Base64.getUrlDecoder().decode(parts[1]).toString(Charsets.UTF_8)
            val obj = json.parseToJsonElement(payloadJson).jsonObject
            val email = obj["preferred_username"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["email"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            email to name
        }.getOrDefault(null to null)
    }

    companion object {
        private const val TAG = "OneDriveAuthManager"
        private const val TOKEN_EXPIRY_BUFFER_MS = 60_000L

        const val CHILD_READ_ONLY_SCOPES =
            "openid profile email offline_access User.Read Files.Read.All"
        const val CAREGIVER_SCOPES =
            "openid profile email offline_access User.Read Files.ReadWrite.All"

        fun hasWriteScope(scopes: Set<String>): Boolean {
            return scopes.any {
                it.equals("Files.ReadWrite.All", ignoreCase = true) ||
                    it.equals("Files.ReadWrite", ignoreCase = true)
            }
        }

        fun parseScopes(raw: String): Set<String> {
            return raw.split(' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }

        fun generatePkceCodeVerifier(random: SecureRandom = SecureRandom()): String {
            return generateRandomUrlSafeToken(random, 32)
        }

        fun computePkceCodeChallengeS256(codeVerifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        private fun generateRandomUrlSafeToken(random: SecureRandom, byteLength: Int): String {
            val bytes = ByteArray(byteLength)
            random.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
