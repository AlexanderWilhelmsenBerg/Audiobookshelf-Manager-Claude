# BookWave product decisions

**Classification:** Canonical settled product-decision ledger.

This file records **definitive owner-approved product and UX decisions from 2026-09-19 onward**. It exists so a
future issue, agent, ADR or implementation cannot quietly reopen a decision that was already made.

## Authority and use

- This file owns **what the product has definitively decided** when the decision is product behavior, UX,
  information architecture, supported workflow or an explicitly accepted product trade.
- `PRODUCT_SPEC.md` remains the requirements baseline. When a new decision changes or narrows an existing
  requirement, the same documentation change must reconcile the affected requirement instead of leaving two
  contradictory authorities.
- `docs/roadmap.md` remains the only sequencing authority. A decision here says **what**, not **when**.
- Accepted ADRs remain the authority for technical architecture and rationale. An ADR may explain how to
  implement a product decision, but must not silently change it.
- Risks, issue bodies, reviews, experiments and implementation notes are evidence. They are not definitive
  product decisions unless the settled outcome is recorded here.
- When the owner makes a new definitive product decision, the implementing PR — or a preceding documentation
  PR — must add or amend an entry here.
- Do not rewrite history to make an old decision look as though it never existed. Mark it superseded and point
  to the newer decision.

## Entry format

Each decision uses a stable `PD-###` id and records:

- **Status** — Accepted or Superseded;
- **Date** — when the owner settled it;
- **Scope** — the product surface it governs;
- **Decision** — the behavior that future work must preserve;
- **Consequences** — important boundaries or deliberately rejected alternatives;
- **Tracked by** — implementation issue/PR when applicable;
- **Supersedes** — older product decisions or prose that no longer applies.

---

## PD-001 — Android Auto browse home is Continue, Series, Authors, Profiles

**Status:** Accepted  
**Date:** 2026-09-19  
**Scope:** Android Auto browse information architecture, artwork and profile switching  
**Tracked by:** Forgejo issue #65

### Decision

The Android Auto root contains exactly these four destinations, in this order:

1. **Continue**
2. **Series**
3. **Authors**
4. **Profiles**

There is no general **Library** root in the Android Auto information architecture.

The **Series** destination is ordered by playback recency when BookWave has playback evidence:

- series with playback activity are ordered by their most recent played/progress activity, newest first;
- series without playback activity follow alphabetically;
- ties use alphabetical ordering for determinism.

Books inside a series keep the canonical series-sequence ordering required by LIB-003.

Android Auto browse surfaces should show artwork from BookWave's safe cached data wherever practical:

- books use their cached cover;
- series use a representative cached book cover;
- authors follow LIB-002's existing portrait/representative-cover policy;
- missing or unavailable artwork falls back cleanly to the host placeholder.

BookWave requests an artwork-first grid/card presentation for Continue, Series, Authors and the book rows reached
through Series/Authors. Profiles stays a text-first list so active/locked/account state remains legible. The
Android Auto/automotive host still owns the exact background, card chrome, spacing and typography; BookWave
supplies its shipped teal accent to platform media surfaces where the host honours the app accent rather than
attempting to draw a custom car background.

**Profiles** is a first-class Android Auto destination. Switching profile from the car uses the same profile
boundary as the rest of BookWave: active progress is preserved/flushed, playback pauses by default, the
profile context changes atomically, and the car browse tree is invalidated before the new profile's content
is presented. Existing profile-lock rules still apply; Android Auto does not become a lock bypass.

### Consequences

- **History is not part of the Android Auto browse library.**
- Do not recreate History under another car browse destination.
- The standard Android Auto **Queue** is not a BookWave product requirement. Do not synthesize History into
  the player timeline to make Queue behave like History.
- The old Android Auto **Library** subtree — including its Chapters/History/Downloads/Recently added/Listen
  again/Discover/Audio output grouping — is not the target information architecture after #65.
- Audio-output controls remain a player/system concern rather than a reason to keep a general Library root.
- Artwork exposed to a car/media host must be readable by that host without putting reusable credentials or
  tokens into metadata/URIs.
- The root stays at four stable destinations; future additions require a new product decision rather than
  silently appending a fifth item.

### Supersedes

For Android Auto browse information architecture, this supersedes the earlier ADR-0029 decision that fixed
the root as **Continue → Series → Authors → Library** and retained History/Chapters inside Library. ADR-0029
remains authoritative for the Android Auto playback/routing decisions that PD-001 does not replace.

---

## PD-002 — Sleep timer stays visible and shake restart has a bounded grace window

**Status:** Accepted  
**Date:** 2026-09-22  
**Scope:** Sleep-timer system surfaces, shake-to-restart behavior and settings  
**Tracked by:** Forgejo issue #77

### Decision

When a sleep timer is active, Android system media controls must visibly communicate the authoritative remaining
time even in the compact/background presentation. A timer glyph alone is not sufficient. The existing
notification/session action still extends the same playback-owned timer.

