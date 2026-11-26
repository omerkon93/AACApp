package com.kon.myaacapp

import android.content.Context
import android.content.Intent
import android.content.res.AssetManager
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.android.billingclient.api.BillingClient
import com.kon.myaacapp.data.billing.CachedFamilyEntitlement
import com.kon.myaacapp.data.billing.FamilyEntitlementCache
import com.kon.myaacapp.data.billing.GatewayBillingResult
import com.kon.myaacapp.data.billing.GatewayProductOffer
import com.kon.myaacapp.data.billing.GatewayPurchase
import com.kon.myaacapp.data.billing.GatewayPurchaseState
import com.kon.myaacapp.data.billing.PlayBillingFamilyEntitlementProvider
import com.kon.myaacapp.data.billing.PlayBillingGateway
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.local.dao.AACTileDao
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.BackendSubscriptionStatus
import com.kon.myaacapp.domain.entitlement.CaregiverAccount
import com.kon.myaacapp.domain.entitlement.CaregiverIdentityProvider
import com.kon.myaacapp.domain.entitlement.CaregiverInviteStatus
import com.kon.myaacapp.domain.entitlement.CaregiverSeatRole
import com.kon.myaacapp.domain.entitlement.FamilySeatBackendClient
import com.kon.myaacapp.domain.entitlement.FamilySeatStatus
import com.kon.myaacapp.domain.entitlement.InvitedCaregiverSeat
import com.kon.myaacapp.domain.entitlement.LinkPlayPurchaseRequest
import com.kon.myaacapp.domain.entitlement.ProfilePlanTier
import com.kon.myaacapp.domain.entitlement.SeatBackendErrorCode
import com.kon.myaacapp.domain.entitlement.SeatBackendException
import com.kon.myaacapp.domain.model.TileLayoutState
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.role.AppActorRole
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.ScopedProfilePackageService
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import com.kon.myaacapp.service.seat.CaregiverSeatManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

