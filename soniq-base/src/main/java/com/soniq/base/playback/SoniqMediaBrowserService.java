package com.soniq.base.playback;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.service.media.MediaBrowserService;

import com.soniq.base.data.Downloads;
import com.soniq.base.data.EpisodeProgress;
import com.soniq.base.data.Library;
import com.soniq.base.data.PodcastFeedClient;
import com.soniq.base.model.MediaItem;
import com.soniq.base.provider.MusicProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android Auto / Android Automotive / Wear browse endpoint.
 *
 * <p>Exposes the library the framework owns — liked songs, downloads, playlists,
 * recently played, and podcasts (in-progress episodes and subscribed shows) — as
 * a browsable tree, and routes playback through {@link PlaybackService} via
 * {@code MediaSession.Callback.onPlayFromMediaId}.
 */
public class SoniqMediaBrowserService extends MediaBrowserService {

    /** The single root id clients browse from. */
    public static final String ROOT_ID = "soniq_root";
    public static final String NODE_LIKED = "soniq_liked";
    public static final String NODE_DOWNLOADS = "soniq_downloads";
    public static final String NODE_RECENT = "soniq_recent";
    public static final String NODE_PLAYLISTS = "soniq_playlists";
    public static final String NODE_PODCASTS = "soniq_podcasts";
    /** Prefix for a local playlist's children; the rest of the id is the playlist id. */
    public static final String PLAYLIST_PREFIX = "soniq_playlist:";
    /** Prefix for a subscribed podcast show's episodes; the rest of the id is {@code show.id}. */
    public static final String PODCAST_SHOW_PREFIX = "soniq_podcast_show:";
    /** Prefix for a provider-supplied browse node; the rest is the MediaItem id. */
    public static final String PROVIDER_PREFIX = "soniq_provider:";

