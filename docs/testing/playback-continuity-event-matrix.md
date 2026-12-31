# Playback continuity event-sequence CI contract

This test-only increment reuses the real CarArrivalResumeGate, RouteHeardOwnership,
and CarArrivalRouteRecovery production classes. It does not copy policy into a
separate test state machine.

PlaybackContinuityInvariantMatrixTest covers focus-loss and noisy callbacks before
or after the first car arrival (four sequences), three intent invalidations for
each sequence (explicit Pause, new book/profile generation, changed output selection),
and positive competing speaker-route evidence.

Safety invariants: recovery secures only the originally heard headset, at most one
automatic Play is authorized, duplicates do not renew arrival, invalidated work
never changes route, and a preferred route without actual headset activity is
not proof that the headset is receiving audio.

The existing playback JVM test tier runs through verifyDebug in ordinary PR CI.
No production source, Gradle dependency, or GitHub workflow changes are needed.

LIMIT: tests inject ordered events into production policy objects, not Android
service callbacks. They do not prove physical AudioTrack routing, Android Auto OEM
behavior, or audible output. Service integration and car/headset acceptance remain
separate requirements before closing playback routing problems.

| Headset comparison | Expected observation |
| --- | --- |
| Downloaded book on Bluetooth and Android Auto at 1× | Local loading resumes below 15 s. The normal PCM target stays at 500 ms. Compare underruns and audible gaps over 15 minutes on each route. |
| Active diagnostics across deep sleep | Timed and full exports agree on recent audio events. Pre-sleep writes stay out of a new incident window. |
| Missing or unreadable cover on phone | Check Home, library, details and both players online and offline. Use the same profile and book in Auto. Switch profiles and confirm no fallback crosses owners. |
| Verified headset, route-safety pause, player clock jumps | Pause-time progress and the same-headset probe retain the earlier book position. |
| Healthy headset, user seek, stale sample or profile change | Ordinary progress follows the player and the newer command wins. |
| Normal, capture blocked, short buffer, both | Run and drive exports identify the case. Compare actual PCM buffer duration, underruns and ordered reference audio on hardware. |
| Disconnect with 500 ms or 1,000 ms PCM | Both cases allow normal capture and disable automatic system take-back. Compare silence and position discontinuities at departure. |
| Connect with automatic take-back off or on | Both cases allow normal capture and use 500 ms PCM. Compare time to audible narration on the same headset. |
| Pause on this output; headset playing, car arrives, then video starts | Keep the verified headset on a route-only loss. Pause for competing audio on the same output, including after a permanent loss. Record the inferred output and the listener result separately. |
| Early take-back 500 ms and 1,000 ms | Each boundary records the effective case. The full export also distinguishes a chip selection, an Apply result, and an arming outcome. |
| Same car connects its media profile with Early speaker protection applied | Hands-free alone leaves the headset playing. The identified media link mutes the book before a safety pause. Only the original headset can automatically become audible. Explicit output selection supersedes the guard. |
| Headset lost while its native presentation clock is advancing | Progress and muted recovery share the last verified frame mapped to book time. A stalled or replaced track cannot advance the checkpoint. Test the spoken sequence and speaker leakage on hardware. |

The paired comparisons and earlier cases are covered in the [headset test procedure](headset-route-test.md#compare-headset-output-settings).
