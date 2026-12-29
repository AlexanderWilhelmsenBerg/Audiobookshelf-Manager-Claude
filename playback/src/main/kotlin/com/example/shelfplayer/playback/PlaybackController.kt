package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.shelfplayer.core.common.dispatcher.ApplicationScope
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.log.LogCategory
import com.example.shelfplayer.core.common.log.LogField
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.log.warn
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.flatMap
import com.example.shelfplayer.core.model.library.Chapter
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.AudioOutput
import com.example.shelfplayer.core.model.playback.AudioOutputLockStatus
import com.example.shelfplayer.core.model.playback.AudioOutputPresentation
import com.example.shelfplayer.core.model.playback.OutputDestination
import com.example.shelfplayer.core.model.playback.PlaybackEvent
import com.example.shelfplayer.core.model.playback.PlaybackSpeed
import com.example.shelfplayer.domain.playback.GlobalTimeline
import com.example.shelfplayer.domain.repository.PlaybackHistoryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PlaybackRepository
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.capturePlaybackOpenOwner
import com.example.shelfplayer.domain.repository.playbackProfileChanged
import com.example.shelfplayer.domain.usecase.OpenPlaybackSessionUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration

/**
 * PRODUCT_SPEC PLAY-001 — the app's one handle on playback.
 *
 * The UI observes one Media3 session through [MediaController]. A connected controller
 * can request installation of a locally opened book through [LivePlaybackSession]. This
 * lets the service check the PIN and commit a prepared book at the forwarding player
 * before any work is attributed to it. The same player handles external commands.
 *
 * [play] owns the lookup and the installation together. Only a successful installation
 * can expand the player or create a resume event.
 */
