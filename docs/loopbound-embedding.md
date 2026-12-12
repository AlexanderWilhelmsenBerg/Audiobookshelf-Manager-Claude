# Loopbound inside BookWave

**Status:** Integration contract for the optional embedded game.

BookWave can host the production web build of the private Loopbound repository as a local-only screen. The two projects remain separate products and repositories: BookWave owns the Android shell and audiobook playback; Loopbound owns its game engine, content, UI, save schema and migrations.

## User experience

Home's overflow menu contains **Profiles**, **Downloads**, **Loopbound** and **Settings**. Opening Loopbound pushes an ordinary BookWave navigation destination. The audiobook `MediaLibraryService` remains the only playback owner, and BookWave's mini player stays above the navigation graph, so listening can continue while the game is open.

The Loopbound page receives bottom padding from the same mini-player inset as the rest of BookWave. The Android `WebView` requests the full size of that remaining host slot explicitly: Loopbound uses a percentage-height web root, and the Android view bounds are also its touch/scroll hit area. The native Loopbound app bar is intentionally compact so the game keeps as much of the phone viewport as practical without reducing the back button below its normal 48 dp touch target. If a BookWave build does not contain a Loopbound bundle, the route remains valid and shows a clear "not included in this build" state rather than failing to load a WebView.

## Security boundary

Loopbound is loaded from APK assets through BookWave's local-only `WebViewClient` asset responder at the fixed origin:

```text
https://appassets.androidplatform.net/assets/loopbound/index.html
```

The host enables JavaScript and DOM storage because Loopbound requires them, but disables file/content access, mixed content, multiple windows and third-party cookies. The responder accepts only that exact HTTPS host and the `/assets/loopbound/` path, rejects traversal segments, serves matching files from the selected package or APK, returns local error responses for everything else, and blocks navigation outside the Loopbound asset path.

There is deliberately no JavaScript bridge into BookWave playback in this slice. The embedded game cannot read Audiobookshelf credentials or take ownership of the Media3 session.

BookWave's repository remains public while Loopbound's source repository is private. The generated game bundle is never committed to BookWave, but a distributed APK necessarily contains the compiled JavaScript/assets and those bytes can be inspected by somebody who has the APK. Repository privacy therefore protects Loopbound's source repository/history; it is not DRM for the shipped game bundle.

## Where the game bundle lives

The generated bundle is copied to:

```text
app/src/main/assets/loopbound/
```

That directory is **gitignored** because BookWave is public and Loopbound is private. Neither Loopbound source nor its compiled JavaScript/content bundle is committed to the BookWave repository.

A developer who has both repositories locally can populate the directory with:

```powershell
.\scripts\bundle-loopbound.ps1
```

The script assumes Loopbound is a sibling directory by default. A different checkout can be supplied explicitly:

```powershell
.\scripts\bundle-loopbound.ps1 -LoopboundRoot C:\Development\Loopbound
```

Before copying anything, the script runs Loopbound's clean install, content validation, tests and production build. It then copies `dist/` and writes `BOOKWAVE_LOOPBOUND_VERSION` containing the exact Loopbound Git commit bundled into that BookWave build.

## Manual GitHub APK builds

The manually dispatched **Build APK** workflow can also embed Loopbound without committing private game files into BookWave.

The workflow exposes:

- `delivery` — select `loopbound-test` to embed the game in an APK for manual installation;
- `build_loopbound_test` — enabled by default for update builds and queues a separate test APK;
- `loopbound_ref` — the Loopbound branch, tag or commit to resolve, defaulting to `main`.

Embedding requires the BookWave repository secret `LOOPBOUND_READ_TOKEN`. It must be a **fine-grained personal access token restricted to `AlexanderWilhelmsenBerg/Loopbound` with only `Contents: Read`**. Do not give it write, administration or BookWave permissions, and never paste its value into repository files, build logs or chat.

The private build and BookWave build are deliberately separate jobs:

1. The Loopbound job checks out only the requested private Loopbound ref using the read-only token with checkout credential persistence disabled.
2. It uses Node 22, runs `npm ci`, content validation, the Vitest suite and the production build.
3. It resolves the exact Loopbound commit, writes that SHA to `dist/BOOKWAVE_LOOPBOUND_VERSION`, and uploads only `dist/` as a one-day workflow artifact.
4. The BookWave APK job independently checks out the selected BookWave commit/PR. It never receives the Loopbound repository token or private source checkout.
5. The APK job downloads only the compiled bundle into `app/src/main/assets/loopbound/`, verifies its version marker against the first job's resolved SHA, and then performs the normal BookWave verification/signing/assembly flow.
6. The workflow summary records the exact Loopbound commit included in the APK.

This separation matters because the Build APK workflow may compile a selected BookWave PR. Private Loopbound credentials and source must not be exposed to code from that selected BookWave revision merely because both are needed to produce one final APK.

