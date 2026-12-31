# Playback architecture

This checkout includes changes under review. Device acceptance and merge status are tracked separately.

This document is the compact entry point for BookWave's playback correctness architecture. Detailed ADRs, bug investigations and reviews remain the evidence for why these rules exist.

The 2026-11-07 [governor continuation](playback-governor.md) is a separate implementation candidate
dependent on PR305. It centralizes command/interruption arbitration and introduces bounded repeated
arrival recovery; it does not change the single-player or specialist state-ownership boundaries.
Its [verification record](../testing/2026-11-07-playback-governor.md) distinguishes software results
from pending physical acceptance.

## One active output, multiple available destinations

The #277 continuation keeps one ExoPlayer, MediaLibrarySession and Media3 focus owner. The existing
AndroidLocalOutputAdapter and LiveOutputEndpointRegistry describe available destinations; they do not
open silent audio tracks. Auto connection state remains in CarLifecycleAuthority, selection/transfer
state in OutputIntentOwner, and actual playing-track evidence in AudioTrackRouteMonitor.

Router events explicitly evaluate safety before publishing derived output state. Publication itself is
passive. A framework prediction cannot erase a previously measured headset recovery candidate or refresh
an interrupted episode. A measured different sink, newer listener intent and book/profile teardown retain
their cancellation authority.

During an inventory omission, a fresh exact process-private Bluetooth identity from the current playing
AudioTrack is represented as RetainedEndpoint. This may preserve the already-owned, unmuted headset only
with two equal current observer samples, current player/book/selection scope and valid identity access.
It is not selectable inventory, new-lock authority, transfer success or permission to start/unmute audio.
Missing/redacted/revoked/colliding identity, multiple sinks, changed observer or mismatch still fail closed.
No timer or cached route alone permits continued audio.

Explicit switches retain OutputHandoffEffects and OutputTransferTransaction: mute, prove the live target,
restore once, and recheck scope/route/position before release. The 50ms position bound is unchanged.
Dual-book playback and independent simultaneous outputs remain deferred. Device acceptance, including
audible interruption duration, remains separate from software verification; see the
[continuity test record](../testing/2026-11-05-delayed-auto-cleanup.md).

## Core principle: evidence is not authority

BookWave receives playback facts from several places:

- local Media3/ExoPlayer movement;
- durable local progress/journal state;
- acknowledged pause/session writes;
- REST/session queries;
- realtime server progress events;
- external media commands such as notification, headset and car Play.

Those sources may provide **evidence** that the server or another device has moved. They must not independently seek the player or invent their own resume rule.

A playback decision belongs at a named policy/service boundary and all UI/system surfaces should enter that boundary.

## One audiobook is one playback timeline

ADR-0016 is the current contract: a book is presented to Media3 as one logical timeline even when its playable media spans several files.

Consequences:

- progress/bookmarks/history use book-relative positions;
- default Media3 previous/next semantics must not accidentally restart a many-hour audiobook;
- chapters are metadata/navigation over the book timeline, not independent playback windows merely to satisfy a host queue UI;
- Android Auto/player presentation must not casually reopen the one-window decision.

## Session ownership is serialized

Recent architectural work made playback-session transitions ordered and durable before Media3 queue/session handoff. A new book/profile session must not race an old session's final progress write or let an obsolete owner keep writing after the player changes.

Profile identity is carried with the playback/session work that owns it rather than resolved from "who is active now" at write time.

The local journal serializes writes before dispatching storage work. A five-second tick therefore
cannot overtake a later rewind. Smart download runs after the local write releases its lock.
The service enters the same journal on the player dispatcher during teardown, with an application
scope that survives the service.

For a guarded book change, `BookChanges` uses `SessionSyncCoordinator.acceptSession`.
A durable `Prepared` row is private to the pending request. Only `Open` and `Pending` can
enter an offline upload. The coordinator checkpoints the outgoing book while retaining its
sync owner, then checks authorization again on the player thread. An abandoned request
discards its preparation. An accepted request publishes the new owner and retires the old
session using its captured checkpoint. Cleanup of an interrupted preparation must leave
legitimate open sessions recoverable, including sessions with zero listening time.