@Singleton
class PlaybackController @Inject constructor(
    private val connector: SessionConnector,
    private val liveSession: LivePlaybackSession,
    private val playbackRepository: PlaybackRepository,
    private val openPlaybackSession: OpenPlaybackSessionUseCase,
    private val profileRepository: ProfileRepository,
    private val bookChanges: BookChanges,
    private val playbackSettings: PlaybackSettingsRepository,
    private val history: PlaybackHistoryRepository,
    /** PRODUCT_SPEC PLAY-002 — where the book goes, which is part of what the player screen shows. */
    private val audioOutputs: AudioOutputRouter,
    private val logger: Logger,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
    @param:Dispatcher(ShelfDispatcher.MainImmediate) private val mainDispatcher: CoroutineDispatcher,
) {
    private val _state = MutableStateFlow(PlaybackUiState.Idle)

    /** What is playing, for a mini player, a lock screen the app draws itself, or a book screen. */
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    /**
     * PRODUCT_SPEC PLAY-002 — the outputs the current book can be sent to.
     *
     * Through this façade rather than injected into the player's view model directly. The screen already
     * takes its playback state from here; routing is part of "what is playing and where it goes", and a
     * second object in the view model would be a second place for the two to disagree.
     */
    val outputs: StateFlow<List<AudioOutput>> = audioOutputs.outputs
    val outputPresentation: StateFlow<AudioOutputPresentation> = audioOutputs.presentation
    val outputIdentityAccess = audioOutputs.identityAccess

    val headsetPlayAvailable by lazy {
        combine(
            connector.companionPlaying ?: flowOf(false),
            outputs,
            audioOutputs.selectedId,
            audioOutputs.identityCapability,
        ) { playing, _, _, _ -> playing && audioOutputs.headsetTarget(acceptSelection = true) != null }
    }

    /**
     * PRODUCT_SPEC PLAY-002 — the output the listener *chose*, or `null` for *Automatic*.
     *
     * An endpoint id only; explicit Car intent also has a null id. The chooser uses
     * [outputPresentation] to distinguish Car from Automatic and to show measured track output.
     */
    val selectedOutput: StateFlow<String?> = audioOutputs.selectedId

    /** Read-only projection for the output chooser's Keep audio here / Release affordance. */
    val outputLock: StateFlow<AudioOutputLockStatus?> = audioOutputs.outputLockStatus
    val canKeepAudioHere: StateFlow<Boolean> = audioOutputs.canKeepAudioHere

    /** PRODUCT_SPEC PLAY-002 — chooses an output, or `null` for *Automatic*. Not remembered (ADR-0027). */
    fun selectOutput(
        id: String?,
        destination: OutputDestination = if (id == null) OutputDestination.Automatic else OutputDestination.Output,
    ) {
        audioOutputs.commands.select(id, destination)
    }

    fun keepAudioHere(): Boolean = audioOutputs.commands.keepHere()

    /** Release is the existing explicit Automatic command, with the same ordering and cancellation. */
    fun releaseOutputLock() {
        audioOutputs.commands.select(null, OutputDestination.Automatic)
    }

    private val connectionMutex = Mutex()
    private var connectionGeneration = 0L
    private var controller: MediaController? = null
    private var controllerToken: SessionToken? = null
    private var ticker: Job? = null
    private var phoneOpen: PhoneRequest? = null

    // Process lifetime. Startup reconciliation can finish after an explicit tap has already failed.
    private var startupAvailable = true

    // Main-dispatcher identity only. Never retain the controller, queue or transfer on a lost reply.
    private var pendingTvClaim = Any()

    /**
     * Media3 owns connection liveness; a non-null Kotlin reference is not proof that its session still exists.
     *
     * The callback is installed before each controller is built so a dead/replaced session cannot leave a
     * stale controller blocking the next foreground attachment.
     */
    private val sessionListener = object : MediaController.Listener {
        override fun onDisconnected(disconnected: MediaController) {
            applicationScope.launch(mainDispatcher) {
                if (controller !== disconnected) return@launch
                connectionGeneration += 1
                releaseCurrentController()
            }
        }
    }

    /**
     * PRODUCT_SPEC PLAY-003 — the current book's chapters.
     *
     * Held here rather than sent through the playlist. A forty-chapter book's list in every `MediaItem`'s
     * extras would be tens of kilobytes across the binder, and the only readers are in this process: the
     * player screen and the sleep timer. It is cleared when a book changes so a chapter list can never
     * outlive the book it describes.
     */
    private var chapters: List<Chapter> = emptyList()

    /**
     * PRODUCT_SPEC PLAY-004 — the chapter the last publish saw, so a crossing can be detected.
     *
     * This detects UI/controller crossings immediately. The service's five-second History sampler also
     * observes crossings independently of the Activity using the chapter list supplied by BookChanges.
     */
    private var lastChapter: Chapter? = null

    /**
     * The service can receive a Pause, Stop or seek before the phone has even attached.
     * A cold request may acquire its first session, provided no command reached it meanwhile.
     * Passive attachment and installing an idle resume card leave the command counter unchanged.
     */
    private fun serviceCommand(): Long = audioOutputs.positions.handlers?.authority()?.command ?: 0L

    private inner class PhoneRequest(val startup: Boolean) {
        private var token = liveSession.currentToken()
        private val command = serviceCommand()
        var dispatched = false

        fun isCurrent(): Boolean {
            if (phoneOpen !== this) return false
            if (dispatched) return true
            val active = liveSession.currentToken()
            if (token == null) token = active
            return token == active && command == serviceCommand()
        }
    }

    /**
     * PLAY-001 / AUTH-004. Each screen owns its lookup. A newer tap revokes the older request's
     * authority to retry, install or report a result. An in-flight credential rotation must finish
     * saving the replacement token even when the listener chooses a different book.
     */
    suspend fun play(bookId: LibraryItemId): AppResult<Unit> =
        openPhoneBook(bookId, startPlaying = true, startup = false)

    /** ROUTE-003. A cold-launch request can yield to a listener command, never the reverse. */
    private suspend fun openPhoneBook(
        bookId: LibraryItemId,
        startPlaying: Boolean,
        startup: Boolean,
    ): AppResult<Unit> = withContext(mainDispatcher) {
        if (startup && (!startupAvailable || serviceCommand() != 0L || controller?.currentMediaItem.isRealBook())) {
            return@withContext AppResult.Success(Unit)
        }
        startupAvailable = false
        if (!startup) pendingTvClaim = Any()
        val request = PhoneRequest(startup)
        phoneOpen = request
        if (!startup) _state.value = _state.value.copy(isLoading = true, openingBookId = bookId)
        try {
            val result = profileRepository.capturePlaybackOpenOwner().flatMap { owner ->
                bookChanges.awaitPendingSync(owner.profileId, bookId)
                ensureRequested(request)
                val opened = openPlaybackSession(owner, bookId) { ensureRequested(request) }
                opened.flatMap { start(it, owner, startPlaying, phoneRequest = request) }
            }
            ensureRequested(request)
            result
        } finally {
            retirePhoneOpen(request)
        }
    }

    private fun ensureRequested(request: PhoneRequest) {
        if (!request.isCurrent()) throw CancellationException("A newer playback command was issued")
    }

    /** A direct command on the loaded book also supersedes a pending shelf or details request. */
    private fun retirePhoneOpen(request: PhoneRequest? = phoneOpen) {
        startupAvailable = false
        if (request == null || request !== phoneOpen) return
        phoneOpen = null
        _state.value = _state.value.copy(
            openingBookId = null,
            isLoading = controller?.playbackState == Player.STATE_BUFFERING,
        )
    }

    private fun currentPhoneRequest(request: PhoneRequest?): Boolean = request == null || request.isCurrent()

    val system = SystemAccess()

    /** Authorized operations shared by Android entry points. */
    inner class SystemAccess internal constructor() {
        /** ROUTE-003. Only a cold launch without intervening listener intent may resume. */
        suspend fun resumeOnOpen(bookId: LibraryItemId): AppResult<Unit> =
            openPhoneBook(bookId, startPlaying = true, startup = true)

        /** PLAY-002. The TV has already opened the matching session before it requests this checkpoint. */
        suspend fun releaseForTv(
            owner: PlaybackOpenOwner,
            bookId: LibraryItemId,
            stillAuthorized: suspend () -> Boolean,
        ): TvTransferCheckpoint? = withContext(mainDispatcher) {
            // A phone tap during either authorization read also revokes this pending checkpoint.
            val previous = pendingTvClaim
            if (!stillAuthorized() || !owner.isCurrent(profileRepository) || pendingTvClaim !== previous) {
                return@withContext null
            }
            val token = controllerToken?.takeIf { it == liveSession.currentToken() } ?: return@withContext null
            val media = controller?.takeIf { it.isConnected } ?: return@withContext null
            val item = media.currentMediaItem?.takeIf { it.isRealBook() } ?: return@withContext null
            if (MediaItems.ownerOf(item) != owner.profileId || MediaItems.bookIdOf(item) != bookId) {
                return@withContext null
            }
            val claim = Any()
            pendingTvClaim = claim
            val checkpoint = pauseForCheckpoint(media, token, item, owner, claim) ?: return@withContext null
            val saved = playbackRepository.recordPosition(
                bookId,
                checkpoint.position,
                media.bookDuration(),
                owner = owner.profileId,
            )
            if (saved is AppResult.Failure || !stillAuthorized() || !owner.isCurrent(profileRepository)) {
                return@withContext null
            }
            checkpoint.takeIf { it.isCurrent() }
        }

        private suspend fun pauseForCheckpoint(
            media: MediaController,
            token: SessionToken,
            item: MediaItem,
            owner: PlaybackOpenOwner,
            claim: Any,
        ): TvTransferCheckpoint? {
            // An interruption can leave the player silent with a future Play pending. Dispatch the
            // service Pause synchronously, then fence the controller update with that command.
            val positions = audioOutputs.positions
            val handlers = positions.handlers ?: return null
            val before = handlers.authority()
            if (!liveSession.pauseForTv(token, item)) return null
            val paused = handlers.authority()
            if (paused.command == before.command || paused.item != before.item || paused.profile != before.profile) {
                return null
            }
            return withTimeoutOrNull(TV_PAUSE_TIMEOUT_MS) {
                while (media.playWhenReady || !positions.isServicePaused()) {
                    if (!media.isConnected || positions.handlers?.authority() != paused) return@withTimeoutOrNull null
                    delay(TV_PAUSE_POLL_MS)
                }
                val position = positions.effectivePosition(media)
                TvTransferCheckpoint(position, owner, claim, media, token, item, paused).takeIf { it.isCurrent() }
            }
        }

        private fun TvTransferCheckpoint.isCurrent(): Boolean =
            pendingTvClaim === claim && matches(controller, liveSession.currentToken(), audioOutputs.positions)

        /** Consume even a refused acknowledgement so a later seek back cannot make it valid. */
        suspend fun finishTvTransfer(checkpoint: TvTransferCheckpoint) = withContext(mainDispatcher) {
            val authorized = checkpoint.owner.isCurrent(profileRepository)
            if (pendingTvClaim !== checkpoint.claim) return@withContext
            pendingTvClaim = Any()
            if (!authorized ||
                !checkpoint.matches(controller, liveSession.currentToken(), audioOutputs.positions)
            ) {
                return@withContext
            }
            checkpoint.media.stop()
            checkpoint.media.clearMediaItems()
        }

        /** Open through the TV's own account. Read the final position only after the session is playable. */
        suspend fun receiveFromPhone(
            owner: PlaybackOpenOwner,
            bookId: LibraryItemId,
            stillAuthorized: suspend () -> Boolean,
            checkpoint: suspend () -> Duration,
        ): AppResult<Unit> {
            if (!stillAuthorized()) return playbackProfileChanged()
            val opened = openPlaybackSession(owner, bookId)
            if (opened is AppResult.Failure) return opened
            val session = (opened as AppResult.Success).value
            if (!stillAuthorized() || session.playableTracks.isEmpty() ||
                MediaItems.serverStartPositionFor(session) == null
            ) {
                return playbackProfileChanged()
            }
            val position = checkpoint()
            return if (position < Duration.ZERO || !position.isFinite() || position >= session.duration) {
                AppResult.Failure(AppError.Validation("The TV received an invalid book position."))
            } else {
                start(session.copy(startAt = position), owner, startPlaying = true, stillAuthorized)
            }
        }

        /** Uses the same route-verified start as a headset key from the approved Companion. */
        suspend fun playInHeadset(): Boolean = withContext(mainDispatcher) {
            val current = connect() ?: return@withContext false
            PairedPlayback.send(current, NotificationButtons.ACTION_PLAY_IN_HEADSET, android.os.Bundle.EMPTY)
        }

        /** PLAY-001 / AUTH-005. Preserve the profile and permission that authorized an external start. */
        suspend fun open(
            bookId: LibraryItemId,
            owner: PlaybackOpenOwner,
            startPlaying: Boolean,
            stillAuthorized: suspend () -> Boolean,
        ): AppResult<Unit> = this@PlaybackController.open(bookId, startPlaying, owner, stillAuthorized)

        /** Attaching to a live session never starts the service on an idle phone. */
        suspend fun existingPlayback(): PlaybackUiState = withContext(mainDispatcher) {
            val token = liveSession.currentToken() ?: return@withContext PlaybackUiState.Idle
            attachToExistingSession(token)
            if (controllerToken != token || controller?.isConnected != true) return@withContext PlaybackUiState.Idle
            liveSession.installedPlayback(token, chapters, audioOutputs.positions) ?: state.value
        }

        suspend fun controlExistingBook(
            owner: PlaybackOpenOwner,
            bookId: LibraryItemId,
            action: ExistingPlaybackAction,
            stillAuthorized: suspend () -> Boolean,
        ): Boolean = withContext(mainDispatcher) {
            if (!stillAuthorized() || !owner.isCurrent(profileRepository)) return@withContext false
            val media = controller?.takeIf { it.isConnected } ?: return@withContext false
            val item = media.currentMediaItem?.takeIf { it.isRealBook() } ?: return@withContext false
            if (MediaItems.ownerOf(item) != owner.profileId ||
                MediaItems.bookIdOf(item) != bookId || !liveSession.matchesBook(controllerToken, item)
            ) {
                return@withContext false
            }
            when (action) {
                ExistingPlaybackAction.Play -> media.playOrResume()

                ExistingPlaybackAction.Pause -> media.pause()

                ExistingPlaybackAction.Stop -> {
                    media.stop()
                    media.clearMediaItems()
                }

                ExistingPlaybackAction.Toggle -> if (media.hasPlayIntent()) media.pause() else media.playOrResume()

                is ExistingPlaybackAction.Skip ->
                    seek(media, audioOutputs.positions.effectivePosition(media) + action.delta, PlaybackEvent.Skip)
            }
            true
        }
    }

    /**
     * PRODUCT_SPEC ROUTE-003 — loads a book **paused**, ready for a play from anywhere.
     *
     * The same path as [play] with the last call omitted, deliberately: a book that is armed rather than
     * played must be armed *identically*, or the sleep timer, the outbox, auto-rewind and the speed would
     * all be set up differently depending on how the book arrived.
     */
    suspend fun arm(bookId: LibraryItemId): AppResult<Unit> =
        openPhoneBook(bookId, startPlaying = false, startup = true)

    /** AUTH-002 — the profile switch's courtesy arm; the claim survives the async /play request. */
    suspend fun armForProfile(bookId: LibraryItemId, profileId: ProfileId, generation: Long): AppResult<Unit> =
        open(bookId, startPlaying = false, claim = PlaybackOpenOwner(profileId, generation))

    private suspend fun open(
        bookId: LibraryItemId,
        startPlaying: Boolean,
        claim: PlaybackOpenOwner? = null,
        stillAuthorized: suspend () -> Boolean = { true },
    ): AppResult<Unit> {
        val captured = claim?.let { AppResult.Success(it) } ?: profileRepository.capturePlaybackOpenOwner()
        if (captured is AppResult.Failure) return captured
        val owner = (captured as AppResult.Success).value
        if (!stillAuthorized() || (claim != null && !owner.isCurrent(profileRepository))) {
            return if (startPlaying) playbackProfileChanged() else AppResult.Success(Unit)
        }

        _state.value = _state.value.copy(isLoading = true)
        val result = try {
            when (val opened = openPlaybackSession(owner, bookId)) {
                is AppResult.Failure -> opened
                is AppResult.Success -> start(opened.value, owner, startPlaying, stillAuthorized)
            }
        } finally {
            _state.value = _state.value.copy(isLoading = _state.value.openingBookId != null)
        }
        val courtesyArm = !startPlaying && claim != null
        return if (courtesyArm && result is AppResult.Failure && result.error is AppError.Conflict) {
            AppResult.Success(Unit)
        } else {
            result
        }
    }

    /** A paused arm may replace a resume placeholder, but never an already loaded book. */
    private suspend fun start(
        session: PlaybackSession,
        owner: PlaybackOpenOwner,
        startPlaying: Boolean,
        stillAuthorized: suspend () -> Boolean = { true },
        phoneRequest: PhoneRequest? = null,
    ): AppResult<Unit> = withContext(mainDispatcher) {
        if (!currentPhoneRequest(phoneRequest) || !stillAuthorized()) return@withContext playbackProfileChanged()
        val media = connect() ?: return@withContext AppResult.Failure(
            AppError.Playback(summary = "The player could not be started.", isRetryable = true),
        )
        val sameOwner = session.profileId == owner.profileId && owner.isCurrent(profileRepository)
        if (!sameOwner || !currentPhoneRequest(phoneRequest)) {
            return@withContext playbackProfileChanged()
        }
        if (!startPlaying && media.currentMediaItem.isRealBook()) return@withContext AppResult.Success(Unit)

        val speed = playbackSettings.speedFor(session.bookId).value
        val queue = MediaItems.queueFor(session, openProfileGeneration = owner.generation)
        val direct =
            liveSession.installation(controllerToken, owner, queue) ?: return@withContext playbackProfileChanged()
        val installed = bookChanges.acceptBook(
            session = session,
            stillAuthorized = { canInstall(media, owner, startPlaying, stillAuthorized, phoneRequest, direct) },
            initialPlayWillFollow = startPlaying,
            direct = direct,
        ) {
            // Our own queue and Play commands advance the service counter after acceptance.
            phoneRequest?.dispatched = true
            chapters = session.chapters
            lastChapter = null
        }
        if (installed) direct.prepare(speed, startPlaying)
        playbackOpenResult(session, owner, startPlaying, installed)
    }

    /** Profile validation can suspend, so recheck both the tap and the controller after it returns. */
    private suspend fun canInstall(
        media: MediaController,
        owner: PlaybackOpenOwner,
        startPlaying: Boolean,
        stillAuthorized: suspend () -> Boolean,
        phoneRequest: PhoneRequest?,
        direct: DirectBookInstallation,
    ): Boolean {
        if (!currentPhoneRequest(phoneRequest) || !stillAuthorized()) return false
        if (!owner.isCurrent(profileRepository) || !direct.authorized()) return false
        val controllerMatches = controller === media && media.isConnected
        val canReplace = (startPlaying && phoneRequest?.startup != true) ||
            (!media.currentMediaItem.isRealBook() && direct.canArm())
        return currentPhoneRequest(phoneRequest) && controllerMatches && canReplace
    }

    private suspend fun playbackOpenResult(
        session: PlaybackSession,
        owner: PlaybackOpenOwner,
        startPlaying: Boolean,
        installed: Boolean,
    ): AppResult<Unit> {
        if (!installed && !owner.isCurrent(profileRepository)) return playbackProfileChanged()
        if (!installed && startPlaying) {
            return AppResult.Failure(
                AppError.Playback(summary = "The session could not be started.", isRetryable = true),
            )
        }
        if (installed && startPlaying) {
            applicationScope.launch {
                history.record(
                    session.bookId,
                    PlaybackEvent.Resume,
                    from = null,
                    to = session.startAt,
                    owner = session.profileId,
                )
            }
        }
        return AppResult.Success(Unit)
    }

    private fun MediaItem?.isRealBook(): Boolean = this != null && !MediaItems.isResumePlaceholder(this)

    /**
     * The transport control a mini player and a notification share.
     *
     * **The `prepare()` is the fix for a real defect.** A player that has hit an error sits in `STATE_IDLE`,
     * and an idle player ignores `play()` and `seekTo()` alike — a device run found a book that stopped and
     * then could not be started, seeked or recovered except by loading a different book. `prepare()` is the
     * only way out of idle, so the play button now takes it whenever the player is not holding a live
     * timeline. Pressing play must always mean something (product priority 1).
     */
    fun togglePlayPause() {
        applicationScope.launch(mainDispatcher) {
            retirePhoneOpen()
            val media = connect() ?: return@launch
            if (media.isPlaying) media.pause() else media.playOrResume()
        }
    }

    /**
     * PRODUCT_SPEC PLAY-001 — retry after a failure the service gave up on.
     *
     * This is the same explicit Play request as the transport button. An empty, recreated session uses
     * Media3's playback resumption callback to resolve the saved book and position.
     */
    fun retry() {
        applicationScope.launch(mainDispatcher) {
            retirePhoneOpen()
            val media = connect() ?: return@launch
            media.playOrResume()
        }
    }

    private fun MediaController.playOrResume() {
        if (mediaItemCount > 0 && needsPreparing()) prepare()
        if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
        play()
    }

    /**
     * `true` when the player is idle or holding an error, which are the two states `play()` cannot leave.
     *
     * `STATE_IDLE` is reached by a fresh player, a stopped one and a failed one. Only the last is a defect,
     * but preparing the other two is harmless — Media3 documents `prepare()` on a prepared player as a
     * no-op — and telling them apart would be a distinction the caller does not need.
     */
    private fun MediaController.needsPreparing(): Boolean = playerError != null || playbackState == Player.STATE_IDLE

    /**
     * PRODUCT_SPEC PLAY-003 — seeks to a position on the **book's** timeline.
     *
     * The conversion goes through [GlobalTimeline], on a track list rebuilt from the playlist's own
     * metadata. That is deliberate rather than convenient: the resume seek uses the same function, so a
     * dragged seek bar and a resumed book cannot disagree about where a position is — which on a
     * multi-file book is the difference between landing in the right chapter and the wrong file.
     *
     * Clamped by [GlobalTimeline] at both ends, so a bar dragged to its extreme lands on a real
     * position rather than past the last track.
     */
    fun seekTo(position: Duration) = seekTo(position, PlaybackEvent.Seek)

    /**
     * The seek every other jump goes through, carrying **why**.
     *
     * The reason is what makes the history pane readable — "chapter" and "back 30" are different events to a
     * listener even though they are the same call — and it is recorded here rather than at each call site so
     * that no route can move the position without leaving a trace.
     */
    private fun seekTo(position: Duration, event: PlaybackEvent) {
        applicationScope.launch(mainDispatcher) {
            retirePhoneOpen()
            // `connect()`, not the cached field. Reading `controller` directly was R-87's mechanism: a seek
            // arriving after the controller had been released returned here silently, and the caller had no
            // way to tell a dropped seek from a completed one. Connecting costs nothing when one is already
            // held — `connect` returns the cached instance — and the item-count guard below is what stops a
            // seek with no session from doing anything.
            val media = connect() ?: return@launch
            if (media.mediaItemCount == 0) return@launch
            seek(media, position, event)
        }
    }

    private fun seek(media: MediaController, position: Duration, event: PlaybackEvent) {
        val bookId = media.currentMediaItem?.let(MediaItems::bookIdOf)
        val owner = media.currentMediaItem?.let(MediaItems::ownerOf)
        val from = audioOutputs.positions.effectivePosition(media)
        val to = position.coerceAtLeast(Duration.ZERO)
        media.seekTo(to.inWholeMilliseconds)
        publish(media)
        if (bookId != null) applicationScope.launch { history.record(bookId, event, from, to, owner = owner) }
    }

    /**
     * PRODUCT_SPEC PLAY-003 — chapter navigation, independent of file boundaries.
     *
     * Both go through [seekTo], so a chapter that begins mid-file lands mid-file. That is the whole point
     * of PLAY-003: a chapter boundary and a track boundary are different things, and navigating by the
     * former must not be limited to the latter.
     *
     * Doing nothing at either end of the book is deliberate. "Next" on the last chapter has nowhere to
     * go, and wrapping to the start — or stopping playback — would be a surprise rather than a feature.
     */
    fun skipToNextChapter() {
        applicationScope.launch(mainDispatcher) {
            val target = GlobalTimeline.nextChapterStart(chapters, currentPosition() ?: return@launch)
            target?.let { seekTo(it, PlaybackEvent.Chapter) }
        }
    }

    fun skipToPreviousChapter() {
        applicationScope.launch(mainDispatcher) {
            val target = GlobalTimeline.previousChapterStart(chapters, currentPosition() ?: return@launch)
            target?.let { seekTo(it, PlaybackEvent.Chapter) }
        }
    }

    /** PRODUCT_SPEC PLAY-003 — jumps to a chapter chosen from a list. */
    fun seekToChapter(chapter: Chapter) = seekTo(chapter.start, PlaybackEvent.Chapter)

    /**
     * PRODUCT_SPEC PLAY-007 — sets the speed for the book playing now, and remembers it for that book.
     *
     * Applied to the player *and* stored, in that order: the listener hears the change immediately and the
     * write happens off the main thread behind it. Storing first would make a fast tap on the plus button
     * wait for a database write between each step.
     *
     * Pitch is preserved because `setPlaybackSpeed` leaves it at 1.0 and Media3's Sonic processor stretches
     * time rather than resampling — PLAY-007's "pitch is preserved" needs no further work.
     */
    fun setSpeed(speed: PlaybackSpeed) {
        applicationScope.launch(mainDispatcher) {
            val media = controller ?: return@launch
            val bookId = media.currentMediaItem?.let(MediaItems::bookIdOf) ?: return@launch
            media.setPlaybackSpeed(speed.value)
            _state.value = _state.value.copy(speed = speed)
            playbackSettings.setSpeedFor(bookId, speed)
        }
    }

    /**
     * Clears the book's override so it follows the profile default again, and applies that default now.
     *
     * Two different things — "no override" and "an override that happens to equal the default" — and this is
     * the first (see `PlaybackSettingsRepository.setSpeedFor`).
     */
    fun clearSpeedOverride() {
        applicationScope.launch(mainDispatcher) {
            val media = controller ?: return@launch
            val bookId = media.currentMediaItem?.let(MediaItems::bookIdOf) ?: return@launch
            playbackSettings.setSpeedFor(bookId, null)
            val fallback = playbackSettings.speedFor(bookId)
            media.setPlaybackSpeed(fallback.value)
            _state.value = _state.value.copy(speed = fallback)
        }
    }

    /** Where the book is now, or `null` when nothing is loaded. Main thread only. */
    private fun currentPosition(): Duration? {
        val media = controller ?: return null
        media.currentMediaItem ?: return null
        return audioOutputs.positions.effectivePosition(media)
    }

    /**
     * PRODUCT_SPEC PLAY-007 — skips [delta] along the book, forwards or backwards.
     *
     * Still expressed as a seek rather than as `Player.seekForward`, even though ADR-0016 removed the
     * reason it had to be: Media3's own skip uses its configured increment, and PLAY-007's is ours and is
     * configurable per direction.
     */
    fun skipBy(delta: Duration) {
        applicationScope.launch(mainDispatcher) {
            val media = controller ?: return@launch
            media.currentMediaItem ?: return@launch
            seekTo(audioOutputs.positions.effectivePosition(media) + delta, PlaybackEvent.Skip)
        }
    }

    /**
     * PRODUCT_SPEC PLAY-004 — stops playback and lets the service go.
     *
     * `stop()` rather than `pause()`: this is the user saying they are done, and a paused foreground
     * service holds a notification they cannot dismiss. The position is written by the service on its
     * way out.
     */
    fun stop() {
        applicationScope.launch(mainDispatcher) {
            retirePhoneOpen()
            controller?.stop()
            controller?.clearMediaItems()
        }
    }

    /**
     * PRODUCT_SPEC 6.5 steps 2–3 — ends [outgoing]'s playback and does not return until its position is
     * written.
     *
     * ### Suspending is the whole feature
     *
     * 6.5 orders the switch: flush, pause, *then* change the profile context. Every other write in this
     * class is launched and forgotten, deliberately, because a database write must not sit between a finger
     * and a position. This one is awaited, because the thing on the other side of it is the profile context
     * changing — and "flush, then switch" written as two launches is not an order, it is a hope.
     *
     * ### And clearing the queue is what stops the next write
     *
     * Pausing alone leaves the book loaded, and a loaded book keeps a five-second journal, a session sync
     * and a metrics recorder pointed at it. `stop()` plus `clearMediaItems()` empties the player, so
     * `PlaybackService.positionSnapshot` returns `null` and there is no further write to get wrong. The
     * writes that were already in flight when this began are covered by the other half of 6.5 — they carry
     * [outgoing] in the item's extras and land on the right row whatever the active profile becomes.
     *
     * ### 6.5.8 — nothing resumes
     *
     * "Optional continue playing across profile switch is not supported in version 1." The incoming account
     * gets a stopped player, and the listener presses play.
     *
     * ### A session the phone never attached to is still handed over (#174)
     *
     * No controller does **not** mean nothing is loaded. Android Auto starts the service and plays through
     * it without the phone UI ever building a controller, and a switch made from the car's Profiles list is
     * exactly that case. Skipping it there left the outgoing book playing — and the incoming book, armed
     * onto a player still set to play, started on its own. So a live session is attached to first, by its
     * direct token: that never starts the service, and with no live session there is genuinely nothing
     * loaded and nothing to lose.
     */
    suspend fun handOver(outgoing: ProfileId) {
        withContext(mainDispatcher) { retirePhoneOpen() }
        attachForHandOver()
        withContext(mainDispatcher) {
            controller?.let { media -> stopAndFlush(media, outgoing) }
            // The connection itself, so the incoming account does not inherit a controller aimed at a session
            // opened as somebody else. On the main thread like every MediaController call: a car switch
            // reaches here from a background dispatcher, and Media3 rejects `release()` off its own looper.
            release()
        }
    }

    /** [handOver]'s pause, flush and clear, on the main thread. */
    private suspend fun stopAndFlush(media: MediaController, outgoing: ProfileId) {
        // Paused first. The flush that follows reads a position that has stopped moving, and a listener
        // hears the switch take effect immediately rather than after a database write.
        media.pause()
        val item = media.currentMediaItem
        // The idle-session holder (#185) is display-only: its position is the cached one from when it was
        // installed, so writing it would mark a stale position unsynced and could move server progress back.
        if (item != null && !MediaItems.isResumePlaceholder(item) && media.currentPosition > 0) {
            // Awaited. This is the step 6.5 puts before the context change, and the only way to put it
            // there is to be here when it finishes.
            playbackRepository.recordPosition(
                bookId = MediaItems.bookIdOf(item),
                position = audioOutputs.positions.effectivePosition(media),
                duration = media.bookDuration(),
                // The outgoing profile by name, not by lookup: `setActiveProfile` may already be queued
                // behind this call, and the item's own owner is the same answer read a different way.
                owner = MediaItems.ownerOf(item) ?: outgoing,
            )
        }
        media.stop()
        media.clearMediaItems()
    }

    /** #174 — attaches to the live session for [handOver] only when no controller exists; never starts one. */
    private suspend fun attachForHandOver() {
        val token = liveSession.currentToken() ?: return
        val isAttached = withContext(mainDispatcher) { controller != null }
        if (!isAttached) attachToExistingSession(token)
    }

    /**
     * Releases the controller.
     *
     * Not the *service*: a released controller leaves playback running, which is the point. This only
     * exists so a test — or [handOver], which must not leave one account's controller pointed at another's
     * session — can drop the connection deliberately.
     */
    fun release() {
        connectionGeneration += 1
        releaseCurrentController()
    }

    /**
     * Issue #75 — observes only the direct token of a MediaSession that already exists.
     *
     * A STARTED Activity collects this flow. The current token is replayed on every foreground entry, while a
     * later publish/replacement is delivered without polling. A null token cancels an in-flight attachment but
     * never falls back to the service-component token, so an ordinary idle launch remains completely lazy.
     */
    suspend fun observeExistingSessions() {
        liveSession.token.collectLatest { token ->
            if (token != null) attachToExistingSession(token)
        }
    }

    /**
     * Projects one already-live service session back into the phone UI without starting one.
     *
     * Connecting is observation only. No media item is replaced and no Play/prepare/seek command is issued.
     */
    private suspend fun attachToExistingSession(token: SessionToken) {
        withContext(mainDispatcher) {
            connectionMutex.withLock {
                if (controllerToken == token && controller?.isConnected == true) return@withLock

                // A different direct token means the service replaced its MediaSession. Drop the old client
                // before attaching to the replacement so stale state cannot win the next publish.
                if (controller != null) {
                    connectionGeneration += 1
                    releaseCurrentController()
                }

                val generation = connectionGeneration
                val built = connector.connectExisting(token, sessionListener) ?: return@withLock
                if (generation != connectionGeneration) {
                    built.release()
                    return@withLock
                }
                adopt(built, token)
            }
        }
    }

    /**
     * Connects to the session, building the controller on first explicit playback use.
     *
     * Lazily rather than at construction: building this service-component controller may start the service.
     * The mutex shares ownership with foreground attachment so explicit Play and Activity reconciliation
     * cannot install two competing controllers.
     */
    private suspend fun connect(): MediaController? = withContext(mainDispatcher) {
        connectionMutex.withLock {
            controller?.let { current ->
                if (current.isConnected) return@withLock current
                connectionGeneration += 1
                releaseCurrentController()
            }

            val generation = connectionGeneration
            val built = connector.connect(sessionListener) ?: return@withLock null
            if (generation != connectionGeneration) {
                built.release()
                return@withLock null
            }
            adopt(built, liveSession.currentToken())
        }
    }

    /**
     * Installs one controller as the UI projection of the session.
     *
     * This is called only while [connectionMutex] is held. The fallback duplicate guard protects against a
     * callback/release race and releases the unowned client rather than replacing established UI state.
     */
    private fun adopt(built: MediaController, token: SessionToken?): MediaController {
        controller?.let { existing ->
            built.release()
            return existing
        }
        built.addListener(ControllerEvents())
        controller = built
        controllerToken = token
        publish(built)
        startTicker()
        return built
    }

    /**
     * Clears only UI-side controller ownership. Releasing a MediaController does not stop the service/player.
     */
    private fun releaseCurrentController() {
        val held = controller
        controller = null
        controllerToken = null
        ticker?.cancel()
        ticker = null
        chapters = emptyList()
        lastChapter = null
        _state.value = PlaybackUiState.Idle
        held?.release()
    }

    /**
     * The position clock.
     *
     * Media3 reports state changes but not the passage of time, so a progress bar needs a tick. Half a
     * second is what makes a seek bar look continuous without waking the main thread more often than a
     * frame.
     */
    private fun startTicker() {
        ticker?.cancel()
        ticker = applicationScope.launch(mainDispatcher) {
            while (isActive) {
                controller?.let(::publish)
                delay(TICK_MS)
            }
        }
    }

    private fun publish(media: MediaController) {
        val next = media.playbackUiState(chapters, audioOutputs.positions.effectivePosition(media))
        if (hasCrossedInto(next.currentChapter)) bookChanges.onChapterCrossed()
        lastChapter = next.currentChapter
        val opening = _state.value.openingBookId
        _state.value = if (opening == null) next else next.copy(isLoading = true, openingBookId = opening)
    }

    /**
     * PRODUCT_SPEC PLAY-004 — "chapter change", detected by comparison rather than by counting.
     *
     * A seek can cross several chapters at once and that is still one crossing to report. Both `null` cases are
     * excluded deliberately: the first publish of a book has no previous chapter to have left, and a book with
     * no chapter metadata has nothing to cross.
     */
    private fun hasCrossedInto(chapter: Chapter?): Boolean {
        val previous = lastChapter ?: return false
        return chapter != null && chapter != previous
    }

    private inner class ControllerEvents : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            controller?.let(::publish)
        }

        override fun onPlayerError(error: PlaybackException) {
            // The book and the URL are not logged — see `PlaybackService.PlayerEvents`.
            logger.warn(
                LogCategory.Playback,
                "Playback reported an error to the app",
                LogField.Public("errorCode", error.errorCodeName),
            )
        }
    }

    private companion object {
        const val TICK_MS = 500L
    }
}