/**
 * Verifies Milestone 2 caregiver seat & server-verified entitlement workflows.
 * All fake identity and backend seat implementations live strictly in test code (`src/test`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CaregiverSeatEntitlementTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Test
    fun ownerLinksPurchaseAndInvitesSecondCaregiver_secondCaregiverClaimsViaRestoreAndPublishesBoard() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val backend = InMemoryVerifiedSeatServer()
                val sharedCloud = InMemoryCloudFiles()
                val folderUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/SharedAAC")

                // Caregiver 1 (Subscription Owner)
                val ownerDevice = createCaregiverDevice(
                    name = "owner_dev",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = "play_sub_token_owner_1",
                )
                ownerDevice.signInAs("sub_owner_1", "parent1@example.com")

                val linkStatus = ownerDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                assertTrue(linkStatus.hasBoardSharingEntitlement)
                assertEquals(CaregiverSeatRole.OWNER, linkStatus.role)
                assertEquals(1, linkStatus.usedCaregiverSeats)
                assertEquals(ProfilePlanTier.FAMILY, ownerDevice.entitlementProvider.currentEntitlement().tier)
                assertTrue(ownerDevice.entitlementProvider.currentEntitlement().isServerVerified)

                // Owner invites second caregiver
                val afterInvite = ownerDevice.seatManager
                    .inviteSecondCaregiver("parent2@example.com")
                    .getOrThrow()
                assertEquals(2, afterInvite.usedCaregiverSeats)
                assertEquals("parent2@example.com", afterInvite.invitedCaregiver?.email)
                assertEquals(CaregiverInviteStatus.PENDING, afterInvite.invitedCaregiver?.status)

                // Caregiver 2 signs in on their own device with NO local Play purchase
                val secondDevice = createCaregiverDevice(
                    name = "invited_dev",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = null,
                )
                assertFalse(secondDevice.entitlementProvider.currentEntitlement().hasFamilyEntitlement)

                secondDevice.signInAs("sub_parent_2", "parent2@example.com")
                // Restore-purchase flow links/claims the invited caregiver seat!
                val claimedStatus = secondDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                assertTrue(claimedStatus.hasBoardSharingEntitlement)
                assertEquals(CaregiverSeatRole.INVITED_CAREGIVER, claimedStatus.role)
                assertEquals(2, claimedStatus.usedCaregiverSeats)
                assertEquals(ProfilePlanTier.FAMILY, secondDevice.entitlementProvider.currentEntitlement().tier)
                assertEquals(
                    CaregiverSeatRole.INVITED_CAREGIVER,
                    secondDevice.entitlementProvider.currentEntitlement().caregiverSeatRole,
                )

                // Invited caregiver connects shared folder and publishes a board!
                secondDevice.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()
                secondDevice.seedProfile("child_board_1", "Lior")

                val publication = secondDevice.boardSharingManager.publishBoard("child_board_1").getOrThrow()
                assertEquals(1L, publication.revision)
                assertEquals("INVITED_CAREGIVER", publication.publisherRole)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun thirdCaregiverSeatIsRejected_forOwnerInviteAndUninvitedClaim() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val backend = InMemoryVerifiedSeatServer()
                val sharedCloud = InMemoryCloudFiles()

                val ownerDevice = createCaregiverDevice(
                    name = "owner_cap",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = "play_sub_token_cap",
                )
                ownerDevice.signInAs("sub_owner", "owner@example.com")
                ownerDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                ownerDevice.seatManager.inviteSecondCaregiver("second@example.com").getOrThrow()

                // Attempting to invite a 3rd caregiver while 2nd seat is occupied -> SEAT_LIMIT_REACHED
                val thirdInviteResult = ownerDevice.seatManager.inviteSecondCaregiver("third@example.com")
                assertTrue(thirdInviteResult.isFailure)
                val seatErr = thirdInviteResult.exceptionOrNull() as? SeatBackendException
                assertEquals(SeatBackendErrorCode.SEAT_LIMIT_REACHED, seatErr?.code)

                // Uninvited 3rd caregiver signs in and runs restore / claim -> stays FREE and cannot publish
                val thirdDevice = createCaregiverDevice(
                    name = "third_dev",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = null,
                )
                thirdDevice.signInAs("sub_third", "third@example.com")
                val thirdRestoreStatus = thirdDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                assertFalse(thirdRestoreStatus.hasBoardSharingEntitlement)
                assertEquals(CaregiverSeatRole.NONE, thirdRestoreStatus.role)

                val thirdClaimAttempt = thirdDevice.seatManager.claimInvitedSeat()
                assertTrue(thirdClaimAttempt.isFailure)
                assertEquals(
                    SeatBackendErrorCode.INVITE_NOT_FOUND,
                    (thirdClaimAttempt.exceptionOrNull() as? SeatBackendException)?.code,
                )
                assertEquals(ProfilePlanTier.FREE, thirdDevice.entitlementProvider.currentEntitlement().tier)

                thirdDevice.seedProfile("child_board_1", "Lior")
                assertTrue(thirdDevice.boardSharingManager.publishBoard("child_board_1").isFailure)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun removingOrReplacingSecondCaregiver_revokesRemovedCaregiverAccessAndAllowsReplacement() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val backend = InMemoryVerifiedSeatServer()
                val sharedCloud = InMemoryCloudFiles()
                val folderUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/SharedAAC")

                val ownerDevice = createCaregiverDevice(
                    name = "owner_rev",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = "play_sub_token_rev",
                )
                ownerDevice.signInAs("sub_owner", "owner@example.com")
                ownerDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                ownerDevice.seatManager.inviteSecondCaregiver("second@example.com").getOrThrow()

                val secondDevice = createCaregiverDevice(
                    name = "second_rev",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = null,
                )
                secondDevice.signInAs("sub_second", "second@example.com")
                secondDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                secondDevice.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()
                secondDevice.seedProfile("child_board_1", "Lior")
                assertTrue(secondDevice.boardSharingManager.publishBoard("child_board_1").isSuccess)

                // Owner removes second caregiver -> second caregiver's publishBoard & refresh revoke access immediately
                val afterRemove = ownerDevice.seatManager.removeSecondCaregiver().getOrThrow()
                assertEquals(1, afterRemove.usedCaregiverSeats)

                val blockedPublish = secondDevice.boardSharingManager.publishBoard("child_board_1")
                assertTrue("Removed caregiver must not be allowed to publish", blockedPublish.isFailure)
                assertEquals(ProfilePlanTier.FREE, secondDevice.entitlementProvider.currentEntitlement().tier)
                assertEquals(
                    CaregiverSeatRole.NONE,
                    secondDevice.entitlementProvider.currentEntitlement().caregiverSeatRole,
                )

                // Owner invites a replacement caregiver via replaceSecondCaregiver (or inviteSecondCaregiver)
                ownerDevice.seatManager.inviteSecondCaregiver("second@example.com").getOrThrow()
                val afterReplace = ownerDevice.seatManager
                    .replaceSecondCaregiver("grandma@example.com")
                    .getOrThrow()
                assertEquals("grandma@example.com", afterReplace.invitedCaregiver?.email)
                assertEquals(2, afterReplace.usedCaregiverSeats)

                // Previous second caregiver still rejected
                assertTrue(secondDevice.seatManager.claimInvitedSeat().isFailure)

                // Replacement caregiver claims seat 2 and gains access
                val grandmaDevice = createCaregiverDevice(
                    name = "grandma_dev",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = null,
                )
                grandmaDevice.signInAs("sub_grandma", "grandma@example.com")
                val grandmaStatus = grandmaDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                assertTrue(grandmaStatus.hasBoardSharingEntitlement)
                assertEquals(CaregiverSeatRole.INVITED_CAREGIVER, grandmaStatus.role)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun subscriptionExpiryAndRefund_revokeAccessForBothOwnerAndInvitedCaregiver() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val backend = InMemoryVerifiedSeatServer()
                val sharedCloud = InMemoryCloudFiles()
                val folderUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/SharedAAC")

                val ownerDevice = createCaregiverDevice(
                    name = "owner_exp",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = "play_sub_token_exp",
                )
                ownerDevice.signInAs("sub_owner", "owner@example.com")
                ownerDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                ownerDevice.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()
                ownerDevice.seedProfile("child_board_1", "Lior")
                ownerDevice.seatManager.inviteSecondCaregiver("second@example.com").getOrThrow()

                val secondDevice = createCaregiverDevice(
                    name = "second_exp",
                    backend = backend,
                    cloud = sharedCloud,
                    scope = scope,
                    ownedPlayPurchaseToken = null,
                )
                secondDevice.signInAs("sub_second", "second@example.com")
                secondDevice.seatManager.restoreAndLinkPurchase().getOrThrow()
                secondDevice.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()
                secondDevice.seedProfile("child_board_1", "Lior")

                // 1. Simulate backend RTDN subscription EXPIRY
                backend.updateSubscriptionStatus(BackendSubscriptionStatus.EXPIRED)

                ownerDevice.entitlementProvider.refreshEntitlements()
                secondDevice.entitlementProvider.refreshEntitlements()

                assertEquals(ProfilePlanTier.FREE, ownerDevice.entitlementProvider.currentEntitlement().tier)
                assertEquals(ProfilePlanTier.FREE, secondDevice.entitlementProvider.currentEntitlement().tier)
                assertTrue(ownerDevice.boardSharingManager.publishBoard("child_board_1").isFailure)
                assertTrue(secondDevice.boardSharingManager.publishBoard("child_board_1").isFailure)

                // 2. Renew subscription -> both recover access; then simulate REFUND -> both immediately revoked!
                backend.updateSubscriptionStatus(BackendSubscriptionStatus.ACTIVE)
                ownerDevice.entitlementProvider.refreshEntitlements()
                secondDevice.entitlementProvider.refreshEntitlements()
                assertEquals(ProfilePlanTier.FAMILY, ownerDevice.entitlementProvider.currentEntitlement().tier)
                assertEquals(ProfilePlanTier.FAMILY, secondDevice.entitlementProvider.currentEntitlement().tier)

                backend.updateSubscriptionStatus(BackendSubscriptionStatus.REFUNDED)
                assertTrue(ownerDevice.boardSharingManager.publishBoard("child_board_1").isFailure)
                assertTrue(secondDevice.boardSharingManager.publishBoard("child_board_1").isFailure)
                assertEquals(ProfilePlanTier.FREE, ownerDevice.entitlementProvider.currentEntitlement().tier)
                assertEquals(ProfilePlanTier.FREE, secondDevice.entitlementProvider.currentEntitlement().tier)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun productionBackendClient_remainsUnconfiguredByDefaultWithZeroMockEntitlements() {
        val defaultProdClient = com.kon.myaacapp.data.billing.HttpFamilySeatBackendClient(
            baseUrl = BuildConfig.FAMILY_SEAT_BACKEND_URL,
        )
        assertFalse(defaultProdClient.isConfigured)
    }

    private suspend fun createCaregiverDevice(
        name: String,
        backend: InMemoryVerifiedSeatServer,
        cloud: InMemoryCloudFiles,
        scope: CoroutineScope,
        ownedPlayPurchaseToken: String?,
    ): CaregiverDeviceHarness {
        val filesDir = tempFolder.newFolder("${name}_files")
        val cacheDir = tempFolder.newFolder("${name}_cache")
        val context = mock(Context::class.java)
        val assetManager = mock(AssetManager::class.java)
        whenever(context.filesDir).thenReturn(filesDir)
        whenever(context.cacheDir).thenReturn(cacheDir)
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.assets).thenReturn(assetManager)
        whenever(context.getString(anyInt())).thenReturn("Localized")

        val assetBytes = resolveAssetFile("initial_data.zip").readBytes()
        doAnswer { ByteArrayInputStream(assetBytes) }.whenever(assetManager).open(anyString())

        val settingsRepository = SettingsRepository(context, InMemoryDataStore())
        val roleSessionManager = RoleSessionManager(initialRole = AppActorRole.CAREGIVER)
        val identityProvider = FakeTestIdentityProvider(backend)
        val backendClient = FakeTestSeatBackendClient(backend)

        val gateway = FakeBillingGateway(
            ownedPurchases = if (ownedPlayPurchaseToken != null) {
                listOf(
                    GatewayPurchase(
                        orderId = "GPA.999",
                        packageName = PKG,
                        products = listOf(PRODUCT_ID),
                        purchaseToken = ownedPlayPurchaseToken,
                        purchaseState = GatewayPurchaseState.PURCHASED,
                        isAcknowledged = true,
                        isAutoRenewing = true,
                    ),
                )
            } else {
                emptyList()
            },
        )
        val entitlementCache = InMemoryEntitlementCache()
        val entitlementProvider = PlayBillingFamilyEntitlementProvider(
            appPackageName = PKG,
            productId = PRODUCT_ID,
            preferredBasePlanId = "",
            isProfileCapEnforced = true,
            gateway = gateway,
            cache = entitlementCache,
            scope = scope,
            settingsRepository = settingsRepository,
            identityProvider = identityProvider,
            seatBackendClient = backendClient,
            retryDelayMsProvider = { 0L },
        )

        val seatManager = CaregiverSeatManager(
            context = context,
            identityProvider = identityProvider,
            backendClient = backendClient,
            familyEntitlementProvider = entitlementProvider,
            settingsRepository = settingsRepository,
            roleSessionManager = roleSessionManager,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val dao = mock(AACTileDao::class.java)
        whenever(dao.getAllTilesSync()).thenReturn(emptyList())
        val database = mock(AACDatabase::class.java)
        whenever(database.aacTileDao()).thenReturn(dao)

        val profileRepository = ProfileRepository(
            context = context,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlementProvider,
        ).also { it.reload() }

        val aacRepository = AACRepository(
            aacTileDao = dao,
            context = context,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
        ).also { it.reload() }

        val backupService = BackupService(context, aacRepository, database, settingsRepository)
        val autoBackupManager = AutomaticBackupManager(
            context = context,
            backupService = backupService,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlementProvider,
        )
        val storageClient = SimpleCloudStorageClient(cloud)
        val uriParser: (String) -> Uri = { raw -> mockTreeUri(raw) }

        val sharedFolderBackupManager = SharedFolderBackupManager(
            context = context,
            storageClient = storageClient,
            automaticBackupManager = autoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlementProvider,
            roleSessionManager = roleSessionManager,
            ioDispatcher = Dispatchers.Unconfined,
            uriParser = uriParser,
        )

        val scopedService = ScopedProfilePackageService(
            context = context,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            database = database,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val boardSharingManager = BoardSharingManager(
            context = context,
            storageClient = storageClient,
            scopedProfilePackageService = scopedService,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
            familyEntitlementProvider = entitlementProvider,
            roleSessionManager = roleSessionManager,
            caregiverSeatManager = seatManager,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            uriParser = uriParser,
        )

        return CaregiverDeviceHarness(
            filesDir = filesDir,
            identityProvider = identityProvider,
            entitlementProvider = entitlementProvider,
            seatManager = seatManager,
            profileRepository = profileRepository,
            sharedFolderBackupManager = sharedFolderBackupManager,
            boardSharingManager = boardSharingManager,
        )
    }

    private inner class CaregiverDeviceHarness(
        val filesDir: File,
        val identityProvider: FakeTestIdentityProvider,
        val entitlementProvider: PlayBillingFamilyEntitlementProvider,
        val seatManager: CaregiverSeatManager,
        val profileRepository: ProfileRepository,
        val sharedFolderBackupManager: SharedFolderBackupManager,
        val boardSharingManager: BoardSharingManager,
    ) {
        suspend fun signInAs(accountId: String, email: String) {
            identityProvider.stageNextSignIn(accountId, email)
            seatManager.handleSignInResult(mock(Intent::class.java)).getOrThrow()
        }

        suspend fun seedProfile(profileId: String, name: String) {
            val profile = UserProfile(
                profileId = profileId,
                profileName = name,
                activeLanguageCode = "he",
                layout = mapOf("0" to TileLayoutState(tileId = "water", cellIndex = 0)),
            )
            val file = File(filesDir, "profiles/profile_$profileId.json")
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(profile), Charsets.UTF_8)
            profileRepository.reload()
        }
    }

    /**
     * Test-only in-memory reference model of the backend contract documented in
     * `docs/FAMILY_PLUS_BACKEND_SPEC.md`.
     */
    private class InMemoryVerifiedSeatServer {
        private data class TokenPrincipal(val sub: String, val email: String)

        private val tokens = mutableMapOf<String, TokenPrincipal>()
        private var ownerSub: String? = null
        private var ownerEmail: String? = null
        private var linkedPurchaseToken: String? = null
        private var subscriptionStatus: BackendSubscriptionStatus = BackendSubscriptionStatus.NONE
        private var invitedSeat: InvitedCaregiverSeat? = null

        fun issueIdToken(sub: String, email: String): String {
            val token = "oidc_tok_${sub}_${email.lowercase()}"
            tokens[token] = TokenPrincipal(sub, email.lowercase())
            return token
        }

        fun updateSubscriptionStatus(newStatus: BackendSubscriptionStatus) {
            subscriptionStatus = newStatus
        }

        private fun authenticate(idToken: String): TokenPrincipal {
            return tokens[idToken] ?: throw SeatBackendException(
                code = SeatBackendErrorCode.UNAUTHORIZED,
                message = "Invalid OIDC token",
            )
        }

        private fun isSubActive(): Boolean {
            return subscriptionStatus == BackendSubscriptionStatus.ACTIVE ||
                subscriptionStatus == BackendSubscriptionStatus.CANCELED_PENDING_EXPIRY
        }

        fun linkPurchase(idToken: String, request: LinkPlayPurchaseRequest): FamilySeatStatus {
            val caller = authenticate(idToken)
            if (request.packageName != PKG || request.productId != PRODUCT_ID || request.purchaseToken.isBlank()) {
                throw SeatBackendException(SeatBackendErrorCode.PURCHASE_INVALID, "Invalid Play purchase")
            }
            if (linkedPurchaseToken == request.purchaseToken && ownerSub != null && ownerSub != caller.sub) {
                throw SeatBackendException(
                    SeatBackendErrorCode.PURCHASE_ALREADY_LINKED_TO_OTHER_OWNER,
                    "Purchase already linked to another owner",
                )
            }
            ownerSub = caller.sub
            ownerEmail = caller.email
            linkedPurchaseToken = request.purchaseToken
            if (subscriptionStatus == BackendSubscriptionStatus.NONE) {
                subscriptionStatus = BackendSubscriptionStatus.ACTIVE
            }
            return statusForCaller(caller)
        }

        fun status(idToken: String): FamilySeatStatus {
            val caller = authenticate(idToken)
            // Auto-claim pending invite on status check if matching email & active subscription
            val currentInvite = invitedSeat
            if (isSubActive() &&
                currentInvite != null &&
                currentInvite.status == CaregiverInviteStatus.PENDING &&
                currentInvite.email == caller.email
            ) {
                invitedSeat = currentInvite.copy(
                    accountId = caller.sub,
                    status = CaregiverInviteStatus.ACTIVE,
                    acceptedAtEpochMs = 1_000L,
                )
            }
            return statusForCaller(caller)
        }

        fun claimInvite(idToken: String): FamilySeatStatus {
            val caller = authenticate(idToken)
            if (!isSubActive()) {
                throw SeatBackendException(SeatBackendErrorCode.SUBSCRIPTION_INACTIVE, "Subscription inactive")
            }
            val currentInvite = invitedSeat
            if (currentInvite == null ||
                currentInvite.status == CaregiverInviteStatus.REMOVED ||
                (currentInvite.accountId != null && currentInvite.accountId != caller.sub) ||
                (currentInvite.accountId == null && currentInvite.email != caller.email)
            ) {
                throw SeatBackendException(SeatBackendErrorCode.INVITE_NOT_FOUND, "No invite for ${caller.email}")
            }
            invitedSeat = currentInvite.copy(
                accountId = caller.sub,
                status = CaregiverInviteStatus.ACTIVE,
                acceptedAtEpochMs = 1_000L,
            )
            return statusForCaller(caller)
        }

        fun invite(idToken: String, email: String): FamilySeatStatus {
            val caller = authenticate(idToken)
            requireOwnerWithActiveSub(caller)
            val normalized = email.trim().lowercase()
            if (normalized == caller.email) {
                throw SeatBackendException(SeatBackendErrorCode.INVALID_EMAIL, "Cannot invite owner")
            }
            val existing = invitedSeat
            if (existing != null && existing.status != CaregiverInviteStatus.REMOVED) {
                throw SeatBackendException(
                    SeatBackendErrorCode.SEAT_LIMIT_REACHED,
                    "2 caregiver seats already in use",
                )
            }
            invitedSeat = InvitedCaregiverSeat(
                email = normalized,
                status = CaregiverInviteStatus.PENDING,
                invitedAtEpochMs = 1_000L,
            )
            return statusForCaller(caller)
        }

        fun replace(idToken: String, newEmail: String): FamilySeatStatus {
            val caller = authenticate(idToken)
            requireOwnerWithActiveSub(caller)
            val normalized = newEmail.trim().lowercase()
            invitedSeat = InvitedCaregiverSeat(
                email = normalized,
                accountId = null,
                status = CaregiverInviteStatus.PENDING,
                invitedAtEpochMs = 2_000L,
            )
            return statusForCaller(caller)
        }

        fun remove(idToken: String): FamilySeatStatus {
            val caller = authenticate(idToken)
            if (caller.sub != ownerSub) {
                throw SeatBackendException(SeatBackendErrorCode.NOT_SUBSCRIPTION_OWNER, "Owner only")
            }
            invitedSeat = invitedSeat?.copy(status = CaregiverInviteStatus.REMOVED)
            return statusForCaller(caller)
        }

        private fun requireOwnerWithActiveSub(caller: TokenPrincipal) {
            if (caller.sub != ownerSub) {
                throw SeatBackendException(SeatBackendErrorCode.NOT_SUBSCRIPTION_OWNER, "Owner only")
            }
            if (!isSubActive()) {
                throw SeatBackendException(SeatBackendErrorCode.SUBSCRIPTION_INACTIVE, "Subscription inactive")
            }
        }

        private fun statusForCaller(caller: TokenPrincipal): FamilySeatStatus {
            val active = isSubActive()
            val invite = invitedSeat?.takeIf { it.status != CaregiverInviteStatus.REMOVED }
            val usedSeats = when {
                !active || ownerSub == null -> 0
                invite != null -> 2
                else -> 1
            }
            val role = when {
                caller.sub == ownerSub && active -> CaregiverSeatRole.OWNER
                invite != null &&
                    active &&
                    (invite.accountId == caller.sub ||
                        (invite.accountId == null && invite.email == caller.email)) ->
                    CaregiverSeatRole.INVITED_CAREGIVER
                else -> CaregiverSeatRole.NONE
            }
            return FamilySeatStatus(
                hasBoardSharingEntitlement = role != CaregiverSeatRole.NONE && active,
                role = role,
                subscriptionStatus = subscriptionStatus,
                isAutoRenewing = subscriptionStatus == BackendSubscriptionStatus.ACTIVE,
                maxCaregiverSeats = FamilySeatStatus.MAX_CAREGIVER_SEATS,
                usedCaregiverSeats = usedSeats,
                ownerEmail = ownerEmail,
                invitedCaregiver = if (caller.sub == ownerSub) invite else null,
            )
        }
    }

    private class FakeTestIdentityProvider(
        private val server: InMemoryVerifiedSeatServer,
    ) : CaregiverIdentityProvider {
        private val _currentAccount = MutableStateFlow<CaregiverAccount?>(null)
        override val currentAccount: StateFlow<CaregiverAccount?> = _currentAccount.asStateFlow()
        override val isIdentityConfigured: Boolean = true

        private var stagedAccount: CaregiverAccount? = null

        fun stageNextSignIn(sub: String, email: String) {
            val token = server.issueIdToken(sub, email)
            stagedAccount = CaregiverAccount(accountId = sub, email = email, idToken = token)
        }

        override fun getSignInIntent(): Intent = mock(Intent::class.java)

        override suspend fun handleSignInResult(data: Intent?): Result<CaregiverAccount> = runCatching {
            val acc = stagedAccount ?: error("No staged sign-in account")
            _currentAccount.value = acc
            acc
        }

        override suspend fun getValidIdToken(forceRefresh: Boolean): Result<String> = runCatching {
            _currentAccount.value?.idToken
                ?: throw SeatBackendException(SeatBackendErrorCode.NOT_SIGNED_IN, "Not signed in")
        }

        override suspend fun signOut(): Result<Unit> = runCatching {
            _currentAccount.value = null
        }
    }

    private class FakeTestSeatBackendClient(
        private val server: InMemoryVerifiedSeatServer,
    ) : FamilySeatBackendClient {
        override val isConfigured: Boolean = true

        override suspend fun verifyAndLinkPlayPurchase(
            idToken: String,
            request: LinkPlayPurchaseRequest,
        ): Result<FamilySeatStatus> = runCatching { server.linkPurchase(idToken, request) }

        override suspend fun fetchSeatStatus(idToken: String): Result<FamilySeatStatus> =
            runCatching { server.status(idToken) }

        override suspend fun claimInvitedSeat(idToken: String): Result<FamilySeatStatus> =
            runCatching { server.claimInvite(idToken) }

        override suspend fun inviteSecondCaregiver(idToken: String, email: String): Result<FamilySeatStatus> =
            runCatching { server.invite(idToken, email) }

        override suspend fun replaceSecondCaregiver(idToken: String, newEmail: String): Result<FamilySeatStatus> =
            runCatching { server.replace(idToken, newEmail) }

        override suspend fun removeSecondCaregiver(idToken: String): Result<FamilySeatStatus> =
            runCatching { server.remove(idToken) }
    }

    private class FakeBillingGateway(
        var ownedPurchases: List<GatewayPurchase>,
    ) : PlayBillingGateway {
        override fun setPurchasesUpdateListener(
            listener: (GatewayBillingResult, List<GatewayPurchase>) -> Unit,
        ) = Unit

        override suspend fun ensureConnected(): GatewayBillingResult =
            GatewayBillingResult(BillingClient.BillingResponseCode.OK)

        override suspend fun querySubscriptionProduct(
            productId: String,
            preferredBasePlanId: String,
        ): Pair<GatewayBillingResult, GatewayProductOffer?> =
            GatewayBillingResult(BillingClient.BillingResponseCode.OK) to GatewayProductOffer(
                productId = PRODUCT_ID,
                basePlanId = "monthly",
                offerToken = "tok",
                formattedPrice = "$4.99",
                billingPeriodIso8601 = "P1M",
                freeTrialPeriodIso8601 = null,
            )

        override suspend fun querySubscriptionPurchases(): Pair<GatewayBillingResult, List<GatewayPurchase>> =
            GatewayBillingResult(BillingClient.BillingResponseCode.OK) to ownedPurchases

        override suspend fun acknowledgePurchase(purchaseToken: String): GatewayBillingResult =
            GatewayBillingResult(BillingClient.BillingResponseCode.OK)

        override suspend fun launchSubscriptionPurchaseFlow(offer: GatewayProductOffer): GatewayBillingResult =
            GatewayBillingResult(BillingClient.BillingResponseCode.OK)

        override fun endConnection() = Unit
    }

    private class InMemoryEntitlementCache : FamilyEntitlementCache {
        private var record = CachedFamilyEntitlement()
        override fun read(): CachedFamilyEntitlement = record
        override fun writeVerified(record: CachedFamilyEntitlement) {
            this.record = record
        }
    }

    private class InMemoryCloudFiles {
        val files = linkedMapOf<String, ByteArray>()
    }

    private class SimpleCloudStorageClient(
        private val cloud: InMemoryCloudFiles,
    ) : SharedFolderStorageClient {
        override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
            Result.success("SharedAAC")

        override suspend fun hasPersistedPermission(treeUri: Uri): Boolean = true

        override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> =
            Result.success("SharedAAC")

        override suspend fun refreshFolder(treeUri: Uri): Boolean = true

        override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
            cloud.files.map { (name, bytes) ->
                SharedFolderEntry("id_$name", mock(Uri::class.java), name, "application/octet-stream", bytes.size.toLong(), 1_000L)
            }
        }

        override suspend fun writeTextFile(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            content: String,
        ): Result<SharedFolderEntry> = runCatching {
            val bytes = content.toByteArray(Charsets.UTF_8)
            cloud.files[fileName] = bytes
            SharedFolderEntry("id_$fileName", mock(Uri::class.java), fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readTextFile(treeUri: Uri, fileName: String): Result<String> = runCatching {
            String(cloud.files[fileName] ?: throw IOException("Not found: $fileName"), Charsets.UTF_8)
        }

        override suspend fun writeFileFromLocal(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<SharedFolderEntry> = runCatching {
            val bytes = sourceFile.readBytes()
            cloud.files[fileName] = bytes
            SharedFolderEntry("id_$fileName", mock(Uri::class.java), fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readFileToLocal(
            treeUri: Uri,
            fileName: String,
            destinationFile: File,
        ): Result<Unit> = runCatching {
            val bytes = cloud.files[fileName] ?: throw IOException("Not found: $fileName")
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun deleteFile(treeUri: Uri, fileName: String): Result<Boolean> = runCatching {
            cloud.files.remove(fileName) != null
        }
    }

    private fun mockTreeUri(raw: String): Uri {
        val uri = mock(Uri::class.java)
        whenever(uri.toString()).thenReturn(raw)
        whenever(uri.authority).thenReturn("com.google.android.apps.docs.storage")
        return uri
    }

    private fun resolveAssetFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset $name")
    }

    private class InMemoryDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = mutex.withLock {
            val updated = transform(state.value)
            state.value = updated
            updated
        }
    }

    private companion object {
        const val PKG = "com.kon.myaacapp"
        const val PRODUCT_ID = "family_subscription"
    }
}
