package com.kon.myaacapp

import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.kon.myaacapp.core.locale.LanguageDownloadHelper
import com.kon.myaacapp.core.locale.DownloadStatus
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.local.dao.AACTileDao
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.ConfigurableFamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementState
import com.kon.myaacapp.domain.entitlement.ProfilePlanTier
import com.kon.myaacapp.domain.model.TileDefinition
import com.kon.myaacapp.domain.model.TileLayoutState
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.role.AppActorRole
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.ChildBoardSyncStatus
import com.kon.myaacapp.service.backup.ChildBoardUpdateOutcome
import com.kon.myaacapp.service.backup.CompositeSharedFolderStorageClient
import com.kon.myaacapp.service.backup.ScopedProfilePackageService
import com.kon.myaacapp.service.backup.SharedFolderAccessRevokedException
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import com.kon.myaacapp.service.backup.onedrive.HttpOneDriveGraphApi
import com.kon.myaacapp.service.backup.onedrive.InMemoryOneDriveSessionStore
import com.kon.myaacapp.service.backup.onedrive.OneDriveAppConfig
import com.kon.myaacapp.service.backup.onedrive.OneDriveAuthManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveBrowseTab
import com.kon.myaacapp.service.backup.onedrive.OneDriveFileMetadata
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderItem
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderRef
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphApi
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphHttpException
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphSharedFolderStorageClient
import com.kon.myaacapp.service.backup.onedrive.OneDriveOAuthException
import com.kon.myaacapp.service.backup.onedrive.OneDriveOAuthTokenClient
import com.kon.myaacapp.service.backup.onedrive.OneDrivePickerTarget
import com.kon.myaacapp.service.backup.onedrive.OneDriveSessionStore
import com.kon.myaacapp.service.backup.onedrive.OneDriveSignInRequiredException
import com.kon.myaacapp.service.backup.onedrive.OneDriveTokenResponse
import com.kon.myaacapp.service.backup.onedrive.OneDriveWritePermissionDeniedException
import com.kon.myaacapp.service.backup.onedrive.StoredOneDriveSession
import com.kon.myaacapp.ui.admin.system.SystemSettingsAction
import com.kon.myaacapp.ui.admin.system.SystemSettingsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class OneDriveBoardSharingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun pkceAuthorizationAndTokenRefresh_usesPublicClientS256WithoutSecretAndHandlesRevokedRefresh() =
        runTest(testDispatcher) {
            var nowMs = 1_000_000L
            val store = InMemoryOneDriveSessionStore()
            val fakeTokenClient = FakeOAuthTokenClient()
            val appConfig = OneDriveAppConfig(
                clientId = "00000000-1111-2222-3333-444444444444",
                tenantId = "common",
                redirectUri = "msauth://com.kon.myaacapp/JK4ywKVFItWDiBY5gtuN3MsdLaw%3D",
                signatureHashBase64 = "JK4ywKVFItWDiBY5gtuN3MsdLaw=",
            )
            val authManager = OneDriveAuthManager(
                appConfig = appConfig,
                sessionStore = store,
                tokenClient = fakeTokenClient,
                ioDispatcher = Dispatchers.Unconfined,
                nowEpochMsProvider = { nowMs },
            )

            // 1. Caregiver PKCE auth URL must include S256 challenge & never embed a client_secret
            val authUrl = authManager.beginAuthorization(writeRequired = true).getOrThrow()
            assertFalse("Auth URL must never contain client_secret", authUrl.contains("client_secret"))
            val parsedAuthUri = URI(authUrl)
            val authParams = OneDriveFolderRef.parseQueryParams(parsedAuthUri.rawQuery)
            assertEquals("00000000-1111-2222-3333-444444444444", authParams["client_id"])
            assertEquals("S256", authParams["code_challenge_method"])
            assertTrue(authParams["scope"].orEmpty().contains("Files.ReadWrite.All"))

            val pending = store.readPendingAuthRequest()
            assertNotNull(pending)
            assertEquals(
                OneDriveAuthManager.computePkceCodeChallengeS256(pending!!.codeVerifier),
                authParams["code_challenge"],
            )

            // 2. State mismatch is rejected
            val badRedirect = authManager.handleAuthorizationRedirect(
                "${appConfig.redirectUri}?code=auth_code_1&state=wrong_state",
            )
            assertTrue(badRedirect.isFailure)
            assertFalse(authManager.state.value.isSignedIn)

            // 3. Valid state + code exchanges PKCE verifier and stores account + scopes
            authManager.beginAuthorization(writeRequired = true).getOrThrow()
            val validState = store.readPendingAuthRequest()!!.state
            val authState = authManager.handleAuthorizationRedirect(
                "${appConfig.redirectUri}?code=auth_code_ok&state=$validState",
            ).getOrThrow()

            assertTrue(authState.isSignedIn)
            assertTrue(authState.hasWriteScope)
            assertEquals("caregiver@outlook.com", authState.accountEmail)
            assertEquals("token_initial", authManager.getValidAccessToken(writeRequired = true))

            // 4. Advance past expiry -> refreshes automatically via refresh_token
            nowMs += 4_000_000L
            fakeTokenClient.nextRefreshTokenResponse = OneDriveTokenResponse(
                accessToken = "token_refreshed_2",
                refreshToken = "refresh_2",
                expiresInSeconds = 3600L,
                scope = OneDriveAuthManager.CAREGIVER_SCOPES,
            )
            assertEquals("token_refreshed_2", authManager.getValidAccessToken(writeRequired = true))

            // 5. Simulate revoked consent / expired refresh token (invalid_grant) -> clears session & throws OneDriveSignInRequiredException
            nowMs += 4_000_000L
            fakeTokenClient.failRefreshWithInvalidGrant = true
            val signInErr = runCatching {
                authManager.getValidAccessToken(writeRequired = false)
            }.exceptionOrNull()
            assertTrue(
                "Expected OneDriveSignInRequiredException, got $signInErr",
                signInErr is OneDriveSignInRequiredException,
            )
            assertFalse(authManager.state.value.isSignedIn)
        }

    @Test
    fun compositeStorageClient_routesSafContentUrisToSafAndOneDriveUrisToGraph() =
        runTest(testDispatcher) {
            val safCalls = mutableListOf<String>()
            val fakeSaf = object : NoOpStorageClient() {
                override suspend fun hasPersistedPermission(treeUri: Uri, writeRequired: Boolean): Boolean {
                    safCalls += "saf:${treeUri}"
                    return true
                }
            }
            val oneDriveCalls = mutableListOf<String>()
            val fakeOneDrive = object : NoOpStorageClient() {
                override suspend fun hasPersistedPermission(treeUri: Uri, writeRequired: Boolean): Boolean {
                    oneDriveCalls += "onedrive:${treeUri}"
                    return true
                }
            }

            val composite = CompositeSharedFolderStorageClient(
                safClient = fakeSaf,
                oneDriveClient = fakeOneDrive,
            )

            val safUri = mockUri("content://com.google.android.apps.docs.storage/tree/folder1")
            val oneDriveRef = OneDriveFolderRef(
                driveId = "DRV_123",
                itemId = "ITEM_456",
                displayName = "Family Boards",
                shareId = OneDriveFolderRef.encodeSharingUrlToShareId("https://1drv.ms/f/s!TestShare"),
            )
            val parsedRef = OneDriveFolderRef.fromUriString(oneDriveRef.toUriString())
            assertEquals(oneDriveRef, parsedRef)
            val oneDriveUri = mockUri(oneDriveRef.toUriString())

            assertTrue(composite.hasPersistedPermission(safUri, writeRequired = true))
            assertTrue(composite.hasPersistedPermission(oneDriveUri, writeRequired = false))
            assertEquals(listOf("saf:content://com.google.android.apps.docs.storage/tree/folder1"), safCalls)
            assertEquals(1, oneDriveCalls.size)
        }

    @Test
    fun httpOneDriveGraphApi_resolvesSharedRemoteItemsAndDoesNotForwardAuthHeaderOnDownloadRedirect() =
        runTest(testDispatcher) {
            val blobContentHeaderAuth = AtomicReference<String?>(null)
            val blobPayload = "PUBLISHED_BOARD_ZIP_BYTES".toByteArray(Charsets.UTF_8)

            val blobServer = SimpleLoopbackHttpServer { _, headers ->
                blobContentHeaderAuth.set(headers["authorization"])
                LoopbackHttpResponse(statusCode = 200, body = blobPayload)
            }

            val graphAuthHeaders = mutableListOf<String?>()
            val blobPort = blobServer.port
            val graphServer = SimpleLoopbackHttpServer { path, headers ->
                graphAuthHeaders += headers["authorization"]
                when {
                    path.startsWith("/v1.0/shares/") && path.endsWith("/driveItem") -> {
                        val body = """
                            {
                              "id": "shortcut_local_id",
                              "name": "Noa Shared Folder",
                              "remoteItem": {
                                "id": "REAL_SHARED_FOLDER_ID",
                                "name": "Noa Shared Folder",
                                "folder": { "childCount": 2 },
                                "parentReference": { "driveId": "OWNER_DRIVE_99" }
                              }
                            }
                        """.trimIndent().toByteArray(Charsets.UTF_8)
                        LoopbackHttpResponse(statusCode = 200, body = body)
                    }
                    path.startsWith("/v1.0/drives/OWNER_DRIVE_99/items/REAL_SHARED_FOLDER_ID:/board.zip:/content") -> {
                        LoopbackHttpResponse(
                            statusCode = 302,
                            headers = mapOf("Location" to "http://127.0.0.1:$blobPort/download/board.zip"),
                        )
                    }
                    else -> LoopbackHttpResponse(statusCode = 404)
                }
            }

            try {
                val api = HttpOneDriveGraphApi(
                    baseUrl = "http://127.0.0.1:${graphServer.port}/v1.0",
                    ioDispatcher = Dispatchers.Unconfined,
                )
                val shared = api.resolveShareLink("secret_graph_bearer", "https://1drv.ms/f/example")
                assertEquals("OWNER_DRIVE_99", shared.driveId)
                assertEquals("REAL_SHARED_FOLDER_ID", shared.itemId)
                assertEquals("Noa Shared Folder", shared.name)

                val downloaded = tempFolder.newFile("downloaded_board.zip")
                api.downloadFileToLocal(
                    accessToken = "secret_graph_bearer",
                    ref = OneDriveFolderRef(driveId = "OWNER_DRIVE_99", itemId = "REAL_SHARED_FOLDER_ID"),
                    fileName = "board.zip",
                    destinationFile = downloaded,
                )

                assertArrayEquals(blobPayload, downloaded.readBytes())
                assertTrue(graphAuthHeaders.all { it == "Bearer secret_graph_bearer" })
                assertNull(
                    "Authorization header must NEVER be forwarded to pre-signed redirect blob host",
                    blobContentHeaderAuth.get(),
                )
            } finally {
                graphServer.close()
                blobServer.close()
            }
        }

    @Test
    fun endToEndOneDriveBoardSharing_persistsAcrossAppRestartAndSupportsReadOnlyChildUpdatesAndErrorMessages() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val graphCloud = InMemoryOneDriveCloud()
                val sharedFolder = graphCloud.createFolder(
                    driveId = "CAREGIVER_DRIVE_1",
                    itemId = "SHARED_FOLDER_1",
                    name = "Noa Family Boards",
                )
                val folderRef = OneDriveFolderRef(
                    driveId = sharedFolder.driveId,
                    itemId = sharedFolder.itemId,
                    displayName = sharedFolder.name,
                )
                val oneDriveTreeUri = mockUri(folderRef.toUriString())

                // Persistent stores for Caregiver device (survive simulated app restart)
                val caregiverDataStore = InMemoryDataStore()
                val caregiverSessionStore = InMemoryOneDriveSessionStore().apply {
                    writeSession(
                        StoredOneDriveSession(
                            accessToken = "caregiver_rw_token",
                            refreshToken = "caregiver_refresh",
                            expiresAtEpochMs = Long.MAX_VALUE / 2,
                            grantedScopes = OneDriveAuthManager.parseScopes(OneDriveAuthManager.CAREGIVER_SCOPES),
                            accountEmail = "mom@outlook.com",
                        ),
                    )
                }
                val caregiverFilesDir = tempFolder.newFolder("caregiver_files")
                val caregiverCacheDir = tempFolder.newFolder("caregiver_cache")

                // 1. Caregiver selects writable OneDrive folder & publishes Revision 1
                val caregiverRun1 = createOneDriveDeviceStack(
                    filesDir = caregiverFilesDir,
                    cacheDir = caregiverCacheDir,
                    dataStore = caregiverDataStore,
                    sessionStore = caregiverSessionStore,
                    graphApi = FakeOneDriveGraphApi(graphCloud, allowWrites = true),
                    scope = scope,
                )

                caregiverRun1.writeProfile(
                    UserProfile(
                        profileId = "noa_profile",
                        profileName = "Noa",
                        activeLanguageCode = "he",
                        layout = mapOf("0" to TileLayoutState(tileId = "tile_water", cellIndex = 0)),
                    ),
                )
                caregiverRun1.writeUserTiles(
                    lang = "he",
                    tiles = listOf(
                        TileDefinition(
                            id = "tile_water",
                            label = "Water v1",
                            ttsText = "Water v1",
                            type = TileType.BASIC,
                        ),
                    ),
                )

                val selectedName = caregiverRun1.sharedFolderBackupManager
                    .onFolderSelectedSuspend(oneDriveTreeUri)
                    .getOrThrow()
                assertEquals("Noa Family Boards", selectedName)

                val rev1 = caregiverRun1.boardSharingManager.publishBoard("noa_profile").getOrThrow()
                assertEquals(1L, rev1.revision)

                // 2. Simulate Caregiver app restart: new managers & storage client over persisted stores
                val caregiverAfterRestart = createOneDriveDeviceStack(
                    filesDir = caregiverFilesDir,
                    cacheDir = caregiverCacheDir,
                    dataStore = caregiverDataStore,
                    sessionStore = caregiverSessionStore,
                    graphApi = FakeOneDriveGraphApi(graphCloud, allowWrites = true),
                    scope = scope,
                )
                assertEquals(folderRef.toUriString(), caregiverAfterRestart.settingsRepository.sharedFolderUriFlow.first())
                assertTrue(
                    "Selected OneDrive folder must remain persisted across app restart",
                    caregiverAfterRestart.storageClient.hasPersistedPermission(oneDriveTreeUri, writeRequired = true),
                )

                // Caregiver updates board and publishes Revision 2 without re-picking folder
                caregiverAfterRestart.writeUserTiles(
                    lang = "he",
                    tiles = listOf(
                        TileDefinition(
                            id = "tile_water",
                            label = "Water v2 (Restarted)",
                            ttsText = "Water v2 (Restarted)",
                            type = TileType.BASIC,
                        ),
                    ),
                )
                val rev2 = caregiverAfterRestart.boardSharingManager.publishBoard("noa_profile").getOrThrow()
                assertEquals(2L, rev2.revision)

                // 3. Read-only folder check: Caregiver publishing setup MUST reject a read-only shared folder
                val childSessionStore = InMemoryOneDriveSessionStore().apply {
                    writeSession(
                        StoredOneDriveSession(
                            accessToken = "child_ro_token",
                            refreshToken = "child_refresh",
                            expiresAtEpochMs = Long.MAX_VALUE / 2,
                            grantedScopes = OneDriveAuthManager.parseScopes(OneDriveAuthManager.CAREGIVER_SCOPES),
                            accountEmail = "child_tablet@outlook.com",
                        ),
                    )
                }
                val readOnlyGraph = FakeOneDriveGraphApi(graphCloud, allowWrites = false)
                val childDataStore = InMemoryDataStore()
                val childFilesDir = tempFolder.newFolder("child_files")
                val childCacheDir = tempFolder.newFolder("child_cache")

                val childDevice = createOneDriveDeviceStack(
                    filesDir = childFilesDir,
                    cacheDir = childCacheDir,
                    dataStore = childDataStore,
                    sessionStore = childSessionStore,
                    graphApi = readOnlyGraph,
                    scope = scope,
                )

                val caregiverAttemptOnReadOnly = childDevice.sharedFolderBackupManager
                    .onFolderSelectedSuspend(oneDriveTreeUri)
                assertTrue(caregiverAttemptOnReadOnly.isFailure)
                assertTrue(caregiverAttemptOnReadOnly.exceptionOrNull() is OneDriveWritePermissionDeniedException)
                assertEquals(
                    "res:${R.string.onedrive_folder_write_permission_required}",
                    childDevice.sharedFolderBackupManager.state.value.errorMessage,
                )

                // 4. Child device connects to the SAME read-only OneDrive folder with read-only scopes
                childSessionStore.writeSession(
                    StoredOneDriveSession(
                        accessToken = "child_ro_token",
                        refreshToken = "child_refresh",
                        expiresAtEpochMs = Long.MAX_VALUE / 2,
                        grantedScopes = OneDriveAuthManager.parseScopes(OneDriveAuthManager.CHILD_READ_ONLY_SCOPES),
                        accountEmail = "child_tablet@outlook.com",
                    ),
                )
                val childConnectedName = childDevice.boardSharingManager
                    .onChildFolderSelected(oneDriveTreeUri)
                    .getOrThrow()
                assertEquals("Noa Family Boards", childConnectedName)
                assertEquals(
                    listOf("noa_profile"),
                    childDevice.boardSharingManager.caregiverState.value
                        .availablePublishedBoardsInChildFolder.map { it.profileId },
                )
                childDevice.boardSharingManager.assignChildProfile("noa_profile", "Noa").getOrThrow()

                // 5. Simulate Child device restart & switch to CHILD role -> receives Revision 2 read-only!
                val childAfterRestart = createOneDriveDeviceStack(
                    filesDir = childFilesDir,
                    cacheDir = childCacheDir,
                    dataStore = childDataStore,
                    sessionStore = childSessionStore,
                    graphApi = readOnlyGraph,
                    scope = scope,
                    initialRole = AppActorRole.CHILD,
                )
                assertEquals(
                    ChildBoardSyncStatus.UPDATE_AVAILABLE,
                    childAfterRestart.boardSharingManager.checkChildUpdateAvailability(),
                )
                val updateOutcome = childAfterRestart.boardSharingManager.getLatestBoardForChild()
                assertTrue("Expected Updated outcome, got $updateOutcome", updateOutcome is ChildBoardUpdateOutcome.Updated)
                assertEquals(2L, (updateOutcome as ChildBoardUpdateOutcome.Updated).revision)

                val syncedTilesFile = File(childFilesDir, "tiles/he/export_user_defined.json")
                val syncedTiles = json.decodeFromString<List<TileDefinition>>(syncedTilesFile.readText())
                assertEquals(
                    "Water v2 (Restarted)",
                    syncedTiles.first { it.id == "tile_water" }.label,
                )

                // 6. Access revoked (403 Forbidden) shows clear access-revoked message
                readOnlyGraph.forceForbiddenAllReads = true
                val revokedOutcome = childAfterRestart.boardSharingManager.getLatestBoardForChild()
                assertTrue(revokedOutcome is ChildBoardUpdateOutcome.AccessRevoked)
                assertEquals(
                    "res:${R.string.child_board_access_revoked}",
                    (revokedOutcome as ChildBoardUpdateOutcome.AccessRevoked).message,
                )
                assertFalse(childAfterRestart.boardSharingManager.childState.value.isSignInRequired)

                // 7. Sign-out / expired session shows clear sign-in-required message (distinct from revoked)
                readOnlyGraph.forceForbiddenAllReads = false
                childAfterRestart.authManager.signOut()
                val signInOutcome = childAfterRestart.boardSharingManager.getLatestBoardForChild()
                assertTrue(signInOutcome is ChildBoardUpdateOutcome.AccessRevoked)
                assertEquals(
                    "res:${R.string.child_board_onedrive_sign_in_required}",
                    (signInOutcome as ChildBoardUpdateOutcome.AccessRevoked).message,
                )
                assertTrue(childAfterRestart.boardSharingManager.childState.value.isSignInRequired)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun systemSettingsViewModel_browsesCreatesAndSelectsOneDriveFoldersForCaregiverAndChild() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val graphCloud = InMemoryOneDriveCloud()
                val existingShared = graphCloud.createFolder(
                    driveId = "SHARED_DRIVE_7",
                    itemId = "SHARED_ITEM_7",
                    name = "Therapist Shared Folder",
                    isSharedWithMe = true,
                )

                val sessionStore = InMemoryOneDriveSessionStore().apply {
                    writeSession(
                        StoredOneDriveSession(
                            accessToken = "vm_rw_token",
                            refreshToken = "vm_refresh",
                            expiresAtEpochMs = Long.MAX_VALUE / 2,
                            grantedScopes = OneDriveAuthManager.parseScopes(OneDriveAuthManager.CAREGIVER_SCOPES),
                            accountEmail = "caregiver@outlook.com",
                        ),
                    )
                }
                val stack = createOneDriveDeviceStack(
                    filesDir = tempFolder.newFolder("vm_files"),
                    cacheDir = tempFolder.newFolder("vm_cache"),
                    dataStore = InMemoryDataStore(),
                    sessionStore = sessionStore,
                    graphApi = FakeOneDriveGraphApi(graphCloud, allowWrites = true),
                    scope = scope,
                )

                val app = mock(Application::class.java)
                whenever(app.applicationContext).thenReturn(stack.context)
                whenever(app.getString(R.string.onedrive_picker_invalid_link)).thenReturn("Enter a complete link")
                val langHelper = mock(LanguageDownloadHelper::class.java)
                whenever(langHelper.downloadStatus).thenReturn(MutableStateFlow(DownloadStatus.Idle))

                val viewModel = SystemSettingsViewModel(
                    application = app,
                    settingsRepository = stack.settingsRepository,
                    aacRepository = stack.aacRepository,
                    profileRepository = stack.profileRepository,
                    backupService = stack.backupService,
                    languageDownloadHelper = langHelper,
                    automaticBackupManager = stack.automaticBackupManager,
                    familyEntitlementProvider = stack.entitlementProvider,
                    googleDriveBackupManager = null,
                    sharedFolderBackupManager = stack.sharedFolderBackupManager,
                    boardSharingManager = stack.boardSharingManager,
                    caregiverSeatManager = null,
                    roleSessionManager = stack.roleSessionManager,
                    oneDriveAuthManager = stack.authManager,
                    oneDriveGraphApi = stack.graphApi,
                    uriParser = stack.uriParser,
                )

                val collector = scope.launch { viewModel.state.collect {} }
                try {
                    // 1. Open Caregiver OneDrive picker -> loads My OneDrive root; cannot select root directly
                    viewModel.onAction(
                        SystemSettingsAction.OpenOneDrivePickerClicked(
                            OneDrivePickerTarget.CAREGIVER_READ_WRITE,
                        ),
                    )
                    assertTrue(viewModel.state.value.oneDrivePicker.isVisible)
                    assertEquals(1, viewModel.state.value.oneDrivePicker.breadcrumbs.size)
                    assertFalse(viewModel.state.value.oneDrivePicker.canSelectCurrentFolder)

                    // 2. Create a new subfolder inside OneDrive & confirm selection
                    viewModel.onAction(SystemSettingsAction.UpdateOneDriveNewFolderName("AAC Family Sync"))
                    viewModel.onAction(SystemSettingsAction.CreateOneDriveSubfolderClicked)
                    assertEquals(2, viewModel.state.value.oneDrivePicker.breadcrumbs.size)
                    assertEquals("AAC Family Sync", viewModel.state.value.oneDrivePicker.currentFolder?.name)
                    assertTrue(viewModel.state.value.oneDrivePicker.canSelectCurrentFolder)

                    viewModel.onAction(SystemSettingsAction.ConfirmCurrentOneDriveFolderClicked)
                    assertFalse(viewModel.state.value.oneDrivePicker.isVisible)
                    assertEquals("AAC Family Sync", stack.settingsRepository.sharedFolderDisplayNameFlow.first())

                    // 3. The child picker opens on the shared-link field.
                    viewModel.onAction(
                        SystemSettingsAction.OpenOneDrivePickerClicked(
                            OneDrivePickerTarget.CHILD_READ_ONLY,
                        ),
                    )
                    assertEquals(OneDriveBrowseTab.SHARED_LINK, viewModel.state.value.oneDrivePicker.activeTab)
                    assertFalse(viewModel.state.value.oneDrivePicker.canSelectCurrentFolder)
                    viewModel.onAction(SystemSettingsAction.UpdateOneDriveShareLink("https://1drv.ms/f/example"))
                    viewModel.onAction(SystemSettingsAction.ResolveOneDriveShareLinkClicked)
                    assertEquals(existingShared.name, viewModel.state.value.oneDrivePicker.currentFolder?.name)
                    viewModel.onAction(SystemSettingsAction.UpdateOneDriveShareLink("invalid link"))
                    assertFalse(viewModel.state.value.oneDrivePicker.canSelectCurrentFolder)
                    viewModel.onAction(SystemSettingsAction.ResolveOneDriveShareLinkClicked)
                    assertEquals("Enter a complete link", viewModel.state.value.oneDrivePicker.errorMessage)
                    viewModel.onAction(SystemSettingsAction.UpdateOneDriveShareLink("https://1drv.ms/f/example"))
                    viewModel.onAction(SystemSettingsAction.ResolveOneDriveShareLinkClicked)
                    assertTrue(viewModel.state.value.oneDrivePicker.canSelectCurrentFolder)
                    viewModel.onAction(SystemSettingsAction.ConfirmCurrentOneDriveFolderClicked)

                    assertEquals(
                        "Therapist Shared Folder",
                        stack.settingsRepository.childSharedFolderDisplayNameFlow.first(),
                    )
                } finally {
                    collector.cancel()
                }
            } finally {
                scope.cancel()
            }
        }

    // =========================================================================
    // Test Fakes & Helpers
    // =========================================================================

    private class FakeOAuthTokenClient : OneDriveOAuthTokenClient {
        var failRefreshWithInvalidGrant = false
        var nextRefreshTokenResponse = OneDriveTokenResponse(
            accessToken = "token_refreshed",
            refreshToken = "refresh_initial",
            expiresInSeconds = 3600L,
            scope = OneDriveAuthManager.CAREGIVER_SCOPES,
        )

        override suspend fun exchangeAuthorizationCode(
            tenantId: String,
            clientId: String,
            code: String,
            redirectUri: String,
            codeVerifier: String,
            scope: String,
        ): OneDriveTokenResponse {
            return OneDriveTokenResponse(
                accessToken = "token_initial",
                refreshToken = "refresh_initial",
                expiresInSeconds = 3600L,
                scope = scope,
            )
        }

        override suspend fun refreshAccessToken(
            tenantId: String,
            clientId: String,
            refreshToken: String,
            scope: String,
        ): OneDriveTokenResponse {
            if (failRefreshWithInvalidGrant) {
                throw OneDriveOAuthException(
                    errorCode = "invalid_grant",
                    errorDescription = "Refresh token expired or revoked",
                    isInvalidGrantOrConsentRevoked = true,
                )
            }
            return nextRefreshTokenResponse
        }

        override suspend fun fetchAccountIdentity(accessToken: String): Pair<String?, String?> {
            return "caregiver@outlook.com" to "Caregiver"
        }
    }

    private class InMemoryOneDriveCloud {
        val rootFolder = OneDriveFolderItem(
            driveId = "CAREGIVER_DRIVE_1",
            itemId = "ROOT_ID",
            name = "OneDrive",
        )
        val foldersByKey = linkedMapOf("${rootFolder.driveId}:${rootFolder.itemId}" to rootFolder)
        val subfoldersByParentKey = linkedMapOf<String, MutableList<OneDriveFolderItem>>()
        val sharedWithMeFolders = mutableListOf<OneDriveFolderItem>()
        val filesByFolderKey = linkedMapOf<String, LinkedHashMap<String, ByteArray>>()
        private var nextId = 100

        fun createFolder(
            driveId: String,
            itemId: String = "ITEM_${nextId++}",
            name: String,
            parentKey: String = "${rootFolder.driveId}:${rootFolder.itemId}",
            isSharedWithMe: Boolean = false,
        ): OneDriveFolderItem {
            val item = OneDriveFolderItem(
                driveId = driveId,
                itemId = itemId,
                name = name,
                isShared = isSharedWithMe,
            )
            foldersByKey["$driveId:$itemId"] = item
            if (isSharedWithMe) {
                sharedWithMeFolders += item
            } else {
                subfoldersByParentKey.getOrPut(parentKey) { mutableListOf() }.add(item)
            }
            return item
        }
    }

    private class FakeOneDriveGraphApi(
        private val cloud: InMemoryOneDriveCloud,
        private val allowWrites: Boolean,
    ) : OneDriveGraphApi {
        var forceForbiddenAllReads = false

        private fun checkRead() {
            if (forceForbiddenAllReads) {
                throw OneDriveGraphHttpException(403, "accessDenied", "Access denied")
            }
        }

        private fun checkWrite() {
            checkRead()
            if (!allowWrites) {
                throw OneDriveGraphHttpException(403, "accessDenied", "Folder is read-only")
            }
        }

        override suspend fun getMyDriveRoot(accessToken: String): OneDriveFolderItem {
            checkRead()
            return cloud.rootFolder
        }

        override suspend fun getFolderMetadata(
            accessToken: String,
            ref: OneDriveFolderRef,
        ): OneDriveFolderItem {
            checkRead()
            return cloud.foldersByKey["${ref.driveId}:${ref.itemId}"]
                ?: throw OneDriveGraphHttpException(404, "itemNotFound", "Folder not found")
        }

        override suspend fun resolveShareLink(accessToken: String, shareUrl: String): OneDriveFolderItem {
            checkRead()
            return cloud.sharedWithMeFolders.firstOrNull()
                ?: throw OneDriveGraphHttpException(404, "itemNotFound", "Shared link not found")
        }

        override suspend fun listSubfolders(
            accessToken: String,
            folder: OneDriveFolderItem,
        ): List<OneDriveFolderItem> {
            checkRead()
            return cloud.subfoldersByParentKey["${folder.driveId}:${folder.itemId}"].orEmpty().toList()
        }

        override suspend fun createSubfolder(
            accessToken: String,
            parent: OneDriveFolderItem,
            folderName: String,
        ): OneDriveFolderItem {
            checkWrite()
            return cloud.createFolder(
                driveId = parent.driveId,
                name = folderName,
                parentKey = "${parent.driveId}:${parent.itemId}",
            )
        }

        override suspend fun listChildren(
            accessToken: String,
            ref: OneDriveFolderRef,
        ): List<OneDriveFileMetadata> {
            checkRead()
            val files = cloud.filesByFolderKey["${ref.driveId}:${ref.itemId}"].orEmpty()
            return files.map { (name, bytes) ->
                OneDriveFileMetadata(
                    driveId = ref.driveId,
                    itemId = "file_$name",
                    name = name,
                    mimeType = if (name.endsWith(".zip")) "application/zip" else "application/json",
                    sizeBytes = bytes.size.toLong(),
                    lastModifiedEpochMs = 1_000L,
                    isFolder = false,
                    shareId = ref.shareId,
                )
            }
        }

        override suspend fun uploadBytes(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
            mimeType: String,
            bytes: ByteArray,
        ): OneDriveFileMetadata {
            checkWrite()
            val map = cloud.filesByFolderKey.getOrPut("${ref.driveId}:${ref.itemId}") { linkedMapOf() }
            map[fileName] = bytes.copyOf()
            return OneDriveFileMetadata(
                driveId = ref.driveId,
                itemId = "file_$fileName",
                name = fileName,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                lastModifiedEpochMs = 2_000L,
                isFolder = false,
                shareId = ref.shareId,
            )
        }

        override suspend fun uploadFile(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): OneDriveFileMetadata {
            return uploadBytes(accessToken, ref, fileName, mimeType, sourceFile.readBytes())
        }

        override suspend fun downloadFileToLocal(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
            destinationFile: File,
        ) {
            checkRead()
            val bytes = cloud.filesByFolderKey["${ref.driveId}:${ref.itemId}"]?.get(fileName)
                ?: throw FileNotFoundException(fileName)
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun downloadTextFile(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
        ): String {
            checkRead()
            val bytes = cloud.filesByFolderKey["${ref.driveId}:${ref.itemId}"]?.get(fileName)
                ?: throw FileNotFoundException(fileName)
            return bytes.toString(Charsets.UTF_8)
        }

        override suspend fun deleteChildFile(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
        ): Boolean {
            checkWrite()
            return cloud.filesByFolderKey["${ref.driveId}:${ref.itemId}"]?.remove(fileName) != null
        }
    }

    private inner class OneDriveDeviceStack(
        val context: Context,
        val filesDir: File,
        val settingsRepository: SettingsRepository,
        val profileRepository: ProfileRepository,
        val aacRepository: AACRepository,
        val backupService: BackupService,
        val automaticBackupManager: AutomaticBackupManager,
        val entitlementProvider: ConfigurableFamilyEntitlementProvider,
        val roleSessionManager: RoleSessionManager,
        val authManager: OneDriveAuthManager,
        val graphApi: OneDriveGraphApi,
        val storageClient: SharedFolderStorageClient,
        val sharedFolderBackupManager: SharedFolderBackupManager,
        val boardSharingManager: BoardSharingManager,
        val uriParser: (String) -> Uri,
    ) {
        suspend fun writeProfile(profile: UserProfile) {
            val f = File(filesDir, "profiles/profile_${profile.profileId}.json")
            f.parentFile?.mkdirs()
            f.writeText(json.encodeToString(profile), Charsets.UTF_8)
            profileRepository.reload()
        }

        suspend fun writeUserTiles(lang: String, tiles: List<TileDefinition>) {
            val f = File(filesDir, "tiles/$lang/export_user_defined.json")
            f.parentFile?.mkdirs()
            f.writeText(json.encodeToString(tiles), Charsets.UTF_8)
            aacRepository.reload()
        }
    }

    private suspend fun createOneDriveDeviceStack(
        filesDir: File,
        cacheDir: File,
        dataStore: DataStore<Preferences>,
        sessionStore: OneDriveSessionStore,
        graphApi: OneDriveGraphApi,
        scope: CoroutineScope,
        initialRole: AppActorRole = AppActorRole.CAREGIVER,
    ): OneDriveDeviceStack {
        val context = mock(Context::class.java)
        val assetManager = mock(AssetManager::class.java)
        whenever(context.filesDir).thenReturn(filesDir)
        whenever(context.cacheDir).thenReturn(cacheDir)
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.assets).thenReturn(assetManager)
        doAnswer { invocation ->
            val resId = invocation.getArgument<Int>(0)
            "res:$resId"
        }.whenever(context).getString(anyInt())

        val assetBytes = resolveInitialDataAsset().readBytes()
        doAnswer { ByteArrayInputStream(assetBytes) }.whenever(assetManager).open(anyString())

        val settingsRepository = SettingsRepository(context, dataStore)
        val entitlement = ConfigurableFamilyEntitlementProvider(
            initialState = FamilyEntitlementState(tier = ProfilePlanTier.FAMILY),
        )
        val roleSessionManager = RoleSessionManager(initialRole = initialRole)

        val dao = mock(AACTileDao::class.java)
        whenever(dao.getAllTilesSync()).thenReturn(emptyList())
        val database = mock(AACDatabase::class.java)
        whenever(database.aacTileDao()).thenReturn(dao)

        val profileRepository = ProfileRepository(
            context = context,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
        ).also { it.reload() }

        val aacRepository = AACRepository(
            aacTileDao = dao,
            context = context,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
        ).also { it.reload() }

        val backupService = BackupService(
            context = context,
            repository = aacRepository,
            database = database,
            settingsRepository = settingsRepository,
        )

        val autoBackupManager = AutomaticBackupManager(
            context = context,
            backupService = backupService,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
        )

        val uriParser: (String) -> Uri = { raw -> mockUri(raw) }
        val authManager = OneDriveAuthManager(
            appConfig = OneDriveAppConfig(
                clientId = "00000000-1111-2222-3333-444444444444",
                tenantId = "common",
                redirectUri = "msauth://com.kon.myaacapp/JK4ywKVFItWDiBY5gtuN3MsdLaw%3D",
            ),
            sessionStore = sessionStore,
            tokenClient = FakeOAuthTokenClient(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        val oneDriveClient = OneDriveGraphSharedFolderStorageClient(
            authManager = authManager,
            sessionStore = sessionStore,
            graphApi = graphApi,
            uriParser = uriParser,
        )
        val compositeClient = CompositeSharedFolderStorageClient(
            safClient = NoOpStorageClient(),
            oneDriveClient = oneDriveClient,
        )

        val sharedFolderBackupManager = SharedFolderBackupManager(
            context = context,
            storageClient = compositeClient,
            automaticBackupManager = autoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
            ioDispatcher = Dispatchers.Unconfined,
            uriParser = uriParser,
            roleSessionManager = roleSessionManager,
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
            storageClient = compositeClient,
            scopedProfilePackageService = scopedService,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
            familyEntitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            uriParser = uriParser,
        )

        return OneDriveDeviceStack(
            context = context,
            filesDir = filesDir,
            settingsRepository = settingsRepository,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            backupService = backupService,
            automaticBackupManager = autoBackupManager,
            entitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
            authManager = authManager,
            graphApi = graphApi,
            storageClient = compositeClient,
            sharedFolderBackupManager = sharedFolderBackupManager,
            boardSharingManager = boardSharingManager,
            uriParser = uriParser,
        )
    }

    private open class NoOpStorageClient : SharedFolderStorageClient {
        override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
            Result.failure(SharedFolderAccessRevokedException("Unsupported"))
        override suspend fun hasPersistedPermission(treeUri: Uri): Boolean = false
        override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> =
            Result.failure(SharedFolderAccessRevokedException("Unsupported"))
        override suspend fun refreshFolder(treeUri: Uri): Boolean = false
        override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> =
            Result.success(emptyList())
        override suspend fun writeFileFromLocal(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<SharedFolderEntry> = Result.failure(SharedFolderAccessRevokedException("Unsupported"))
        override suspend fun writeTextFile(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            content: String,
        ): Result<SharedFolderEntry> = Result.failure(SharedFolderAccessRevokedException("Unsupported"))
        override suspend fun readFileToLocal(
            treeUri: Uri,
            fileName: String,
            destinationFile: File,
        ): Result<Unit> = Result.failure(SharedFolderAccessRevokedException("Unsupported"))
        override suspend fun readTextFile(treeUri: Uri, fileName: String): Result<String> =
            Result.failure(SharedFolderAccessRevokedException("Unsupported"))
        override suspend fun deleteFile(treeUri: Uri, fileName: String): Result<Boolean> =
            Result.success(false)
    }

    private fun mockUri(uriString: String): Uri {
        val parsed = runCatching { URI(uriString) }.getOrNull()
        val uri = mock(Uri::class.java)
        whenever(uri.toString()).thenReturn(uriString)
        whenever(uri.scheme).thenReturn(parsed?.scheme)
        whenever(uri.authority).thenReturn(parsed?.host)
        return uri
    }

    private fun resolveInitialDataAsset(): File {
        val candidates = listOf(
            File("src/main/assets/initial_data.zip"),
            File("app/src/main/assets/initial_data.zip"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset initial_data.zip")
    }

    private class LoopbackHttpResponse(
        val statusCode: Int,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
    )

    private class SimpleLoopbackHttpServer(
        private val handler: (path: String, headers: Map<String, String>) -> LoopbackHttpResponse,
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int = serverSocket.localPort
        @Volatile
        private var closed = false

        init {
            thread(isDaemon = true, name = "test-http-$port") {
                while (!closed) {
                    val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    runCatching {
                        socket.use { client ->
                            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.US_ASCII))
                            val requestLine = reader.readLine() ?: return@use
                            val path = requestLine.split(' ').getOrNull(1).orEmpty()
                            val headers = linkedMapOf<String, String>()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                val colon = line.indexOf(':')
                                if (colon > 0) {
                                    headers[line.substring(0, colon).trim().lowercase()] =
                                        line.substring(colon + 1).trim()
                                }
                            }
                            val resp = handler(path, headers)
                            val out = client.getOutputStream()
                            val statusText = when (resp.statusCode) {
                                200 -> "OK"
                                302 -> "Found"
                                else -> "Error"
                            }
                            val headerBlock = buildString {
                                append("HTTP/1.1 ${resp.statusCode} $statusText\r\n")
                                append("Content-Length: ${resp.body.size}\r\n")
                                append("Connection: close\r\n")
                                resp.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                                append("\r\n")
                            }
                            out.write(headerBlock.toByteArray(Charsets.US_ASCII))
                            if (resp.body.isNotEmpty()) {
                                out.write(resp.body)
                            }
                            out.flush()
                        }
                    }
                }
            }
        }

        override fun close() {
            closed = true
            runCatching { serverSocket.close() }
        }
    }

    private class InMemoryDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = mutex.withLock {
            val updated = transform(state.value)
            state.value = updated
            updated
        }
    }
}