/**
 * The UI projection of one Media3 player snapshot.
 *
 * Issue #75 makes this boundary explicit because attaching a fresh [MediaController] to an already-live
 * service must immediately produce the same [PlaybackUiState] as a controller that started the book itself.
 * The source remains the session: this function stores nothing and issues no player command.
 */
internal fun Player.playbackUiState(
    chapters: List<Chapter> = emptyList(),
    effectivePosition: Duration = bookPosition(),
): PlaybackUiState {
    val item: MediaItem? = currentMediaItem
    val position = if (item == null) Duration.ZERO else effectivePosition
    val chapter = if (item == null) null else GlobalTimeline.chapterAt(chapters, position)
    return PlaybackUiState(
        bookId = item?.let(MediaItems::bookIdOf),
        // PLAY-008 / PD-002: the countdown is shown by the Sleep action; the session title may carry the clock.
        title = item?.mediaMetadata?.let(SleepTimerMediaMetadata::ordinaryTitle)?.toString().orEmpty(),
        author = item?.mediaMetadata?.artist?.toString(),
        artworkUri = item?.mediaMetadata?.artworkUri?.toString(),
        isPlaying = isPlaying,
        isLoading = playbackState == Player.STATE_BUFFERING,
        position = position,
        duration = if (item == null) Duration.ZERO else bookDuration(),
        chapters = if (item == null) emptyList() else GlobalTimeline.ordered(chapters),
        currentChapter = chapter,
        // Read from the player rather than from the settings, so the state always reports what is
        // actually happening — including a speed something else set through the media session.
        speed = PlaybackSpeed.of(playbackParameters.speed),
        // PRODUCT_SPEC PLAY-001 — a stopped book says so. The service retries a transient error a few
        // times first (`PlaybackRecovery`); by the time this is non-null it has given up, and the only
        // thing left is to tell the listener and offer the button.
        hasFailed = playerError != null,
        ownerProfileId = item?.let(MediaItems::ownerOf),
        playWhenReady = hasPlayIntent(),
        isResumePlaceholder = item?.let(MediaItems::isResumePlaceholder) == true,
    )
}

