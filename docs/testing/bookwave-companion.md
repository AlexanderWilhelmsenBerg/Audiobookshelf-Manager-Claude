# BookWave Companion acceptance

Build APK accepts `companion-test` delivery with the debug variant. Install the signed BookWave debug APK and
the signed Companion APK from the same run. Companion checks its own prerelease feed in **Settings → About**.
Turn off `build_loopbound_test` when the debug host does not need the optional Loopbound bundle.
Copy a verified signed Companion APK into a prerelease tagged `bookwave-companion-<versionCode>`, with an
asset of the same name plus `.apk`. Keep the matching Companion R8 mapping from the build. Existing Companion
installations without an updater need the signed APK installed over them once.

### Cold launch of the signed APK

Run this check on a dedicated test device or emulator with ADB on the path. Install the signed
Companion APK over the previous version and leave the screen unlocked. Use the serial from
`adb devices`. The test stops and opens Companion, so run it while playback is idle.

```sh
adb -s SERIAL install -r bookwave-companion-VERSION.apk
python scripts/device-test/companion-launch.py --serial SERIAL
```

The check resolves the enabled launcher icon, checks for a fatal crash from the app since launch
and waits for the same process to hold window focus. Confirm the expected setup or library screen
appears. A successful install or launch request alone missed the Android 16 startup failure in
2388 and 2389. R8 inlined the background palette into `AppAppearance`, and Android rejected the
resulting bytecode with `VerifyError` before the first screen. Keep the matching mapping for diagnosis.
If Companion cannot open its updater, install a newer matching signed APK in place to preserve app data.

### Pairing and playback

1. Open Companion before pairing. Verify it offers **Import from BookWave** with no sign-in fields and that its
   heading and instructions are readable in the light and dark themes. Verify its Android Auto media library
   contains no books. A compatible BookWave install must be present on the same Android user.
2. In BookWave, sign in to an Audiobookshelf listener account over HTTPS and turn on Child mode in Profiles.
   The first version pairs regular listener accounts without management permissions or a BookWave passcode.
   It respects the Audiobookshelf account's library permissions. Child mode also queues the next accessible
   book in a series from the beginning. See [TV handoff and same-phone checks](tv-player-and-handoff.md).
3. Open Companion and choose **Import from BookWave**. Select the child profile in BookWave's approval screen.
   Check that cancelling returns to setup. After approval, verify that Companion shows only the linked child's
   books, uses the Child mode cover settings, and can play and resume a book.
4. Switch BookWave to the adult's profile. While parked, play an adult book through the headset in BookWave and
   open **BookWave Companion** (the book-and-stars icon) in Android Auto. Play a distinct child book. Verify what
   each output actually plays, then try Pause and Play separately from the dashboard and the headset. Disconnect
   the car and verify the child book does not play through the phone speaker or replace the headset book.
5. Open Companion again after Android kills its process. Verify that it can load the authorized library with
   BookWave's screen closed and without asking for a server address or login. Check token renewal using a test account.
6. While Companion plays, select **Unlink BookWave Companion** under BookWave **Settings → About**. Within one
   link check, verify that Companion stops, its previously cached Android Auto books are unavailable, and the
   phone shows setup. Repeat by removing or signing out the linked profile in BookWave.

### Headset playback while Companion plays in the car

PLAY-001, PLAY-002 and ROUTE-001. Use matching builds with an approved link. Enable headset-button
routing in both apps. While parked, connect one identifiable headset and leave a book paused in
BookWave. Choose a different book in Companion on projected Android Auto.

1. Start Companion on the car. Open the main player. The headset should turn green with a Play
   triangle. The triangle also identifies the action if a media host applies its own tint. Opening
   the main player must leave Companion playing. The arrow beside the headset opens the output picker.
2. Tap the green headset. Check that the main book resumes at its own position through the headset.
   The car book should continue without a gap or a change of position. Check the phone speaker stays quiet.
3. Press headset Pause, then Play. Repeat with a single-button toggle. Only the main book should
   pause and resume. An explicit Pause on an already paused player must leave it paused. Try the
   same controls with the phone locked. Android can send steering-wheel and headset keys through
   the same dispatcher, so test a dashboard tap separately.
4. Pause Companion from the dashboard. The main book should continue and the headset button should
   return to the ordinary output picker. A cached green button must no longer start BookWave.
5. Repeat with the headset disconnected during startup, an output lock on another route, and
   multiple headsets without a selection. The app must never guess an endpoint or play over the
   speaker. Try unlinking and closing each process. Check that the indication clears and the other
   app can still pause normally. Confirm independent resume positions when both apps reopen.
6. Turn off **Headset Play selects its output**. A headset key delivered to the active app should
   follow that app's normal media controls and keep its selected output. Turn the setting back on
   and confirm that headset Pause still targets BookWave while Companion plays in the car.
7. While both books are playing, take a call. Repeat after unlinking BookWave during the call
   and after disconnecting and reconnecting the main app. Companion must stay paused when the
   original link is gone. Use dashboard Play to resume it explicitly.

