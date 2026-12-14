package com.soniq.base.provider;

import com.soniq.base.model.LyricsState;
import com.soniq.base.model.MediaItem;
import com.soniq.base.model.StreamSource;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * The service Provider SPI. An app implements this for its music source and
 * hands it to the framework through {@code SoniqApp.createProvider()}; the
 * framework supplies the player, queue, library, downloads, lyrics, scrobbling
 * and UI.
 *
 * <p>All methods are called on background threads and may block. Return an
 * empty list for "nothing found"; throw {@link IOException} with a message the
 * user can read for failures. Implementations must be safe to call from
 * several threads concurrently.
 */
public interface MusicProvider {

    /** Standard search filters. Unknown filters should be treated as songs. */
    String FILTER_SONGS = "songs";
    String FILTER_ARTISTS = "artists";
    String FILTER_ALBUMS = "albums";
    String FILTER_PLAYLISTS = "playlists";
    /**
     * Podcast shows for search — required in every shipping Soniq app (see
     * {@code docs/REQUIRED-FEATURES.md}). Returns shows — browsable
     * {@link MediaItem#KIND_PODCAST} items — and must never return songs; the
     * framework opens a show via {@link #browse(MediaItem)} to list its
     * episodes ({@link MediaItem#KIND_EPISODE}). Providers whose podcast
     * directory yields public RSS/Atom feed URLs can delegate episode browsing
     * and resolution to {@link com.soniq.base.data.PodcastFeedClient}.
     */
    String FILTER_PODCASTS = "podcasts";

    /** Stable identifier, e.g. {@code "youtube-music"}. Used for diagnostics only. */
    String id();

    /** Human-readable name shown in the UI, e.g. {@code "YouTube Music"}. */
    String displayName();

    /** Optional one-line description shown under the Home heading. */
    default String tagline() {
        return "";
    }

    /**
     * Searches the catalogue. Results may mix tracks, artists, albums,
     * playlists and (for podcast-capable providers) shows; the framework
     * routes each by {@link MediaItem#isBrowsable()}.
     *
     * @param filter one of the {@code FILTER_*} constants
     */
    List<MediaItem> search(String query, String filter) throws IOException;

    /**
     * Children of an artist, album, playlist or podcast show. Artists may
     * return a mix of albums and tracks; albums and playlists return tracks;
     * podcast shows return episodes ({@link MediaItem#KIND_EPISODE}).
     */
    List<MediaItem> browse(MediaItem item) throws IOException;

    /** Resolves a playable stream for a track. Called off the main thread. */
    StreamSource resolve(MediaItem track) throws IOException;

    /**
     * Optional: the tracks shown as "Quick picks" on the Home screen. The
     * default runs a song search for "popular music"; providers with a real
     * charts/feed endpoint should override this.
     */
    default List<MediaItem> quickPicks() throws IOException {
        return search("popular music", FILTER_SONGS);
    }

    /**
     * Optional: a mix seeded by a track (used by "Start radio"). The default
     * returns nothing and the framework falls back to a title search.
     */
    default List<MediaItem> radio(MediaItem seed) throws IOException {
        return Collections.emptyList();
    }

    /**
     * Podcast shows to feature on the Podcasts tab's Discover section (for
     * example trending or featured shows). Required for every shipping Soniq
     * app — override this together with {@link #FILTER_PODCASTS} in
     * {@link #search}, show {@link #browse} and episode {@link #resolve} (using
     * your source's native podcast API or a public podcast directory backed by
     * {@link com.soniq.base.data.PodcastFeedClient}). Kept as a {@code default}
     * method for SPI compatibility; the fallback returns an empty list rather
     * than fabricating shows. Subscriptions and direct RSS feeds are stored
     * locally by the framework.
     */
    default List<MediaItem> podcasts() throws IOException {
        return Collections.emptyList();
    }

    /**
     * Optional: what to call the podcast catalogue on the Podcasts tab. Only
     * differs from {@link #displayName()} for a provider that plays music from
     * one service and public podcasts from another, so the tab does not credit
     * the music service for shows it never served. Defaults to the display
     * name, which is right for a single-catalogue provider.
     */
    default String podcastSourceName() {
        return displayName();
    }

    /**
     * Optional: the ListenBrainz {@code music_service} domain for this
     * provider's tracks (e.g. {@code "music.youtube.com"}), or "" to omit.
     */
    default String musicService() {
        return "";
    }

    /** Optional: the ListenBrainz {@code origin_url} for a track, or "" to omit. */
    default String originUrl(MediaItem track) {
        return "";
    }

    /**
     * Optional: what this provider knows about a track's lyrics, before any
     * lookup happens.
     *
     * <p>Return {@link LyricsState#INSTRUMENTAL} when the catalogue marks a
     * track as having no vocals, or {@link LyricsState#EXTERNAL} when lyrics
     * exist but are only available outside the app. Return
     * {@link LyricsState#UNKNOWN} (the default) when the provider has no
     * opinion — the framework then searches lrclib and reports honestly
     * whether it found nothing or the request failed. Never return
     * INSTRUMENTAL for a guess: a wrong "instrumental" label is worse than
     * "no lyrics found".
     */
    default String lyricsState(MediaItem track) {
        return LyricsState.UNKNOWN;
    }
}
