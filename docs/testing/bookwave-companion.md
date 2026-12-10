# BookWave Companion acceptance

Build APK accepts `companion-test` delivery with the debug variant. Install the signed BookWave debug APK and
the signed Companion APK from the same run. The normal stable and debug update feeds carry their usual package IDs.

1. Open Companion before pairing. Verify it offers **Import from BookWave** with no sign-in fields and that its
   heading and instructions are readable in the light and dark themes. Verify its Android Auto media library
   contains no books. A compatible BookWave install must be present on the same Android user.
2. In BookWave, sign in to an Audiobookshelf listener account over HTTPS and turn on Child mode in Profiles.
   The first version pairs regular listener accounts without management permissions or a BookWave passcode.
   It respects the Audiobookshelf account's library permissions. Child mode changes presentation.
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

The permission-protected handshake serves the approved profile only and validates the caller's package and signer.
Companion holds access tokens in memory. BookWave keeps the refresh token and owns token renewal. Each app keeps
its own database and playback state. The in-car layout and media-button dispatch require a vehicle or DHU test.
