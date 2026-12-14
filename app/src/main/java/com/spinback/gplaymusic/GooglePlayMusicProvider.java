package com.spinback.gplaymusic;

import android.content.Context;

import com.soniq.base.model.MediaItem;
import com.soniq.base.model.StreamSource;
import com.soniq.base.provider.MusicProvider;

import java.io.IOException;
import java.util.List;

/**
 * Adapts the YouTube Music public client ({@link YouTubeMusicApi}) and the
 * public podcast directory ({@link PublicPodcastsApi}) to the framework's
 * {@link MusicProvider} SPI, under a Google Play Music theme.
 *
 * <p><b>Why YouTube Music and Apple's podcast directory underneath?</b> Google
 * Play Music was shut down in December 2020 and replaced by YouTube Music;
 * Google migrated users' libraries to the successor service, and Google
 * Podcasts later shut down as well. There is no Google Play Music API left to
 * call, so this revival uses YouTube Music's public, unauthenticated endpoints
 * for music and Apple's public iTunes directory + publisher RSS feeds for
 * podcasts. Everything source-specific stays behind this class, exactly as the
 * Soniq Base SPI intends — swapping the catalogue later means writing one new
 * provider, not touching the framework.
 *
 * <p>Honesty notes (also in {@code docs/GOOGLE-PLAY-MUSIC.md}):
 * <ul>
 *   <li>{@link #displayName()} is the theme name, while
 *       {@link #podcastSourceName()} names the podcast directory
 *       ({@code Apple Podcasts}). The tagline and README say plainly that this
 *       is an unofficial revival and where the catalogues actually come from.</li>
 *   <li>{@link #musicService()} / {@link #originUrl(MediaItem)} report the
 *       real source ({@code music.youtube.com}) for music tracks and omit URLs
 *       for podcast episodes (which the framework never scrobbles).</li>
 *   <li>No sign-in, no cookies, no bypass of age / member / region
 *       restrictions. Provider refusals are surfaced as text.</li>
 * </ul>
 */
public final class GooglePlayMusicProvider implements MusicProvider {

    public static final String ID = "google-play-music";
    public static final String MUSIC_SERVICE = "music.youtube.com";
    private static final String ORIGIN_PREFIX = "https://music.youtube.com/watch?v=";
    /** Shown on the Podcasts tab: the catalogue behind {@link PublicPodcastsApi}. */
    private static final String PODCAST_SOURCE = "Apple Podcasts";

    private final YouTubeMusicApi api;
    private final PublicPodcastsApi podcastApi;

    public GooglePlayMusicProvider(Context context) {
        this.api = new YouTubeMusicApi(context);
        this.podcastApi = new PublicPodcastsApi();
    }

    /** Exposed for app-level settings (preferred InnerTube client) and diagnostics. */
    public YouTubeMusicApi api() {
        return api;
    }

    /** Exposed for diagnostics: the public podcast directory adapter. */
    public PublicPodcastsApi podcastsApi() {
        return podcastApi;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Google Play Music";
    }

    @Override
    public String tagline() {
        return "Unofficial revival · Google Play Music 2011–2020 · "
                + "music via YouTube Music · podcasts via Apple's public directory · no sign-in";
    }

    @Override
    public List<MediaItem> search(String query, String filter) throws IOException {
        if (FILTER_PODCASTS.equals(filter)) {
            return podcastApi.searchShows(query, 25);
        }
        return api.search(query, modeFor(filter));
    }

    @Override
    public List<MediaItem> quickPicks() throws IOException {
        // "official audio" keeps results to proper tracks rather than
        // music videos, interviews and fan uploads.
        return api.search("popular music official audio", YouTubeMusicApi.MODE_SONGS);
    }

    @Override
    public List<MediaItem> podcasts() throws IOException {
        return podcastApi.featuredShows();
    }

    @Override
    public String podcastSourceName() {
        return PODCAST_SOURCE;
    }

    @Override
    public List<MediaItem> browse(MediaItem item) throws IOException {
        if (item == null) {
            throw new IOException("Nothing to browse.");
        }
        if (item.isPodcast()) {
            return podcastApi.episodes(item);
        }
        return item.isArtist() ? api.browseArtist(item) : api.browseCollection(item);
    }

    @Override
    public StreamSource resolve(MediaItem track) throws IOException {
        if (track != null && track.isEpisode()) {
            return podcastApi.resolve(track);
        }
        if (track == null || track.id.length() == 0) {
            throw new IOException("This track has no video id.");
        }
        return api.resolve(track.id);
    }

    @Override
    public String musicService() {
        return MUSIC_SERVICE;
    }

    @Override
    public String originUrl(MediaItem track) {
        if (track == null || track.isEpisode()) {
            return "";
        }
        return track.id.length() > 0 ? ORIGIN_PREFIX + track.id : "";
    }

    /**
     * YouTube Music returns lyrics separately (and only for some tracks), so
     * this provider does not claim to know anything here: the framework
     * searches lrclib and reports honestly. A provider that knows a track is
     * an instrumental should return
     * {@link com.soniq.base.model.LyricsState#INSTRUMENTAL}.
     */
    @Override
    public String lyricsState(MediaItem track) {
        return com.soniq.base.model.LyricsState.UNKNOWN;
    }

    /** Maps the framework's standard filters onto this API's search modes. */
    public static String modeFor(String filter) {
        if (FILTER_ARTISTS.equals(filter)) {
            return YouTubeMusicApi.MODE_ARTISTS;
        }
        if (FILTER_ALBUMS.equals(filter)) {
            return YouTubeMusicApi.MODE_ALBUMS;
        }
        if (FILTER_PLAYLISTS.equals(filter)) {
            return YouTubeMusicApi.MODE_PLAYLISTS;
        }
        return YouTubeMusicApi.MODE_SONGS;
    }

    /** Placeholder track for a watch link; the resolver fills in the real metadata. */
    public static MediaItem trackForVideoId(String videoId) {
        MediaItem item = new MediaItem();
        item.id = videoId;
        item.kind = MediaItem.KIND_TRACK;
        item.title = "Opening link…";
        item.thumbnailUrl = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
        return item;
    }

    /** Placeholder playlist for a {@code list=} link; ids are kept in browse ("VL…") form. */
    public static MediaItem playlistForId(String playlistId) {
        MediaItem item = new MediaItem();
        item.id = playlistId.startsWith("VL") ? playlistId : "VL" + playlistId;
        item.kind = MediaItem.KIND_PLAYLIST;
        item.title = "YouTube playlist";
        return item;
    }
}
