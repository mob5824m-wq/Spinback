<p align="center">
  <img src="assets/logo.png" width="160" height="160" alt="Spinback logo — white headphones on Google Play Music orange">
</p>

# Spinback — Google Play Music revival

**Spinback** is an unofficial revival of **Google Play Music** (2011–2020),
built on the [Soniq Base Android](https://github.com/mob5824m-wq/Soniq-Base-Android)
framework. It brings back the orange, headphones-first music app — Listen Now
(Home), My Music (Library), Explore (Search), radio, offline downloads — as a
modern Android app (API 26+, zero runtime dependencies).

> **Unofficial tribute.** Google Play Music and Google Play are trademarks of
> Google LLC. This project is not affiliated with, sponsored by, or endorsed
> by Google. Google Play Music shut down in December 2020 and was replaced by
> YouTube Music; this revival uses the successor's public endpoints as its
> catalogue. See [`docs/GOOGLE-PLAY-MUSIC.md`](docs/GOOGLE-PLAY-MUSIC.md)
> for the full theme mapping and what is deliberately not replicated.

![Android](https://img.shields.io/badge/minSdk-26-3DDC84?logo=android&logoColor=white)
![Target](https://img.shields.io/badge/targetSdk-35-3DDC84?logo=android&logoColor=white)
![Java](https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk&logoColor=white)
![Dependencies](https://img.shields.io/badge/runtime%20dependencies-0-4C1)

## What you get

- **Listen Now** — quick actions, Quick picks, Recently played,
  Continue listening.
- **Explore** — songs, artists, albums, playlists, and podcasts with history.
- **My Music** — liked songs, saved artists/albums, local
  playlists, downloads. All on-device; no account, no cloud.
- **Podcasts** — in-progress episodes with automatic resume, subscribed shows,
  direct `https://` RSS/Atom feed subscriptions (**Add RSS feed** via
  `PodcastFeedClient`), discovery via Apple's public podcast directory,
  Android Auto podcast browsing, and −15 s / +30 s episode skip controls (never
  scrobbled).
- **Mandatory automatic updates** — checks Spinback's GitHub Releases on launch,
  automatically downloads and verifies newer stable APKs, locks playback and UI
  behind a non-dismissible update screen until installed, and preserves your
  saved queue across the upgrade.
- **Full player** — artwork, scrubber, synced lyrics (tap a line to seek),
  like, download, queue, radio; shuffle/repeat; up-next sheet.
- **Offline** — downloads to `Music/Google Play Music` with progress and
  cancellation; offline tracks play without the network.
- **System integration** — foreground playback service, media session,
  lock-screen/Bluetooth/headset controls, media notification, audio focus,
  home-screen widget, Android Auto browse.
- **Settings** — stream quality target, sleep timer, equalizer presets,
  crossfade/gapless, Wi-Fi only, library order, search history, storage,
  notifications, opt-in ListenBrainz scrobbling, Year in review.

## How it works

```
app/  (com.spinback.gplaymusic)          soniq-base/  (com.soniq.base)
  SpinbackApp ──► SoniqApp                PlaybackService · MediaSession
  GooglePlayMusicProvider ──► MusicProvider SPI
    ├─► YouTubeMusicApi ──► InnerTubeClient   Library · Downloads · Lyrics
    └─► PublicPodcastsApi (iTunes + RSS)      Podcasts · ListenBrainz · Widget · Auto
```

The framework (`:soniq-base`, vendored from Soniq Base Android, MIT) ships
playback, queue, library, downloads, podcasts, lyrics, scrobbling and the
complete UI behind one small interface, `MusicProvider`. The app implements that
interface for its catalogue and extends `SoniqApp` + `MusicActivity` — the
same split as the Soniq Base reference app, customized with light surfaces,
Google Play Music-inspired orange accents and familiar navigation labels.
The vendored framework is synced with Soniq Base commit `5784a04` (podcasts with
built-in RSS 2.0 / Atom parsing, mandatory automatic GitHub Release APK updates,
opaque overlay sheets, startup/release crash hardening, exported consumer
ProGuard rules, and `VISIONOS` → `IOS` → `ANDROID` stream routing). Uncaught
crashes are also written to
`Android/data/com.spinback.gplaymusic/files/last-crash.txt` for field debugging.

## Build

```bash
./gradlew :soniq-base:assembleDebug   # library AAR
./gradlew :app:assembleDebug          # debug APK
./gradlew :app:assembleRelease        # release APK (debug-signed, R8)
./gradlew :soniq-base:testDebugUnitTest :app:testDebugUnitTest
ANDROID_HOME=~/Android/Sdk python3 scripts/compile-check.py --tests
```

Requires JDK 17 and an Android SDK with platform 35. The Gradle wrapper pins
Gradle 8.9 and AGP 8.7.3. Module versions are derived from git — the latest
`vX.Y.Z` tag, or `X.Y.Z-SNAPSHOT` on later commits — so there is no version
number to bump by hand.

No APK or AAR is committed to the repository. Build with the commands above,
or download the `spinback-google-play-music-debug` /
`soniq-base-debug-aar` artifacts from the GitHub Actions **Build** workflow.

## Releases

A release is a `vX.Y.Z` tag on `main` plus a `CHANGELOG.md` section — nothing
else. Pushing the tag runs `.github/workflows/release.yml`, which builds and
tests both modules and creates the GitHub Release with
`spinback-google-play-music-<version>-release.apk` (plus the library AAR and
sources JAR) attached. Versions come from git tags, so the tag *is* the
version bump (`versionName` and `versionCode` are derived from it).

Three ways to cut one:

```bash
# 1. Manual (from a clean checkout of main):
python3 scripts/release.py 0.2.0            # validate and show the plan (dry run)
python3 scripts/release.py 0.2.0 --yes      # commit the changelog, tag v0.2.0, push both

# 2. Auto-bump (no version to type):
python3 scripts/release.py --bump patch     # dry run: next patch from the latest tag
python3 scripts/release.py --bump patch --yes
```

Or without a local checkout: **Actions → Release → Run workflow** and pick
`patch` / `minor` / `major` — the workflow bumps, tags, builds and publishes
the APK for you. Pushing to `main` with `[release]` in the commit message
(`[release:minor]` / `[release:major]` for a bigger bump) does the same
automatically; ordinary commits never cut a version. To recover a failed
release without creating a new version, run the workflow and enter its existing
`vX.Y.Z` tag in the optional **tag** field; the tagged commit is checked out
and the bump choice is ignored.

The auto-bump paths build and test **before** anything is pushed: the version,
its tag and the `Release X.Y.Z` commit only reach `main` once the APK builds
and the unit tests pass, so a failed release leaves no tag or Release to clean
up. Release notes come from `## [Unreleased]` when it has entries; when it is
empty they are built from the commit subjects since the last release tag, so an
unattended bump never fails on a missing changelog entry. The signed APK is also
retained as a workflow artifact, even if publishing the GitHub Release fails.

Configure the four repository secrets `SONIQ_KEYSTORE_BASE64`,
`SONIQ_KEYSTORE_PASSWORD`, `SONIQ_KEY_ALIAS`, and `SONIQ_KEY_PASSWORD` in
**Settings → Secrets and variables → Actions** so `release.yml` signs every
release APK with one persistent certificate (required by Android for in-place
mandatory automatic updates). When those secrets are absent, local and CI builds
fall back to a runner-generated debug key so `assembleRelease` still works out
of the box (Android will require uninstalling the old build if signatures differ).

Add entries under `## [Unreleased]` in `CHANGELOG.md` as you go (or pass
`--notes "…"`); the script moves them into the new version's section and the
Release workflow uses them as the GitHub Release notes. When `[Unreleased]` is
empty, `--from-commits` writes the commits since the last release tag instead
(the workflow uses it for auto-bumps; local runs stay strict unless you pass it).
A `-rc.1`-style suffix (e.g. `v0.2.0-rc.1`) becomes a pre-release.

## Docs

- [`docs/GOOGLE-PLAY-MUSIC.md`](docs/GOOGLE-PLAY-MUSIC.md) — theme mapping:
  what Google Play Music had, what this app does, what it does not claim.
- [`docs/REQUIRED-FEATURES.md`](docs/REQUIRED-FEATURES.md) — framework-wide
  requirements every Soniq app must meet (vendored from Soniq Base).
- [`docs/WIDGETS.md`](docs/WIDGETS.md) — widget and Android Auto contract
  (vendored from Soniq Base).

## License

MIT (see [`LICENSE`](LICENSE)). The vendored `:soniq-base` framework
originates in [Soniq-Base-Android](https://github.com/mob5824m-wq/Soniq-Base-Android)
(MIT); keep its copyright notice when redistributing.
