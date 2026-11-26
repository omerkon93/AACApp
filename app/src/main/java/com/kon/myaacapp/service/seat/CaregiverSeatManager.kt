package com.kon.myaacapp.service.seat

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.billing.PlayBillingFamilyEntitlementProvider
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.CaregiverAccount
import com.kon.myaacapp.domain.entitlement.CaregiverIdentityProvider
import com.kon.myaacapp.domain.entitlement.CaregiverSeatRole
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.FamilySeatBackendClient
import com.kon.myaacapp.domain.entitlement.FamilySeatStatus
import com.kon.myaacapp.domain.entitlement.FamilyUpgradeOutcome
import com.kon.myaacapp.domain.entitlement.SeatBackendErrorCode
import com.kon.myaacapp.domain.entitlement.SeatBackendException
import com.kon.myaacapp.domain.role.RoleSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class CaregiverSeatUiState(
    val signedInAccount: CaregiverAccount? = null,
    val seatStatus: FamilySeatStatus = FamilySeatStatus(),
    val isBackendConfigured: Boolean = false,
    val isIdentityConfigured: Boolean = false,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val lastErrorCode: SeatBackendErrorCode? = null,
) {
    val isOwner: Boolean
        get() = seatStatus.role == CaregiverSeatRole.OWNER && seatStatus.hasBoardSharingEntitlement

    val isInvitedCaregiver: Boolean
        get() = seatStatus.role == CaregiverSeatRole.INVITED_CAREGIVER && seatStatus.hasBoardSharingEntitlement
}

/**
 * Coordinates caregiver account sign-in, Play purchase linking via restore,
 * 2-caregiver seat management (invite / replace / remove), and server-verified
 * seat checks before board publication.
 */
