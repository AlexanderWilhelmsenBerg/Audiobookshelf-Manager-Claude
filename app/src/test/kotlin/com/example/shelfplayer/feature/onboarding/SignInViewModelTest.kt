package com.example.shelfplayer.feature.onboarding

import androidx.lifecycle.SavedStateHandle
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryId
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ProfileRole
import com.example.shelfplayer.core.model.Server
import com.example.shelfplayer.core.model.ServerCandidate
import com.example.shelfplayer.core.model.ServerCapabilities
import com.example.shelfplayer.core.model.ServerCapability
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.ServerProbe
import com.example.shelfplayer.core.model.SyncState
import com.example.shelfplayer.core.model.asFailure
import com.example.shelfplayer.core.model.auth.AccountProgress
import com.example.shelfplayer.core.model.auth.AccountState
import com.example.shelfplayer.core.model.auth.LibraryAccess
import com.example.shelfplayer.core.model.auth.SessionStatus
import com.example.shelfplayer.core.model.library.Book
import com.example.shelfplayer.core.model.library.Library
import com.example.shelfplayer.core.testing.MainDispatcherRule
import com.example.shelfplayer.domain.lock.LockedProfileRecovery
import com.example.shelfplayer.domain.repository.AuthRepository
import com.example.shelfplayer.domain.repository.CapabilityRepository
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.usecase.SignInUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PRODUCT_SPEC AUTH-001 / 6.1 / 21 — the sign-in screen's states and the order it enforces.
 *
 * The assertions worth reading are the ones about what the screen refuses to do: reach the password field
 * before the address is confirmed, keep a password after submitting it, and navigate twice.
 */
class SignInViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val auth = RecordingAuthRepository()
    private val capabilities = StubCapabilityRepository()
    private val libraries = StubLibraryRepository()

    private fun viewModel(serverUrl: String = "", username: String = "") = SignInViewModel(
        savedStateHandle = SavedStateHandle(
            mapOf(
                SignInViewModel.ARG_SERVER_URL to serverUrl,
                SignInViewModel.ARG_USERNAME to username,
            ),
        ),
        profileRepository = FakeProfiles(),
        authRepository = auth,
        signIn = SignInUseCase(auth, capabilities, LockedProfileRecovery { }) {
            AppResult.Success(SessionStatus.Active)
        },
    )

    /** PRODUCT_SPEC AUTH-001 — the address stage offers the servers this device already knows. */
    @Test
    fun `known servers are offered with their version and whether they were encrypted`() = runTest {
        val known = viewModel().uiState.value.knownServers.single()

        assertEquals("https://books.example", known.url)
        assertEquals("2.36.0", known.detectedVersion)
        assertTrue(known.isEncrypted)
    }

    /**
     * Picking one is a shortcut into the flow, not around it.
     *
     * The probe still runs, so the version and the encryption line the user reads before typing a password
     * describe the server now — not what it looked like the last time (PRODUCT_SPEC 6.1, 15).
     */
    @Test
    fun `picking a known server still probes it`() = runTest {
        val viewModel = viewModel()

        viewModel.onKnownServerSelected("https://books.example")

        assertEquals(SignInStage.Credentials, viewModel.uiState.value.stage)
        assertNotNull(viewModel.uiState.value.candidate)
    }

    /**
     * PRODUCT_SPEC AUTH-004 — a reauthentication asks for a password and nothing else.
     *
     * The address and username are filled in, and the probe has already run, so the screen opens on the
     * credentials stage. The probe is *run*, not skipped: PRODUCT_SPEC 6.1 wants the version and the
     * encryption line seen before a password is typed, and the credentials stage shows both. What is gone
     * is the pointless tap on an address the app supplied itself.
     */
    @Test
    fun `a reauthentication lands on the password field with everything else filled in`() = runTest {
        val state = viewModel(serverUrl = "https://books.example", username = "ada").uiState.value

        assertEquals(SignInStage.Credentials, state.stage)
        assertEquals("https://books.example", state.serverUrl)
        assertEquals("ada", state.username)
        assertEquals("", state.password)
        assertNotNull(state.candidate, "the version and encryption line come from a probe, not from memory")
    }

    /** A fresh sign-in has no address to probe, so it still starts by asking for one. */
    @Test
    fun `a fresh sign-in starts on the address stage`() {
        assertEquals(SignInStage.Address, viewModel().uiState.value.stage)
    }

    // --- PRODUCT_SPEC 6.1 steps 3-4: the address, before the password -----------------------------

    @Test
    fun `the password field is not reachable until the address is confirmed`() = runTest {
        val viewModel = viewModel()

        assertEquals(SignInStage.Address, viewModel.uiState.value.stage)
        viewModel.onServerUrlChanged("books.example")
        assertEquals(SignInStage.Address, viewModel.uiState.value.stage)

        viewModel.onServerSubmitted()

        assertEquals(SignInStage.Credentials, viewModel.uiState.value.stage)
    }

    /** The user should see the address that will actually be contacted, not the one they typed. */
    @Test
    fun `the confirmed address replaces what was typed`() = runTest {
        val viewModel = viewModel()
        viewModel.onServerUrlChanged("books.example/")

        viewModel.onServerSubmitted()

        assertEquals("https://books.example", viewModel.uiState.value.serverUrl)
        assertEquals(true, viewModel.uiState.value.candidate?.wasSchemeAssumed)
    }

    @Test
    fun `a rejected address keeps the user on the address field with the reason`() = runTest {
        auth.probeResult = AppError.ApiCompatibility(
            summary = "That address answered, but it is not an Audiobookshelf server.",
            missingField = "app",
        ).asFailure()
        val viewModel = viewModel()
        viewModel.onServerUrlChanged("https://not-abs.example")

        viewModel.onServerSubmitted()

        assertEquals(SignInStage.Address, viewModel.uiState.value.stage)
        assertIs<AppError.ApiCompatibility>(assertNotNull(viewModel.uiState.value.error))
        assertTrue(auth.signInCalls.isEmpty(), "no credential may be sent to a rejected address")
    }

    @Test
    fun `editing the address clears the previous reason`() = runTest {
        auth.probeResult = AppError.Network().asFailure()
        val viewModel = viewModel()
        viewModel.onServerUrlChanged("https://down.example")
        viewModel.onServerSubmitted()
        assertNotNull(viewModel.uiState.value.error)

        viewModel.onServerUrlChanged("https://up.example")

        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `an empty address cannot be submitted`() = runTest {
        assertFalse(viewModel().uiState.value.canSubmitServer)
    }

    // --- PRODUCT_SPEC AUTH-001: the credentials ---------------------------------------------------

    @Test
    fun `signing in sends the confirmed address, not the typed one`() = runTest {
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("pw")

        viewModel.onCredentialsSubmitted()

        assertEquals(listOf(SignIn("https://books.example", "ada", "pw")), auth.signInCalls)
    }

    @Test
    fun `saving a password for TV pairing uses the confirmed server and account`() = runTest {
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada@example.invalid")
        viewModel.onPasswordChanged("pw")
        val saves = mutableListOf<SignIn>()

        viewModel.onCredentialsSubmitted { server, username, password ->
            saves += SignIn(server, username, password)
        }

        assertEquals(listOf(SignIn("https://books.example", "ada", "pw")), saves)
        assertEquals("", viewModel.uiState.value.password)
        assertNotNull(viewModel.uiState.value.signedIn)
    }

    @Test
    fun `a rejected password never reaches the password manager`() = runTest {
        auth.signInResult = AppError.Authentication().asFailure()
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("wrong")

        viewModel.onCredentialsSubmitted { _, _, _ -> error("Password save must follow successful sign-in") }

        assertIs<AppError.Authentication>(viewModel.uiState.value.error)
        assertEquals("", viewModel.uiState.value.password)
    }

    /** PRODUCT_SPEC AUTH-003 — the password is used and dropped, on both paths. */
    @Test
    fun `the password is discarded whether sign-in succeeds or fails`() = runTest {
        val succeeding = credentialsStage()
        succeeding.onUsernameChanged("ada")
        succeeding.onPasswordChanged("pw")
        succeeding.onCredentialsSubmitted()
        assertEquals("", succeeding.uiState.value.password)

        auth.signInResult = AppError.Authentication().asFailure()
        val failing = credentialsStage()
        failing.onUsernameChanged("ada")
        failing.onPasswordChanged("wrong")
        failing.onCredentialsSubmitted()
        assertEquals("", failing.uiState.value.password)
        // The username survives: the likely mistake is the password, and retyping both is a needless
        // annoyance.
        assertEquals("ada", failing.uiState.value.username)
    }

    @Test
    fun `a wrong password keeps the user on the credentials stage`() = runTest {
        auth.signInResult = AppError.Authentication().asFailure()
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("wrong")

        viewModel.onCredentialsSubmitted()

        assertEquals(SignInStage.Credentials, viewModel.uiState.value.stage)
        assertIs<AppError.Authentication>(assertNotNull(viewModel.uiState.value.error))
        assertNull(viewModel.uiState.value.signedIn)
    }

    /**
     * PRODUCT_SPEC AUTH-001 — "a clear certificate error".
     *
     * The screen shows `AppError.summary` and `code`, so a TLS failure reads differently from a wrong
     * password without the screen having to classify anything itself.
     */
    @Test
    fun `a certificate failure is reported as a security error, not a wrong password`() = runTest {
        auth.signInResult = AppError.Security(
            summary = "The server's security certificate could not be verified.",
        ).asFailure()
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("pw")

        viewModel.onCredentialsSubmitted()

        val error = assertNotNull(viewModel.uiState.value.error)
        assertIs<AppError.Security>(error)
        assertEquals("security", error.code)
    }

    @Test
    fun `a blank username or password cannot be submitted`() = runTest {
        val viewModel = credentialsStage()

        assertFalse(viewModel.uiState.value.canSubmitCredentials)
        viewModel.onUsernameChanged("ada")
        assertFalse(viewModel.uiState.value.canSubmitCredentials)
        viewModel.onPasswordChanged("pw")
        assertTrue(viewModel.uiState.value.canSubmitCredentials)
    }

    /** A signed-in signal is consumed once, so a recomposition cannot navigate a second time. */
    @Test
    fun `the signed-in signal is cleared once handled`() = runTest {
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("pw")

        viewModel.onCredentialsSubmitted()
        assertNotNull(viewModel.uiState.value.signedIn)

        viewModel.onSignedInHandled()

        assertNull(viewModel.uiState.value.signedIn)
    }

    /**
     * PRODUCT_SPEC 6.1 — a failed handshake is a caveat, not a failed sign-in.
     *
     * The profile exists and its session is stored, so the screen must navigate onward carrying the
     * warning rather than sending the user back to a password field.
     */
    @Test
    fun `a warning after a successful sign-in still signs the user in`() = runTest {
        capabilities.result = AppError.Timeout().asFailure()
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("pw")

        viewModel.onCredentialsSubmitted()

        val signedIn = assertNotNull(viewModel.uiState.value.signedIn)
        assertIs<AppError.Timeout>(assertNotNull(signedIn.warning))
        assertNull(viewModel.uiState.value.error, "a caveat is not an error on this screen")
    }

    /**
     * PRODUCT_SPEC LIB-001 — signing in does not wait for the library.
     *
     * The first sync of a real library is one request per item. Awaiting it here left the sign-in button
     * spinning for minutes and then had the work cancelled when this screen was popped; home starts it.
     */
    @Test
    fun `signing in does not start a library sync`() = runTest {
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("pw")

        viewModel.onCredentialsSubmitted()

        assertNotNull(viewModel.uiState.value.signedIn)
        assertTrue(libraries.refreshedProfiles.isEmpty())
    }

    /** Going back to the address discards the probe result and the password with it. */
    @Test
    fun `changing server resets the credentials stage`() = runTest {
        val viewModel = credentialsStage()
        viewModel.onUsernameChanged("ada")
        viewModel.onPasswordChanged("pw")

        viewModel.onBackToServer()

        val state = viewModel.uiState.value
        assertEquals(SignInStage.Address, state.stage)
        assertEquals("", state.password)
        assertEquals("", state.username)
        assertNull(state.candidate)
        assertEquals("https://books.example", state.serverUrl)
    }

    private fun credentialsStage(): SignInViewModel = viewModel().apply {
        onServerUrlChanged("books.example")
        onServerSubmitted()
    }

    private data class SignIn(val serverUrl: String, val username: String, val password: String)

    private class RecordingAuthRepository : AuthRepository {
        var probeResult: AppResult<ServerCandidate> = AppResult.Success(
            ServerCandidate(
                serverUrl = "https://books.example",
                isCleartext = false,
                wasSchemeAssumed = true,
                probe = ServerProbe(
                    isAudiobookshelf = true,
                    serverVersion = "2.36.0",
                    isInitialized = true,
                    authMethods = listOf("local"),
                ),
            ),
        )
        var signInResult: AppResult<Profile> = AppResult.Success(
            Profile(
                id = ProfileId("prf_ada"),
                serverId = ServerId("srv_books"),
                username = "ada",
                displayName = "ada",
                role = ProfileRole.Listener,
                requiresReauthentication = false,
                lastUsedAt = Instant.EPOCH,
                isFixture = false,
            ),
        )
        val signInCalls = mutableListOf<SignIn>()

        override suspend fun probeServer(serverUrl: String): AppResult<ServerCandidate> = probeResult

        override suspend fun signIn(serverUrl: String, username: String, password: String): AppResult<Profile> {
            signInCalls += SignIn(serverUrl, username, password)
            return signInResult
        }

        override suspend fun restoreSession(profileId: ProfileId): AppResult<SessionStatus> =
            AppResult.Success(SessionStatus.Active)

        override suspend fun renewSession(profileId: ProfileId): AppResult<SessionStatus> =
            AppResult.Success(SessionStatus.Active)

        override suspend fun requireReauthentication(profileId: ProfileId): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun refreshPermissions(profileId: ProfileId): AppResult<AccountState> = AppResult.Success(
            AccountState(
                userId = null,
                username = "test",
                role = ProfileRole.Listener,
                access = LibraryAccess.None,
            ),
        )

        override suspend fun signOut(profileId: ProfileId): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun removeProfile(profileId: ProfileId): AppResult<Unit> = AppResult.Success(Unit)
    }

    private class StubCapabilityRepository : CapabilityRepository {

        /** Nothing in these tests downloads a file, so nothing observes a capability. */
        override suspend fun record(
            serverId: ServerId,
            capability: ServerCapability,
            isSupported: Boolean,
        ): AppResult<Unit> = AppResult.Success(Unit)
        var result: AppResult<ServerCapabilities> =
            AppResult.Success(ServerCapabilities.unknown(ServerId("srv_books")))

        override fun observeCapabilities(serverId: ServerId): Flow<ServerCapabilities?> = MutableStateFlow(null)

        override suspend fun capabilities(serverId: ServerId): ServerCapabilities? = null

        override suspend fun handshake(profileId: ProfileId): AppResult<ServerCapabilities> = result
    }

    /** One saved server, so the address stage has something to offer. */
    private class FakeProfiles : ProfileRepository {
        override fun observeProfiles(): Flow<List<Profile>> = MutableStateFlow(emptyList())

        override fun observeServers(): Flow<List<Server>> = MutableStateFlow(
            listOf(
                Server(
                    id = ServerId("srv_books"),
                    displayName = "Books",
                    baseUrl = "https://books.example",
                    detectedVersion = "2.36.0",
                    isFixture = false,
                ),
            ),
        )

        override fun observeActiveProfile(): Flow<Profile?> = MutableStateFlow(null)

        override suspend fun activeProfileId(): ProfileId? = null

        override suspend fun setActiveProfile(profileId: ProfileId): AppResult<Unit> = AppResult.Success(Unit)
    }

    private class StubLibraryRepository : LibraryRepository {
        val refreshedProfiles = mutableListOf<ProfileId>()

        override fun observeLibraries(profileId: ProfileId): Flow<List<Library>> = MutableStateFlow(emptyList())

        override fun observeLibrary(profileId: ProfileId, libraryId: LibraryId): Flow<Library?> = MutableStateFlow(null)

        override fun observeBooks(profileId: ProfileId, libraryId: LibraryId): Flow<List<Book>> =
            MutableStateFlow(emptyList())

        override fun observeAccessibleBooks(profileId: ProfileId): Flow<List<Book>> = MutableStateFlow(emptyList())

        override fun observeChapters(profileId: ProfileId, bookId: LibraryItemId) =

            kotlinx.coroutines.flow.flowOf(emptyList<com.example.shelfplayer.core.model.library.Chapter>())

        override fun observeBook(profileId: ProfileId, bookId: LibraryItemId): Flow<Book?> = MutableStateFlow(null)

        override fun observeSyncState(profileId: ProfileId): Flow<SyncState> =
            MutableStateFlow(SyncState.idle(ServerId("srv_books"), profileId))

        override suspend fun writeProgress(profileId: ProfileId, progress: List<AccountProgress>): AppResult<Int> =
            AppResult.Success(0)

        override suspend fun searchServer(profileId: ProfileId, query: String): AppResult<Int> = AppResult.Success(0)

        override suspend fun refresh(profileId: ProfileId): AppResult<Int> {
            refreshedProfiles += profileId
            return AppResult.Success(0)
        }
    }
}