Opening a session does not reset a completed book. For an online restart, the service
binds the accepted request to the installed media item. The first audible position and
the original start must both be within the first minute. The local journal orders that
change with later seeks. A late server response cannot rewrite the journal.

An outgoing offline checkpoint consumes listening time only once Room has saved it.
A live checkpoint still belongs to the original session if a switch is rejected. While
that session owes a live interval, the uploader skips its reserved row and can still
send other books. Reservations are local to the running process. After process death
the durable row is available to the next upload.

If the outgoing book kept playing during the first write, the installation callback
captures its final position and audible time before changing the player. After publication,
the live close includes the entire unsent interval. An offline session adds only the
extra time to the same row. A failed or rolled back refresh leaves the first saved
checkpoint available. The new book can keep playing and recording positions while the
old book closes.

Queue installation and the Room state change cannot be atomic across a process death.
A kill after acceptance but before publication can leave a private preparation. The next
process must exclude that candidate from upload. A later cleanup retires preparations older
than the retention cutoff established at repository creation. The server close runs outside
the caller after publication. Later network sends wait for that close.

While that close is pending, the installed book can already play, seek and pause. The
service writes the latest observed cursor to the exact open row for that session, profile
and book. One local writer retains the newest waiting position. A repeated paused sample
keeps the time of the last movement, even if the previous write failed. An explicit rewind
can move the cursor backwards. A batch upload skips the row until these writes finish or
the process restarts. These position updates never consume a listening interval.

The session keeps the last movement time after the previous close finishes. Pause, retry
and shutdown use that time for an unchanged position. An intentional short seek still
updates it. A shelf tap or a controller browse request for the same book waits for
the queued pause before looking up its start. Selecting the departing book again
waits for its close. The controller rechecks the request and profile after waiting.
An explicit chapter position remains authoritative.

The repository waits for matching live sends and reserved successor positions before
draining and opening. Staged changes that still need player acceptance cannot block
the lookup. No transaction or upload lock is held while waiting. Other books can drain.

Before asking the server where to resume, `RefreshingPlaybackRepository` requests one
batch of at most 50 sessions for the captured profile. The requested book gets priority
even when its rewind lies beyond 50 older sessions. Room selects the newest eligible
observation for that book. Sessions tied at that millisecond travel together up to
the batch limit, in start order, with insertion order breaking any remaining tie.
The other slots go to the oldest eligible sessions for other books. Both reads share
one transaction and the same exclusions for prepared and reserved sessions.

Older sessions for the requested title stay queued. The periodic and background
uploads still work oldest first. A failed upload leaves the rows available for retry
and allows the normal online open or downloaded fallback to proceed. When an online
session starts with a failed upload for the same profile and book, Room marks it
`Unobserved`. Its starting position cannot supersede a pending rewind during a
stationary pause or restart. Listening or moving the cursor makes the row eligible.
Abandoned untouched rows follow the cleanup period for unused preparations.

The queue reads one extra row to avoid splitting observations for a book in the same
millisecond. A partial reply settles only the accepted sessions before the first
missing or refused one in that group. Later tied sessions stay queued with their
original UUIDs, timestamps and totals. Retrying them in order prevents the older
position from winning when timestamps compare equal. Other groups settle independently.
If one group exceeds the 50-session limit it must progress in oldest-first batches.

Live sync and close do not transmit the observation time. When replaying a previously
recorded position after a delay, the repository checks the server version first.
A newer conflicting position or a failed check leaves the local session for the
timestamped batch upload. When a live write was withheld before transmission,
the session keeps its local UUID and uses cumulative batch totals from that point on.
The outgoing checkpoint tells the coordinator when it has stored an interval so a
second checkpoint adds only newly heard audio. A lost response to a transmitted
request is a separate case. An unchanged close retains any pending listening interval.
If the upload already settled, the same close leaves that session settled. Sending an
empty replacement under its UUID could erase the listening time already on the server.
A new local movement can sync normally. A separate server write between a version
check and a live request cannot be excluded by this protocol.

### Accepting a book opened in this process

For a direct book change the connected controller binds the request to the service's
current session and forwarding player. The service checks its profile generation, PIN,
selected output and player again after storage work. The forwarding player authorizes
movement and invalidates the previous command before committing the session and setting
its book in one player-thread operation. This keeps a refused replacement from changing
the active sync session, timer or listening history. External media controllers continue
to use the Media3 library callbacks.

