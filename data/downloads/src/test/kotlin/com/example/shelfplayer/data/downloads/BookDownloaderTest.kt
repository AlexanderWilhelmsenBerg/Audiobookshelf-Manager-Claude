package com.example.shelfplayer.data.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.shelfplayer.core.common.log.DefaultRedactor
import com.example.shelfplayer.core.common.log.RedactingLogger
import com.example.shelfplayer.core.common.log.RedactionPolicy
import com.example.shelfplayer.core.database.ShelfPlayerDatabase
import com.example.shelfplayer.core.database.entity.ProfileEntity
import com.example.shelfplayer.core.database.entity.ServerEntity
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ProfileRole
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.download.DownloadPaths
import com.example.shelfplayer.core.model.download.DownloadProgress
import com.example.shelfplayer.core.model.download.DownloadState
import com.example.shelfplayer.core.model.download.OfflineBook
import com.example.shelfplayer.core.model.download.OfflineFile
import com.example.shelfplayer.core.model.download.StorageVolumeOption
import com.example.shelfplayer.core.model.getOrNull
import com.example.shelfplayer.core.network.gateway.DownloadApi
import com.example.shelfplayer.core.network.gateway.FileTransfer
import com.example.shelfplayer.core.testing.RecordingLogSink
import com.example.shelfplayer.core.testing.TestAppClock
import com.example.shelfplayer.domain.download.BookAssetSource
import com.example.shelfplayer.domain.download.BookAssets
import com.example.shelfplayer.domain.download.DownloadClaimAccess
import com.example.shelfplayer.domain.repository.DownloadRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.OutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PRODUCT_SPEC DL-001 / DL-003 — a whole book, and what happens to it afterwards.
 *
 * The filesystem is real and the gateway is faked, the same split `FileDownloaderTest` uses: everything
 * worth asserting is about what is on disk and in the manifest once a run ends, and a fake filesystem would
 * only prove that a fake was asked nicely.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookDownloaderTest {

    private lateinit var database: ShelfPlayerDatabase
    private lateinit var repository: DefaultDownloadRepository
    private lateinit var storage: DownloadStorage
    private lateinit var downloader: BookDownloader
    private lateinit var copyLocks: DownloadCopyLocks
    private lateinit var roots: MutableDownloadRoots
    private lateinit var internalRoot: File
    private lateinit var cardRoot: File
    private val api = ScriptedDownloadApi()
    private var afterManifestSnapshot: suspend () -> Unit = {}

    @Before
    fun setUp() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, ShelfPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        internalRoot = context.filesDir
        cardRoot = File(context.cacheDir, "book-downloader-card").apply {
            deleteRecursively()
            mkdirs()
        }
        roots = MutableDownloadRoots(internalRoot, cardRoot)
        storage = DownloadStorage(context, roots)
        copyLocks = DownloadCopyLocks()
        val logger = RedactingLogger(RecordingLogSink(), DefaultRedactor(RedactionPolicy.Default))
        repository = DefaultDownloadRepository(
            downloadDao = database.downloadDao(),
            storage = storage,
            copyLocks = copyLocks,
            clock = TestAppClock(),
            ioDispatcher = UnconfinedTestDispatcher(),
        )
        val snapshotSource = repository
        downloader = BookDownloader(
            repository = object : DownloadRepository by snapshotSource {
                override fun observeAll() = snapshotSource.observeAll().map { snapshot ->
                    afterManifestSnapshot()
                    snapshot
                }
            },
            downloads = api,
            fileDownloader = FileDownloader(
                downloads = api,
                storage = storage,
                repository = repository,
                // Robolectric has no media stack, so the container check is a decision here
                // rather than a parser. `FileDownloaderTest` covers what it decides.
                verifier = MediaContainerVerifier { true },
                capabilities = RecordingCapabilities(),
                logger = logger,
            ),
            storage = storage,
            copyLocks = copyLocks,
            logger = logger,
            claimAccess = DownloadClaimAccess(
                repository,
                fixtureProfiles(),
                object : BookAssetSource {
                    override suspend fun assetsFor(profileId: ProfileId, bookId: LibraryItemId): AppResult<BookAssets> =
                        AppResult.Success(BookAssets(files(), coverUrl = null, estimatedBytes = 300))
                },
            ),
        )
        seedAccounts()
    }

    @After
    fun tearDown() {
        database.close()
        File(internalRoot, DownloadPaths.ROOT_DIRECTORY).deleteRecursively()
        cardRoot.deleteRecursively()
        api.reset()
    }

    /** Every file, then the commit that makes the book playable offline. */
    @Test
    fun `a book downloads every one of its files and becomes complete`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())

        val done = assertNotNull(downloader.download(ADA, SERVER, BOOK).getOrNull())

        assertEquals(DownloadState.Complete, done.state)
        assertTrue(done.isComplete)
        assertEquals(3, api.fetched.size, "one request per file")
        assertEquals(listOf("file-1", "file-2", "file-3"), api.fetched, "in playback order")
        done.files.forEach { file -> assertTrue(File(java.net.URI(file.uri)).exists(), file.uri) }
    }

    /** R-122: queued work still carries Ada's id after her claim and profile disappear. */
    @Test
    fun `shared transfer survives removal of its original profile`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        repository.request(SERVER, BOOK, GRACE, files())
        assertEquals(false, downloader.remove(ADA, SERVER, BOOK).getOrNull())
        database.profileDao().deleteProfile(ADA.value)
        api.credentialErrors = mapOf(ADA to AppError.Authentication())

        val done = assertIs<AppResult.Success<OfflineBook>>(downloader.download(ADA, SERVER, BOOK))

        assertTrue(done.value.isComplete)
        assertEquals(listOf(GRACE, GRACE, GRACE), api.fileProfiles)
        assertEquals(listOf(GRACE), api.coverProfiles)
        assertEquals(setOf(GRACE), repository.observe(SERVER, BOOK).first()?.requestedBy)
    }

    @Test
    fun `shared transfer changes owner between files after the original profile is removed`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        repository.request(SERVER, BOOK, GRACE, files())
        api.afterWrite = {
            downloader.remove(ADA, SERVER, BOOK)
            database.profileDao().deleteProfile(ADA.value)
            api.credentialErrors = mapOf(ADA to AppError.Authentication())
        }

        assertIs<AppResult.Success<*>>(downloader.download(ADA, SERVER, BOOK))

        assertEquals(listOf(ADA, GRACE, GRACE), api.fileProfiles)
        assertEquals(listOf(GRACE), api.coverProfiles)
        assertTrue(repository.observe(SERVER, BOOK).first()?.isComplete == true)
    }

    @Test
    fun `shared transfer can use another claimant after authentication expires during a request`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        repository.request(SERVER, BOOK, GRACE, files())
        api.credentialErrors = mapOf(ADA to AppError.Authentication())

        assertIs<AppResult.Success<*>>(downloader.download(ADA, SERVER, BOOK))

        assertEquals(listOf(ADA, GRACE, GRACE, GRACE), api.fileProfiles)
        assertEquals(setOf(ADA, GRACE), repository.observe(SERVER, BOOK).first()?.requestedBy)
    }

    @Test
    fun `unclaimed queued work cannot fetch more media`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        repository.release(SERVER, BOOK, ADA)

        assertIs<AppResult.Failure>(downloader.download(ADA, SERVER, BOOK))

        assertTrue(api.fileProfiles.isEmpty())
        assertTrue(api.coverProfiles.isEmpty())
        assertTrue(partsIn(itemDirectory()).isEmpty())
    }

    @Test
    fun `replacement owner resumes validated partial bytes and keeps committed audio`() = runTest {
        val committed = interruptedSharedTransfer()
        val partial = assertNotNull(repository.observe(SERVER, BOOK).first()).files[1]
        repository.updateFile(SERVER, BOOK, partial.copy(eTag = "\"file-2\""))
        api.honorRanges = true

        val done = assertIs<AppResult.Success<OfflineBook>>(downloader.download(ADA, SERVER, BOOK)).value

        assertEquals(committed.uri, done.files[0].uri)
        assertEquals(8, File(java.net.URI(done.files[0].uri)).length())
        assertEquals(4, api.resumeOffsets.last { it.first == "file-2" }.second)
        assertEquals("\"file-2\"", api.validators.last { it.first == "file-2" }.second)
        assertEquals(8, File(java.net.URI(done.files[1].uri)).length())
        assertEquals(listOf("file-1", "file-2", "file-2", "file-3"), api.fetched)
        assertEquals(listOf(ADA, ADA, GRACE, GRACE), api.fileProfiles)
    }

    @Test
    fun `replacement owner restarts an unvalidated part without discarding committed audio`() = runTest {
        val committed = interruptedSharedTransfer()
        api.honorRanges = true

        val done = assertIs<AppResult.Success<OfflineBook>>(downloader.download(ADA, SERVER, BOOK)).value

        assertEquals(committed.uri, done.files[0].uri)
        assertEquals(0, api.resumeOffsets.last { it.first == "file-2" }.second)
        assertNull(api.validators.last { it.first == "file-2" }.second)
        assertEquals(8, File(java.net.URI(done.files[1].uri)).length(), "replacement body is not appended")
        assertEquals(listOf("file-1", "file-2", "file-2", "file-3"), api.fetched)
    }

    private suspend fun interruptedSharedTransfer(): OfflineFile {
        repository.request(SERVER, BOOK, ADA, files())
        repository.request(SERVER, BOOK, GRACE, files())
        api.truncateOn = "file-2"
        assertIs<AppResult.Failure>(downloader.download(ADA, SERVER, BOOK))
        repository.markPaused(SERVER, BOOK)
        val stored = assertNotNull(repository.observe(SERVER, BOOK).first())
        assertEquals(4, stored.files[1].downloadedBytes)
        assertEquals(DownloadState.Complete, stored.files[0].state)
        downloader.remove(ADA, SERVER, BOOK)
        database.profileDao().deleteProfile(ADA.value)
        api.credentialErrors = mapOf(ADA to AppError.Authentication())
        api.truncateOn = null
        repository.markQueued(SERVER, BOOK)
        return stored.files[0]
    }

    /**
     * PRODUCT_SPEC DL-001 — the progress a notification and a ring read, weighted by bytes.
     *
     * The middle file is ten times the others, so a fraction that counted *files* would report a third
     * after the first one and this asserts otherwise. A book whose parts differ in length is the normal
     * case, not an edge one.
     */
    @Test
    fun `progress is weighted by size rather than by file count`() = runTest {
        repository.request(SERVER, BOOK, ADA, files(sizes = listOf(100, 1_000, 100)))
        val seen = mutableListOf<DownloadProgress>()
        api.bodyBytesByFile = mapOf(
            "file-1" to 100,
            "file-2" to 1_000,
            "file-3" to 100,
        )

        downloader.download(ADA, SERVER, BOOK) { seen += it }

        assertTrue(seen.isNotEmpty())
        val afterFirst = seen.first { it.fraction > 0f }
        assertTrue(
            afterFirst.fraction < 0.2f,
            "the first of three files is a twelfth of the bytes, not a third: ${afterFirst.fraction}",
        )
        assertEquals(1_200L, seen.last().totalBytes)
        assertEquals(1_200L, seen.last().downloadedBytes)
        assertEquals(1f, seen.last().fraction)
    }

    /**
     * The first failure ends the run, and nothing already fetched is thrown away.
     *
     * Continuing would spend a metered connection on files that cannot make the book playable anyway — it is
     * not `Downloaded` until all of them are committed — and would turn one bad moment into three failures.
     */
    @Test
    fun `a failed file stops the book and keeps what arrived`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        api.failOn = "file-2"

        assertIs<AppResult.Failure>(downloader.download(ADA, SERVER, BOOK))

        val stored = assertNotNull(repository.observe(SERVER, BOOK).first())
        assertEquals(DownloadState.Failed, stored.state)
        assertEquals(
            listOf(DownloadState.Complete, DownloadState.Failed, DownloadState.Queued),
            stored.files.map { it.state },
            "the third was never attempted",
        )
        assertEquals(listOf("file-1", "file-2"), api.fetched)
    }

    @Test
    fun `removing owner during transfer stays queued and retryable without falling back internally`() = runTest {
        roots.selectedUuid = MutableDownloadRoots.CARD_UUID
        val requested = assertNotNull(repository.request(SERVER, BOOK, ADA, files()).getOrNull())
        assertEquals(MutableDownloadRoots.CARD_UUID, requested.storageVolumeUuid)
        api.afterWrite = { roots.cardAvailable = false }

        val failure = assertIs<AppResult.Failure>(downloader.download(ADA, SERVER, BOOK))
        val stored = assertNotNull(repository.observe(SERVER, BOOK).first())

        assertIs<AppError.Storage>(failure.error)
        assertTrue(failure.error.isRetryable)
        assertEquals(DownloadState.Queued, stored.state)
        assertEquals(
            listOf(DownloadState.Queued, DownloadState.Queued, DownloadState.Queued),
            stored.files.map { it.state },
        )
        assertEquals(setOf(ADA), stored.requestedBy)
        assertTrue(partsIn(itemDirectory(cardRoot)).isNotEmpty(), "the interrupted bytes stay with their owner")
        assertFalse(itemDirectory(internalRoot).exists(), "the next write must not fall back to internal storage")
    }

    /** And a retry picks up where it stopped rather than re-fetching what is already committed. */
    @Test
    fun `a retry only fetches what is missing`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        api.failOn = "file-2"
        downloader.download(ADA, SERVER, BOOK)
        api.failOn = null
        api.fetched.clear()

        val done = assertNotNull(downloader.download(ADA, SERVER, BOOK).getOrNull())

        assertTrue(done.isComplete)
        assertEquals(listOf("file-2", "file-3"), api.fetched, "the committed first file was not fetched again")
    }

    /**
     * PRODUCT_SPEC DL-003 criterion 5 — removing releases a claim, and only the last one deletes.
     *
     * Both halves in one test because the assertion is the *transition*: after Ada releases, Grace's copy is
     * still on disk; after Grace does, it is gone. Either half alone would pass against a `remove` that
     * always deleted or never did.
     */
    @Test
    fun `removing deletes only when the last profile lets go`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        downloader.download(ADA, SERVER, BOOK)
        repository.request(SERVER, BOOK, GRACE, files())
        val onDisk = itemDirectory()

        assertEquals(false, downloader.remove(ADA, SERVER, BOOK).getOrNull(), "Grace still wants it")
        assertTrue(onDisk.exists(), "so nothing on disk changed")

        assertEquals(true, downloader.remove(GRACE, SERVER, BOOK).getOrNull())
        assertFalse(onDisk.exists(), "the files are gone")
        assertNull(repository.observe(SERVER, BOOK).first(), "and so is the manifest")
    }

    @Test
    fun `profile without a claim cannot delete another profiles sole copy`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        downloader.download(ADA, SERVER, BOOK)
        val onDisk = itemDirectory()

        assertEquals(false, downloader.remove(GRACE, SERVER, BOOK).getOrNull())

        val stored = assertNotNull(repository.observe(SERVER, BOOK).first())
        assertTrue(onDisk.exists())
        assertEquals(setOf(ADA), stored.requestedBy)
    }

    @Test
    fun `last claim removal preserves card copy manifest and claim while owner is unavailable`() = runTest {
        roots.selectedUuid = MutableDownloadRoots.CARD_UUID
        repository.request(SERVER, BOOK, ADA, files())
        downloader.download(ADA, SERVER, BOOK)
        val onDisk = itemDirectory(cardRoot)
        assertTrue(onDisk.exists())
        roots.cardAvailable = false

        val failure = assertIs<AppResult.Failure>(downloader.remove(ADA, SERVER, BOOK))
        val stored = assertNotNull(repository.observe(SERVER, BOOK).first())

        assertIs<AppError.Storage>(failure.error)
        assertTrue(failure.error.isRetryable)
        assertTrue(onDisk.exists(), "unreachable owner must not be treated as already deleted")
        assertEquals(setOf(ADA), stored.requestedBy, "the last claim must survive a failed physical delete")
        assertTrue(stored.isComplete, "temporary storage absence must not corrupt durable completion")

        roots.cardAvailable = true
        assertTrue(stored.files.all { file -> File(java.net.URI(file.uri)).exists() })
    }

    /**
     * PRODUCT_SPEC DL-001 — a `.part` outlives a failure on purpose, and outlives its manifest by mistake.
     *
     * The sweep is for the second. A book whose manifest went — an item deleted upstream, a crash between
     * the bytes and the row — leaves files nothing will ever ask for and nothing else in the app would ever
     * find, because every other path starts from a manifest.
     */
    @Test
    fun `the sweep removes files no manifest claims, and leaves the ones that are claimed`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        downloader.download(ADA, SERVER, BOOK)

        val orphan = File(itemDirectory().parentFile, "vanished-book").apply {
            mkdirs()
            File(this, "file-9.mp3.part").writeText("bytes nobody will ever ask for")
        }

        val reclaimed = assertNotNull(downloader.sweepOrphans().getOrNull())

        assertFalse(orphan.exists(), "the orphan went")
        assertTrue(reclaimed > 0, "and its bytes were counted")
        assertTrue(itemDirectory().exists(), "while the claimed book was left alone")
    }

    @Test
    fun `startup sweep cannot delete a download claimed after its manifest snapshot`() = runTest {
        val directory = itemDirectory().apply { mkdirs() }
        val unrelated = File(directory.parentFile, "stale").apply { mkdirs() }
        File(unrelated, "old.part").writeText("orphan")
        afterManifestSnapshot = {
            assertIs<AppResult.Success<*>>(repository.request(SERVER, BOOK, ADA, files()))
            assertIs<AppResult.Success<*>>(downloader.download(ADA, SERVER, BOOK))
        }

        val reclaimed = downloader.sweepOrphans().getOrNull()

        val live = assertNotNull(repository.observe(SERVER, BOOK).first())
        assertTrue(live.isComplete)
        assertTrue(live.files.all { File(java.net.URI(it.uri)).isFile }, "newly committed audio disappeared")
        assertFalse(unrelated.exists())
        assertEquals(6L, reclaimed)
    }

    @Test
    fun `startup sweep skips an in-flight claim and a later sweep can reclaim an abandoned part`() = runTest {
        val part = File(itemDirectory().apply { mkdirs() }, "audio.part").apply { writeText("resume") }
        copyLocks.withLock(SERVER, BOOK) {
            assertEquals(0L, downloader.sweepOrphans().getOrNull())
            assertTrue(part.isFile)
        }

        assertEquals(6L, downloader.sweepOrphans().getOrNull())
        assertFalse(part.exists())
    }

    /** Discarding a partial download keeps the manifest, so the book reads as not-downloaded rather than gone. */
    @Test
    fun `discarding partials keeps the manifest`() = runTest {
        repository.request(SERVER, BOOK, ADA, files())
        // Bytes written and then the connection dropped, which is the only way a part survives a failure.
        api.truncateOn = "file-1"
        downloader.download(ADA, SERVER, BOOK)
        assertTrue(partsIn(itemDirectory()).isNotEmpty(), "a part exists to discard")

        downloader.discardPartials(SERVER, BOOK)

        assertTrue(partsIn(itemDirectory()).isEmpty())
        assertNotNull(repository.observe(SERVER, BOOK).first(), "the book is still known, just not downloaded")
    }

    @Test
    fun `partial inspection and discard fail safely while removable owner is absent`() = runTest {
        roots.selectedUuid = MutableDownloadRoots.CARD_UUID
        repository.request(SERVER, BOOK, ADA, files())
        api.truncateOn = "file-1"
        downloader.download(ADA, SERVER, BOOK)
        val cardItem = itemDirectory(cardRoot)
        assertTrue(partsIn(cardItem).isNotEmpty())

        roots.cardAvailable = false

        val measured = assertIs<AppResult.Failure>(downloader.partialBytes(SERVER, BOOK))
        val discarded = assertIs<AppResult.Failure>(downloader.discardPartials(SERVER, BOOK))

        assertTrue(measured.error.isRetryable)
        assertTrue(discarded.error.isRetryable)
        assertTrue(partsIn(cardItem).isNotEmpty(), "absent storage must not be reported as zero reclaimed bytes")
    }

    private fun itemDirectory(root: File = internalRoot) = File(
        root,
        DownloadPaths.itemDirectory(SERVER.value, BOOK.value).joinToString(File.separator),
    )

    private fun fixtureProfiles(): ProfileRepository = object : ProfileRepository {
        override fun observeProfiles() = database.profileDao().observeProfiles().map { rows ->
            rows.map { row ->
                Profile(
                    id = ProfileId(row.profileId),
                    serverId = ServerId(row.serverId),
                    username = row.username,
                    displayName = row.displayName,
                    role = ProfileRole.Listener,
                    requiresReauthentication = row.requiresReauthentication,
                    lastUsedAt = null,
                    isFixture = row.isFixture,
                    canDownload = row.canDownload,
                )
            }
        }
        override fun observeServers(): Nothing = error("Transfer does not resolve a server through the UI")
        override fun observeActiveProfile(): Nothing = error("Transfer must not read the active profile")
        override suspend fun activeProfileId(): Nothing = error("Transfer must not read the active profile")
        override suspend fun setActiveProfile(profileId: ProfileId): Nothing =
            error("Transfer must not switch profiles")
    }

    private fun partsIn(directory: File) = directory.listFiles().orEmpty().filter { DownloadPaths.isPart(it.name) }

    private fun files(sizes: List<Long> = listOf(100, 100, 100)) = sizes.mapIndexed { index, size ->
        OfflineFile(
            remoteFileId = "file-${index + 1}",
            index = index,
            uri = "",
            state = DownloadState.Queued,
            expectedBytes = size,
            downloadedBytes = 0,
            mimeType = "audio/mpeg",
            duration = null,
            eTag = null,
            lastModified = null,
        )
    }

    /** Writes a body the size the caller asked for, records what it was asked for, and can be told to fail. */
    private class ScriptedDownloadApi : DownloadApi {
        val fetched = mutableListOf<String>()
        val fileProfiles = mutableListOf<ProfileId>()
        val coverProfiles = mutableListOf<ProfileId>()
        val resumeOffsets = mutableListOf<Pair<String, Long>>()
        val validators = mutableListOf<Pair<String, String?>>()
        var honorRanges = false
        var credentialErrors: Map<ProfileId, AppError> = emptyMap()
        var failOn: String? = null
        var afterWrite: (suspend () -> Unit)? = null
        var bodyBytesByFile: Map<String, Int> = emptyMap()

        /** Writes bytes and *then* fails, which is how a real dropped connection leaves a `.part` behind. */
        var truncateOn: String? = null

        override suspend fun fetchFile(
            profileId: ProfileId,
            bookId: LibraryItemId,
            fileId: String,
            sink: (Boolean) -> OutputStream,
            resumeFrom: Long,
            validator: String?,
            onProgress: (Long) -> Unit,
        ): AppResult<FileTransfer> {
            fileProfiles += profileId
            credentialErrors[profileId]?.let { return AppResult.Failure(it) }
            fetched += fileId
            resumeOffsets += fileId to resumeFrom
            validators += fileId to validator
            if (fileId == failOn) return AppResult.Failure(AppError.Network())
            if (fileId == truncateOn) {
                sink(false).use { stream -> stream.write(ByteArray(BODY_BYTES / 2)) }
                return AppResult.Failure(AppError.Network())
            }
            val body = ByteArray(bodyBytesByFile[fileId] ?: BODY_BYTES) { 'a'.code.toByte() }
            val resumed = honorRanges && resumeFrom > 0 && validator != null
            val remaining = if (resumed) body.copyOfRange(resumeFrom.toInt(), body.size) else body
            sink(resumed).use { stream -> stream.write(remaining) }
            onProgress(if (resumed) resumeFrom + remaining.size else body.size.toLong())
            afterWrite?.invoke()
            afterWrite = null
            return AppResult.Success(
                FileTransfer(
                    bytesWritten = remaining.size.toLong(),
                    totalBytes = body.size.toLong(),
                    wasResumed = resumed,
                    eTag = "\"$fileId\"",
                    lastModified = null,
                    contentType = "audio/mpeg",
                ),
            )
        }

        override suspend fun fetchCover(
            profileId: ProfileId,
            bookId: LibraryItemId,
            sink: () -> OutputStream,
        ): AppResult<String?> {
            coverProfiles += profileId
            credentialErrors[profileId]?.let { return AppResult.Failure(it) }
            sink().use { stream -> stream.write(ByteArray(COVER_BYTES)) }
            return AppResult.Success("image/webp")
        }

        fun reset() {
            fetched.clear()
            fileProfiles.clear()
            coverProfiles.clear()
            resumeOffsets.clear()
            validators.clear()
            honorRanges = false
            credentialErrors = emptyMap()
            failOn = null
            truncateOn = null
            afterWrite = null
            bodyBytesByFile = emptyMap()
        }

        private companion object {
            /** Small and constant. What is asserted is the *weighting*, which comes from the manifest. */
            const val BODY_BYTES = 8
            const val COVER_BYTES = 4
        }
    }

    private class MutableDownloadRoots(private val internalRoot: File, private val cardRoot: File) : DownloadRoots {
        var selectedUuid: String = StorageVolumeOption.INTERNAL_UUID
        var cardAvailable: Boolean = true

        override fun roots(): List<File> = buildList {
            add(internalRoot)
            if (cardAvailable) add(cardRoot)
        }

        override fun destinationVolumeUuid(): String =
            selectedUuid.takeIf { it == CARD_UUID && cardAvailable } ?: StorageVolumeOption.INTERNAL_UUID

        override fun rootForVolume(uuid: String?): File? = when (uuid) {
            StorageVolumeOption.INTERNAL_UUID -> internalRoot
            CARD_UUID -> cardRoot.takeIf { cardAvailable }
            else -> null
        }

        override fun availableVolumeUuids(): Set<String> = buildSet {
            add(StorageVolumeOption.INTERNAL_UUID)
            if (cardAvailable) add(CARD_UUID)
        }

        companion object {
            const val CARD_UUID = "card-uuid"
        }
    }

    private suspend fun seedAccounts() {
        database.profileDao().upsertServer(
            ServerEntity(
                serverId = SERVER.value,
                displayName = "Demo",
                baseUrl = "https://fixture.invalid",
                detectedVersion = "fixture-0",
                isFixture = true,
                lastFetchedAt = 0,
                authMethodsJson = "[]",
                capabilitiesJson = "[]",
                capabilitiesDetectedAt = null,
            ),
        )
        listOf(ADA, GRACE).forEach { profile ->
            database.profileDao().upsertProfile(
                ProfileEntity(
                    profileId = profile.value,
                    serverId = SERVER.value,
                    remoteUserId = null,
                    username = profile.value,
                    displayName = profile.value,
                    role = "Listener",
                    requiresReauthentication = false,
                    lastUsedAt = null,
                    isFixture = true,
                    accessibleLibrariesJson = "[]",
                    hasAllLibraryAccess = true,
                    hasAllTagAccess = true,
                    canDownload = true,
                ),
            )
        }
    }

    private companion object {
        val SERVER = ServerId("server-1")
        val BOOK = LibraryItemId("book-1")
        val ADA = ProfileId("ada")
        val GRACE = ProfileId("grace")
    }
}