private const val TV_PAUSE_TIMEOUT_MS = 1_500L
private const val TV_PAUSE_POLL_MS = 20L

private fun Player.hasPlayIntent(): Boolean =
    playWhenReady && playerError == null && playbackState != Player.STATE_ENDED

/**
 * What the app shows about playback.
 *
 * Every field is derived from the media session rather than from whatever started playback, so a book
 * started from a headset button or from Android Auto renders identically to one started from a tap.
 */
data class PlaybackUiState(
    val bookId: LibraryItemId?,
    val title: String,
    val author: String?,
    val artworkUri: String?,
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val position: Duration,
    val duration: Duration,
    /** PRODUCT_SPEC PLAY-003 — in time order, so a list renders in the order it plays. */
    val chapters: List<Chapter> = emptyList(),
    val currentChapter: Chapter? = null,
    /** PRODUCT_SPEC PLAY-007 — what the player is actually running at, not what a setting says. */
    val speed: PlaybackSpeed = PlaybackSpeed.Normal,
    /**
     * PRODUCT_SPEC PLAY-001 — playback stopped on an error and the service has stopped retrying.
     *
     * A separate flag rather than an [AppError], because the player is the source and Media3's own message
     * can carry the failing URL — a path on somebody's private server (14.5). What the user needs is that it
     * stopped and that there is a button; what a *diagnostic* needs is the error code, and that is in the
     * event log.
     */
    val hasFailed: Boolean = false,
    /** Captured by Media3 when the queue opened; external displays must never infer it from selection. */
    val ownerProfileId: ProfileId? = null,
    /** The user's current transport choice, including while Media3 is buffering. */
    val playWhenReady: Boolean = isPlaying,
    /** Media3 holds a browse/resume card rather than a playable book. */
    val isResumePlaceholder: Boolean = false,
    /** A phone request can be resolving while another book is still loaded and playing. */
    val openingBookId: LibraryItemId? = null,
) {
    /** Fraction in `0.0..1.0`; `0` when the duration is not known yet rather than a division by zero. */
    val fractionComplete: Float
        get() = when {
            duration.inWholeMilliseconds <= 0L -> 0f

            else -> (position.inWholeMilliseconds.toDouble() / duration.inWholeMilliseconds)
                .coerceIn(0.0, 1.0)
                .toFloat()
        }

    companion object {
        val Idle = PlaybackUiState(
            bookId = null,
            title = "",
            author = null,
            artworkUri = null,
            isPlaying = false,
            isLoading = false,
            position = Duration.ZERO,
            duration = Duration.ZERO,
        )
    }
}