Media3 can still show the previous item until it publishes the next timeline. Initial
Play, a paused startup request, TV status and commands for a named book check the actual
installed item during that interval. A pending Play for the old book cannot block the
new one's initial Play.

Phone Play and Pause follow the installed player's playing state shown on screen.
A named remote toggle follows Play intent, including during buffering.
Phone skips take the installed book's effective cursor. Chapter commands reject a
timeline from another book. The same item identifies seek history and the book's speed
preference. A delayed speed reset yields to a newer speed request or installation.
The service executes named transport commands on its player thread. Stop checks that
the command, player and item are still current before clearing the queue, including
after synchronous listener callbacks.

Stop can leave Play requested on an empty player. Before loading a book paused, the
service clears that intent on Automatic as well as on a locked output. If it cannot
hold the player paused, it refuses the new queue. This also applies to Open Player and
Open History when those shortcuts restore a remembered book.

## Transferring or resuming interrupted playback

A phone-to-TV transfer sends Pause to the live service even during a temporary interruption.
It waits for the service and controller to agree under that Pause command before saving a
checkpoint. A new phone selection revokes any earlier TV confirmation immediately, including
while the new selection is still loading.

When Companion holds the paired car session on Automatic, it must verify the playing
projection again after a call. The existing route guard mutes the track, holds the position
and checks for Android Auto output before restoring sound. Losing the pairing, timing out or
measuring another output leaves the book paused. This never changes the listener's selection.

## Realtime is evidence, never a direct seek command

Realtime progress events may tell BookWave that another device moved or finished a book. They update evidence/state used by the resume policy and history, but the socket does not directly seek the player.

This separation is deliberate: a transport/event callback does not own user intent and cannot safely decide whether a remote rewind/advance should replace current local playback.

## Acknowledged pause state is evidence

When this device pauses and the server acknowledges the position, that acknowledgement is meaningful evidence about the server baseline. It must not be discarded simply because a later Play originates outside the app UI.

Once local playback moves again, that paused baseline becomes stale and must be invalidated for future freshness decisions.

## Unified resume freshness

PR #93 established `ResumeFreshnessCoordinator` as the one owner for standard Play resume freshness.

The current contract is:

- app Play, notification/system Play, headset Play and car Play use the same policy;
- realtime evidence can prove newer remote movement;
- REST/session query remains a correctness fallback when evidence is insufficient;
- acknowledged paused state is valid baseline evidence;
- local movement invalidates stale evidence;
- intentional remote rewinds are preserved, including a trusted rewind to `0:00`; never replace the rule with `max(position)`;
- small drift within the product threshold continues locally, while meaningful remote movement is adopted;
- wrong-profile, wrong-book, stale-generation and own-session echo evidence is rejected.

A fresh-session first-Play exemption is narrower than "new `/play` means authoritative". It may be minted only when one direct BookWave action opens the server session and immediately issues Play. Service-owned browse/arm opens do not get it.

Cold Media3 playback resumption is also explicitly excluded. `MediaSession.Callback.onPlaybackResumption(isForPlayback = true)` opens the real Audiobookshelf session and returns media for Media3 to install; Media3 then issues a loaded-item Play. That loaded Play must enter `ResumeFreshnessCoordinator` before raw Play because a newly opened `/play` position can still be stale or zero. The REST fallback remains bounded by the coordinator's timeout, and an unavailable check preserves the installed local position rather than inventing movement.

If the still-valid acknowledged baseline and Media3's installed position have diverged without a local-movement invalidation, a successful REST check may prove that the server still agrees with that baseline. In that case the coordinator restores the verified baseline before audio starts. That restore is not another device's progress and must not be recorded as remote movement. If the REST lookup is unavailable, the coordinator does not manufacture authority from the baseline and leaves the installed position untouched.

The debug cold-resume diagnostic may replace only the Media3-installed initial position. It must not change the underlying opened session/baseline, become durable progress, run for foreground Play, or run for metadata-only `onPlaybackResumption(false)` queries.

No future widget, shortcut, App Action, Android Auto callback or UI button may reimplement this policy privately.

### Guarded activation in the output-ownership candidate