On Android 13 and newer, where System UI renders the media card from the MediaSession, BookWave may add the
localized sleep countdown to the current media byline while the timer is active. It must preserve and restore
the original byline exactly when the timer becomes idle. (#77 later moved the countdown from the byline to the
title, because the byline was invisible on the compact media card in physical testing; see the amendment below.)

Shake-to-restart remains explicit opt-in. After a timer naturally expires and pauses playback, motion sensing
may remain active for a configurable grace period of at most ten seconds. The default is ten seconds and the
listener may turn the grace period off. A qualifying shake inside that window starts a new timer session with
the same timer mode and resumes playback; a shake after the window has no effect.

Shake sensitivity is configurable as **Low**, **Normal**, or **High**. Normal preserves the behavior that
predates this setting, High is easier to trigger, and Low requires a more deliberate movement.

### Consequences

- Motion sensing is never an indefinite background listener. It exists only for an active opted-in timer or
  its bounded post-expiry grace window.
- Manual cancellation, disabling shake-to-restart, changing books, or playback-service teardown clears stale
  grace state.
- Post-expiry grace owns only the pause created by that expiry. A newer Play, Pause, Stop, listener seek/media
  replacement, or service-owned continuity resume supersedes that authority. A valid grace resume enters the
  existing resume-freshness owner rather than issuing an independent raw Player Play.
- A grace shake after an automatically scheduled timer expires is explicit listener intent, but it does not
  override the schedule end boundary.
- Natural expiry still records/closes the expired timer and performs its progress sync. A grace restart is a
  new timer session rather than rewriting the completed history entry.
- The MediaSession metadata projection is shared with Android system media surfaces; it must not create a
  second countdown owner or modify the book's identity inside BookWave (its own players keep the book title
  and progress).

### Amended 2026-10-03 — the sleep timer never shows in Android Auto

Owner decision: "A sleep timer should never show in Android Auto. I shouldn't sleep while driving."

- While an Android Auto or Android Automotive controller is bound (`CarConnections.isConnected`), BookWave
  projects no countdown into the session (the book title stays), leaves the timer button out of every
  media-button slot, does not grant the extend command to car controllers and refuses it if one sends it.
  The countdown and button return, within a second, when the car is no longer bound.
- The timer keeps running. Only its presentation changes. BookWave's own full player still shows it.
- Media3 has one shared session with no per-controller metadata or custom actions, so the phone's notification
  and lock screen also lose the countdown and the sleep/extend button for as long as a car is bound. This is a
  deliberate carve-out from "must visibly communicate the remaining time" above and from PLAY-008's notification
  wording.
- A plain Bluetooth car without Android Auto is not a Media3 controller and cannot be detected. It keeps the
  countdown as the title.
- Timers keep running and the schedule is unchanged (owner, 2026-10-03): "If I am suddenly connected while
  sleep timer is on it's by mistake. Either sleep timer was set on by mistake, or I am close enough to the car
  when it starts when I am about to sleep. So just continue the sleep timer and because of the already present
  headset wiring I shouldn't hear a difference and can sleep soundly." A car connecting therefore neither
  cancels nor pauses an existing manual or scheduled timer; route handling keeps audio on the headset.

### Amended 2026-10-03 — suppress new nightly timers while the car is connected

The approved reliability plan narrows automatic scheduling during a car connection. No new nightly timer
starts while Android Auto/Automotive owns the connection, including a timer whose persistence is still
suspended when the car arrives. A controller rebind does not temporarily restore automatic eligibility while
projection still owns the car lifecycle.

Existing timers continue, and an explicit manual timer remains available in BookWave's player. Disconnect
re-evaluates the ordinary nightly window only if playback is already active; it does not start audio or erase
the listener's manual cancellation for that window. This amendment replaces the earlier "schedule is
unchanged" wording for new automatic timer creation only.

---

### Amended 2026-10-03 — countdown follows audible playback and supports gentle movement

The owner reported that the sleep timer continued during pauses and requested that new timers cannot
start without a running book. New timer creation now requires actual playing audio and a loaded book,
including after suspended persistence. Pause, focus loss and buffering freeze the fixed countdown;
resume uses the saved remainder. A paused timer remains cancellable/extendable. The schedule's civil
end still cancels only automatic timers. This supersedes elapsed wall-clock countdown through pauses;
the earlier car decision means a connection alone does not pause or cancel a timer.

The owner also requested Extra high and Ultra high sensitivity, with the latter intended for breathing
movement transmitted through bedding. These are additional opt-in levels with gravity estimation and
sustained-sample filtering. A stationary or noisy sensor must not count as a deliberate gesture. Actual
bedside effectiveness needs device/placement calibration; thresholds alone cannot prove breathing
detection. Natural expiry/grace restart and the ten-second sensing bound retain their existing ownership.

## PD-003 — Downloads use one device copy, profile claims, and a device-level pin

**Status:** Accepted  
**Date:** 2026-09-27  
**Scope:** Shared offline media, profile download state, removal, pinning and cross-profile presentation  
**Tracked by:** Forgejo issue #21 and PR #94

### Decision

BookWave stores at most one physical downloaded copy for a server item on a device. Profiles do not own
separate media files; each entitled profile records its own claim on that shared copy.

