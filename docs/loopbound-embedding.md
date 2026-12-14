# Loopbound inside BookWave

**Status:** Integration contract for the optional embedded game.

BookWave can host the production web build of the public Loopbound repository as a local-only screen. BookWave owns the Android shell and audiobook playback. Loopbound owns its game engine, content, UI, save schema and migrations.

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

Loopbound publishes downloadable game packages in its public repository. Generated game assets stay out of BookWave’s source history.

## Where the game bundle lives

The generated bundle is copied to:

```text
app/src/main/assets/loopbound/
```

That directory is **gitignored** because it contains generated game assets.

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

The manually dispatched **Build APK** workflow can also embed Loopbound for a device-test APK.

The workflow exposes:

- `delivery` — select `loopbound-test` to embed the game in an APK for manual installation;
- `build_loopbound_test` — enabled by default for update builds and queues a separate test APK;
- `loopbound_ref` — the Loopbound branch, tag or commit to resolve, defaulting to `main`.

The existing bundled-APK workflow uses the repository secret `LOOPBOUND_READ_TOKEN` for checkout.
The in-app game updater reads public releases directly and needs no checkout credential.

The private build and BookWave build are deliberately separate jobs:

1. The Loopbound job checks out the requested Loopbound ref with checkout credential persistence disabled.
2. It uses Node 22, runs `npm ci`, content validation, the Vitest suite and the production build.
3. It resolves the exact Loopbound commit, writes that SHA to `dist/BOOKWAVE_LOOPBOUND_VERSION`, and uploads only `dist/` as a one-day workflow artifact.
4. The BookWave APK job independently checks out the selected BookWave commit/PR. It never receives the Loopbound repository token or private source checkout.
5. The APK job downloads only the compiled bundle into `app/src/main/assets/loopbound/`, verifies its version marker against the first job's resolved SHA, and then performs the normal BookWave verification/signing/assembly flow.
6. The workflow summary records the exact Loopbound commit included in the APK.

The separate jobs keep the checkout credential away from the selected BookWave revision.

The `update` delivery publishes the signed APK to the public in-app feed and excludes the Loopbound bundle. Its separate test run uses the same BookWave source and links its download from the update run summary. The public build and ordinary CI can complete independently of the Loopbound build.

## How Loopbound updates in BookWave

Open **Settings → About → Loopbound updates**. Debug offers **Main** and open
Loopbound PRs in the source menu. Release checks main and only offers an
advancing bundle from that branch. The screen shows the installed game revision,
the selected source's repository commit and the published game commit. Tap
**Update Loopbound** to change the game within the existing Android installation.

Loopbound builds game packages in GitHub Actions. Its public release feed contains
stable packages for main and prereleases tied to exact PR heads. A source without
a matching published package shows that it is waiting for a build. BookWave can
still offer a verified older main package when it advances the installed version.
No GitHub account or token is required to check or download packages.

BookWave checks the release publisher, channel, tag, commit and ZIP digest.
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
