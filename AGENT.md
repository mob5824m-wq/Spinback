# AGENT.md — Spinback

Instructions for AI coding agents working in this repository.

## What this repo is

**Spinback** (`:app`, package `com.spinback.gplaymusic`, `minSdk 26` → `targetSdk 35`)
is an unofficial **Google Play Music** (2011–2020) revival built on the vendored
**[Soniq Base Android](https://github.com/mob5824m-wq/Soniq-Base-Android)**
framework (`:soniq-base`, package `com.soniq.base`).

Both modules have **zero runtime dependencies**: Android framework `MediaPlayer`,
`MediaSession`, `Notification.MediaStyle`, `AudioFocusRequest`, `MediaStore`,
`SharedPreferences`, `org.json`, and `XmlPullParser` only — no AndroidX, Compose,
ExoPlayer, OkHttp, Gson, or Kotlin.

## Non-negotiable product rules

- **Keep `:soniq-base` provider-agnostic.** Nothing under `soniq-base/` may
  mention Google Play Music, YouTube Music, Apple Podcasts, or any specific
  catalogue in code, strings, resource names, or default behaviour. Spinback's
  only presentation additions in `:soniq-base` are generic light-theme and
  navigation-label hooks on `Theme` / `Tab` / `Ui` / `MusicActivity` (covered
  by `ThemeTest`). All catalogue logic lives in `app/`.
- **Keep the `MusicProvider` SPI small and backward-compatible.** New framework
  capabilities are added as `default` methods on `MusicProvider`. Persisted JSON
  keys on `MediaItem` and `StreamSource` must never be renamed without migration.
- **No account, no bypass.** Music uses public InnerTube endpoints
  (`YouTubeMusicApi` → `InnerTubeClient`, routing streams through `VISIONOS` →
  `IOS` → `ANDROID`), and podcasts use Apple's public iTunes Search / Lookup /
  chart endpoints (`PublicPodcastsApi`) paired with `:soniq-base`'s built-in
  HTTPS RSS 2.0 / Atom parser and `<enclosure>` resolver (`PodcastFeedClient`).
  Never add cookies, OAuth, bot-check solving, signature deciphering, or a
  sign-in workaround. Surface provider refusals plainly to the listener.
- **Mandatory automatic updates.** Root `build.gradle.kts` and
  `app/build.gradle.kts` populate `@string/soniq_update_github_repo` from
  `GITHUB_REPOSITORY` or `git remote get-url origin`, with
  `SpinbackApp.updateRepository()` falling back to `"mob5824m-wq/Spinback"`.
  Configure `SONIQ_KEYSTORE_BASE64`, `SONIQ_KEYSTORE_PASSWORD`,
  `SONIQ_KEY_ALIAS`, and `SONIQ_KEY_PASSWORD` in GitHub Actions secrets so every
  release APK keeps a persistent signature for in-place upgrades; never commit a
  binary keystore to git.
- **Honest scrobbling and origins.** `GooglePlayMusicProvider.musicService()`
  reports `music.youtube.com` and `originUrl()` returns the YouTube watch URL
  for songs and `""` for podcast episodes (which `ScrobbleQueue` never scrobbles).
  ListenBrainz tokens stay in private `SharedPreferences`, masked in the UI and
  never logged.
- **Zero runtime dependencies & no bundled binaries.** Do not add third-party
  runtime libraries, checked-in APKs/AARs, keystores, or JARs (the Gradle
  wrapper is the only binary in the tree).
- **Versions come from git tags.** The root `build.gradle.kts` derives module
  versions from the latest `vX.Y.Z` tag (`X.Y.Z` on the tag, `X.Y.Z-SNAPSHOT`
  afterward). Never hard-code versions in build scripts. Cut releases via
  `python3 scripts/release.py` or the **Release** GitHub Actions workflow, and
  record user-visible changes under `## [Unreleased]` in `CHANGELOG.md`.
- **Thread discipline & playback position.** Network, RSS/JSON parsing, artwork
  decoding, and disk I/O run on background `ExecutorService` threads; UI views
  and `MediaPlayer` run on the main thread. `PlaybackService.getPosition()`
  always goes through `PlaybackPosition`.

## Repository map

```
app/src/main/java/com/spinback/gplaymusic/
  SpinbackApp.java              Extends SoniqApp; applies Google Play Music light
                                palette + tab labels ("Listen Now", "Explore",
                                "My Music"), configures updateRepository(), and
                                installs last-crash.txt handler
  GooglePlayMusicProvider.java  MusicProvider SPI implementation bridging
                                YouTubeMusicApi (music) + PublicPodcastsApi (podcasts)
  YouTubeMusicApi.java          InnerTube search, browse, and audio stream selection
  InnerTubeClient.java          HTTP client & profiles (VISIONOS → IOS → ANDROID)
  PublicPodcastsApi.java        Public iTunes podcast search/charts + PodcastFeedClient
  MainActivity.java             Extends MusicActivity; handles YouTube watch/playlist links
app/src/test/java/              JUnit tests for InnerTube stream routing & headers
soniq-base/                     Vendored Soniq Base Android framework + JVM unit tests
docs/
  GOOGLE-PLAY-MUSIC.md          Theme mapping & honest scope notes
  REQUIRED-FEATURES.md          Vendored Soniq Base required-features contract
  WIDGETS.md                    Vendored Soniq Base backbone vs app-half checklist
scripts/
  compile-check.py              Fast android.jar-only compile check (library + app + tests)
  release.py                    Changelog + tag release automation (tested in scripts/tests)
.github/workflows/
  build.yml                     CI build, unit tests, and APK DEX/launcher verification
  release.yml                   Tag / workflow_dispatch / [release] APK release pipeline
```

## Build & verify

```bash
./gradlew :soniq-base:assembleDebug :app:assembleDebug :app:assembleRelease
./gradlew :soniq-base:testDebugUnitTest :app:testDebugUnitTest
python3 -m unittest discover -s scripts/tests -v
ANDROID_HOME=~/Android/Sdk python3 scripts/compile-check.py --tests
```
