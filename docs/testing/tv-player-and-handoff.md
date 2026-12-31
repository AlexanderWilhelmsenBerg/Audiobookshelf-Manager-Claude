# Android TV player, Child mode queue and Listen on

## Behavior

The development TV launcher and main phone player share the Media3 playback service in their respective
installations. Android TV uses pinned navigation, visible D-pad focus and predictable Back behavior per
[Google's TV navigation guidance](https://developer.android.com/training/tv/get-started/navigation).
The primary control follows [TV playback controls](https://developer.android.com/training/tv/playback/controls).
Phone and Companion browsing keep their existing layout.

### Verify a paired update

Check the signed main APK for the Android TV launcher before offering it to the Shield. The main
phone and TV both use `org.homebord.bookwave.debug`. Matching the package and signing key alone
does not guarantee that the TV launcher is present. On the updated TV, confirm Android resolves
`android.intent.category.LEANBACK_LAUNCHER` to `BookWaveTvActivity`.

On the phone, the grey headset opens **Listen on**. While Companion plays on the projected car
and a known headset is available, the green headset starts BookWave. Its arrow still opens
**Listen on** with the saved TV. Opening the menu alone must leave both books playing.

### Pair once

Upgrade both devices. Sign in to the same Audiobookshelf URL and user. On the TV, select
**Receive from phone** on the launcher or the Cast icon beside the library tabs. On the same home
network, open **Listen on → Cast → Scan TV code** from the phone library or player. Compare the
six digits, keep **Remember this TV** selected, optionally enable **Control away from home**, then
select **Pair remote** and approve on the TV. This replaces the previous peer for that profile.
Old one-time transfers did not retain trust and require a new scan to enroll.

### Use a saved TV

Open **Listen on** and select **Play on TV** under the saved TV. The phone relinquishes its player
after acknowledgment. Open the Cast icon in the library to reach **Listen on** without loading a
local book. Check status, pause, play, skip 30 seconds either way or stop. Refresh to get a new
snapshot after using the physical remote. Use **Forget TV** on the phone or **Receive from phone →
Forget phone** on the TV to remove local trust. Forget on the TV to stop its relay subscription.
The receiver is active while BookWave is visible or Media3 has a live session. This cannot wake a
sleeping Shield or start a stopped app.

At home the phone tries the remembered private address and Android network service discovery
(`_bookwave._tcp.`, port 45768). The random discovery label is only an address hint. Untrusted peers
cannot issue commands. Do not expose this port or ADB to the internet.

Away control is optional. Only after both devices agree, the TV listens through an outbound
[ntfy WebSocket](https://docs.ntfy.sh/subscribe/api/#websockets). The phone can fall back to the
relay if a local exchange has not submitted a command. Messages use per-pair AES-GCM, separate
direction labels and a fresh one-command TV challenge. The relay sees IP addresses, an opaque topic,
timing and sizes. No audio, titles, server URLs or session credentials are sent. Book IDs and
positions are encrypted. The phone resolves titles in its local authorized library.
Requests disable caching and Firebase forwarding. [Service limits](https://docs.ntfy.sh/publish/#limitations)
apply. A lost reply leaves the result unknown. Check the TV before resuming the phone.

### One-time playback

With a book loaded, clear **Remember this TV** before choosing **Play on TV** for a one-time transfer.

The existing pinned TLS transport accepts a different challenge version for playback and consumes the
code before accepting a request. It expires after three minutes. A fresh nonce binds the book reference
to the server, user and item. The TV looks up that reference only among accessible books, opens its own
session and requests the phone checkpoint. The phone rechecks its owner, pauses, records the position
and sends it. The TV installs the session at that position. Only a positive acknowledgment retires the
matching paused source. If the connection breaks after Pause, check the TV before resuming on the phone.
No password, token, server address, title or media URL goes in the playback request.

**Android Cast** opens the phone's system Cast settings. Available targets depend on the device.
This option may share the screen and other apps' audio. Use **BookWave TV** when Companion is playing.
Native Google Cast discovery and cold launch still require
[receiver registration](https://developers.google.com/cast/docs/registration) and device acceptance.
A one-time transfer does not provide those features.

## Device acceptance

- Test both QR and saved transfers while audio focus is temporarily lost. Withhold the
  TV reply, restore focus and confirm that the phone stays paused. Compare a normal
  interruption without a transfer, which should still resume when eligible.
- Start transferring A and hold the acknowledgement. Choose B on the phone. Release
  the reply while B is still loading. The phone should start B without reporting an
  error or clearing the new queue.

- For a saved TV, verify both Playing and Paused on the transferred book confirm the handoff.
  Interrupt the transfer after the phone pauses. A missing reply, Idle or a different book must
  leave the phone queue paused at the checkpoint and prompt you to check the TV. Check that no
  second transfer is sent.
- For both QR and saved TV, delay the reply and play or seek on the phone. Repeat with a fresh
  session paused on the same book at the same position. A late or repeated acknowledgement
  must leave that phone session intact.

- Pair with away control off. Verify no relay connection. Restart each app, change the Shield's
  DHCP address and verify local discovery, including Ethernet to Wi-Fi. Revoke from either end,
  replace a phone, switch profiles and test sign-out, expired credentials and a locked profile.
- Pair with away control on. Transfer, disconnect the phone from Wi-Fi, reopen Listen on over mobile
  data and check the title and position. Pause, resume, skip and stop while Companion is playing.
  Verify the TV does not restart after a lost acknowledgment. Repeat with the relay unreachable
  and verify the local path still works. Check that a stale Stop cannot stop a different book.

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
