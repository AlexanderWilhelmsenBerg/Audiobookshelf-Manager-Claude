# Playback intent and verification map

This is a review guide for the build 2385 code (`d60382e7`). The intended outcomes come from
[PLAY-001 to PLAY-009, ROUTE-001 and AUTH-005](../../PRODUCT_SPEC.md) and
[PD-009](../product-decisions.md#pd-009--optional-bluetooth-identity-and-bounded-auto-continuity).
The tests below cover parts of each path. The last column identifies checks to make before
changing that path. This map records no new policy or device results.

## Which player should respond?

Start each case with the active installation, profile, book, last audible position, requested
destination and measured output. Record what the listener did separately from what Android
reported. A Bluetooth connection, a selected device and audio heard on that device are three
different observations.

| Listener action or event | Intended result | Entry point and existing evidence | Check before refactoring |
| --- | --- | --- | --- |
| Start a book from the shelf, online or offline | Use a complete valid local copy first. Otherwise stream only when policy permits. Keep the book on one timeline and refuse a stale profile. | `PlayerViewModel.onPlayFromShelf` → `PlaybackController.play`. `OpenPlaybackSessionUseCaseTest`, `BookMediaSourceFactoryTest` | Try a complete and a partial download offline. Change profiles during a delayed open. Verify a rejected open cannot start another profile's book. |
| Listen across a track boundary, skip or retry a decoder error | Preserve the book position across files. Apply the configured skip once. Only explicit Play or Retry may replace a failed decoder in the current session. | `PlaybackController.skipBy`, `PlaybackController.retry`. `PlaybackServiceCommandContinuityTest`, `PlaybackServiceDecoderRecoveryTest` | Listen without touching controls first (#384). Repeat a skip across tracks from the player and notification. Pause while retry is pending. |
| Open the app, rotate, go Home or return from the lock screen | Reattach to the existing book. Leaving the activity keeps audio running. Hide all protected UI until unlock. | `MainActivity` → `observeExistingSessions`. `PlaybackSessionEntryReachabilityTest`, `ExistingSessionAttachmentTest`, `PlayerCoverMotionScreenTest` | Recreate the activity during playback, then lock and unlock. Check for one session, one mini player and no title behind the curtain. |
| Restart with no player, then use Play from a notification, headset or Auto | A resume holder is silent. Resolve an authorized, fresh position on valid Play. Refuse a stale owner, unavailable book or cancelled request. | `PlaybackService` → `PlaybackResumeEffects`. `IdleResumeWiringTest`, `ColdPlaybackResumptionFreshnessTest` (S17, S20) | Exercise each cold entry point with a locked, empty and playable profile. Stop while the open is suspended. |
| Tap the green headset while Companion plays in the car | Start the main book at its own position on the eligible headset. Keep the car book playing. The grey button or the arrow beside the green button opens the chooser without changing playback. | `PlayerViewModel.onPlayInHeadset` → `SystemAccess.playInHeadset` → `PlaybackService.playPairedHeadset`. `AudioOutputLockChooserScreenTest`, `PairedHeadsetPauseTest` | Remove the headset or revoke pairing mid-start. Verify no speaker fallback, no car interruption and no cross-book position write. |
| Press headset Pause, Play or toggle during paired playback | With routing enabled, recognized headset commands target main. Verified dashboard controls target Companion. An ambiguous toggle must leave the car playing. | `PairedPlayback`, `PairedHeadsetPause`. `PairedHeadsetKeyTest`, `PairedHeadsetPauseTest` | Repeat locked and unlocked. Check two different positions after reopening both apps. Repeat with routing disabled. |
| Receive a call while both are playing | Both yield to the call. A book already paused stays paused. Revoking the link or a later listener Pause must defeat stale resume. | `PairedCarFocus`. `PairedCarFocusTest`, `PlaybackFocusMedia3Test` | Repeat call-end callbacks after unlink and reconnect. Check the audible output of each book. |
| Transfer the phone book to a TV | The authorized TV opens its own session before requesting the phone checkpoint. Only an acknowledgement can retire the matching paused source. Lost reply must never auto-restart the phone. | `TvBookHandoff` or `TvRemoteClient` → `receiveFromPhone`, `releaseForTv`, `finishTvTransfer`. `TvPairingTransportProtocolTest`, `TvRemoteExchangeTest` | Exercise both transfer modes. Reject before Pause, drop the reply after Pause, then deliver a late acknowledgement after a phone seek or profile change. Verify queue and position on both sides. |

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

## Recommended first changes

1. **Add tests at the service boundary first (#392).** Start with verified headset playback,
   Auto arrival, a deliberate Pause and a late focus gain or departure. The cancelled-transition
   tests in `CarProjectionLifecycleTest` call `continuity.cancelAll()` directly.
   `PlaybackServiceHeadsetReturnTest` already sends Pause through the forwarding player during
   a headset gap. Use that same command path in the lifecycle replay. Run focus before and after
   the first car bind. Assert zero subsequent Play calls, no route switch and no advance beyond
   the paused checkpoint. Pair this with an eligible interruption that resumes once for that claim.
2. **Simplify the diagnostic decision in isolation.** In `recordAutoConnection`, separate the
   decision to skip, confirm without sampling, or sample from the route reads and recording.
   Keep reads lazy. Confirmation must still reach `confirmed` when capture is disabled so that
   enabling it mid-connection works. Preserve the three caller timings and add no new state owner.
3. **Handle one command path per change.** After the ordering tests pass, examine duplicated
   arrival and departure effects in `onCarProjectionUpdate` and controller callbacks. Preserve
   the first synchronous observation and the distinction between initial state and a real edge.
   Review `prepareControllerRoute` separately. Capture input before advancing the command
   generation and recheck authority after callbacks that can issue another command. Leave the
   router and persistence changes for separate reviews.

For each change, compare accepted commands, measured output and saved position against the same
baseline. Keep a guard if removing it changes any of these. Run the focused tests and
`verifyDebug`, then check [Companion](../testing/bookwave-companion.md),
[TV](../testing/tv-player-and-handoff.md) and physical output or cold controls (#391) as applicable.
Compare ordinary uninterrupted listening (#384) separately from car transitions. A passing
software replay cannot establish what the listener heard.
