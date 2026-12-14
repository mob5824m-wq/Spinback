# Changelog

All notable changes to Spinback are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow
[SemVer](https://semver.org/). A version is a `vX.Y.Z` git tag; cut one with
`python3 scripts/release.py --bump patch --yes` (see README → Releases).

## [Unreleased]

## [1.0.2] - 2026-12-14

### Added
- **Mandatory automatic APK updates (synced from Soniq Base `5784a04`).**
  Spinback now checks its GitHub `releases/latest` endpoint on launch and
  foreground resume (`AppUpdate`, `AppUpdateClient`), automatically downloads
  and verifies newer stable `.apk` assets, halts playback while preserving the
  saved queue and resume point, and locks the UI behind the non-dismissible
  `UpdateGateSheet` until installed via `SoniqUpdateProvider`
  (`com.spinback.gplaymusic.soniq.update`). Added automatic `soniqGithubRepo`
  detection in Gradle (with `SpinbackApp.updateRepository()` fallback to
  `mob5824m-wq/Spinback`), an **Automatic updates** status/check row under
  **Settings → About**, and optional `SONIQ_KEYSTORE_*` persistent signing
  secret support in `app/build.gradle.kts` and `.github/workflows/release.yml`.
- **Podcasts (Google Play Music 2016 revival, synced from Soniq Base `5784a04`).**
  Added the **Podcasts** bottom-navigation tab (`PodcastsScreen`), an **Explore**
  "Podcasts" filter chip, show subscriptions (`Library.PODCASTS`), direct
  `https://` RSS 2.0 / Atom feed subscriptions (**Add RSS feed** backed by
  `:soniq-base`'s `PodcastFeed` + `PodcastFeedClient`), **Play latest** and
  **Subscribe / Subscribed** show header controls in `CollectionSheet`,
  per-episode playback progress and automatic resume (`EpisodeProgress`),
  `−15s` / `+30s` skip pills in the full player, and Android Auto / car podcast
  browsing (`NODE_PODCASTS` + `onPlayFromMediaId`). `GooglePlayMusicProvider`
  wires `PublicPodcastsApi` (Apple's public iTunes podcast directory +
  `PodcastFeedClient` — no account, no API key). Episodes never scrobble to
  ListenBrainz, never look up song lyrics, and never seed music radio.
- **On-device release crash log.** `SpinbackApp` writes uncaught exceptions to
  `Android/data/com.spinback.gplaymusic/files/last-crash.txt` so crashes in
  minified builds remain readable without `adb`.
- **App-level routing tests & `AGENT.md`.** Added `InnerTubeRoutingTest` under
  `:app` (executed in CI and `scripts/compile-check.py --tests`) and repository
  agent guidance in `AGENT.md`.

### Changed
- **YouTube Music stream routing.** `InnerTubeClient` and `YouTubeMusicApi` now
  resolve streams through `VISIONOS` first, then `IOS`, then `ANDROID`
  (`PLAYER_ORDER`), and prefer default/original audio tracks when multi-language
  adaptive audio streams are returned.

### Fixed
- **Full-screen player & overlay sheets.** Synced `Theme.blendOverBg` opaque
  top gradients, edge-to-edge system-bar inset padding, touch consumption,
  `bringToFront()` stacking, artwork sizing while hidden, centered transport and
  action rows, nested scrolling inside `LyricsView`, and plain (unsynced) lyrics
  preservation in `PlayerSheet` and `RecapSheet`.
- **Tab UI, navigation, accessibility & main-thread I/O.** Synced active-tab
  TalkBack selection and pill highlight in `BottomNav`, tablet/landscape
  adaptive margins, cold-start "Continue listening" card and pre-bind restore
  queueing on **Listen Now**, context menus on `⋮` across **Explore** / **My Music**
  / **Podcasts**, `Play all` and `Show all` / `Show fewer` toggles in **My Music**,
  Android Back closing an open local playlist before leaving the tab, and O(1)
  off-main-thread download storage stats and bulk delete in **Settings**.
- **Startup & release-APK crash hardening.** Synced `:soniq-base` exported
  `consumer-rules.pro`, `SoniqMediaBrowserService` null-session guard,
  `MusicActivity` Android 12+ `startService()` / back-dispatcher guards, and
  `PlaybackService` wake/Wi-Fi lock hardening.

## [1.0.1] - 2026-11-25

- Fixed the release APK failing to install (reported as ~119 KB): the app
  shipped with no custom ProGuard rules, so R8 full mode could over-strip
  the framework code. Added `app/proguard-rules.pro` pinning the
  application, launcher activity, provider and framework entry points, and
  wired it into the release build. Both workflows now verify the APK
  contains a real `classes.dex` and a launchable `MainActivity` before
  publishing, so an over-stripped build fails CI instead of shipping.
- Fixed the Release workflow attaching an intermediate `out.aar` alongside
  the library AAR: the asset search now excludes `intermediates/` outputs.

- Fixed the Release workflow failing on `error: nothing under [Unreleased] and
  no --notes` when **Actions → Release → Run workflow** was used with an empty
  `[Unreleased]` section: auto-bumps now fall back to the commit subjects since
  the last release tag (`scripts/release.py --from-commits`), so a bump never
  needs a hand-written changelog entry. Hand-written entries still win.
- Auto-bump releases now build and test **before** publishing: `--prepare`
  writes the section and creates the tag locally, and `--publish-prepared`
  pushes the `Release X.Y.Z` commit and tag only after Gradle and the unit tests
  pass. A broken build no longer leaves a tag or a half-cut release behind.
  `scripts/release.py` gained tests for both paths.

## [1.0.0] - 2026-11-24

- Initial release: Google Play Music themed revival on Soniq Base Android.
  Vendored `:soniq-base` framework (playback, queue, library, downloads,
  lyrics, ListenBrainz scrobbling, widget, Android Auto, crossfade/gapless,
  resume, search history, Wi-Fi only, year in review) plus `:app`
  (`com.spinback.gplaymusic`) with Google Play Music orange branding,
  headphones launcher icon, and a `MusicProvider` backed by YouTube Music's
  public endpoints (Google Play Music's successor service).
- Added `assets/logo.png` (white headphones on Google Play Music orange,
  shown in the README) and `.github/workflows/release.yml`: tag-triggered
  releases with the versioned APK attached, plus auto version bumping via
  Actions → Release → Run workflow or a `[release]` commit message on `main`.
  `scripts/release.py` gained `--bump patch|minor|major`.

[unreleased]: https://github.com/mob5824m-wq/Spinback/compare/v1.0.2...HEAD
[1.0.2]: https://github.com/mob5824m-wq/Spinback/compare/v1.0.1...v1.0.2
[1.0.1]: https://github.com/mob5824m-wq/Spinback/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/mob5824m-wq/Spinback/releases/tag/v1.0.0
