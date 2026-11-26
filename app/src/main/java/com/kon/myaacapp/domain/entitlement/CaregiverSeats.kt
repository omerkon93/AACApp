package com.kon.myaacapp.domain.entitlement

import android.content.Intent
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class CaregiverAccount(
    val accountId: String,
    val email: String,
    val displayName: String? = null,
    val idToken: String? = null,
)

@Serializable
enum class CaregiverSeatRole {
    NONE,
    OWNER,
    INVITED_CAREGIVER,
}

@Serializable
enum class BackendSubscriptionStatus {
    NONE,
    ACTIVE,
    CANCELED_PENDING_EXPIRY,
    EXPIRED,
    REFUNDED,
    REVOKED,
}

@Serializable
enum class CaregiverInviteStatus {
    PENDING,
    ACTIVE,
    REMOVED,
}

@Serializable
data class InvitedCaregiverSeat(
    val email: String,
    val accountId: String? = null,
    val status: CaregiverInviteStatus = CaregiverInviteStatus.PENDING,
    val invitedAtEpochMs: Long = 0L,
    val acceptedAtEpochMs: Long? = null,
)

@Serializable
data class FamilySeatStatus(
    val hasBoardSharingEntitlement: Boolean = false,
    val role: CaregiverSeatRole = CaregiverSeatRole.NONE,
    val subscriptionStatus: BackendSubscriptionStatus = BackendSubscriptionStatus.NONE,
    val expiryTimeEpochMs: Long? = null,
    val isAutoRenewing: Boolean = false,
    val maxCaregiverSeats: Int = MAX_CAREGIVER_SEATS,
    val usedCaregiverSeats: Int = 0,
    val ownerEmail: String? = null,
    val invitedCaregiver: InvitedCaregiverSeat? = null,
) {
    companion object {
        const val MAX_CAREGIVER_SEATS = 2
    }
}

@Serializable
data class LinkPlayPurchaseRequest(
    val packageName: String,
    val productId: String,
    val purchaseToken: String,
    val orderId: String? = null,
)

enum class SeatBackendErrorCode {
    BACKEND_NOT_CONFIGURED,
    IDENTITY_NOT_CONFIGURED,
    NOT_SIGNED_IN,
    UNAUTHORIZED,
    SEAT_LIMIT_REACHED,
    NOT_SUBSCRIPTION_OWNER,
    SUBSCRIPTION_INACTIVE,
    PURCHASE_INVALID,
    PURCHASE_ALREADY_LINKED_TO_OTHER_OWNER,
    INVITE_NOT_FOUND,
    INVALID_EMAIL,
    NETWORK_ERROR,
    SERVER_ERROR,
}

class SeatBackendException(
    val code: SeatBackendErrorCode,
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause)

interface CaregiverIdentityProvider {
    val currentAccount: StateFlow<CaregiverAccount?>
    val isIdentityConfigured: Boolean

    fun getSignInIntent(): Intent?

    suspend fun handleSignInResult(data: Intent?): Result<CaregiverAccount>

    suspend fun getValidIdToken(forceRefresh: Boolean = false): Result<String>

    suspend fun signOut(): Result<Unit>
}

interface FamilySeatBackendClient {
    val isConfigured: Boolean

    suspend fun verifyAndLinkPlayPurchase(
        idToken: String,
        request: LinkPlayPurchaseRequest,
    ): Result<FamilySeatStatus>

    suspend fun fetchSeatStatus(
        idToken: String,
    ): Result<FamilySeatStatus>

    suspend fun claimInvitedSeat(
        idToken: String,
    ): Result<FamilySeatStatus>

    suspend fun inviteSecondCaregiver(
        idToken: String,
        email: String,
    ): Result<FamilySeatStatus>

    suspend fun replaceSecondCaregiver(
        idToken: String,
        newEmail: String,
    ): Result<FamilySeatStatus>

    suspend fun removeSecondCaregiver(
        idToken: String,
    ): Result<FamilySeatStatus>
}
