package com.example.shelfplayer.data.auth

import android.content.Context
import androidx.datastore.core.DataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.shelfplayer.core.common.log.DefaultRedactor
import com.example.shelfplayer.core.common.log.RedactingLogger
import com.example.shelfplayer.core.common.log.RedactionPolicy
import com.example.shelfplayer.core.database.RoomDatabaseTransactionRunner
import com.example.shelfplayer.core.database.ShelfPlayerDatabase
import com.example.shelfplayer.core.datastore.AppSettingsDataSource
import com.example.shelfplayer.core.datastore.AppSettingsSerializer
import com.example.shelfplayer.core.datastore.security.LockCipher
import com.example.shelfplayer.core.datastore.security.ProfilePasscodeStore
import com.example.shelfplayer.core.datastore.security.SessionTokenStore
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryId
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ProfileRole
import com.example.shelfplayer.core.model.ServerCandidate
import com.example.shelfplayer.core.model.ServerProbe
import com.example.shelfplayer.core.model.asFailure
import com.example.shelfplayer.core.model.auth.AuthToken
import com.example.shelfplayer.core.model.auth.SessionIdentity
import com.example.shelfplayer.core.model.auth.SessionStatus
import com.example.shelfplayer.core.model.lock.ProfileLockState
import com.example.shelfplayer.core.network.gateway.PasswordChangeSession
import com.example.shelfplayer.core.network.http.ServerUrlNormalizer
import com.example.shelfplayer.core.testing.RecordingLogSink
import com.example.shelfplayer.core.testing.TestAppClock
import com.example.shelfplayer.domain.lock.ProfileLockGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PRODUCT_SPEC AUTH-001 / AUTH-002 / AUTH-003 — sign-in, profile creation and session custody, against
 * a real database, a real settings store and a real (fake-ciphered) token store.
 *
 * Only the gateway is faked. Everything below it is the production code, because the requirements under
 * test are about what ends up written where — and a test with a fake database would not have caught the
 * one thing most worth catching: a profile row and a stored credential disagreeing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DefaultAuthRepositoryTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dispatcher = UnconfinedTestDispatcher()
    private val sink = RecordingLogSink()
    private val gateway = FakeAuthGateway()
    private val cipher = ReversibleTestCipher()

    @get:Rule
    val testName = TestName()

    private lateinit var database: ShelfPlayerDatabase
    private lateinit var settingsFile: File
    private lateinit var settings: AppSettingsDataSource
    private lateinit var tokens: SessionTokenProvider
    private lateinit var repository: DefaultAuthRepository

    @Before
    fun setUp() {
        val logger = RedactingLogger(sink, DefaultRedactor(RedactionPolicy.Default))
        database = Room.inMemoryDatabaseBuilder(context, ShelfPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // Named after the test rather than after a timestamp: `@Before` runs once per test, so the name
        // is already unique, and the injected clock is deliberately frozen.
        settingsFile = File(context.cacheDir, "auth-test-${testName.methodName.hashCode()}.pb")
        settings = AppSettingsDataSource(
            dataStore = DataStoreFactory.create(
                serializer = AppSettingsSerializer(),
                scope = CoroutineScope(dispatcher),
            ) { settingsFile },
            logger = logger,
        )
        tokens = SessionTokenProvider(SessionTokenStore(context, cipher, dispatcher))
        repository = DefaultAuthRepository(
            gateway = gateway,
            urlNormalizer = ServerUrlNormalizer(),
            profileDao = database.profileDao(),
            transaction = RoomDatabaseTransactionRunner(database),
            sessionTokens = tokens,
            settings = settings,
            clock = TestAppClock(),
            logger = logger,
            ioDispatcher = dispatcher,
        )
    }

    @After
    fun tearDown() {
        database.close()
        settingsFile.delete()
        File(context.filesDir, "sessions").deleteRecursively()
    }

    // --- AUTH-001: probing before a password -------------------------------------------------------

    /** PRODUCT_SPEC AUTH-001 — a URL without a scheme is proposed as HTTPS, and the caller is told. */
    @Test
    fun `probing normalizes the address before it reaches the network`() = runTest {
        val result = repository.probeServer("books.example/")

        val candidate = assertIs<AppResult.Success<*>>(result).value as ServerCandidate
        assertEquals("https://books.example", candidate.serverUrl)
        assertTrue(candidate.wasSchemeAssumed)
        assertFalse(candidate.isCleartext)
        assertEquals(listOf("https://books.example"), gateway.probedUrls)
    }

    /**
     * A host that answers but is not Audiobookshelf must not be reported as a bad password later
     * (PRODUCT_SPEC 14.4: the user needs the right action).
     */
    @Test
    fun `a host that is not Audiobookshelf is a compatibility failure, not a login failure`() = runTest {
        gateway.probeResult = AppResult.Success(
            ServerProbe(
                isAudiobookshelf = false,
                serverVersion = null,
                isInitialized = true,
                authMethods = emptyList(),
            ),
        )

        val error = assertIs<AppResult.Failure>(repository.probeServer("https://not-abs.example")).error

        assertIs<AppError.ApiCompatibility>(error)
    }

    @Test
    fun `a server that has not finished setup cannot be signed in to`() = runTest {
        gateway.probeResult = AppResult.Success(
            ServerProbe(
                isAudiobookshelf = true,
                serverVersion = "2.36.0",
                isInitialized = false,
                authMethods = listOf("local"),
            ),
        )

        val error = assertIs<AppResult.Failure>(repository.probeServer("https://fresh.example")).error

        assertIs<AppError.Validation>(error)
    }

    @Test
    fun `an unusable address never reaches the network`() = runTest {
        val error = assertIs<AppResult.Failure>(repository.probeServer("https://host.example/?token=abc")).error

        assertIs<AppError.Validation>(error)
        assertTrue(gateway.probedUrls.isEmpty())
    }

    // --- AUTH-001/AUTH-002: sign-in and profile creation -------------------------------------------

    @Test
    fun `a successful sign-in stores the server profile and token for activation`() = runTest {
        val profile = assertIs<AppResult.Success<*>>(repository.signIn("books.example", "ada", "pw")).value
            as Profile

        val serverId = SessionIdentity.serverIdFor("https://books.example")
        assertEquals(serverId, profile.serverId)
        assertEquals("ada", profile.username)
        assertFalse(profile.isFixture)
        assertFalse(profile.requiresReauthentication)

        val storedServer = database.profileDao().findServer(serverId.value)
        assertNotNull(storedServer)
        assertEquals("https://books.example", storedServer.baseUrl)
        assertEquals("books.example", storedServer.displayName)

        val storedProfile = database.profileDao().findProfile(profile.id.value)
        assertNotNull(storedProfile)
        assertEquals("remote-user-1", storedProfile.remoteUserId)

        assertEquals("access-1", tokens.accessTokenFor(profile.id)?.value)
        assertNull(tokens.current())
        assertNull(settings.activeProfileId.first())
    }

    @Test
    fun `a TV pairing exchanges the offered token and stores only the rotated session`() = runTest {
        val profile = assertIs<AppResult.Success<Profile>>(
            repository.importTvPairingSession("books.example", AuthToken("pairing-refresh")),
        ).value

        assertEquals(listOf(FakeAuthGateway.Refresh("https://books.example", "pairing-refresh")), gateway.refreshCalls)
        assertEquals("access-1", tokens.accessTokenFor(profile.id)?.value)
        assertEquals("refresh-1", tokens.refreshTokenFor(profile.id)?.value)
        assertTrue(gateway.signInCalls.isEmpty())
        assertNull(settings.activeProfileId.first())
    }

    @Test
    fun `a pairing failure revokes the temporary session only before transfer begins`() = runTest {
        val phone = successfulSignIn()
        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(refreshToken = "tv-refresh"))
        val issuer = TvPairingSessionIssuer(gateway, repository)
        val error = AppError.Security(summary = "Pairing failed.")
        val beforeTransfer = issuer.issue("books.example", "ada", "pw") { _, token, _ ->
            assertEquals(AuthToken("tv-refresh"), token)
            error.asFailure()
        }
        val afterTransfer = issuer.issue("books.example", "ada", "pw") { _, _, started ->
            started()
            error.asFailure()
        }

        assertEquals(error, assertIs<AppResult.Failure>(beforeTransfer).error)
        assertEquals(error, assertIs<AppResult.Failure>(afterTransfer).error)
        assertEquals(listOf(FakeAuthGateway.Refresh("https://books.example", "tv-refresh")), gateway.pairingRevocations)
        assertEquals(phone.id, settings.activeProfileId.first())
        assertEquals("refresh-1", tokens.refreshTokenFor(phone.id)?.value)
    }

    @Test
    fun `an older server cannot issue a separate TV session`() = runTest {
        val probe = assertIs<AppResult.Success<ServerProbe>>(gateway.probeResult).value
        gateway.probeResult = AppResult.Success(probe.copy(serverVersion = "2.35.0"))
        val issuer = TvPairingSessionIssuer(gateway, repository)

        val result = issuer.issue("books.example", "ada", "pw") { _, _, _ -> error("must not transfer") }

        assertIs<AppError.ApiCompatibility>(assertIs<AppResult.Failure>(result).error)
        assertTrue(gateway.signInCalls.isEmpty())
    }

    /** PRODUCT_SPEC AUTH-001 — the password is used and dropped; only the token is stored. */
    @Test
    fun `no password reaches storage`() = runTest {
        repository.signIn("books.example", "ada", "correct-horse-battery-staple")

        val storedBytes = File(context.filesDir, "sessions").walkTopDown()
            .filter(File::isFile)
            .joinToString(separator = "\n") { it.readBytes().decodeToString() }
        assertFalse(storedBytes.contains("correct-horse-battery-staple"))
        val storedSettings = settingsFile.takeIf(File::isFile)?.readBytes()?.decodeToString().orEmpty()
        assertFalse(storedSettings.contains("correct-horse-battery-staple"))
    }

    @Test
    fun `changing your password adopts the new session for only the named profile`() = runTest {
        val other = successfulSignIn()
        gateway.signInResult = AppResult.Success(
            FakeAuthGateway.session(userId = "remote-user-2", username = "grace"),
        )
        val active = successfulSignIn(username = "grace")
        gateway.ownPasswordChange = AppResult.Success(
            PasswordChangeSession(AuthToken("replacement-access"), AuthToken("replacement-refresh")),
        )

        assertEquals(AppResult.Success(Unit), repository.changeOwnPassword(active.id, "old", "new"))

        assertEquals("replacement-access", tokens.current()?.token)
        assertEquals("replacement-refresh", tokens.refreshTokenFor(active.id)?.value)
        assertEquals("refresh-1", tokens.refreshTokenFor(other.id)?.value)
        assertEquals(active.id, settings.activeProfileId.first())
        assertFalse(checkNotNull(database.profileDao().findProfile(active.id.value)).requiresReauthentication)
    }

    @Test
    fun `a confirmed password change without replacement tokens requires sign-in again`() = runTest {
        val profile = successfulSignIn()

        assertEquals(AppResult.Success(Unit), repository.changeOwnPassword(profile.id, "old", "new"))

        assertNull(tokens.current())
        assertNull(tokens.refreshTokenFor(profile.id))
        assertTrue(checkNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
    }

    /** PRODUCT_SPEC AUTH-001 — "given an invalid login, then no credential material is persisted". */
    @Test
    fun `a rejected sign-in writes nothing at all`() = runTest {
        gateway.signInResult = AppError.Authentication().asFailure()

        val result = repository.signIn("books.example", "ada", "wrong")

        assertIs<AppResult.Failure>(result)
        assertTrue(database.profileDao().observeProfiles().first().isEmpty())
        assertNull(database.profileDao().findServer(SessionIdentity.serverIdFor("https://books.example").value))
        assertNull(tokens.current()?.token)
        assertNull(settings.activeProfileId.first())
    }

    /**
     * PRODUCT_SPEC AUTH-004 — reauthenticating must return to the same profile, or its downloads and
     * progress are orphaned.
     */
    @Test
    fun `signing the same account in again reuses its profile`() = runTest {
        val first = successfulSignIn()
        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(accessToken = "access-2"))

        val second = successfulSignIn()

        assertEquals(first.id, second.id)
        assertEquals(1, database.profileDao().observeProfiles().first().size)
        assertEquals("access-2", tokens.current()?.token)
    }

    /** PRODUCT_SPEC AUTH-002 — two accounts on one server are two profiles sharing one server row. */
    @Test
    fun `two accounts on one server become two profiles and one server`() = runTest {
        val ada = successfulSignIn()
        gateway.signInResult = AppResult.Success(
            FakeAuthGateway.session(accessToken = "access-grace", userId = "remote-user-2", username = "grace"),
        )

        val grace = successfulSignIn(username = "grace")

        assertEquals(ada.serverId, grace.serverId)
        assertEquals(2, database.profileDao().observeProfiles().first().size)
        assertEquals(setOf("ada", "grace"), database.profileDao().observeProfiles().first().map { it.username }.toSet())
    }

    @Test
    fun `accepted sign-in leaves the outgoing selection and credential available for handover`() = runTest {
        val outgoing = successfulSignIn()
        gateway.signInResult = AppResult.Success(
            FakeAuthGateway.session(accessToken = "access-grace", userId = "remote-user-2", username = "grace"),
        )

        val incoming = assertIs<AppResult.Success<Profile>>(repository.signIn("books.example", "grace", "pw")).value

        assertEquals(outgoing.id, settings.activeProfileId.first())
        assertEquals(outgoing.id, tokens.activeProfileId())
        assertEquals("access-grace", tokens.accessTokenFor(incoming.id)?.value)
    }

    /**
     * PRODUCT_SPEC SYNC-001 — a second sign-in must not blank the capability handshake the first one
     * established. Signing in is not a handshake, so it has nothing to put in those columns.
     */
    @Test
    fun `a second sign-in preserves the server's stored capability handshake`() = runTest {
        val ada = successfulSignIn()
        database.profileDao().updateServerCapabilities(
            serverId = ada.serverId.value,
            capabilitiesJson = """["Websocket"]""",
            authMethodsJson = """["local"]""",
            serverVersion = "2.36.0",
            detectedAt = 1_234,
        )

        gateway.signInResult = AppResult.Success(
            FakeAuthGateway.session(userId = "remote-user-2", username = "grace"),
        )
        successfulSignIn(username = "grace")

        val server = assertNotNull(database.profileDao().findServer(ada.serverId.value))
        assertEquals("""["Websocket"]""", server.capabilitiesJson)
        assertEquals(1_234L, server.capabilitiesDetectedAt)
        assertEquals("2.36.0", server.detectedVersion)
    }

    /** PRODUCT_SPEC AUTH-004 — a non-renewable session stores no refresh token to try later. */
    @Test
    fun `a session the server would not let us renew stores no refresh token`() = runTest {
        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(refreshToken = null))

        val profile = successfulSignIn()

        assertNull(tokens.refreshTokenFor(profile.id))
        assertEquals("access-1", tokens.current()?.token)
    }

    /** A renewable sign-in must not leave the previous session's refresh token behind. */
    @Test
    fun `signing in again without a refresh token discards the previous one`() = runTest {
        val profile = successfulSignIn()
        assertNotNull(tokens.refreshTokenFor(profile.id))

        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(refreshToken = null))
        successfulSignIn()

        assertNull(tokens.refreshTokenFor(profile.id))
    }

    @Test
    fun `the role the server reported is what the profile records`() = runTest {
        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(role = ProfileRole.Admin))

        assertEquals(ProfileRole.Admin, successfulSignIn().role)
    }

    // --- AUTH-004: restoring and ending a session -------------------------------------------------

    @Test
    fun `password recovery with an unreadable inventory unlocks one profile for this session`() = runTest {
        val profile = successfulSignIn()
        val inventory = File(context.filesDir, "locks").apply { writeText("unreadable inventory fixture") }
        try {
            settings.setActiveProfile(profile.id)
            val clock = TestAppClock()
            val passcodes = ProfilePasscodeStore(
                context,
                object : LockCipher {
                    override fun wrap(plaintext: ByteArray): ByteArray = plaintext
                    override fun unwrap(encrypted: ByteArray): ByteArray = encrypted
                    override fun clear() = Unit
                },
                clock,
                dispatcher,
            )
            val lock = DefaultProfileLockRepository(
                passcodes,
                ProfileLockGate(clock),
                settings,
                database.profileDao(),
                RedactingLogger(sink, DefaultRedactor(RedactionPolicy.Default)),
            )
            assertIs<ProfileLockState.Locked>(lock.observeLockState().first())
            assertTrue(lock.isActiveProfileLocked())
            lock.clearIfLocked(profile.id)
            assertEquals(ProfileLockState.Unlocked, lock.observeLockState().first())
            assertFalse(lock.isActiveProfileLocked())
            assertFalse(lock.mayActivate(ProfileId("different-fixture-profile")))
            assertTrue(inventory.isFile)
            lock.lockNow()
            assertTrue(lock.isActiveProfileLocked())
        } finally {
            inventory.delete()
        }
    }

    @Test
    fun `restoring a profile with a stored token reports an active session`() = runTest {
        val profile = successfulSignIn()

        assertEquals(AppResult.Success(SessionStatus.Active), repository.restoreSession(profile.id))
        assertEquals("access-1", tokens.current()?.token)
    }

    /**
     * PRODUCT_SPEC AUTH-003 — a credential that can no longer be decrypted requires reauthentication
     * and must not crash. This is the invalidation path a real Keystore key takes after a lock-screen
     * change; only the *handling* is reachable here (see [TokenCipher]).
     */
    @Test
    fun `a credential that can no longer be decrypted marks the profile, keeping it saved`() = runTest {
        val profile = successfulSignIn()
        cipher.loseKey()

        val status = repository.restoreSession(profile.id)

        assertEquals(AppResult.Success(SessionStatus.ReauthenticationRequired), status)
        assertNull(tokens.current()?.token)
        val stored = assertNotNull(database.profileDao().findProfile(profile.id.value))
        assertTrue(stored.requiresReauthentication, "the profile must be marked, not removed")
    }

    @Test
    fun `restoring a profile that is not saved is a validation failure`() = runTest {
        val error = assertIs<AppResult.Failure>(repository.restoreSession(ProfileId("prf_missing"))).error

        assertIs<AppError.Validation>(error)
    }

    @Test
    fun `restoring a usable session clears an earlier reauthentication mark`() = runTest {
        val profile = successfulSignIn()
        database.profileDao().setRequiresReauthentication(profile.id.value, required = true)

        repository.restoreSession(profile.id)

        assertFalse(assertNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
    }

    // --- AUTH-004: renewing a session -------------------------------------------------------------

    @Test
    fun `a renewable session is renewed with the stored refresh token and replaces both tokens`() = runTest {
        val profile = successfulSignIn()
        gateway.refreshResult = AppResult.Success(
            FakeAuthGateway.session(accessToken = "access-2", refreshToken = "refresh-2"),
        )

        val status = repository.renewSession(profile.id)

        assertEquals(AppResult.Success(SessionStatus.Active), status)
        assertEquals(
            listOf(FakeAuthGateway.Refresh("https://books.example", "refresh-1")),
            gateway.refreshCalls,
        )
        assertEquals("access-2", tokens.current()?.token)
        // The server issues a new refresh token each time; keeping the old one would work once and then
        // fail at the following renewal.
        assertEquals("refresh-2", tokens.refreshTokenFor(profile.id)?.value)
    }

    @Test
    fun `renewing clears an earlier reauthentication mark`() = runTest {
        val profile = successfulSignIn()
        database.profileDao().setRequiresReauthentication(profile.id.value, required = true)

        repository.renewSession(profile.id)

        assertFalse(assertNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
    }

    @Test
    fun `renewing a background profile does not replace the active profile credential`() = runTest {
        val ada = successfulSignIn()
        gateway.signInResult = AppResult.Success(
            FakeAuthGateway.session(
                accessToken = "access-grace",
                refreshToken = "refresh-grace",
                userId = "remote-user-2",
                username = "grace",
            ),
        )
        val grace = successfulSignIn(username = "grace")
        gateway.refreshResult = AppResult.Success(
            FakeAuthGateway.session(accessToken = "access-ada-2", refreshToken = "refresh-ada-2"),
        )

        repository.renewSession(ada.id)

        assertEquals(grace.id, tokens.activeProfileId())
        assertEquals("access-grace", tokens.current()?.token)
        assertEquals("access-ada-2", tokens.accessTokenFor(ada.id)?.value)
    }

    /**
     * PRODUCT_SPEC AUTH-004 — the case the whole `isRenewable` flag exists for. A session the server
     * never issued a refresh token for is marked for reauthentication and never silently signed out.
     */
    @Test
    fun `a session with no refresh token is marked rather than renewed`() = runTest {
        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(refreshToken = null))
        val profile = successfulSignIn()

        val status = repository.renewSession(profile.id)

        assertEquals(AppResult.Success(SessionStatus.ReauthenticationRequired), status)
        assertTrue(gateway.refreshCalls.isEmpty(), "there is no token to attempt a renewal with")
        assertTrue(assertNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
    }

    @Test
    fun `a refused renewal marks the profile and keeps everything else`() = runTest {
        val profile = successfulSignIn()
        gateway.refreshResult = AppError.Authentication().asFailure()

        val status = repository.renewSession(profile.id)

        assertEquals(AppResult.Success(SessionStatus.ReauthenticationRequired), status)
        val stored = assertNotNull(database.profileDao().findProfile(profile.id.value))
        assertTrue(stored.requiresReauthentication)
        assertEquals("ada", stored.username)
    }

    @Test
    fun `a rejected refresh cannot be renewed again or restored from storage`() = runTest {
        val profile = successfulSignIn()
        gateway.refreshResult = AppError.Authentication().asFailure()

        val first = repository.renewSession(profile.id)
        val next = repository.renewSession(profile.id)
        val restoration = repository.restoreSession(profile.id)

        assertEquals(1, gateway.refreshCalls.size)
        assertEquals(AppResult.Success(SessionStatus.ReauthenticationRequired), first)
        assertEquals(first, next)
        assertEquals(first, restoration)
        assertNull(tokens.current())
        assertNull(tokens.accessTokenFor(profile.id))
        assertNull(tokens.refreshTokenFor(profile.id))
        assertTrue(assertNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
    }

    @Test
    fun `an unavailable server preserves the profile and allows renewal when it returns`() = runTest {
        val profile = successfulSignIn()
        val originalRefresh = tokens.refreshTokenFor(profile.id)

        assertNotNull(originalRefresh)
        for (error in listOf(AppError.Network(), AppError.Timeout(), AppError.Server(statusCode = 503))) {
            gateway.refreshResult = error.asFailure()
            assertEquals(error.asFailure(), repository.renewSession(profile.id))
            assertFalse(assertNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
            assertEquals(originalRefresh, tokens.refreshTokenFor(profile.id))
            assertEquals("access-1", tokens.accessTokenFor(profile.id)?.value)
        }

        gateway.refreshResult =
            AppResult.Success(FakeAuthGateway.session(accessToken = "access-2", refreshToken = "refresh-2"))
        assertEquals(AppResult.Success(SessionStatus.Active), repository.renewSession(profile.id))
        assertEquals("refresh-2", tokens.refreshTokenFor(profile.id)?.value)
    }

    @Test
    fun `renewing a profile that is not saved is a validation failure`() = runTest {
        val error = assertIs<AppResult.Failure>(repository.renewSession(ProfileId("prf_missing"))).error

        assertIs<AppError.Validation>(error)
        assertTrue(gateway.refreshCalls.isEmpty())
    }

    /** The trap AUTH-003 exists to avoid: clearing storage but leaving the process authenticated. */
    @Test
    fun `signing out clears the token in memory as well as on disk`() = runTest {
        val profile = successfulSignIn()

        repository.signOut(profile.id)

        assertNull(tokens.current()?.token)
        assertNull(tokens.accessTokenFor(profile.id))
        assertNull(tokens.refreshTokenFor(profile.id))
    }

    /** PRODUCT_SPEC AUTH-004 — signing out keeps the profile so reauthenticating restores it. */
    @Test
    fun `signing out keeps the profile and marks it for reauthentication`() = runTest {
        val profile = successfulSignIn()

        repository.signOut(profile.id)

        val stored = assertNotNull(database.profileDao().findProfile(profile.id.value))
        assertTrue(stored.requiresReauthentication)
    }

    /** PRODUCT_SPEC 5.2 — the sign-out carries the credential of the profile being signed out. */
    @Test
    fun `signing out sends that profile's own token to its own server`() = runTest {
        val profile = successfulSignIn()

        repository.signOut(profile.id)

        assertEquals(
            listOf(FakeAuthGateway.SignOut("https://books.example", "access-1")),
            gateway.signOutCalls,
        )
    }

    /** A user who asked to sign out is signed out, even if their server is unreachable. */
    @Test
    fun `a server that refuses the sign-out does not keep the local session alive`() = runTest {
        val profile = successfulSignIn()
        gateway.signOutResult = AppError.Network().asFailure()

        assertIs<AppResult.Success<*>>(repository.signOut(profile.id))
        assertNull(tokens.current()?.token)
    }

    // --- 5.2: refreshing permissions ---------------------------------------------------------------

    /**
     * PRODUCT_SPEC 5.2 — a grant narrowed on the server is a grant narrowed here.
     *
     * The device-run failure this closes: a library was revoked from an account and stayed on its shelf,
     * because the grant recorded at sign-in was never asked about again.
     */
    @Test
    fun `a refresh replaces the stored grant with what the server now reports`() = runTest {
        val profile = successfulSignIn()
        assertTrue(assertNotNull(database.profileDao().findProfile(profile.id.value)).hasAllLibraryAccess)

        gateway.currentAccountResult = AppResult.Success(
            FakeAuthGateway.account(
                accessibleLibraryIds = listOf(LibraryId("lib-nonfiction")),
                hasAllLibraryAccess = false,
                hasAllTagAccess = false,
            ),
        )
        val refreshed = repository.refreshPermissions(profile.id)

        assertIs<AppResult.Success<*>>(refreshed)
        val stored = assertNotNull(database.profileDao().findProfile(profile.id.value))
        assertFalse(stored.hasAllLibraryAccess)
        assertFalse(stored.hasAllTagAccess)
        assertEquals("""["lib-nonfiction"]""", stored.accessibleLibrariesJson)
    }

    /**
     * PRODUCT_SPEC DL-001 — the download permission is persisted at sign-in rather than parsed and dropped.
     *
     * `user.permissions.download` has been on the wire since the first capture and reached nothing: the
     * mapper read it, `LibraryAccess` did not carry it, and no column existed to write it to. DL-001's first
     * criterion — the download button is visible only when the server grants it — had no plumbing at all.
     */
    @Test
    fun `sign-in records whether the server allows downloading`() = runTest {
        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(canDownload = true))

        val profile = successfulSignIn()

        assertTrue(assertNotNull(database.profileDao().findProfile(profile.id.value)).canDownload)
        assertTrue(profile.canDownload, "and the domain model the screens read carries it too")
    }

    /**
     * PRODUCT_SPEC 5.2 / DL-001 — a permission revoked on the server is revoked here.
     *
     * The same path that narrows a library grant, for the same reason: a permission recorded at sign-in and
     * never asked about again is a permission that outlives its removal. Tested in the revoking direction
     * because that is the one that matters — a stale *grant* offers an action the server will refuse.
     */
    @Test
    fun `a refresh withdraws a download permission the server has revoked`() = runTest {
        gateway.signInResult = AppResult.Success(FakeAuthGateway.session(canDownload = true))
        val profile = successfulSignIn()
        assertTrue(assertNotNull(database.profileDao().findProfile(profile.id.value)).canDownload)

        gateway.currentAccountResult = AppResult.Success(FakeAuthGateway.account(canDownload = false))
        assertIs<AppResult.Success<*>>(repository.refreshPermissions(profile.id))

        assertFalse(assertNotNull(database.profileDao().findProfile(profile.id.value)).canDownload)
    }

    /** PRODUCT_SPEC 5.1 — a role changed on the server changes which actions the UI offers. */
    @Test
    fun `a refresh records a role the server has changed`() = runTest {
        val profile = successfulSignIn()

        gateway.currentAccountResult = AppResult.Success(FakeAuthGateway.account(role = ProfileRole.Admin))
        repository.refreshPermissions(profile.id)

        assertEquals("Admin", assertNotNull(database.profileDao().findProfile(profile.id.value)).role)
    }

    /** PRODUCT_SPEC 5.2 — asked as the profile named, with that profile's own credential. */
    @Test
    fun `a refresh asks the profile's own server with the profile's own token`() = runTest {
        val profile = successfulSignIn()

        repository.refreshPermissions(profile.id)

        assertEquals(
            listOf(FakeAuthGateway.CurrentAccount("https://books.example", "access-1")),
            gateway.currentAccountCalls,
        )
    }

    /**
     * PRODUCT_SPEC AUTH-004 — an account disabled on the server is marked, not silently left signed in.
     *
     * A device run found the asymmetry from the other side: disabling a user did lock them out, while
     * changing their password did not, because Audiobookshelf does not invalidate tokens on a password
     * change. This call is what notices either of them.
     */
    @Test
    fun `a refusal marks the profile as needing to sign in again`() = runTest {
        val profile = successfulSignIn()
        gateway.currentAccountResult = AppError.Authorization(
            summary = "This account has been disabled on the server.",
        ).asFailure()

        assertIs<AppResult.Failure>(repository.refreshPermissions(profile.id))

        assertTrue(assertNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
    }

    /**
     * …and being offline is not a permission change.
     *
     * Treating an unreachable server as a revocation would empty a user's library every time they lost
     * signal, which is product priority 3 read backwards.
     */
    @Test
    fun `an unreachable server leaves the stored grant exactly as it was`() = runTest {
        val profile = successfulSignIn()
        gateway.currentAccountResult = AppError.Network().asFailure()

        assertIs<AppResult.Failure>(repository.refreshPermissions(profile.id))

        val stored = assertNotNull(database.profileDao().findProfile(profile.id.value))
        assertTrue(stored.hasAllLibraryAccess)
        assertFalse(stored.requiresReauthentication)
    }

    /** A token that still works is proof the profile does not need reauthenticating. */
    @Test
    fun `a successful refresh clears an outstanding reauthentication mark`() = runTest {
        val profile = successfulSignIn()
        database.profileDao().setRequiresReauthentication(profile.id.value, required = true)

        repository.refreshPermissions(profile.id)

        assertFalse(assertNotNull(database.profileDao().findProfile(profile.id.value)).requiresReauthentication)
    }

    // --- AUTH-002: removing a profile -------------------------------------------------------------

    @Test
    fun `removing a profile deletes its row, its credential and its selection`() = runTest {
        val profile = successfulSignIn()

        repository.removeProfile(profile.id)

        assertNull(database.profileDao().findProfile(profile.id.value))
        assertNull(tokens.accessTokenFor(profile.id))
        assertNull(settings.activeProfileId.first())
    }

    /** PRODUCT_SPEC AUTH-002 — "removing one profile does not remove another profile's data". */
    @Test
    fun `removing one profile leaves the other's credential and selection intact`() = runTest {
        val ada = successfulSignIn()
        gateway.signInResult = AppResult.Success(
            FakeAuthGateway.session(accessToken = "access-grace", userId = "remote-user-2", username = "grace"),
        )
        val grace = successfulSignIn(username = "grace")

        repository.removeProfile(ada.id)

        assertNull(database.profileDao().findProfile(ada.id.value))
        assertNotNull(database.profileDao().findProfile(grace.id.value))
        assertEquals("access-grace", tokens.accessTokenFor(grace.id)?.value)
        // grace was the active profile, and removing ada must not have disturbed that.
        assertEquals(grace.id, settings.activeProfileId.first())
    }

    // --- PRODUCT_SPEC 14.5: what the logs may contain ---------------------------------------------

    @Test
    fun `no log line carries a token, a password, a host or a username`() = runTest {
        val profile = successfulSignIn()
        repository.signOut(profile.id)
        repository.removeProfile(profile.id)

        // `sink` records lines *after* redaction, which is what actually reaches the device log.
        listOf("access-1", "refresh-1", "pw", "books.example", "ada").forEach { secret ->
            assertFalse(sink.text.contains(secret), "a log line leaked \"$secret\"")
        }
    }

    private suspend fun successfulSignIn(username: String = "ada"): Profile {
        val result = repository.signIn("books.example", username, "pw")
        val profile = assertIs<AppResult.Success<Profile>>(result).value
        settings.setActiveProfile(profile.id)
        repository.restoreSession(profile.id)
        return profile
    }
}
