# Google Play Music theme — what this app is and is not

**Spinback** is an unofficial revival of **Google Play Music** (2011–2020),
built on the [Soniq Base Android](https://github.com/mob5824m-wq/Soniq-Base-Android)
framework. This document maps the original service — as described on
[Wikipedia](https://en.wikipedia.org/wiki/Google_Play_Music) — onto what
this app actually does, so the theme never overclaims.

> **Unofficial tribute.** Google Play Music and Google Play are trademarks of
> Google LLC. This project is not affiliated with, sponsored by, or endorsed
> by Google. No Google asset is used: the launcher icon is an original vector
> drawn in the spirit of the original headphones mark.

## Why the catalogue is YouTube Music

Google Play Music was announced on 10 May 2011, launched publicly on
16 November 2011, and **shut down in December 2020 after being replaced by
YouTube Music**. Google migrated users' libraries to the successor service.
There is no Google Play Music API left to call — the service, its upload
locker, its store, and its `play.google.com/music/…` links are all dead.

This revival therefore uses the successor's **public, unauthenticated
InnerTube endpoints** for music (`YouTubeMusicApi` → `InnerTubeClient`, routing
streams through `VISIONOS` → `IOS` → `ANDROID`) and **Apple's public podcast
directory plus publisher RSS feeds** for podcasts (`PublicPodcastsApi`), behind
the framework's `MusicProvider` SPI (`GooglePlayMusicProvider`). That is the
same approach as the Soniq Base reference app, re-themed. Consequences, stated
plainly:

- **No sign-in.** Public endpoints only. Age-restricted, members-only, or
  region-locked videos (and plain-HTTP podcast feeds/enclosures) refuse to play
  and the reason is shown as text.
- **No bypass.** No cookies, OAuth, bot-check solving, or signature
  deciphering. If Google changes the player response enough that audio URLs
  can no longer be read directly, playback breaks until `YouTubeMusicApi`
  is updated.
- **Honest scrobbling.** `musicService()` returns `music.youtube.com` and
  `originUrl()` returns the YouTube watch URL for songs (and `""` for podcast
  episodes, which never scrobble), so ListenBrainz listens never claim a Google
  Play Music origin.

Swapping the catalogue later means writing one new `MusicProvider` — the
framework, UI, playback, library, downloads, lyrics, and scrobbling do not
change.

## Theme mapping

| Google Play Music (2011–2020) | This app |
|---|---|
| Orange identity (`#FF5722` family), headphones mark | Accessible deep-orange accent (`#BF360C`) in `SpinbackApp`, original white-headphones-on-orange adaptive icon |
| **Listen Now** (Home) | **Listen Now** tab: tagline, quick actions, Quick picks, Recently played, Continue listening |
| **My Music** / library | **My Music** tab: Liked songs, saved artists/albums, local playlists, downloads, recent — all on-device, no account |
| **Explore** / search | **Explore** tab with Songs / Artists / Albums / Playlists / Podcasts filters and search history |
| Curated **radio** by mood/activity | **Start radio** from any track (provider `radio()`), plus queue shuffle/repeat |
| Offline playback, downloads | **Downloads** to `Music/Google Play Music` via MediaStore, offline index, Wi-Fi-only gate |
| Full player, queue, lyrics | Framework player sheet: artwork, scrubber, synced lyrics (tap-to-seek), like/download/queue/radio, up-next queue |
| Web player, Android TV, Wear OS | Android app + **Android Auto** browse (`SoniqMediaBrowserService`) + home-screen **widget**. No web/TV/Wear clients — not claimed |
| Podcasts (2016) | **Podcasts** tab + Explore filter: subscribed shows, direct `https://` RSS/Atom feed subscriptions (`Add RSS feed`), per-episode resume, −15 s / +30 s skip controls, Android Auto `NODE_PODCASTS`, discovery via Apple's public directory and `PodcastFeedClient` |
| Store purchases, 5 phones / 10 devices | **Not replicated.** Local-first: no account, no cloud sync, no device limits to claim |
| Light Material theme (2016 redesign) | Light backgrounds and dark text, with orange controls and a light native-dialog theme. This is a tribute rather than a pixel-identical copy |

## What the framework gives this app (for free)

Everything below comes from `:soniq-base` and is provider-agnostic:

- Foreground `mediaPlayback` service, `MediaSession`, lock-screen /
  Bluetooth / headset controls, `MediaStyle` notification, audio focus with
  ducking, wake/Wi-Fi locks, unplug-to-pause.
- Queue with shuffle (current song stays first), repeat off/all/one, up-next
  sheet, per-item removal.
- Liked songs, saved artists/albums, subscribed podcasts, and local playlists in
  private storage, plus per-episode resume progress and played markers.
- Offline downloads with progress/cancellation and an offline index.
- Synced lyrics from lrclib.net with plain-text fallback and honest
  instrumental / not-found / unavailable states.
- Opt-in ListenBrainz scrobbling (official listen rule, 1 req/s, offline
  queue) and a Wrapped-style **Year in review** from public statistics.
- Now-playing widget, Android Auto browse (including subscribed & in-progress
  podcasts), mandatory automatic GitHub Release APK updates (`UpdateGateSheet`),
  crossfade/gapless, resume, search history, Wi-Fi-only switch, sleep timer,
  equalizer presets, accessibility (labels, 48 dp targets, one focus stop per
  row).

See `docs/REQUIRED-FEATURES.md` and `docs/WIDGETS.md` (vendored from Soniq
Base) for the framework contract.

## Repository layout

```
soniq-base/   Vendored Soniq Base framework (MIT). Provider-agnostic.
app/          Google Play Music themed app (com.spinback.gplaymusic).
  SpinbackApp.java              SoniqApp + light palette, nav labels, crash log
  GooglePlayMusicProvider.java  MusicProvider SPI → YouTubeMusicApi + PublicPodcastsApi
  YouTubeMusicApi.java          Search / browse / resolve (successor music catalogue)
  InnerTubeClient.java          Public InnerTube HTTP client (VISIONOS → IOS → ANDROID)
  PublicPodcastsApi.java        Public iTunes podcast directory + RSS feeds
  MainActivity.java             MusicActivity + YouTube deep links
docs/         This file + vendored framework docs
scripts/      compile-check.py and release.py
```

## Build

```bash
./gradlew :soniq-base:assembleDebug   # library AAR
./gradlew :app:assembleDebug          # debug APK
./gradlew :app:assembleRelease        # release APK (debug-signed, R8)
./gradlew :soniq-base:testDebugUnitTest :app:testDebugUnitTest
ANDROID_HOME=~/Android/Sdk python3 scripts/compile-check.py --tests
```

Requires JDK 17 and an Android SDK with platform 35. Gradle 8.9 / AGP 8.7.3
via the wrapper. Versions come from git tags (`vX.Y.Z`, or
`X.Y.Z-SNAPSHOT` after it, or `0.0.0-SNAPSHOT` with no tags).
