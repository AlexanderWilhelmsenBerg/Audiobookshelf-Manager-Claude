# Android TV player, Child mode queue and Listen on

## Behavior

The development TV launcher and main phone player share the Media3 playback service in their respective
installations. Android TV uses pinned navigation, visible D-pad focus and predictable Back behavior per
[Google's TV navigation guidance](https://developer.android.com/training/tv/get-started/navigation).
The primary control follows [TV playback controls](https://developer.android.com/training/tv/playback/controls).
Phone and Companion browsing keep their existing layout.

**Listen on → Cast → BookWave TV** uses a one-time local transfer. Both devices need a build supporting
the transfer and an independent login to the same Audiobookshelf URL and user. On the TV, select
**Receive from phone** on the launcher or the Cast icon beside the library tabs.
In the phone player tap **Scan TV code**, compare the six digits and
choose **Play on TV**. Playback continues on TV with the phone off. Subsequent controls are on the TV.

The existing pinned TLS transport accepts a different challenge version for playback and consumes the
code before accepting a request. It expires after three minutes. A fresh nonce binds the book reference
to the server, user and item. The TV looks up that reference only among accessible books, opens its own
session and requests the phone checkpoint. The phone rechecks its owner, pauses, records the position
and sends it. The TV installs the session at that position. Only a positive acknowledgment retires the
matching paused source. If the connection breaks after Pause, check the TV before resuming on the phone.
No password, token, server address, title or media URL goes in the playback request.

**Android Cast** opens the phone's system Cast settings. Available targets depend on the device.
This option may share the screen and other apps' audio. Use **BookWave TV** when Companion is playing.
Google Cast Connect discovery, cold launch and persistent remote controls still require
[receiver registration](https://developers.google.com/cast/docs/registration) and device acceptance.
A one-time transfer does not provide those features.

## Device acceptance

- On Shield, enter the library and select each top tab with the D-pad. In the Books list, toggle
  **Filter and sort** to check the filter controls and regain vertical space. Browse deep into a list.
  Back goes to the current tab. Back again leaves the library. Verify large type and Norwegian labels.
- Play from the launcher, library shelf, series and book detail. Check that focus moves to the
  player. Center toggles, Left and Right skip the configured amounts, and Back returns to browsing.
  Pause, resume and test a buffering interruption. Avoid repeated navigation on progress ticks.
- Enable Child mode for the active TV profile. With standard series auto-advance off, play near
  the end of a book followed by a partly played book, then a finished book. Check the next title
  and start from zero each time. Repeat with an inaccessible member, the final book, a standalone
  book, offline downloads, a lock and a profile change during loading. Verify manual resume and
  the ordinary profile's opt-in behavior separately.
- Start Companion on the same handset. Open and dismiss Listen on, test Bluetooth and output locks,
  then send a different main-app book to the TV. Verify the transition after a backward seek,
  cross-file position, progress ownership, independent Companion controls and uninterrupted audio.
  Repeat with the wrong TV account, expired code, sign-in QR, network loss and denied access.
  A rejected request before the TV opens its session must leave the sender playing.
- On a phone with no local endpoints, test Cast and Pair a TV. Verify Companion has neither action.
  Check that no device-wide mirroring can begin merely by opening the sheet or choosing BookWave TV.

The above are hardware acceptance steps. Host-side Compose and protocol tests do not establish
actual Shield playback, acoustic continuity or Cast device availability.
