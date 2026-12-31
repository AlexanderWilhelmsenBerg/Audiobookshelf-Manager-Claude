# Playback intent and verification map

This guide started with build 2385 (`d60382e7`). The intended outcomes come from
[PLAY-001 to PLAY-009, ROUTE-001 and AUTH-005](../../PRODUCT_SPEC.md) and
[PD-009 and PD-011](../product-decisions.md).
The tests cover specific parts of each path. The last column lists additional acceptance
checks. This map makes no claim about device results.

## Which player should respond?

Start each case with the active installation, profile, book, last audible position, requested
destination and measured output. Record what the listener did separately from what Android
reported. A Bluetooth connection, a selected device and audio heard on that device are three
different observations.

| Listener action or event | Intended result | Entry point and existing evidence | Check before refactoring |
| --- | --- | --- | --- |
| Start a book from the shelf, online or offline | Only the latest phone tap may install a book or show a failure. Use a complete valid local copy first. Otherwise stream only when policy permits. Keep the book on one timeline and refuse a stale profile. | `PlayerViewModel.onPlayFromShelf` → `PlaybackController.play`. `OpenPlaybackSessionUseCaseTest`, `BookMediaSourceFactoryTest` | Try a complete and a partial download offline. Change profiles during a delayed open. Verify a rejected open cannot start another profile's book. |
| Listen across a track boundary, skip or retry a decoder error | Preserve the book position across files. Apply the configured skip once. Only explicit Play or Retry may replace a failed decoder in the current session. | `PlaybackController.skipBy`, `PlaybackController.retry`. `PlaybackServiceCommandContinuityTest`, `PlaybackServiceDecoderRecoveryTest` | Listen without touching controls first (#384). Repeat a skip across tracks from the player and notification. Pause while retry is pending. |
| Open the app, rotate, go Home or return from the lock screen | Reattach to the existing book. Leaving the activity keeps audio running. Hide all protected UI until unlock. | `MainActivity` → `observeExistingSessions`. `PlaybackSessionEntryReachabilityTest`, `ExistingSessionAttachmentTest`, `PlayerCoverMotionScreenTest` | Recreate the activity during playback, then lock and unlock. Check for one session, one mini player and no title behind the curtain. |
| Restart with no player, then use Play from a notification, headset or Auto | A resume holder is silent. Resolve an authorized, fresh position on valid Play. Refuse a stale owner, unavailable book or cancelled request. | `PlaybackService` → `PlaybackResumeEffects`. `IdleResumeWiringTest`, `ColdPlaybackResumptionFreshnessTest` (S17, S20) | Exercise each cold entry point with a locked, empty and playable profile. Stop while the open is suspended. |
| Tap the green headset on the phone while Companion plays in the car | Verified projection can qualify on Automatic. Start the main book at its own position on the eligible headset. Keep the car book playing. The grey button or the arrow beside the green button opens the chooser without changing playback. | `PlayerViewModel.onPlayInHeadset` → `SystemAccess.playInHeadset` → `PlaybackService.playPairedHeadset`. `AudioOutputLockChooserScreenTest`, `PairedHeadsetPauseTest` | Remove the headset or revoke pairing mid-start. Verify no speaker fallback, no car interruption and no cross-book position write. |
| Observe the Car icon on the main dashboard | Sound bars show verified Companion playback independently of headset availability. The underline represents BookWave’s own route. The icon changes do not select an output or issue Play. | `PlaybackService.companionOutput`, `OutputActionIcons.car`, `PairedHeadsetSelectionRaceTest` | Start and pause Companion without a headset. Check that the bars change even under monochrome tint. |
| Tap the headset in the main BookWave dashboard | Auto receives the current button state on connection. During verified Companion car playback, a cached plain headset action and the Play triangle use the same guarded headset start when a headset is eligible. With Companion paused, the plain button selects an output only. | `PlaybackService.LibraryCallback` and `PairedHeadsetSelectionRaceTest` | Switch from Companion to the paused main book. Verify one tap starts only the headset and both positions remain independent. |
| Press headset Pause, Play or toggle during paired playback | With routing enabled, recognized headset commands target main. After PIN relock they may pause or resume the same loaded book only. Verified dashboard controls target Companion. An ambiguous toggle must leave the car playing. | `PairedPlayback`, `PairedHeadsetPause`. `PairedHeadsetKeyTest`, `PairedHeadsetPauseTest` | Repeat locked and unlocked. Check two different positions after reopening both apps. Repeat with routing disabled. |
| Receive a call while both are playing | Both yield to the call. A book already paused stays paused. Revoking the link or a later listener Pause must defeat stale resume. Automatic must verify the playing car track again while muted and stay paused if verification fails. | `PairedCarFocus`. `PairedCarFocusTest`, `PlaybackFocusMedia3Test` | Repeat call-end callbacks after unlink and reconnect. Check the audible output of each book. |
| Transfer the phone book to a TV | The authorized TV opens its own session before requesting the phone checkpoint. The service must cancel any pending automatic resume, even during an interruption. Only a matching acknowledgement can retire the paused session once, and a new phone tap revokes it. Idle or a different saved TV book means keep the phone paused and check the TV. | `TvBookHandoff` or `TvRemoteClient` → `receiveFromPhone`, `releaseForTv`, `finishTvTransfer`. `TvPairingTransportProtocolTest`, `TvRemoteExchangeTest` | Exercise both transfer modes. Reject before Pause, drop the reply after Pause, then deliver a late acknowledgement after a phone seek or profile change. Verify queue and position on both sides. |

## Which request can change books?

The phone controller is shared across the shelf and details screens. A new request supersedes
the old lookup, including when the new book fails. The controller checks the request again
before installing a prepared queue. Pause, Resume, Retry or Stop on the loaded book also
withdraw a pending phone request. The service command at the time of the tap covers
headset and notification controls, even before a screen attaches. A progress refresh must keep the pending book visible as
loading without disabling Play on another title.

Automatic startup has one opportunity in a process. An authorized Open Player or
Open History request can withdraw it. A manual choice takes priority even
if it fails while the app is still retrieving the remembered book. An earlier lookup
cannot install a queue after an explicit tap or transport command. Restore Paused and
Resume on Open both require an empty player or a resume placeholder. A later profile
switch has its own authorized paused restore. See `DirectBookStartTest`.

### Checks for a superseded start

Use two short books at recognizable positions and an account reserved for testing.

- Finish one book, then open it from the beginning and immediately choose another.
  If the replay never starts, the finished flag and position must survive a restart.
  Let the replay become audible on a second attempt and verify the intentional restart.
- Use a test server that delays a credential refresh. Choose another title while the first
  lookup is renewing the session. Verify that only the second title can start and that
  the account stays signed in. Keep tokens and account details out of diagnostics.
- From a headset or notification, pause the playing book while a second book opens.
  Repeat during local preparation. The player must stay paused in both cases without
  an error about the withdrawn request.
- Interrupt a replacement just before the offline checkpoint is saved. After reconnecting,
  compare the listening interval with the elapsed playing time. Repeat online with a
  pending upload between requests. A rejected switch must neither erase nor double count
  that interval.

### Recovery and PIN checks

- Hold the previous book's close on a test server. Start a new book at ten minutes,
  rewind to five minutes and pause. Interrupt the process, reopen online and check
  that playback starts at five minutes. Repeat with a newer seek on a second device.
  A stationary phone must not overrule the second device. See `SlowCloseRecoveryTest`
  and `DelayedCloseRestartTest`.
- Repeat the same rewind without killing the process. Select the book again from its
  shelf before releasing the previous close. Expect five minutes, or the newer position
  if a second device moved the book while the phone was paused.
- With an empty queue, use Open Player or Open History while Resume on Open is still
  loading. The explicit paused request should win. `PhoneBookRelockTest` also exercises
  the controller's Stop followed by a paused Open before and after Media3 refreshes.
  There is no dedicated phone Stop button for this test.
- With the profile set to relock immediately, background the app while a replacement
  loads. After unlocking, verify that the original book can still sync. Compare a
  normal unlocked change and verify that the new book starts. See `PhoneBookRelockTest`.
- Hold a resume check for the original book and directly select a new one. Confirm
  that the new book plays without waiting for the previous check. A delayed command
  naming the original book must leave the new one alone.

## What can change the output or saved position?

Use the [S01–S22 ledger](../testing/playback-scenario-coverage.md) for detailed coverage and the
[event matrix](../testing/playback-continuity-event-matrix.md) for ordering permutations.

| Event | Expected behavior and owner | Existing evidence | Check before refactoring |
| --- | --- | --- | --- |
| Auto connects or disconnects while a headset is playing or paused | `CarLifecycleAuthority` identifies boundaries. `CarContinuityRecoveryCoordinator` governs eligible recovery. Preserve the verified headset and position. A connection alone cannot start a paused book. | `CarProjectionLifecycleTest`, `PlaybackContinuityInvariantMatrixTest` (S01–S05, S14–S16) | Reorder focus, noisy, controller and projection events. Include duplicates, unknown projection and a deliberate Pause before departure. Check for skipped speech on arrival and departure (#376, #377). |
| Choose Car, choose a headset or lose a protected route | `OutputIntentOwner` owns the choice. `AudioTrackRouteMonitor` supplies actual evidence. Respect locks. An unverified protected transfer must stay silent. | `AudioOutputRouterThreadTest`, `MutedPositionEffectsTest` (S06–S12, S18–S19) | Change selection during a muted probe. Try wrong, missing and multiple sinks. Check volume restoration, no speaker leakage and no saved probe movement. |
| Pause, Stop, seek, change profile or replace a book while work is pending | `PlaybackGovernor` invalidates obsolete effects synchronously. A late callback must never restart, seek or write into the successor. | `PlaybackGovernorIngressTest`, `PlaybackServiceCommandContinuityTest`, `SessionSyncCoordinatorTest` (S12–S16, S20–S21) | Suspend a resume, route query or progress write. Issue the newer command through the real controller and release the old work. Check the two owners separately. |
| Timer expires, a listener resumes, or an offline session reconnects | `SleepTimerController` owns timer state. Preserve valid rewinds and real seeks. `SessionSyncCoordinator` must retain the correct book and profile through failed uploads. | `SleepTimerControllerTest`, `AutoRewindOwnershipTest`, `SessionSyncCoordinatorTest` (S20–S21) | Compare the audible checkpoint, local journal and eventual server position. Repeat after offline restart and a profile switch. |
| Capture Android Auto diagnostics | A Bluetooth hint may open an unconfirmed attempt. Session or projection evidence can confirm it. Missing route proof stays unknown. Recording confers no playback authority. | `recordAutoConnection` → `AndroidAutoDiagnosticsCapture`. `AndroidAutoDiagnosticsCaptureTest` (S22) | Compare capture on and off, duplicate hints and enabling during an established connection. Count route reads and assert identical transport, output and position effects. |

## Regression tests for the playback changes after build 2385

| Scenario | Automated check | Device check |
| --- | --- | --- |
| Auto arrival and deliberate Pause | `PlaybackServiceArrivalPauseTest` uses the forwarding player during interruption in both focus and controller orders. `PlaybackServiceCurrentOutputFocusTest` delivers late focus gain. | Pause during connection, disconnect the car and confirm silence on the headset and speaker. Check the position on next Play. |
| Overlapping local writes | `DefaultPlaybackRepositoryTest` holds a journal tick at 40 minutes while a listener seeks back to 3 minutes. | Rewind near a journal tick, background the app and reopen offline. |
| Interrupted sync and retry | `SessionUploadRecoveryTest` covers pending rewinds, partial responses, and deferred listening. `PhoneBookRelockTest` waits for a queued pause before a controller lookup. | Rewind offline and reconnect. Reopen the book and check again after the next sync. While parked, pause and immediately select the same book from Auto. |
| More than 50 offline sessions | `DelayedCloseRestartTest` opens a rewound book after restart and checks later uploads. `SessionOutboxDaoTest` checks profile and session exclusions. | After a long offline period, reconnect and reopen the last book you rewound. Verify the start and then check the server history as the remaining sessions upload. |
| Cancelled book preparation | `SessionPreparationTest` drains during preparation and after cancellation. `SessionSyncCoordinatorTest` exercises seek, supersession, a delayed server close and app cancellation. | Interrupt a slow open, check that the original book still syncs and compare the server history after reconnecting. |
| Controls during a book change | `PhoneBookRelockTest` sends commands before the controller receives the new timeline and delays a speed reset. | Switch books and immediately skip or change speed. Verify the new position, speed and history on the second book. Stop the first book on TV and immediately open the second. It should keep playing. |
| Listening during a slow local write | `SessionSyncCoordinatorTest` compares live and offline intervals. `SessionPreparationTest` covers an intervening drain, failed write and transaction rollback. | After a switch, check the outgoing book's final position and listening history on the server. Repeat offline and reconnect. |
| Two phone book requests | `DirectBookStartTest` completes the older request last, tests both failure orders and exercises Pause, Resume, Retry and Stop on the loaded book. | Tap two books quickly across the shelf and details. If the last request fails, the first request must stay cancelled. |
| Changed output during the headset request | `PairedHeadsetSelectionRaceTest` changes the requested route while the profile check is suspended. | Select Car or Automatic immediately after a headset request. The newer selection must survive. |
| Two independent players | `PairedPlaybackIntentTest` covers Automatic, ambiguous keys and an app PIN relock. | Use the [Companion procedure](../testing/bookwave-companion.md). Verify the two books and positions by ear. |
| TV confirmation | `TvRemoteExchangeTest` covers matching, conflicting and lost results. `TvTransferCheckpointTest` checks late and repeated acknowledgements against the originating phone session. | Follow the [Shield procedure](../testing/tv-player-and-handoff.md) with a saved TV and a one-time transfer. |
| Auto diagnostics | `AndroidAutoDiagnosticsCaptureTest` counts route reads and checks transport, position and output preferences. | Compare one marked listening interval with and without recording. Keep ordinary skips (#384) separate from arrival (#376) and departure (#377). |

Software replay contributes to #392. Physical device checks in #391 remain separate.
