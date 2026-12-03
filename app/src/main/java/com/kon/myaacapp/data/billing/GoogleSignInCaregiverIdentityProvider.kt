package com.kon.myaacapp.data.billing

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.tasks.Tasks
import com.kon.myaacapp.domain.entitlement.CaregiverAccount
import com.kon.myaacapp.domain.entitlement.CaregiverIdentityProvider
import com.kon.myaacapp.domain.entitlement.SeatBackendErrorCode
import com.kon.myaacapp.domain.entitlement.SeatBackendException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Production [CaregiverIdentityProvider] backed by Google Sign-In OIDC ID tokens.
 *
 * Account metadata is stored in private SharedPreferences outside `files/` so manual
 * board archives never copy caregiver identity across devices.
 */
class GoogleSignInCaregiverIdentityProvider(
    private val context: Context,
    private val backendWebClientId: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CaregiverIdentityProvider {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    private val _currentAccount = MutableStateFlow(loadPersistedAccount())
    override val currentAccount: StateFlow<CaregiverAccount?> = _currentAccount.asStateFlow()

    override val isIdentityConfigured: Boolean
        get() = backendWebClientId.isNotBlank()

    override fun getSignInIntent(): Intent? {
        if (!isIdentityConfigured) return null
        return buildClient().signInIntent
    }

    override suspend fun handleSignInResult(data: Intent?): Result<CaregiverAccount> =
        withContext(ioDispatcher) {
            runCatching {
                if (!isIdentityConfigured) {
                    throw SeatBackendException(
                        code = SeatBackendErrorCode.IDENTITY_NOT_CONFIGURED,
                        message = "Backend OAuth Web Client ID is not configured",
                    )
                }
                val task = GoogleSignIn.getSignedInAccountFromIntent(data)
                val googleAccount = try {
                    Tasks.await(task)
                } catch (e: Exception) {
                    val cause = e.cause
                    if (cause is ApiException) {
                        throw SeatBackendException(
                            code = SeatBackendErrorCode.NOT_SIGNED_IN,
                            message = "Google Sign-In failed (${cause.statusCode})",
                            cause = cause,
                        )
                    }
                    throw SeatBackendException(
                        code = SeatBackendErrorCode.NOT_SIGNED_IN,
                        message = e.message ?: "Google Sign-In failed",
                        cause = e,
                    )
                }
                val mapped = mapGoogleAccount(googleAccount)
                persistAccount(mapped)
                _currentAccount.value = mapped
                mapped
            }
        }

    override suspend fun getValidIdToken(forceRefresh: Boolean): Result<String> =
        withContext(ioDispatcher) {
            runCatching {
                if (!isIdentityConfigured) {
                    throw SeatBackendException(
                        code = SeatBackendErrorCode.IDENTITY_NOT_CONFIGURED,
                        message = "Backend OAuth Web Client ID is not configured",
                    )
                }
                if (_currentAccount.value == null) {
                    throw SeatBackendException(
                        code = SeatBackendErrorCode.NOT_SIGNED_IN,
                        message = "Caregiver is not signed in",
                    )
                }

                if (!forceRefresh) {
                    val lastToken = GoogleSignIn.getLastSignedInAccount(appContext)?.idToken
                    if (!lastToken.isNullOrBlank()) {
                        return@runCatching lastToken
                    }
                }

                val silentAccount = try {
                    Tasks.await(buildClient().silentSignIn())
                } catch (e: Exception) {
                    throw SeatBackendException(
                        code = SeatBackendErrorCode.NOT_SIGNED_IN,
                        message = "Unable to refresh caregiver ID token; please sign in again",
                        cause = e,
                    )
                }
                val mapped = mapGoogleAccount(silentAccount)
                persistAccount(mapped)
                _currentAccount.value = mapped
                mapped.idToken?.takeIf { it.isNotBlank() }
                    ?: throw SeatBackendException(
                        code = SeatBackendErrorCode.NOT_SIGNED_IN,
                        message = "Signed-in Google account did not return an OIDC ID token",
                    )
            }
        }

    override suspend fun signOut(): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            clearPersistedAccount()
            _currentAccount.value = null
            if (isIdentityConfigured) {
                runCatching { Tasks.await(buildClient().signOut()) }
            }
            Unit
        }
    }

    private fun buildClient(): GoogleSignInClient {
        val gsoBuilder = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
        if (backendWebClientId.isNotBlank()) {
            gsoBuilder.requestIdToken(backendWebClientId)
        }
        return GoogleSignIn.getClient(appContext, gsoBuilder.build())
    }

    private fun mapGoogleAccount(account: GoogleSignInAccount): CaregiverAccount {
        val email = account.email?.trim()?.lowercase()
            ?: throw SeatBackendException(
                code = SeatBackendErrorCode.NOT_SIGNED_IN,
                message = "Google account is missing an email address",
            )
        val accountId = account.id?.takeIf { it.isNotBlank() } ?: email
        return CaregiverAccount(
            accountId = accountId,
            email = email,
            displayName = account.displayName,
            idToken = account.idToken,
        )
    }

    private fun loadPersistedAccount(): CaregiverAccount? {
        val email = prefs.getString(KEY_EMAIL, null)?.takeIf { it.isNotBlank() } ?: return null
        val accountId = prefs.getString(KEY_ACCOUNT_ID, null)?.takeIf { it.isNotBlank() } ?: email
        val displayName = prefs.getString(KEY_DISPLAY_NAME, null)
        return CaregiverAccount(
            accountId = accountId,
            email = email,
            displayName = displayName,
        )
    }

    private fun persistAccount(account: CaregiverAccount) {
        prefs.edit {
            putString(KEY_ACCOUNT_ID, account.accountId)
            putString(KEY_EMAIL, account.email)
            putString(KEY_DISPLAY_NAME, account.displayName)
        }
    }

    private fun clearPersistedAccount() {
        prefs.edit { clear() }
    }

    private companion object {
        const val PREFS_NAME = "myaac_caregiver_identity_prefs"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_EMAIL = "email"
        const val KEY_DISPLAY_NAME = "display_name"
    }
}