class CaregiverSeatManager(
    private val context: Context,
    private val identityProvider: CaregiverIdentityProvider,
    private val backendClient: FamilySeatBackendClient,
    private val familyEntitlementProvider: FamilyEntitlementProvider,
    private val settingsRepository: SettingsRepository,
    private val roleSessionManager: RoleSessionManager,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    private val _state = MutableStateFlow(
        CaregiverSeatUiState(
            signedInAccount = identityProvider.currentAccount.value,
            isBackendConfigured = backendClient.isConfigured,
            isIdentityConfigured = identityProvider.isIdentityConfigured,
        ),
    )
    val state: StateFlow<CaregiverSeatUiState> = _state.asStateFlow()

    init {
        scope.launch(ioDispatcher) {
            identityProvider.currentAccount.collect { account ->
                _state.update {
                    it.copy(
                        signedInAccount = account,
                        isBackendConfigured = backendClient.isConfigured,
                        isIdentityConfigured = identityProvider.isIdentityConfigured,
                    )
                }
            }
        }
    }

    fun getSignInIntent(): Intent? {
        if (!roleSessionManager.isCaregiver) return null
        return identityProvider.getSignInIntent()
    }

    suspend fun handleSignInResult(data: Intent?): Result<CaregiverAccount> =
        withContext(ioDispatcher) {
            runCatching {
                roleSessionManager.requireCaregiver("caregiverSignIn")
                _state.update { it.copy(isBusy = true, errorMessage = null, lastErrorCode = null) }
                try {
                    val account = identityProvider.handleSignInResult(data).getOrThrow()
                    _state.update { it.copy(signedInAccount = account) }
                    if (backendClient.isConfigured) {
                        syncAfterSignInInternal()
                    } else {
                        val msg = resolveLocalizedString(
                            R.string.caregiver_seat_signed_in_backend_pending,
                            account.email,
                        )
                        _state.update { it.copy(statusMessage = msg, errorMessage = null) }
                    }
                    account
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    applyErrorState(t)
                    throw t
                } finally {
                    _state.update { it.copy(isBusy = false) }
                }
            }
        }

    suspend fun signOut(): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("caregiverSignOut")
            mutex.withLock {
                identityProvider.signOut().getOrThrow()
                (familyEntitlementProvider as? PlayBillingFamilyEntitlementProvider)
                    ?.handleCaregiverSignedOut()
                familyEntitlementProvider.refreshEntitlements()
                val signedOutMsg = resolveLocalizedString(R.string.caregiver_seat_signed_out)
                _state.update {
                    it.copy(
                        signedInAccount = null,
                        seatStatus = FamilySeatStatus(),
                        statusMessage = signedOutMsg,
                        errorMessage = null,
                        lastErrorCode = null,
                    )
                }
            }
        }
    }

    suspend fun restoreAndLinkPurchase(): Result<FamilySeatStatus> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("restoreAndLinkPurchase")
            mutex.withLock {
                _state.update { it.copy(isBusy = true, errorMessage = null, lastErrorCode = null) }
                try {
                    val outcome = familyEntitlementProvider.restoreFamilyPurchase()
                    if (backendClient.isConfigured && identityProvider.currentAccount.value != null) {
                        val idToken = identityProvider.getValidIdToken().getOrThrow()
                        val latestStatus = backendClient.fetchSeatStatus(idToken).getOrThrow()
                        applySeatStatus(latestStatus)
                        when {
                            latestStatus.hasBoardSharingEntitlement -> {
                                val msg = when (latestStatus.role) {
                                    CaregiverSeatRole.INVITED_CAREGIVER ->
                                        resolveLocalizedString(R.string.caregiver_seat_invited_active_status)
                                    else ->
                                        resolveLocalizedString(R.string.caregiver_seat_owner_active_status)
                                }
                                _state.update { it.copy(statusMessage = msg, errorMessage = null) }
                            }
                            outcome is FamilyUpgradeOutcome.Failed -> {
                                throw SeatBackendException(
                                    code = SeatBackendErrorCode.SUBSCRIPTION_INACTIVE,
                                    message = outcome.reason
                                        ?: resolveLocalizedString(R.string.caregiver_seat_no_active_entitlement),
                                )
                            }
                            else -> {
                                val noSubMsg = resolveLocalizedString(R.string.caregiver_seat_no_active_entitlement)
                                _state.update { it.copy(statusMessage = null, errorMessage = noSubMsg) }
                            }
                        }
                        latestStatus
                    } else {
                        val hasLocal = familyEntitlementProvider.currentEntitlement().hasFamilyEntitlement
                        FamilySeatStatus(
                            hasBoardSharingEntitlement = hasLocal,
                            role = if (hasLocal) CaregiverSeatRole.OWNER else CaregiverSeatRole.NONE,
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    applyErrorState(t)
                    throw t
                } finally {
                    _state.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    suspend fun refreshSeatStatus(): Result<FamilySeatStatus> = withContext(ioDispatcher) {
        runCatching {
            mutex.withLock {
                if (!backendClient.isConfigured) {
                    throw SeatBackendException(
                        code = SeatBackendErrorCode.BACKEND_NOT_CONFIGURED,
                        message = resolveLocalizedString(R.string.caregiver_seat_backend_not_configured),
                    )
                }
                val idToken = identityProvider.getValidIdToken().getOrThrow()
                val status = backendClient.fetchSeatStatus(idToken).getOrThrow()
                applySeatStatus(status)
                status
            }
        }
    }

    suspend fun claimInvitedSeat(): Result<FamilySeatStatus> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("claimInvitedSeat")
            mutex.withLock {
                _state.update { it.copy(isBusy = true, errorMessage = null, lastErrorCode = null) }
                try {
                    ensureBackendConfigured()
                    val idToken = identityProvider.getValidIdToken().getOrThrow()
                    val status = backendClient.claimInvitedSeat(idToken).getOrThrow()
                    applySeatStatus(status)
                    val msg = if (status.hasBoardSharingEntitlement) {
                        resolveLocalizedString(R.string.caregiver_seat_invited_active_status)
                    } else {
                        resolveLocalizedString(R.string.caregiver_seat_no_active_entitlement)
                    }
                    _state.update { it.copy(statusMessage = msg, errorMessage = null) }
                    status
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    applyErrorState(t)
                    throw t
                } finally {
                    _state.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    suspend fun inviteSecondCaregiver(rawEmail: String): Result<FamilySeatStatus> =
        withContext(ioDispatcher) {
            runCatching {
                roleSessionManager.requireCaregiver("inviteSecondCaregiver")
                val email = normalizeAndValidateEmail(rawEmail)
                mutex.withLock {
                    _state.update { it.copy(isBusy = true, errorMessage = null, lastErrorCode = null) }
                    try {
                        ensureBackendConfigured()
                        val idToken = identityProvider.getValidIdToken().getOrThrow()
                        val updated = backendClient.inviteSecondCaregiver(idToken, email).getOrThrow()
                        applySeatStatus(updated)
                        val msg = resolveLocalizedString(R.string.caregiver_seat_invite_sent, email)
                        _state.update { it.copy(statusMessage = msg, errorMessage = null) }
                        updated
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        applyErrorState(t)
                        throw t
                    } finally {
                        _state.update { it.copy(isBusy = false) }
                    }
                }
            }
        }

    suspend fun replaceSecondCaregiver(rawEmail: String): Result<FamilySeatStatus> =
        withContext(ioDispatcher) {
            runCatching {
                roleSessionManager.requireCaregiver("replaceSecondCaregiver")
                val email = normalizeAndValidateEmail(rawEmail)
                mutex.withLock {
                    _state.update { it.copy(isBusy = true, errorMessage = null, lastErrorCode = null) }
                    try {
                        ensureBackendConfigured()
                        val idToken = identityProvider.getValidIdToken().getOrThrow()
                        val updated = backendClient.replaceSecondCaregiver(idToken, email).getOrThrow()
                        applySeatStatus(updated)
                        val msg = resolveLocalizedString(R.string.caregiver_seat_replaced, email)
                        _state.update { it.copy(statusMessage = msg, errorMessage = null) }
                        updated
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        applyErrorState(t)
                        throw t
                    } finally {
                        _state.update { it.copy(isBusy = false) }
                    }
                }
            }
        }

    suspend fun removeSecondCaregiver(): Result<FamilySeatStatus> =
        withContext(ioDispatcher) {
            runCatching {
                roleSessionManager.requireCaregiver("removeSecondCaregiver")
                mutex.withLock {
                    _state.update { it.copy(isBusy = true, errorMessage = null, lastErrorCode = null) }
                    try {
                        ensureBackendConfigured()
                        val idToken = identityProvider.getValidIdToken().getOrThrow()
                        val updated = backendClient.removeSecondCaregiver(idToken).getOrThrow()
                        applySeatStatus(updated)
                        val msg = resolveLocalizedString(R.string.caregiver_seat_removed)
                        _state.update { it.copy(statusMessage = msg, errorMessage = null) }
                        updated
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        applyErrorState(t)
                        throw t
                    } finally {
                        _state.update { it.copy(isBusy = false) }
                    }
                }
            }
        }

    /**
     * Verifies caregiver role and active Family Plus entitlement (including live backend
     * revocation/expiry check when a backend is configured) before publishing a board.
     */
    suspend fun verifyEntitledForBoardSharing(operation: String): Result<Unit> =
        withContext(ioDispatcher) {
            runCatching {
                roleSessionManager.requireCaregiver(operation)

                if (backendClient.isConfigured && identityProvider.currentAccount.value != null) {
                    val refreshed = refreshSeatStatus()
                    if (refreshed.isSuccess) {
                        val seatStatus = refreshed.getOrThrow()
                        if (!seatStatus.hasBoardSharingEntitlement) {
                            throw SeatBackendException(
                                code = SeatBackendErrorCode.SUBSCRIPTION_INACTIVE,
                                message = resolveLocalizedString(R.string.caregiver_seat_access_revoked),
                            )
                        }
                    } else {
                        val err = refreshed.exceptionOrNull()
                        if (err is SeatBackendException &&
                            err.code != SeatBackendErrorCode.NETWORK_ERROR &&
                            err.code != SeatBackendErrorCode.SERVER_ERROR
                        ) {
                            throw err
                        }
                    }
                }

                if (!familyEntitlementProvider.currentEntitlement().hasFamilyEntitlement) {
                    throw IllegalStateException(
                        resolveLocalizedString(R.string.board_sharing_family_required),
                    )
                }
            }
        }

    private suspend fun syncAfterSignInInternal() {
        val outcome = familyEntitlementProvider.restoreFamilyPurchase()
        val idToken = identityProvider.getValidIdToken().getOrNull()
        if (idToken != null) {
            val status = backendClient.fetchSeatStatus(idToken).getOrNull()
            if (status != null) {
                applySeatStatus(status)
                if (status.hasBoardSharingEntitlement) {
                    val msg = when (status.role) {
                        CaregiverSeatRole.INVITED_CAREGIVER ->
                            resolveLocalizedString(R.string.caregiver_seat_invited_active_status)
                        else ->
                            resolveLocalizedString(R.string.caregiver_seat_owner_active_status)
                    }
                    _state.update { it.copy(statusMessage = msg, errorMessage = null) }
                    return
                }
            }
        }
        if (outcome is FamilyUpgradeOutcome.Activated) {
            val msg = resolveLocalizedString(R.string.caregiver_seat_owner_active_status)
            _state.update { it.copy(statusMessage = msg, errorMessage = null) }
        } else {
            val msg = resolveLocalizedString(R.string.caregiver_seat_signed_in_no_seat)
            _state.update { it.copy(statusMessage = msg, errorMessage = null) }
        }
    }

    private suspend fun applySeatStatus(status: FamilySeatStatus) {
        (familyEntitlementProvider as? PlayBillingFamilyEntitlementProvider)
            ?.applyVerifiedSeatStatus(status)
        _state.update {
            it.copy(
                seatStatus = status,
                isBackendConfigured = backendClient.isConfigured,
                isIdentityConfigured = identityProvider.isIdentityConfigured,
            )
        }
    }

    private suspend fun ensureBackendConfigured() {
        if (!backendClient.isConfigured) {
            throw SeatBackendException(
                code = SeatBackendErrorCode.BACKEND_NOT_CONFIGURED,
                message = resolveLocalizedString(R.string.caregiver_seat_backend_not_configured),
            )
        }
    }

    private suspend fun normalizeAndValidateEmail(rawEmail: String): String {
        val normalized = rawEmail.trim().lowercase()
        if (normalized.isEmpty() || !EMAIL_REGEX.matches(normalized)) {
            throw SeatBackendException(
                code = SeatBackendErrorCode.INVALID_EMAIL,
                message = resolveLocalizedString(R.string.caregiver_seat_invalid_email),
            )
        }
        return normalized
    }

    private suspend fun applyErrorState(throwable: Throwable) {
        val code = (throwable as? SeatBackendException)?.code
        val localized = when (code) {
            SeatBackendErrorCode.BACKEND_NOT_CONFIGURED ->
                resolveLocalizedString(R.string.caregiver_seat_backend_not_configured)
            SeatBackendErrorCode.IDENTITY_NOT_CONFIGURED ->
                resolveLocalizedString(R.string.caregiver_seat_identity_not_configured)
            SeatBackendErrorCode.NOT_SIGNED_IN ->
                resolveLocalizedString(R.string.caregiver_seat_sign_in_required)
            SeatBackendErrorCode.SEAT_LIMIT_REACHED ->
                resolveLocalizedString(R.string.caregiver_seat_limit_reached)
            SeatBackendErrorCode.NOT_SUBSCRIPTION_OWNER ->
                resolveLocalizedString(R.string.caregiver_seat_owner_only)
            SeatBackendErrorCode.SUBSCRIPTION_INACTIVE ->
                resolveLocalizedString(R.string.caregiver_seat_access_revoked)
            SeatBackendErrorCode.INVITE_NOT_FOUND ->
                resolveLocalizedString(R.string.caregiver_seat_invite_not_found)
            SeatBackendErrorCode.INVALID_EMAIL ->
                resolveLocalizedString(R.string.caregiver_seat_invalid_email)
            else -> throwable.message ?: resolveLocalizedString(R.string.caregiver_seat_generic_error)
        }
        _state.update {
            it.copy(
                errorMessage = localized,
                statusMessage = null,
                lastErrorCode = code,
            )
        }
    }

    private suspend fun resolveLocalizedString(@StringRes resId: Int, vararg formatArgs: Any): String {
        return runCatching {
            val interfaceLang = settingsRepository.interfaceLanguageCodeFlow.first()
            val localizedContext = LocaleHelper.createLocalizedContext(context, interfaceLang)
            if (formatArgs.isEmpty()) {
                localizedContext.getString(resId)
            } else {
                localizedContext.getString(resId, *formatArgs)
            }
        }.getOrNull() ?: runCatching {
            if (formatArgs.isEmpty()) context.getString(resId) else context.getString(resId, *formatArgs)
        }.getOrNull() ?: "Caregiver Seat"
    }

    private companion object {
        val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    }
}