    private static final int MAX_REMEMBERED_PLAYABLES = 300;
    private static final Map<String, MediaItem> BROWSED_PLAYABLES = Collections.synchronizedMap(
            new LinkedHashMap<String, MediaItem>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, MediaItem> eldest) {
                    return size() > MAX_REMEMBERED_PLAYABLES;
                }
            });

    private final ExecutorService browseIo = Executors.newSingleThreadExecutor();
    private MediaSession.Token sessionToken;
    private Library library;
    private MusicProvider provider;

    /**
     * Resolves a car/Wear {@code mediaId} back to a playable {@link MediaItem},
     * checking recently browsed items (including subscribed podcast show
     * episodes), in-progress episodes, liked tracks, recent plays, downloads
     * and local playlists.
     */
    public static MediaItem playableForMediaId(Context context, String mediaId) {
        if (context == null || mediaId == null || mediaId.length() == 0) {
            return null;
        }
        MediaItem cached = BROWSED_PLAYABLES.get(mediaId);
        if (cached != null && cached.isPlayable()) {
            return cached.copy();
        }
        List<EpisodeProgress.Entry> inProgress = new EpisodeProgress(context).inProgress();
        for (int i = 0; i < inProgress.size(); i++) {
            MediaItem ep = inProgress.get(i).toMediaItem();
            if (ep != null && mediaId.equals(ep.identity())) {
                return ep;
            }
        }
        Library lib = new Library(context);
        MediaItem fromLiked = findByIdentity(lib.list(Library.LIKED), mediaId);
        if (fromLiked != null) {
            return fromLiked;
        }
        MediaItem fromRecent = findByIdentity(lib.recent(50), mediaId);
        if (fromRecent != null) {
            return fromRecent;
        }
        MediaItem fromDownloads = findByIdentity(new Downloads(context).all(), mediaId);
        if (fromDownloads != null) {
            return fromDownloads;
        }
        List<MediaItem> playlists = lib.playlists();
        for (int i = 0; i < playlists.size(); i++) {
            MediaItem found = findByIdentity(lib.playlistTracks(playlists.get(i).id), mediaId);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static MediaItem findByIdentity(List<MediaItem> list, String identity) {
        if (list == null) {
            return null;
        }
        for (int i = 0; i < list.size(); i++) {
            MediaItem item = list.get(i);
            if (item != null && item.isPlayable() && identity.equals(item.identity())) {
                return item;
            }
        }
        return null;
    }

    /** Host hook: extra browse nodes for the provider's own catalogue. */
    protected List<MediaItem> providerChildren() {
        return new ArrayList<>();
    }

    /** Host hook: "Play from <node>" for a node id this framework does not know. */
    protected List<MediaItem> browseProviderNode(String providerId) {
        return new ArrayList<>();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        library = new Library(this);
        try {
            provider = com.soniq.base.SoniqApp.providerOf(this);
        } catch (RuntimeException notSoniqApp) {
            provider = null;
        }
        sessionToken = PlaybackService.sessionToken();
        if (sessionToken != null) {
            setSessionToken(sessionToken);
        }
    }

    @Override
    public void onDestroy() {
        browseIo.shutdownNow();
        super.onDestroy();
    }

    @Override
    public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle hints) {
        return new BrowserRoot(ROOT_ID, null);
    }

    @Override
    public void onLoadChildren(final String parentId,
                               final Result<List<MediaBrowser.MediaItem>> result) {
        result.detach();
        if (parentId != null && parentId.startsWith(PODCAST_SHOW_PREFIX)) {
            final String showId = parentId.substring(PODCAST_SHOW_PREFIX.length());
            browseIo.execute(new Runnable() {
                @Override
                public void run() {
                    List<MediaBrowser.MediaItem> items = new ArrayList<>();
                    try {
                        MediaItem show = findSubscribedShow(showId);
                        if (show != null) {
                            addTracks(PodcastFeedClient.browseWithRssFallback(provider, show), items);
                        }
                    } catch (Exception ignored) {
                        items.clear();
                    }
                    result.sendResult(items);
                }
            });
            return;
        }
        List<MediaBrowser.MediaItem> items = new ArrayList<>();
        try {
            loadChildren(parentId, items);
        } catch (RuntimeException error) {
            // A car head unit must never see a crash: return what we have.
            items.clear();
        }
        result.sendResult(items);
    }

    private void loadChildren(String parentId, List<MediaBrowser.MediaItem> out) {
        if (parentId == null || ROOT_ID.equals(parentId)) {
            out.add(node(NODE_LIKED, "Liked songs", "Your liked tracks", true));
            out.add(node(NODE_RECENT, "Recently played", "Where you left off", true));
            out.add(node(NODE_DOWNLOADS, "Downloads", "Available offline", true));
            out.add(node(NODE_PLAYLISTS, "Playlists", "Playlists saved in this app", true));
            out.add(node(NODE_PODCASTS, "Podcasts",
                    "In-progress episodes and subscribed shows", true));
            for (MediaItem extra : providerChildren()) {
                if (extra != null) {
                    out.add(treeItem(extra));
                }
            }
            return;
        }
        if (NODE_LIKED.equals(parentId)) {
            addTracks(library.list(Library.LIKED), out);
            return;
        }
        if (NODE_RECENT.equals(parentId)) {
            addTracks(library.recent(20), out);
            return;
        }
        if (NODE_DOWNLOADS.equals(parentId)) {
            addTracks(new Downloads(this).all(), out);
            return;
        }
        if (NODE_PLAYLISTS.equals(parentId)) {
            for (MediaItem playlist : library.playlists()) {
                out.add(node(PLAYLIST_PREFIX + playlist.id, playlist.title,
                        library.playlistTracks(playlist.id).size() + " songs", true));
            }
            return;
        }
        if (NODE_PODCASTS.equals(parentId)) {
            List<EpisodeProgress.Entry> inProgress = new EpisodeProgress(this).inProgress();
            for (int i = 0; i < inProgress.size(); i++) {
                MediaItem ep = inProgress.get(i).toMediaItem();
                if (ep != null && ep.isPlayable()) {
                    out.add(treeItem(ep));
                }
            }
            List<MediaItem> shows = library.list(Library.PODCASTS);
            for (int i = 0; i < shows.size(); i++) {
                MediaItem show = shows.get(i);
                if (show != null && show.id != null && show.id.length() > 0) {
                    String subtitle = show.author != null && show.author.length() > 0
                            ? show.author : "Subscribed podcast";
                    out.add(node(PODCAST_SHOW_PREFIX + show.id, show.title, subtitle, true));
                }
            }
            return;
        }
        if (parentId.startsWith(PLAYLIST_PREFIX)) {
            addTracks(library.playlistTracks(parentId.substring(PLAYLIST_PREFIX.length())), out);
            return;
        }
        if (parentId.startsWith(PROVIDER_PREFIX)) {
            addTracks(browseProviderNode(parentId.substring(PROVIDER_PREFIX.length())), out);
        }
    }

    private MediaItem findSubscribedShow(String showId) {
        if (showId == null || showId.length() == 0) {
            return null;
        }
        List<MediaItem> shows = library.list(Library.PODCASTS);
        for (int i = 0; i < shows.size(); i++) {
            MediaItem show = shows.get(i);
            if (show != null && showId.equals(show.id)) {
                return show;
            }
        }
        MediaItem fallback = new MediaItem();
        fallback.kind = MediaItem.KIND_PODCAST;
        fallback.id = showId;
        return fallback;
    }

    private void addTracks(List<MediaItem> tracks, List<MediaBrowser.MediaItem> out) {
        if (tracks == null) {
            return;
        }
        for (MediaItem track : tracks) {
            if (track != null && track.isPlayable()) {
                out.add(treeItem(track));
            }
        }
    }

    /** A browsable folder node. */
    private MediaBrowser.MediaItem node(String id, String title, String subtitle,
                                        boolean browsable) {
        MediaDescription description = new MediaDescription.Builder()
                .setMediaId(id)
                .setTitle(title)
                .setSubtitle(subtitle)
                .build();
        return new MediaBrowser.MediaItem(description,
                browsable ? MediaBrowser.MediaItem.FLAG_BROWSABLE
                        : MediaBrowser.MediaItem.FLAG_PLAYABLE);
    }

    /** A playable leaf backed by a framework {@link MediaItem}. */
    private MediaBrowser.MediaItem treeItem(MediaItem item) {
        if (item.isPlayable() && item.identity().length() > 0) {
            BROWSED_PLAYABLES.put(item.identity(), item.copy());
        }
        MediaDescription.Builder description = new MediaDescription.Builder()
                .setMediaId(item.identity())
                .setTitle(item.title)
                .setSubtitle(item.author);
        if (item.durationSec > 0) {
            description.setExtras(durationExtras(item.durationSec * 1000L));
        }
        boolean browsable = item.isBrowsable();
        return new MediaBrowser.MediaItem(description.build(),
                browsable ? MediaBrowser.MediaItem.FLAG_BROWSABLE
                        : MediaBrowser.MediaItem.FLAG_PLAYABLE);
    }

    private static Bundle durationExtras(long durationMs) {
        Bundle extras = new Bundle();
        extras.putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs);
        return extras;
    }

    /** Turns a browsed id back into the queue the app would have played. */
    public List<MediaItem> queueFor(String mediaId) {
        if (mediaId != null && mediaId.startsWith(PLAYLIST_PREFIX)) {
            return library.playlistTracks(mediaId.substring(PLAYLIST_PREFIX.length()));
        }
        if (NODE_LIKED.equals(mediaId)) {
            return library.list(Library.LIKED);
        }
        if (NODE_DOWNLOADS.equals(mediaId)) {
            return new Downloads(this).all();
        }
        if (NODE_RECENT.equals(mediaId)) {
            return library.recent(20);
        }
        if (NODE_PODCASTS.equals(mediaId)) {
            List<MediaItem> episodes = new ArrayList<>();
            List<EpisodeProgress.Entry> entries = new EpisodeProgress(this).inProgress();
            for (int i = 0; i < entries.size(); i++) {
                MediaItem ep = entries.get(i).toMediaItem();
                if (ep != null && ep.isPlayable()) {
                    episodes.add(ep);
                }
            }
            return episodes;
        }
        List<MediaItem> providerItems = mediaId != null && mediaId.startsWith(PROVIDER_PREFIX)
                ? browseProviderNode(mediaId.substring(PROVIDER_PREFIX.length()))
                : new ArrayList<MediaItem>();
        return providerItems;
    }

    /** PendingIntent a car client can use to open the full app. */
    protected PendingIntent openAppIntent() {
        Intent intent = new Intent(this, com.soniq.base.ui.MusicActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(this, 7, intent, flags);
    }
}