The `update` delivery publishes the signed APK to the public in-app feed and excludes the Loopbound bundle. Its separate test run uses the same BookWave source and links its download from the update run summary. The public build and ordinary CI can complete independently of the Loopbound build.

## How Loopbound updates in BookWave

Open **Settings → About → Loopbound updates**. BookWave can replace the
embedded web-game bundle within the current Android installation. Choose **Sign in with GitHub**
and enter the displayed device code on GitHub in your browser. Return to BookWave and check for the
game update. BookWave renews the GitHub session when needed and encrypts it with a dedicated Android
Keystore key in app storage excluded from Android backups. Sign out in About to clear the local session.
Debug can choose a Loopbound PR by number or pick an open PR, and can request a
build if the selected revision has no completed package. With no PR
selected, debug checks main. Release checks main and only offers a newer
commit from its history.

Main releases and PR prereleases are published in the private Loopbound
repository. The game ZIP is attached as a release asset and carries the full
source revision. BookWave checks the published tag, source channel, and asset
digest. Older builds can still be found through the Actions artifact feed when
no matching release is available. BookWave continues to back up the active save
before switching.
Game builds are created by the private Loopbound Actions workflow
`bookwave-game.yml` and the separate main-only workflow. Normal successful Loopbound CI queues compatible
packages. GitHub sign-in uses read access to download packages and select PRs. Debug can also
dispatch that workflow from About through **Use a token instead**. Copy in a
fine-grained GitHub token limited to Loopbound with **Contents: Read**,
**Pull requests: Read**, and **Actions: Read**. To request a build in
debug, grant **Actions: Write**. BookWave keeps the token in memory on
the screen. BookWave sends authorization only to GitHub's native API requests.

For GitHub sign-in, register a private GitHub App with Device Flow enabled, webhooks off,
and read permissions for Contents, Pull requests and Actions. Install it on Loopbound only.
Set its public Client ID in `LOOPBOUND_GITHUB_APP_CLIENT_ID`. The device flow can issue and
renew expiring user credentials without a client secret. Each user must already have access
to the private Loopbound repository.

BookWave checks the artifact's workflow, channel, revision and digest.
It stages bounded, local-only web assets before changing the active
bundle. A failed download leaves the existing game selected. Both the
downloaded and APK-bundled game use the same WebView address, a local-only
content policy, and no native JavaScript bridge. Open Loopbound again
after installing to load the selected revision. The package selection changes
only after BookWave checks the last saved state through a local checkpoint page
at the game origin. If the checkpoint fails, the current package stays active.

## Saves across game updates

Inside BookWave, Loopbound is not running in Capacitor, so its existing save abstraction selects IndexedDB. The fixed `appassets.androidplatform.net` origin remains the same between BookWave releases, allowing the WebView's origin storage to survive an ordinary app update. Loopbound remains responsible for versioned serialization and save migrations.

Uninstalling BookWave or clearing its app data can remove the embedded WebView's IndexedDB. Before switching builds, BookWave keeps the most recent eight save checkpoints in
private app storage. Export any of them from **Settings → About → Loopbound
updates → Save backups**. The exported file is readable by Loopbound's
existing import control. BookWave's checkpoint reader leaves a fresh install's
IndexedDB schema creation to the game and does not expose a native JavaScript
interface to game pages. Moving the save into a native BookWave-owned store would require a separate, deliberately versioned bridge and is not part of this integration slice.

## Verification

With no local Loopbound bundle:

```powershell
.\gradlew.bat verifyDebug -Pshelfplayer.warningsAsErrors=true
```

BookWave must build normally and the Loopbound route must show the fallback state.

With both repositories available locally:

```powershell
.\scripts\bundle-loopbound.ps1
.\gradlew.bat verifyDebug -Pshelfplayer.warningsAsErrors=true
```

For GitHub device builds, run **Build APK** from `main`, select the BookWave source branch, and choose `loopbound-test`. Confirm the run summary identifies the intended Loopbound commit before installing the artifact.

Device acceptance should verify:

- Home's overflow menu exposes Profiles, Downloads, Loopbound and Settings;
- each menu item reaches the expected destination;
- Loopbound renders from local assets with the device offline;
- the game WebView fills the usable destination below the compact native app bar, with no dark dead-touch region; dragging anywhere over the visible game viewport scrolls the game where content is scrollable;
- an audiobook keeps playing while Loopbound is open;
- the mini player remains usable and does not cover the game;
- leaving and reopening Loopbound preserves game progress;
- killing and reopening BookWave preserves game progress;
- installing an in-app game update leaves the Android app version unchanged and preserves the save across
  two game revisions at the same origin;
- release checks main only, while debug can select a PR and switch back to main;
- external navigation/resource requests from the game are not loaded by the embedded WebView.