The dependent #277 candidate uses one service-owned `PlaybackCommandEffects` for raw Prepare and Play. Loaded
controller Play, including the direct fresh-session exemption and duplicate Play, enters that boundary;
the exemption skips only a redundant server check. Controller Prepare, deferred retry/install, post-connect
restore and car continuity use the same instance. Existing attachment, item and caller command/profile claims
are checked around synchronous callbacks; retained Play intent cannot turn Prepare into an unguarded start.
Arm-only installation and adopted preparation hold inherited intent paused with local safety provenance.

Continuity registers its awaited target before the final raw Play, so a newer synchronous Stop can clear it
permanently. There is no post-Play old-target registration, alternate player, focus owner or route policy in
these adapters. See [ADR-0034](../adr/0034-one-guarded-playback-command-boundary.md). This remains a draft software
candidate with the muted-position and explicit-transfer software described below. Hardware routing and
physical media-key attribution are separate evidence.

When a muted resume still needs proof of the held Bluetooth headset, the first scheduled route check
refreshes Android's output list once. This handles a port change while paused even if the device callback
never arrives. Only a unique verified identity can carry the held headset across ports. The playing
AudioTrack must still confirm that exact output before unmute. The refresh keeps the original timeout
and position checkpoint and issues no additional Play. Focus return and explicit output transfers
keep their existing verification paths.

The following position candidate uses the existing probe as the sole held-position owner.
`MutedPositionEffects` captures before synchronous mute callbacks, projects the held point to service,
session-sync, history and controller/profile-handover readers, and compensates silent advancement while muted.
Forwarded Pause/Stop retire the probe after the actual command; later seek/Play/item work cannot inherit its
timeout. Compensation provenance is call-scoped. Legitimate adopted seeks and auto-rewind rebase the same
checkpoint and require fresh proof after a cancellable playback-thread barrier. Barrier delivery itself does
not authorize unmute. An old pause's authorization is checked inside the existing session mutex before it can
capture a successor. See [ADR-0035](../adr/0035-muted-verification-holds-heard-position.md). This is still a draft
software candidate; physical acceptance remains separate work.

Explicit Car/output selection now uses `OutputHandoffEffects` and the same probe/preference owners:
reserve checkpoint/mute, publish desired intent with the retained prior lock, request preference, then
commit only current target-specific proof. Success publication is rechecked for newer selection, seek
and actual path. Failure pauses while muted and restores held progress; rollback requires fresh unique
original-route proof. Paused choice never manufactures Play. RemoteSubmix plus positive projection is
delegation, not physical Car speaker proof. Actual-track verification also works below API33's separate
policy-prediction API; unknown observation remains fail-closed. See [ADR-0036](../adr/0036-explicit-output-transfer-requires-current-track-proof.md).

## Remembered book identity

BW-PLAY-01 gives the device one durable answer to **which book did this phone last actually play for this profile?** That fact is intentionally separate from resume-position freshness.

The contract is:

- one opaque remembered-book ID is stored in profile-scoped Proto DataStore;
- ownership changes only when Media3 reports that locally owned media is actually playing; opening, arming or syncing a book does not claim it;
- REST/realtime progress, including deliberate remote rewinds or advances, never changes the remembered identity;
- startup/profile restore and Android Auto Continue resolve that identity against the profile's accessible books, then leave position choice to `ResumeFreshnessCoordinator`;
- finished or inaccessible remembered books produce no fallback selection; another book is never invented from `progress.updatedAt`;
- a temporarily missing cached progress projection does not erase a valid remembered identity: Android Auto may expose the remembered book as `book/<id>` and let the shared session opener supply the authoritative start position;
- profile deletion clears the remembered identity, and per-profile writes/clears are serialized so a delayed playback write cannot recreate deleted state;
- existing profiles migrate to **no remembered book** until this device actually plays one.

This state stores no title, cover or resume position. Those remain projections from the library/progress owners rather than duplicated device-local metadata.

## Profile boundaries

Playback, library, history, resume and Android Auto surfaces are profile-bound.

A profile switch must not allow:

- the previous profile's session to continue writing under the new profile;
- cached Android Auto nodes from the previous profile to remain authoritative;
- a widget/shortcut/system surface to expose locked or inaccessible profile metadata;
- restore/resume selection to be inferred from another profile's state.