When an entitled profile that does not yet claim a book selects **Download** and another local profile already
has a complete physical copy, BookWave adds the new profile claim immediately and does not download the media
again.

Removing a download is profile-scoped:

- the active profile's claim is removed;
- if another profile still claims the book, the physical media stays;
- physical media is removed only after the final claim is removed.

Pinning is device-level. The pin belongs to the one physical copy and protects it from automatic cleanup.
Every authorized profile that can see the copy sees and changes the same pin state.

### Presentation and privacy

A profile that is entitled to a book but does not claim it may be told that the book is **downloaded on this
device for another profile**. The UI must not reveal which other profile owns a claim. Selecting Download from
that state attaches the current profile to the existing copy.

A profile-scoped Remove, Pause, Resume or Retry action must not be offered merely because another profile has
a claim on the physical copy. Device-level storage management may still show the physical row subject to the
existing metadata-redaction rules.

### Consequences

- Download progress and listening progress remain profile-specific where they already are; media bytes are not.
- A shared-copy attach still performs the active profile's entitlement check. Knowing a server item ID is not
  sufficient to gain offline access to another profile's media.
- Existing database storage may represent the device pin redundantly on claim rows, but repository behavior
  must expose one logical physical-copy pin and keep those stored bits coherent.
- Losing or deleting one profile must never silently delete a physical copy that another profile still claims.


---

## PD-004 — The Book download button shows live percent and asks Pause or Stop

**Status:** Accepted  
**Date:** 2026-10-03  
**Scope:** The Book screen's download button, in-flight download controls, and what Stop does to shared copies  
**Tracked by:** GitHub #111 (Forgejo issue #21)

### Decision

1. **Joining a downloaded copy only adds a claim.** When the book is downloaded on this device for another
   profile, the Book screen says so, and tapping Download adds the active profile's claim without another
   transfer (PD-003). It never changes another profile's claim.
2. **Removal is profile-scoped.** The files are deleted only when the last claiming profile removes the
   download. Removing or stopping while other profiles claim the copy releases only the active profile's
   claim and never stops another profile's transfer.
3. **In flight, the button shows an integer percent from 0 to 99 inside the button, with a progress ring
   around it.** The percent never reads 100 while a transfer is running: completion is shown by the
   Downloaded state. Before the first byte the ring is indeterminate and the percent reads 0.
4. **Tapping an in-flight download opens a prompt: Pause, Stop or Keep downloading.** A tap never pauses or
   stops by itself.
   - **Pause** keeps everything downloaded so far and can be resumed. It is offered while the download is
     queued, running, waiting for a network or retrying, on the Book screen and on the Downloads rows alike.
     Pause is offered **only for a copy no other profile claims**: the transfer belongs to the physical
     copy, so pausing a shared one would stop the other profile's download too. For a shared copy the prompt
     offers Stop or Keep downloading, the Downloads row shows no Pause, and the pause itself is refused.
   - **Stop** releases this profile's claim. If it was the last claim, the transfer is cancelled and the
     partly downloaded files and the manifest are deleted. If another profile still claims the copy, only this
     profile's claim is released: the other profile's download continues and no files are deleted. The prompt
     says which of the two applies.
   - **Keep downloading** dismisses the prompt.
5. **A paused download shows its percent with a muted ring and no play glyph.** Tapping it resumes, without a
   prompt, because resuming loses nothing.

### Consequences

- The Book button reads WorkManager's execution evidence through the same recovery policy the Downloads rows
  use, so a retried download is never shown as Failed or stuck, and a paused one is never shown as
  downloading. Evidence is transient and never written to the database.
- Notifications stay per book; there is no group summary.
- Stop is the same claim-aware removal as Remove. The Book overflow's *Delete local item* is unchanged and
  still applies only to completed downloads.
- Copies left without any claim after a profile is removed are a separate, recorded risk and are not handled
  here.

**Supersedes:** the Book button's former "tap cancels" behaviour, which kept the partial files but left the
manifest unchanged, so the book looked stuck.

## PD-005 — Readable series state and local listening checkpoints

**Status:** Accepted

**Date:** 2026-10-03

**Scope:** Series detail and playback History (LIB-003/004, PLAY-003/004)
**Source:** Owner's screenshot and requested fixes in this chat.

Series rows must show complete wrapped metadata and identify finished books with Finished text and a subtle green glow inside the card border,
alongside in-progress/not-started state. The next book's full title stays readable outside a short Continue
button. Details and explicit Play keep separate actions; ordering and cached repository state remain authoritative.

History must show the event's date/time, book position and percentage when duration is known, and mark
chapter crossings. During listening, a local rolling checkpoint updates until a new event occurs; prior
events retain their original data. The owner's suggested minute interval is a maximum recovery interval:
retain the stronger existing five-second local journal and update the History checkpoint at that cadence.
This is local/offline persistence, independent of the existing server synchronization. It adds no endpoint
and does not replace or weaken the current-position journal or profile ownership.

## PD-006 — Browse selection, entity counts and grouped author details