`PairedCarFocusTest` covers failed registration, duplicate notifications, an already paused car and
late callbacks after a reconnect. `PairedHeadsetPauseTest` checks controller permissions, disabled
routing and revocation of call resume when the link changes. `PlaybackFocusMedia3Test` checks that
Media3 takes focus back on disconnect. Simultaneous audible playback, call handling, physical button
delivery and vehicle rendering still need device evidence.

### Trace a car playback start

In **Companion → Settings → About → Advanced & diagnostics → Playback diagnostics**, start recording before
playing a book from the car. Leave the adult book playing in the headset. After the test, stop the Companion
capture and export `bookwave-companion-diagnostics-*.json`. On this screen, **Car detected** means the dashboard
controller has appeared. **Car connection confirmed** comes from the platform projection signal. The recording
label shows whether this app is collecting evidence. Start recording in each app whose events you need.
The `audio-startup` events contain Media3 load stages, transport and position changes,
and caller stacks for sink flushes, output flushes and releases. Match `monotonicNs` to the phone trace and
`trackEpoch` to the other Companion audio events. Use the mapping for the exact Companion APK to retrace
release stacks. The capture records timing, code locations and error types without URLs or error messages.

For a cold start, press Play once from Android Auto and confirm the car book starts while BookWave
keeps playing on the headset. The first Play can restore its held position once and then verify the
car output. Repeated `RouteCheckpoint` writes and AudioTrack releases for that one Play fail the check.

### Start in the car, then join on the headset

Use matching BookWave and Companion builds. Play a book on the dashboard while BookWave is closed.
Connect the headset and press its Play button once. A recognized Play should resume BookWave's last
book on the headset. Listen to confirm that the car book keeps playing and the phone speaker stays silent.
Repeat with BookWave open and paused. If Android sends an anonymous toggle, verify that the car book
keeps playing. In BookWave, use **Settings → About → Play in headset** to start the headset book.

Pause and resume from the headset, then from the dashboard. Pause once from the in-app player of each
app. Check each book's position and output independently. Use the focus capture helper to confirm that
Companion releases its focus request before BookWave requests focus and that in-app Pause leaves the
request with BookWave. Repeat the start with no identifiable headset and verify that Companion keeps
playing. Disconnect the headset during route verification and verify that BookWave stays silent.

### Test the headset button on the main BookWave dashboard

While parked, leave a playable book paused in BookWave with the headset disconnected.
Start a different book in Companion on Android Auto and switch to the main BookWave player.
Sound bars above the Car icon mean BookWave has detected Companion playing through Android Auto.
Pause Companion and check that the bars disappear. Resume Companion and check that they return.
An underline below either icon still marks BookWave’s own output. The Car button still selects Car.

![Monochrome preview of the Car and Headset buttons with and without Companion playback](bookwave-auto-companion.png)

Connect one recognizable headset. The Headset icon should gain a Play triangle. Some dashboards
override the green tint. Tap Headset once and check that BookWave resumes in your ears while
Companion continues in the car. Disconnect the headset while Companion keeps playing and
check that the sound bars remain. Reconnect the headset.
Repeat after opening the main dashboard before starting Companion. A cached plain headset
action must use the same checks when both the car playback and headset are verified.

Pause Companion. A plain headset tap now changes the output only. A stale Play triangle must
not start a book. Disconnect the headset and confirm neither command can start audio on the
phone speaker. If the bars or triangle do not follow playback, capture the main app's Android Auto
diagnostics. Record which symbol was missing and whether the headset was connected.

### Check Automatic and profile lock behavior

1. Leave Companion on **Automatic** with headset button routing enabled. Connect the car without
   playing a book. The main headset action should stay grey. Start a Companion book and verify
   projected audio on the dashboard. With an eligible headset connected, the action turns green.
   Use it to start the main book. Confirm both positions advance and Companion still says **Automatic**.
2. Relock the main BookWave profile with its PIN while both books are playing. Use the physical
   headset to pause and resume the same loaded main book. The app must stay locked and the
   dashboard book must continue. Repeat with no playable main book loaded, including a resume
   card. The key must leave the main player silent. Repeat after changing profiles.
3. Stop the car book or end projection. Verify the green action clears. Repeat the start while
   choosing Car or Automatic during a delayed headset request. The latest choice must survive.

### Test a call with both outputs playing

With BookWave set to **Pause on this output** in the headset and Companion set to **Pause** in the car,
start both books before a call. End the call while both outputs are still connected. Check that
each book returns to its previous output and that the headset can resume while the car book is
already playing. The BookWave decisions should show `Pause:Call` followed by one resume decision.
Repeat with a listener Pause on BookWave during the call and with the headset disconnected during
the call. BookWave should stay paused in both cases.

Repeat with Companion on Automatic. Check the first sound after the call as well as the
eventual output. A brief switch to the phone speaker counts as a failure. Repeat after
ending projection during the call and verify that Companion does not restart on the phone.
Companion must stay on Automatic. Check the playback position after each attempt. Time
spent verifying the car route while muted must not move the saved position. Host tests
simulate a playing projected track, a speaker, missing output and a revoked pairing.
The device check covers actual focus transfer and the first audio path.

The permission-protected handshake serves the approved profile only and validates the caller's package and signer.
Companion holds access tokens in memory. BookWave keeps the refresh token and owns token renewal. Each app keeps
its own database and playback state. The in-car layout and media-button dispatch require a vehicle or DHU test.