## Android Auto headset continuity (GitHub #128)

Car connection is not a playback command. For an already-loaded Media3 item, Android Auto
must not rebuild the queue, replace the item, rewind, open a new server session or issue a
service-originated Play simply because Gearhead connected. A deliberate headset Pause wins
over any in-flight continuity candidate. The host's Start music automatically toggle is
separate from BookWave's per-car `DevicePolicy`; the host may issue its own explicit Play.

For playback genuinely heard through an exact headset, `RouteHeardOwnership` captures
generation-bound and listener-selection-bound evidence. When the headset remains the only
reported active route, first car connection leaves the player and route preference untouched.
If Media3 itself interrupts playback, `CarArrivalResumeGate` treats either
`AUDIO_FOCUS_LOSS` or `AUDIO_BECOMING_NOISY` as a *candidate* for recovery. A timely,
car-specific first-arrival boundary, fresh observed playback, identical book generation
and no newer listener command/selection are all required before route recovery can
authorize a one-shot Play.

`CarArrivalRouteRecovery` uses the already-active exact headset immediately where
platform output evidence is unambiguous. Otherwise it retains the bounded, exact-target
reassertion/reappearance fallback. **A successful `setPreferredAudioDevice` request or a
connected headset is not evidence of an actual headset route**. The replay of real
car trace `auto-5` forbids issuing Play while `getAudioDevicesForAttributes` provides
no positive headset route; no selected or connected-but-inactive preference is enough.
The service will leave the book paused if Android fails to expose a route within the
recovery window. It never chooses another headset, speaker, or car output
on behalf of a previous headset listener.

`AudioOutputRouter` preserves the exact already-heard headset preference without
reasserting the healthy AudioTrack at initial car bind. While that policy preference
is held, framework route changes to unknown, competing or multiple outputs suspend
an actively playing track rather than let it become audible in a car or phone speaker.
A temporary device-list disappearance retains the guard while the router checks actual track evidence.
If the track no longer proves the protected headset, the router pauses playback. The separate
two-second recovery claim can resume the exact headset after a safety pause with fresh track proof.
If the claim expires, the destination remains guarded until the exact output returns or a newer
listener destination supersedes it. Retaining the guard prevents an unattributed headset media key
from playing through the car after the output has been lost.
A stale disconnected preference may remain visible until the listener selects another
output; it cannot automatically choose a new ambiguous A2DP device.
The physical Android route APIs expose media routing *policy*, not incontrovertible
proof of the AudioTrack sink; hardware listening remains required to accept the result.
If Media3 still has `playWhenReady=true`, it owns focus restoration; BookWave must
not issue a second Play or disturb routing.
Do not disable ExoPlayer focus management or noisy-route safety to eliminate a pause.

**Explicit destination ownership:** a Play accepted from the Android Auto controller while
BookWave is paused is an explicit request for car playback. The shared output router clears
a stale guarded headset selection through the same `selectCar()` path as BookWave's Car
button, and the normal resume-freshness pipeline handles that Play. Android Auto
connection alone does not select the car, and a redundant host Play while BookWave already
has `playWhenReady=true` does not steal healthy headset audio. Explicit headset output
selection remains stronger than ambient car connection. **Hardware headset Play requirement:** a physical Play pressed on headset A is intended
to play on A, even when headset B and Android Auto are also connected; B should similarly
play on B. A generic Bluetooth media-key callback does not reliably identify which physical
headset generated it. KeyEvent's `deviceId` may be zero (virtual/system) or identify only
an input device unrelated to an audio-output identity. BookWave now logs the input-ID class,
key source and number of unique name matches without exposing raw device names or
Bluetooth addresses. A name match is *diagnostic only*, not verified physical identity:
BookWave must not guess an A/B switch or silently play in the car from that evidence.
The current build does **not** guarantee headset-A/B source-based switching; proving a
reliable input-to-output mapping on physical Android hardware is a separate acceptance
gate. Android may refuse a requested output route, so hardware acceptance must verify
what was actually heard, not infer it from the selected device.

Android Auto `onPostConnect` retains any existing current media item; an empty player
uses the already-shared remembered-book/server-progress fallback and applicable car
start policy. The same Media3 resume freshness path remains authoritative for explicit Play.