**Status:** Accepted product behavior. Gesture/count PR #230 and grouped Author PR #234 are merged
with scoped phone evidence and carried acceptance gaps. The roadmap and case reports own delivery status.
**Date:** 2026-10-04.
**Scope:** Home axes and author detail; LIB-001/002/003/004, PLAY-004, AUTH-002.
**Tracked by:** [#227](https://github.com/AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude/issues/227), [#228](https://github.com/AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude/issues/228),
[#229](https://github.com/AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude/issues/229); existing #194/#195 audits and #187 completion work.
**Source:** Owner report and approved revised issue/roadmap plan in this chat.

- Gestures and taps leave the Home pill, highlighted icon/label, settled selected semantics and displayed
  axis aligned. Cancelled gestures preserve the original destination and existing continuous motion.
- Headers count the displayed entity (books/series/authors/genres) in the authorized library/search/filter
  scope. Focused book results count books; uncapped Books shelf totals and truthful partial/loading status remain.
- Authors cards push the existing author destination. Book-detail author links use the same destination.
  Show Series and Standalone books including coauthors/all memberships, cached portraits and profile-safe
  Room projections. Genre focus retains its existing behavior. Back restores the origin's browse state.
- Series cards open series details; standalone cards open book details. Details navigation never implies Play.
  Completed books/series use a subtle inward green cue without checkmarks and readable/spoken state.
  Full accessible series membership determines completion; a filtered/author-only subset or unknown data
  cannot manufacture completion.

**Supersedes:** the intentional in-place Authors-axis narrowing and flat author-only detail presentation,
plus book-count labels on the Series/Authors/Genres axes. PD-005's series readability/completion policy remains.
PRODUCT_SPEC LIB-002 records these criteria; this decision is not evidence they are implemented.

## PD-007 — Small browse bugs next; Garmin waits for owner evaluation

**Status:** Historical priority/deferral decision, qualified by the 2026-10-07 repository-state reconciliation below. Offline provider replacement remains unproven.
**Date:** 2026-10-04.
**Scope:** Delivery ordering and parked [Garmin #119](https://github.com/AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude/issues/119).
**Source:** Owner selected small bugs next, then explicitly parked Garmin while evaluating the existing watch app/sidecar.

After any critical playback/progress/privacy defect, fix #227 gesture selection then #228 entity
counts, then return to measured performance/download work. #229 is the first larger remaining UI slice.
The roadmap remains the sequencing authority; hardware acceptance can stay pending alongside software work.

Garmin #119 is low priority and parked. No BookWave Garmin research, prototypes, development or agent-run
watch acceptance starts until the owner returns with evaluation findings and explicitly resumes the lane.
No separate research child issue is opened now; the proposal does not block an Android release.

Retain the future goal of BookWave-managed preparation/transfers, fēnix 8 downloaded playback without
the phone, and later watch progress reconciliation through BookWave with Audiobookshelf. The owner chose
phone-free listening with phone-assisted preparation and later sync; fully independent downloads/direct
watch-server sync are outside the initial target. Replacing a separate helper is an unproven target,
not an approved protocol, transport, transcoder or hosting design. Optional phone remote controls remain
under #114's action contract; that dependency does not define watch-local audiobook feasibility.

**Supersedes:** #119's remote-only product scope, its ban on watch downloads/progress and its earlier
"run Control Phone tests early" execution order. The old proposal is retained as explicitly superseded issue history.


### PD-007 status reconciliation — 2026-10-07

**Historical transition:** The following candidate/provider-deferral snapshot is superseded by the
implementation supplement below and PD-008's later accepted provider/feed selection. Android PR #240
is merged; the selected provider uses existing Sidecar. Android priority remains unchanged.

The owner requested reconciliation of the new Garmin repository and confirmed the Android transport
branch is the work in scope. Garmin PR #1 is merged; the Android Phase 2 bridge is an unmerged candidate.
The blanket "no Garmin development" instruction above describes the October 4 decision and must not be
used as a claim about current implementation. This reconciliation does not authorize new feature work
or make Garmin higher priority than Android reliability.

The current Garmin repository agreement is Companion-first and initially coexists with WatchShelf +
Sidecar. Transport, commands, reconciliation/Android Force sync, complication, watch face and Data Field
are separate phases. Optional offline Audio Provider/helper replacement remains subject to evaluation.
See [cross-repository boundaries](garmin-integration.md) and [Garmin plan](https://github.com/AlexanderWilhelmsenBerg/Bookwave-garmin/blob/main/plan.md).
No normal Audiobookshelf credentials go to the watch; no reconciliation may start playback or choose
the maximum position as authority. Later protocol/reconciliation design must preserve legitimate rewinds.

### 2026-10-07 implementation authorization supplement

The owner subsequently requested completion of the Garmin bridge and Loopbound APK recovery.
Phase 2 Android/foreground Companion transport is implemented with the shared contract and privacy/
ack/lifecycle corrections. Physical acceptance remains pending; commands/reconciliation/other watch
surfaces remain later phases. This supersedes the old no-development/candidate-only delivery status,
without reprioritizing Garmin over Android reliability or starting the optional audio provider.
See [the delivery log](testing/2026-10-07-garmin-bridge.md).


## PD-008 — Garmin devices expand inside Playback settings

**Status:** Accepted product/UX requirements and separate Audio Provider/Sidecar architecture.
**Date:** 2026-10-07.
**Scope:** Settings → Playback → Devices; Android #119 and Bookwave-garmin.
**Source:** Owner requested an inline device menu with connectivity/sync timestamps, Force sync,
watch-download inventory and choosing a completed phone download to queue on the watch.

Use a compact expandable watch row. Connected state uses a small green dot with accessible text;
otherwise show last connected. Show last successful sync, Force sync, Downloads and New download.
Downloads and New download open small scrollable dialogs rather than separate navigation destinations.
The eligible source list contains only completely downloaded, current-profile-authorized Android books.
Watch inventory and sessions come from the owning watch engine; queued requests never mean completed
downloads. Sync preserves legitimate rewinds and never starts playback. Keep phone playback uninterrupted.

This authorizes the device-management/download integration scope, superseding the previous blanket
deferral for these controls. The owner accepted a **separate BookWave Audio Provider using existing
WatchShelf Sidecar**, tracked by [Garmin #7](https://github.com/AlexanderWilhelmsenBerg/Bookwave-garmin/issues/7). Keep Companion and provider separate,
with distinct application IDs. Sidecar retrieves/transcodes the selected server item; selecting a
completed phone download does not mean copying its local bytes. Unmodified WatchShelf has no supported
BookWave command/inventory interface in the inspected version. This choice supersedes PD-007's older
optional-provider deferral for this scope; it does not remove Sidecar or claim runtime delivery. See
[the implementation boundary and test inventory](garmin-device-management.md).

The owner also requires data for a future watch face. Use BookWave's Garmin Complications publisher
for validated PHONE state and actual GARMIN listening, with source, original event time when known,
freshness and complete privacy clearing. Audiobookshelf integration stays behind existing Android/
Sidecar owners. [Feed plan](garmin-watchface-state-plan.md); [Garmin #8](https://github.com/AlexanderWilhelmsenBerg/Bookwave-garmin/issues/8). The publisher
is implemented with physical acceptance pending; watch face and Data Field implementation remain later. iOS/Silo remain excluded.

### Implementation record — 2026-10-08

PD008 provider/device controls and protected Complications publishers now have runtime source. Physical
acceptance remains pending. Protected id0 requires future consumers to share the retained developer
key; CI temporary keys are not stable upgrades. [Delivery, limits and test inventory](testing/2026-10-08-garmin-provider.md).

### Owner setup/presentation refinement — 2026-10-08

Use the signed-in BookWave account without requesting username/password. Add HTTPS automatically and
remember Sidecar's successful address. This supersedes one-time password entry as the intended phone
UX. Current Android removes credential entry and reuses the anchored watch session; fresh-watch
phone bootstrap still needs credential-egress authorization and
Sidecar exchange support. No stored/recovered password or Android rotating-refresh-token
sharing is authorized by this decision. Garmin text must remain fully readable through measured pages,
with visible physical-key cues and BookWave theming. [Implementation/acceptance state](testing/2026-10-08-garmin-watch-layout.md).

## PD-009 — Optional Bluetooth identity and bounded Auto continuity

**2026-12-12 call recovery with two outputs.** In **Pause on this output**, a call can pause an
audible book even after Android gave another output permanent focus. Once the call ends, allow one
continuation on the previously heard endpoint. When Android has not returned focus, allow one second
for other players to resume before requesting focus on a quiet output. If media is playing
on a different output, keep observing competing audio and verify the book's original route while
muted before it resumes. Listener Pause, a different book or profile, or loss of the endpoint
cancels continuation. Media3 continues to own focus in **Pause** and **Duck**. Vehicle acceptance is pending.

**2026-12-06 late spoken prompt (#381).** In **Pause on this output**, Android can report a temporary
loss before a Garmin prompt starts playing. If the book was audible on a verified output, retain the
focus request across that pause. Android returning focus and the original output clearing are both
required for continuation. A listener Pause or loss of the original headset cancels it.

**2026-12-02 owner refinement.** In **Pause on this output**, yield to another app on the measured
output and continue the book after that interruption. Temporary focus loss can resume on focus return.
After confirmed same-output playback takes permanent focus, an observed quiet period can authorize one
new request. Keep the original output, verify it while muted and let any newer listener action win.
Audio predicted on a different output leaves ongoing playback alone. Calls and unexplained loss keep
their conservative pause behavior. A call can resume after a temporary loss when focus returns and the
original output is verified.

**2026-11-30 headset preference and speaker protection.** Keep the verified playing headset as
BookWave’s preferred output. A listener Play or an explicit output choice can select a different
destination. Android can override a per-track preference. Phone-wide take-back is an opt-in debug
experiment. The early speaker-protection case keeps system take-back off and mutes BookWave
when the same car connects its media profile. Recovery uses the most recent reliable headset
presentation timestamp and falls back to the verified book cursor. Physical acceptance is pending.

**2026-11-30 owner refinement.** Offer **Pause on this output** alongside the existing focus choices. With a
book playing in the headset, starting another app on the headset should pause the book. Connecting Android Auto
alone should leave the book there. A listener Play or explicit output command can choose a new destination.
Android reports the focus change without a requester or destination. Compare anonymous active audio and the
predicted outputs for its attributes with BookWave's measured track. A call, an unresolved competing player,
or an ordinary unexplained loss yields. A recognized transition with a held output can continue and still
yield if another player starts later. The physical comparison is pending on the owner's headset and car.

**2026-11-26 owner clarification.** Evaluate wireless Android Auto continuity across phone and
car models with the listener's usual settings. Measure the real player's preferred and actual
outputs during an ordinary connection and disconnection. [Headset route test](testing/headset-route-test.md)

**2026-11-24 owner refinement (same-headset return during car arrival).** A safety pause of previously
verified headset playback may wait up to five seconds from the pause when a recent trusted Auto boundary
matches that headset or a recent car-class hands-free connection is observed in normal audio mode.
The ordinary gap has a two-second limit. One claim owns the wait and the muted proof through the
original deadline. Pause, route selection and other newer playback intent cancel it.

**2026-11-22 owner refinement (headset lock and manual focus).** Enable **Lock headset while playing**
by default and expose the switch in Playback settings. An explicit Play from paused may follow Android's
uniquely selected headset, using the same muted route proof as an explicit transfer. This is routing
evidence rather than evidence about the key sender. An explicit picker choice or **Keep audio here** wins.
**Ignore focus loss** is a separate opt-in mode. BookWave requests focus on Play, releases it on Pause
or Stop, and logs later focus callbacks without pausing playback. Android can still deny a request, mute
or move the route. This changes focus ownership only for the opt-in mode. Confirm headset switching,
ongoing playback during Auto arrival, and call muting on the phone before calling the behavior hardware-tested.

**2026-11-18 owner refinement (earlier inferred arrival checks).** Observe route publications during
the inferred-arrival settle wait. A fresh, stable framework prediction of the exact held headset as the
sole route can shorten the wait, with a 350 ms minimum and the existing 500 ms fallback. The existing
muted AudioTrack verification owns unmute. A healthy playing headset stays undisturbed on arrival.
Media3 continues to own focus. Pause and newer listener intent retain precedence.
[Implementation and hardware comparison](testing/2026-11-16-car-bluetooth-inferred-arrival.md#faster-route-checks-2026-11-18).

**2026-11-17 owner refinement (diagnostic comparison).** The owner approved a diagnostic follow-up
on the build-2280 baseline. A debug-only setting, default on, permits ordinary parked connections with
automatic system headset take-back disabled for comparison. Changing it never initiates a transfer;
disabled work is rejected before a deferred platform call. Identity access, headset protection, manual
selection, recovery limits and Media3 focus ownership remain unchanged. The opt-in diagnostic pins the
first suspected output stall and its safe context; no forced Auto failure or new recovery is required.
See [capture and comparison procedure](testing/2026-11-17-audio-output-stall-diagnostics.md).

**2026-11-17 owner refinement (deferred system take-back and narrow simplification).** Build 2279
accepted a system headset transfer on its first arrival, but a second arrival measured a remote mix
while the system router reported the remembered destination `AlreadySelected`. The owner approved
retaining that take-back until a route callback makes the remembered target transferable, within the
original car-link window. An absent/already-selected route does not spend the allowance; at most one
actual transfer invocation is allowed per link, including failed invocations. Disconnect/replacement,
expiry, listener Pause/Stop and newer output/content/player intent revoke deferred work. Calls and
permission loss block it. The helper does not extend the deadline or add polling, Play or focus requests.
The existing window is the single deadline/budget owner. A measured headset-to-system-route association
is pinned for that endpoint and may only be learned with positive car absence and no active arrival
window. Capture-local route aliases distinguish remembered and selected system routes without names or
addresses. Release/benchmark behavior and the existing playback recovery budget/proof are unchanged.
See [hardware evidence and regressions](testing/2026-11-17-system-route-take-back.md).

**2026-11-17 owner refinement (confirmed inferred arrival interrupted before Auto binds).** After an
already qualified inferred arrival has confirmed both exact headset route and active playback, a distinct
route-safety interruption may rearm that same episode before the real Auto controller binds. This uses
the existing maximum three automatic Play claims and original absolute 30-second deadline. It cannot
start a new episode, renew the deadline, retry unconfirmed playback from route safety or bypass fresh
exact-headset proof. Pause/Stop and newer selection/book/profile/player intent retain precedence.
Media3 remains the sole focus owner. This extends the connected-Auto condition of the 2026-11-07 entry
only for an already qualified inferred arrival; ordinary Bluetooth connectivity does not authorize Play.
See [regression and acceptance](testing/2026-11-16-car-bluetooth-inferred-arrival.md#repeated-route-loss-before-the-auto-bind-2026-11-17).

**2026-11-16 owner refinement (automatic take-back experiment, debug builds only).** With the wait for
Auto's bind removed, the remaining pause equals how long the car's own Bluetooth holds the active media
device: measured from nothing to 3.8 seconds across runs. The owner declined the manual transfer button
and approved testing an automatic take-back in a real arrival. In debug builds only, when a trusted,
verified headset is paused for route safety within 30 seconds of a car-class hands-free link connecting,
BookWave may ask Android's system media router once per link to make that headset the active media
route again. The headset's route is the one Android had selected while BookWave measured its own track
on that headset; names are never matched. No request is made during a call, without both Nearby devices
permissions, or when that route is absent or already selected. The transfer moves all media on the phone.
It never presses Play, changes output intent or touches focus: the existing route wait and muted
actual-track proof still decide the resume. Release and benchmark builds bind a no-op and do not declare
`BLUETOOTH_SCAN`. This supersedes the "not approval for automatic route take-back" sentence in the
2026-11-15 entry for debug builds only; shipping it needs a further decision on the scan permission.
The short return claim also now waits for the inventory to change, or 0.3 seconds, before probing.
[Implementation and acceptance](testing/2026-11-16-car-bluetooth-inferred-arrival.md). Hardware
acceptance pending.

**2026-11-16 owner refinement (car-Bluetooth inferred arrival).** Android Auto was measured requesting
audio focus three or more seconds before its controller binds, and the car's hands-free Bluetooth link
about ten seconds before that request. A car-class hands-free link (Bluetooth device class car audio)
connected within the last 30 seconds may therefore stand in for the Auto boundary, for one arrival, when
Media3 reports focus loss for a trusted, verified, playing headset and Android's audio mode is normal.
BookWave then waits 0.5 seconds for Auto's burst of focus requests to pass and uses the existing route
wait and muted actual-track proof. The 2026-11-18 refinement permits an earlier check with qualifying
route evidence. A ringing or active call blocks the inference. The original 30-second
deadline, three-claim budget and exact-headset rule are unchanged; an inferred Play taken straight back
may use the existing retry before the bind. Pause, Stop, seek, output/book/profile change and teardown
retain precedence. Without Nearby devices access the window never opens and the Auto-boundary behavior
below applies. This is an inference, not car identity: another media app started in the same window
would lose focus back to BookWave. The owner accepted a short interruption and declined requiring users
to disable the car's media audio. Media3 retains focus ownership; no scan, extra track or permission.
[Implementation and acceptance](testing/2026-11-16-car-bluetooth-inferred-arrival.md). Hardware
acceptance pending.

**2026-11-16 owner refinement (measured other route).** A playing track measured on another route no
longer clears the verified headset at once. It is treated as part of a safety pause or focus loss that
follows within two seconds, and as a real route move otherwise. Repeated samples cannot extend the two
seconds. Recorded after APK 2273 recovered on hardware; that run did not prove the grace was needed.

**2026-11-15 owner refinement (manual diagnostic experiment).** The owner approved the proposed
diagnostic system-route spike after review of PR #307's hardware findings. Debug builds may declare
`BLUETOOTH_SCAN` with `neverForLocation`, requesting it with `BLUETOOTH_CONNECT` only when explicitly
enabling the Audio Route Lab experiment. No discovery, active scanning or location access is permitted.
An explicit per-route action may request a system-wide Bluetooth media transfer, with one request per
enabled session, normal audio mode required, and callback/timeout diagnostics using process-local aliases.
The permission and transfer adapter are absent from release and benchmark builds. This is not approval
for automatic route take-back or early automatic Play inferred from car Bluetooth connectivity.
See [procedure and limitations](testing/2026-11-15-system-route-experiment.md). Hardware acceptance pending.

**2026-11-13 owner refinement (interrupted arrival Play).** After an automatic arrival Play was
issued but before exact-track and active-playback confirmation, a subsequent Media3 focus-loss
observation may authorize another attempt while Auto is positively connected. Retain the original
trusted headset, generation and selection, original 30-second deadline and maximum three Play claims.
Wait 1.5 seconds before attempt two and 3 seconds before attempt three, then recheck authorization
and use the existing muted route proof. Duplicate callbacks cannot restart the delay. Noisy/unplug
events cannot create this retry and cancel a queued retry. Pause, Stop, seek, output/book/profile
change, departure and teardown retain precedence. This supersedes the failed/unproven rearm restriction
below only for an issued Play interrupted by focus loss. Media3 retains focus ownership. Timing is an
experimental recovery policy, with physical-car acceptance pending and focus requester still unknown.

**2026-11-08 owner refinement (brief headset return).** A BookWave route-safety pause interrupting
verified healthy headset playback may authorize one recovery of that exact trusted headset within
two seconds of the pause, without an Auto boundary. Reuse the existing single-use coordinator claim,
route wait and muted actual-track verification. No fallback to a similarly named device or sole
Bluetooth candidate. Repeated callbacks cannot extend the deadline. User Pause/Stop, new selection,
book/profile/player changes, focus loss and identity loss cancel this short attempt. A noisy notification
during the same gap may retain only the still-unconsumed claim and cannot extend its deadline.
The longer car-boundary recovery remains separately qualified; ordinary connection is not autoplay.
This supersedes the boundary-only restriction below solely for this app-issued safety interruption.

**2026-11-07 owner refinement (governor continuation).** The approved implementation plan supersedes
the original one-claim-per-arrival restriction below with at most three single-use automatic Play claims
within the same original 30-second episode. A further claim requires a distinct route-safety interruption
after actual same-headset playback was confirmed for the preceding claim, connected Auto and unchanged
trusted identity/book/selection scope. It does not require a second connection event. Duplicates,
inventory return and failed/unproven attempts cannot rearm or extend the deadline. Departure pairing
uses its own fresh interruption timestamp. Listener Pause and newer intent retain precedence.
All playback orchestration is coordinated through a service-scoped governor and focused helpers,
retaining existing durable owners, one player/session and Media3 focus ownership. Deliver on a separate
draft PR dependent on PR305. [Architecture](architecture/playback-governor.md);
[implementation and acceptance](testing/2026-11-07-playback-governor.md). Hardware acceptance remains open.

**Owner decision:** 2026-11-01. Optional Nearby devices access is requested only from the phone output
chooser to recognize an exact headset across Android handle churn. No scan/location access; denial
preserves basic playback and explicit output selection. Permission never starts playback. Full unique
identity stays process-private, and neither addresses nor correlation keys enter diagnostics or storage.

Preserve a verified playing headset with one preference per current attachment/native handle and intent.
If Android interrupts it, recovery requires an actual Auto boundary and previously verified identity,
with one automatic Play claim and a 30-second absolute expiry from the earliest interruption. This is
not a delay or a generic Bluetooth reconnect auto-start. Fresh actual-track proof is still required;
newer listener/book/profile intent and permission/identity loss win. Keep one player/session and Media3
focus ownership. An unattributed Play keeps the selected destination; device identity is not physical
button provenance. No zero-silence guarantee or physical acceptance is implied.

[Implementation and acceptance procedure](testing/2026-11-01-headset-continuity.md).

**2026-11-03 owner refinement.** During Android Auto, an eligible Bluetooth- or Google-dispatched media key
followed by its fresh Play may request the sole recognizable headset. This is a default-on user preference.
The dispatcher identifies a command path shared by some car controls and does not prove physical origin.
Verified Android Auto Play requests Car. Multiple possible headsets require an exact match. Ordinary phone
Play and unmatched media commands keep the current selection. Dashboard output icons and output locks retain
their authority. Direct WF-1000XM6 tap evidence is optional, defaults off and is unavailable while Sound
Connect is installed and enabled. The app uses the existing Nearby devices grant and never changes the
companion app's state. See the [hardware test procedure](testing/2026-11-03-headset-button-routing.md).

**2026-11-26 daily testing.** The opt-in Android Auto diagnostics history lists each observed car
connection with its headset evidence. The listener can filter drives and share or save one or several
nonconsecutive drives in one JSON. Day-to-day collection uses the normal player and its existing
settings. The manual headset test remains available for explicitly annotated runs.

**2026-11-27 disconnect diagnosis.** A recorded drive includes the first observed audio sink flush
and its preceding output levels. The disconnect observation also preserves its first flush when an
earlier flush occurred during the drive. The capture stores code symbols and amplitude summaries.

## PD-010 — Edit series order from the series screen

**Status** Accepted

**Date** 2026-11-19

**Scope** Series detail, multipart books and missing book numbers

### Decision

Open Edit on the series screen, drag books vertically to reorder them and use sideways movement to group
or separate parts. Offer the same actions through a menu. An explicit missing book number keeps a place
for a future book without creating a library item.

The 2026-11-20 interaction revision adds covers and reserves vertical dragging for insertion. Group
parts by moving right over the centre of another card. Show parts inside a parent frame whose × separates
all books in order. Place a + at each top-level boundary for missing books. Keep Cancel, Undo and Save
visible while editing.

### Consequences

Audiobookshelf owns real book sequences. The app stores empty slots per profile and series on the device.
Saves preserve other series memberships and report partial completion when a server write fails.

## PD-011 — Preserve the listener's latest choice across playback requests

**Status** — Accepted
**Date** — 2026-12-28
**Scope** — Phone playback, paired headset controls and TV transfer (PLAY-001/002/004/005, ROUTE-001)

### Decision

- The last book tapped on the phone wins, including when it fails to open. Keep the current
  book or stay idle. A slower earlier tap must not start listening.
- With the BookWave PIN locked, verified paired headset controls may pause and resume only
  the real book already loaded for the same profile. A resume card alone cannot start a book.
- Confirmed Companion playback through Android Auto enables independent controls and the green
  headset action even on Automatic. Keep the output choice on Automatic.
- If a saved TV reports Idle or a different book after transfer, keep the phone book paused
  and prompt the listener to check the TV before resuming.

### Consequences

The two installations keep separate playback positions. Verification still requires an eligible
headset, an approved link and actual projected playback. No paired command unlocks the app or
changes the active profile. An uncertain TV result never starts the phone or retries a transfer.