The deterministic gate/recovery tests establish callback-order authorization, **not**
audible Bluetooth routing. Hardware acceptance still requires the owner's in-app Auto race
trace with host autoplay ON and OFF, a verified same-headset physical listen, and a measured
gap target under one second where the OS grants prompt focus/route recovery.
A >1s interruption caused by actual Android focus or Bluetooth route removal must be
diagnosed from the trace rather than bypassing focus or enabling speaker fallback.

## Android Auto

ADR-0029 remains the routing/media-control architecture, while PD-001 is the current browse-home product decision.

The separation is:

- Android Auto owns host rendering/player chrome;
- BookWave owns media-session semantics, browse hierarchy, metadata and allowed custom actions;
- the root is exactly **Continue → Series → Authors → Profiles**; the old Library/History/Chapters/output subtree is not an alternate car path;
- Series presentation derives recency from the active profile's existing `Book.progress.updatedAt` evidence, while books inside a Series retain LIB-003 sequence order; no second playback-history/Series-recency owner exists;
- browse invalidation is profile-bound and snapshot-derived: one accessible-book emission produces one immutable exposed-shape snapshot, ordinary changes notify only parents whose ordered opaque child membership changed, and profile-generation changes evict all profile-scoped plus emitted dynamic parents (BW-AUTO-01);
- browse artwork crosses the host-process boundary only through opaque local `content://` capabilities; each browse request reads the download manifest once so durable offline covers are preferred, then the bridge may reuse BookWave's existing image cache with network loading disabled. A capability is profile-bound and an unavailable image degrades to the host placeholder;
- Continue, Series, Authors and their book children request artwork-first host grid presentation, while Profiles requests a text-first list; the automotive host still owns the exact background/card chrome, with BookWave contributing its shipped teal platform accent where supported;
- Profiles uses the existing `SwitchProfileUseCase` for lock/flush/pause/context ownership and `RestoreProfilePlaybackUseCase` for the incoming paused restore, which resolves the resume candidate with the same rule as Android Auto's resume row (remembered unfinished book, else the newest Continue book; owner-approved) and only ever arms. Each saved profile is published as a **playable, non-browsable action row** (#174): a browsable row made the host open an empty child view, because a profile has no children. Selecting the row reaches `onSetMediaItems`, which runs the switch and always answers with a failed future — Media3's contract for that is to leave the player untouched, so the selection never sets, prepares or plays media. Selecting the active profile is a no-op, car selections are serialised, and a refusal (for example a locked profile) is sent to the car as a session error. Inactive rows also keep the `Use profile` media-item command for hosts that draw browse actions; it runs the same switch. Because the car can switch while the phone UI never attached a controller, `PlaybackController.handOver` attaches to the live session by its direct token first, so the outgoing book is still paused and flushed. The car surface never implements a separate switch transaction or credential-entry flow;
- Android Auto uses the same playback/resume owner as every other Play surface. On connection it keeps
  the current item. In Ready, a cold player shows the cached book and position while the playable
  queue opens. Preparing that queue can replace only the display item installed by the same request.
  If a Play-policy queue fails to open, the same cached book can appear as a paused holder (#382).
  Install and preparation respect a newer transport command or profile change.

JVM/Robolectric tests can assert browse-tree construction, ordering, metadata, URI shape and delegation. They cannot prove how a real head unit renders artwork/action buttons or whether a projected host visibly redraws after `notifyChildrenChanged`; those remain DHU/physical-car acceptance.

## Audio routing

Transport classification and semantic role are separate facts.

Classic Bluetooth A2DP can represent headphones, a speaker or a projected-car route. BookWave must allow an ambiguous/unknown semantic answer where Android does not expose enough information.

GitHub #100 (historical Forgejo #11) tracks acceptance of the implemented replacement for the inference-heavy `HeadsetHold` / `heardAudio` / release-state combination with one service-owned `RouteHeardOwnership`. Its route record is bound to the currently loaded Media3 book generation and is invalidated when the book changes or the queue empties.

The owner distinguishes explicit BookWave listener intent from weaker Android route-policy observation. Every explicit phone/Android Auto output choice enters through `AudioOutputRouter.select`; framework policy from `getAudioDevicesForAttributes` is considered only while BookWave playback is observed as running and is never described as proof of the exact AudioTrack sink. An explicit listener choice therefore outranks enumeration/order disagreement, and multiple ambiguous classic-A2DP routes never become ownership merely because one was listed first.

GitHub #128 (historical Forgejo #36) adds one service-owned `CarArrivalResumeGate` beside, not above, route-heard ownership. Its scope is narrow: correlate Media3's measured audio-focus loss with a car-specific boundary inside the bounded window. Arrival may use a positive projection connection or the first 0→1 Android Auto controller bind. Confirmed projection departure supports either focus/boundary order; the conservative final 1→0 legacy-controller fallback supports only a focus loss already observed while the car was still connected. It may snapshot only an exact headset that `RouteHeardOwnership` positively proved while the current generation was playing, together with the explicit output-selection sequence that was current at that moment.

Arrival captures that snapshot at focus loss because live route evidence may flap immediately afterward. While a car is connected, departure additionally retains the last positively proven playing headset so a transient A2DP omission cannot erase stable listener intent. `AndroidAutoProjectionMonitor` supplies the stronger physical lifecycle signal: the service retains its existing positive lifecycle latch across Unknown reads until confirmed NotConnected, clears stale controller counts on exit and never treats recovery from Unknown as another arrival. Without a positive projection observation, disconnect-first/later-focus-loss remains diagnostic-only. That retained snapshot is not a second route authority: it cannot discover an output, cannot replace a newer explicit Car/Headset/Automatic selection, cannot cross a generation/profile/session boundary and cannot make speaker or car output eligible. A policy reassertion remains separate from listener selection.

The exact captured id is passed to `CarArrivalRouteRecovery`, which may wait for and reassert only that same headset. Live Android device enumeration is therefore observation used to prove presence, not authority to choose a replacement. Car still releases BookWave's preference to Automatic, Headset still targets only headset candidates, and classic A2DP remains semantically `Ambiguous`.

BookWave continues to delegate audio-focus ownership to ExoPlayer/Media3. On the measured setup, arrival focus loss precedes the first trustworthy car-controller bind by two to four seconds, so there is no safe app signal that can guarantee zero-gap entry without generalising focus-loss resume. JVM tests prove BookWave's ownership, generation, lifecycle-correlation and precedence rules; they do not prove audible continuity, focus reacquisition or the exact physical sink. Headset/car/speaker acceptance remains a device boundary.

## Sleep timer and automatic schedule

`SleepTimerController` remains the source of truth for timer behavior. The implemented schedule is an eligibility policy around the same timer, evaluated during active playback against the civil window; it does not start audio through an alarm or worker. Manual cancellation suppresses the current occurrence durably, and a later occurrence can become eligible again.

PD-002 and merged PR #213 suppress new automatic timers while a car controller/projection owns the connection, preserve existing/manual timers and re-evaluate eligible active playback on disconnect without starting audio or clearing cancellation. The service supplies connection truth to that existing timer owner.

Route verification and sleep fades share the singleton `PlaybackVolumeEffects` writer. The headset guard holds an
opaque mute claim; sleep updates the requested gain through the same writer, so timer ticks cannot unmute a
verification probe and probe completion restores the latest fade gain. The sleep timer and session listened-time
owner consume synchronous monotonic mute-boundary callbacks: route-only silence freezes countdown and listened
time without creating a Pause, consuming a pending explicit Play, changing the session, or issuing Play. A real
Pause remains authoritative. Volume composition alone does not compensate position. The subsequent
ADR-0035 candidate projects the held point through existing progress/history readers, with repository/session
ownership preserved. ADR-0036 adds verified handoff/rollback; device/headset/Auto listening acceptance remains pending.

`SleepTimerHistory` handles timer-session persistence and book-history effects. It snapshots the current book,
profile, position and time before dispatching a history write. The controller retains all phase/claim and
schedule decisions; committed end effects preserve the order of timer-session close, progress-sync request,
and sync drain. An invalidated provisional start closes only its own returned session id.

Phone players retain the book title and display the countdown on the Sleep action. Car metadata/commands never expose it; because one MediaSession is shared, the phone notification/lock screen also hide it while Auto is connected. Device rendering, sensors/grace and the timer-expiry/continuity interaction remain acceptance cases in the [verification register](../testing/roadmap-verification-register.md).

## System surfaces

On the phone, `MainActivity` observes an existing session while started. After the profile lock
resolves, the unlocked composition wires system shortcuts, navigation, background sync and
notification permission. `ShelfPlayerLayout` presents one `PlayerViewModel` across both players
and the output chooser. `PlayerLayers` keeps the shelf mounted but hides its controls from
accessibility until the full player finishes closing. `PlayerSheetState` keeps Back with the
open sheets, even if a shortcut opens another one. Locking the profile removes this composition.
The activity never owns an audio session.

BW-SYS-01 launcher shortcuts, App Actions and automation delegate to `SystemActionDispatcher`. Its
external Android entry accepts `<applicationId>://action/v1/<command>` as an `ACTION_VIEW` activity intent.
Use `org.homebord.bookwave` for release and `org.homebord.bookwave.debug` for debug.

Available commands are `continue`, `play`, `pause`, `toggle`, `skip-forward`, `skip-back`,
`start-sleep-timer/<minutes>` (1–120), `cancel-sleep-timer`, `open-current-book`, `open-player`,
`open-library`, `open-search`, `open-downloads`, `open-history`, `open-sleep-settings`, and `open-sleep-timer`.
Assistant's open-app-feature capability accepts Library, Search and Downloads. Launcher shortcuts are
generic and pin through the Android launcher.

Enable **Settings → Playback → Allow external playback actions** on the intended profile before
sending an external playback command. Unlock the device and BookWave profile first. Android may
defer an automation app's activity launch until the user interacts with it. BookWave obtains the
book and profile internally and rejects unknown commands, media IDs and URI arguments.
Play and Toggle use the active profile's playable Media3 item before falling back to its locally
remembered book. A Media3 resume placeholder is a browse card, so these actions load the remembered
book through the normal playback path when that is the only item held by the session.

BW-WIDGET-01 renders a responsive Home-screen widget from the authorized current or remembered
book. The full layout places the cover beside title, author and series, then shows the stored checkpoint
as a bar with elapsed time, percentage and remaining time. Its three icons open BookWave, control the
book's playback and open a sleep timer pop-up over the launcher. The pop-up shares the player's timer
choices and rechecks the requesting profile before a change. The launcher retains rendered widgets after
a process dies, so passcode-protected profiles show the generic app entry point. Book actions recheck
authorization when invoked.

BW-QS-01 adds the system-sized BookWave Quick Settings tile. It delegates its tap to the shared Toggle
action and opens Playback settings on long press. The tile uses a playable Media3 queue's percentage
or the remembered book's stored percentage when there is no loaded audiobook. The percentage is
omitted for protected profiles and when the tile renders on a locked device. Android prompts for
device unlock when needed and controls tile dimensions and subtitle visibility.

They may display a projection of durable BookWave state; they do not own:

- remembered-book selection;
- resume freshness;
- session reconciliation;
- playback progress truth;
- profile authorization.

## Testing contract

Use the [playback intent and verification map](playback-intent-map.md) to trace an action to the
correct installation, expected output, position owner and regression tests before refactoring.

Playback correctness should be proven at the lowest level that can actually prove the claim:

- **pure JVM/domain tests:** policy/state-machine decisions, ownership, generation/profile/book rejection;
- **repository/storage tests:** persistence, migration and profile boundaries;
- **Robolectric/Media3 tests:** session/controller integration and metadata/browse construction where platform shadows are meaningful;
- **connected device:** process death, real AndroidKeyStore/storage/audio/service lifecycle where applicable;
- **DHU / real car:** Android Auto rendering/controller behavior;
- **real audio routes:** headset/car/speaker routing plus Android Auto arrival and departure races.

Never upgrade a lower-level test into evidence about a host/device behavior it cannot observe.

## Evidence/history

Useful historical reasoning remains in:

- `docs/adr/` for accepted/superseded decisions;
- `docs/bugs/` for reproductions and correctness investigations;
- `docs/reviews/` for dated audits;
- `docs/risks.md` for live residual risk.

Those documents should be read as evidence beneath this current contract and `docs/roadmap.md`, not as competing work queues.
