package com.soniq.base.data;

import android.util.Xml;

import com.soniq.base.model.MediaItem;
import com.soniq.base.model.StreamSource;
import com.soniq.base.provider.MusicProvider;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Provider-agnostic RSS 2.0 and Atom 1.0 podcast feed client and enclosure
 * resolver built on standard Android XML + HTTPS.
 *
 * <p>Powers direct RSS feed subscriptions on {@code PodcastsScreen} across all
 * Soniq apps and provides a reusable RSS parser/resolver for
 * {@link MusicProvider} implementations whose podcast directory returns public
 * feed URLs.
 */
public final class PodcastFeedClient {

    /** Parsed channel metadata and episode list from one RSS or Atom feed. */
    public static final class ParsedFeed {
        public final MediaItem show;
        public final List<MediaItem> episodes;

        ParsedFeed(MediaItem show, List<MediaItem> episodes) {
            this.show = show;
            this.episodes = episodes;
        }
    }

    private static final PodcastFeedClient SHARED = new PodcastFeedClient();

    private static final String USER_AGENT =
            "SoniqMusic/1.0 ( +https://github.com/mob5824m-wq/Soniq-Base )";
    private static final int CONNECT_TIMEOUT_MS = 14_000;
    private static final int READ_TIMEOUT_MS = 25_000;
    private static final int MAX_FEED_BYTES = 8 * 1024 * 1024;
    private static final int MAX_EPISODES = 100;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_REMEMBERED_TYPES = 250;

    private final Map<String, String> mimeByEpisode = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_REMEMBERED_TYPES;
                }
            });

    public static PodcastFeedClient shared() {
        return SHARED;
    }

    /**
     * Browses a collection or podcast show via {@code provider}, automatically
     * falling back to direct HTTPS RSS/Atom feed parsing when {@code item} is a
     * podcast show identified by an {@code https://} feed URL.
     */
    public static List<MediaItem> browseWithRssFallback(MusicProvider provider, MediaItem item)
            throws IOException {
        if (item == null) {
            throw new IOException("Nothing to browse.");
        }
        IOException providerFailure = null;
        if (provider != null) {
            try {
                List<MediaItem> results = provider.browse(item);
                if (results != null && (!results.isEmpty()
                        || !item.isPodcast()
                        || !PodcastFeed.isHttpsUrl(item.id))) {
                    return results;
                }
            } catch (IOException error) {
                if (!item.isPodcast() || !PodcastFeed.isHttpsUrl(item.id)) {
                    throw error;
                }
                providerFailure = error;
            }
        }
        if (item.isPodcast() && PodcastFeed.isHttpsUrl(item.id)) {
            try {
                return SHARED.episodes(item);
            } catch (IOException rssError) {
                if (providerFailure != null) {
                    rssError.addSuppressed(providerFailure);
                }
                throw rssError;
            }
        }
        if (providerFailure != null) {
            throw providerFailure;
        }
        return Collections.emptyList();
    }

    /**
     * Resolves a playable track or podcast episode via {@code provider},
     * falling back to direct HTTPS enclosure resolution for RSS episodes whose
     * {@code id} is an {@code https://} audio URL.
     */
    public static StreamSource resolveWithRssFallback(MusicProvider provider, MediaItem item)
            throws IOException {
        if (item == null) {
            throw new IOException("Nothing to play.");
        }
        IOException providerFailure = null;
        if (provider != null) {
            try {
                StreamSource source = provider.resolve(item);
                if (source != null && source.url != null && source.url.length() > 0) {
                    return source;
                }
            } catch (IOException error) {
                if (!item.isEpisode() || !PodcastFeed.isHttpsUrl(item.id)) {
                    throw error;
                }
                providerFailure = error;
            }
        }
        if (item.isEpisode() && PodcastFeed.isHttpsUrl(item.id)) {
            try {
                return SHARED.resolve(item);
            } catch (IOException rssError) {
                if (providerFailure != null) {
                    rssError.addSuppressed(providerFailure);
                }
                throw rssError;
            }
        }
        if (providerFailure != null) {
            throw providerFailure;
        }
        throw new IOException("Stream could not be resolved.");
    }

    /**
     * Fetches and validates a public HTTPS RSS/Atom podcast feed URL, returning
     * a subscribable {@link MediaItem#KIND_PODCAST} show item.
     */
    public MediaItem fetchShow(String rawFeedUrl) throws IOException {
        String feedUrl;
        try {
            feedUrl = PodcastFeed.validateHttpsFeedUrl(rawFeedUrl);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(invalid.getMessage(), invalid);
        }
        ParsedFeed parsed = parseXml(fetchBytes(feedUrl), feedUrl, null);
        if (parsed.episodes.isEmpty() && parsed.show.title.length() == 0) {
            throw new IOException("No podcast episodes were found at that feed URL.");
        }
        return parsed.show;
    }

    /** Lists the playable audio episodes of an HTTPS RSS/Atom podcast show. */
    public List<MediaItem> episodes(MediaItem show) throws IOException {
        if (show == null) {
            throw new IOException("Nothing to browse.");
        }
        String feedUrl = show.id == null ? "" : show.id.trim();
        if (!PodcastFeed.isHttpOrHttpsUrl(feedUrl)) {
            throw new IOException("This show has no public feed address.");
        }
        if (!PodcastFeed.isHttpsUrl(feedUrl)) {
            throw new IOException("This show's feed is served over plain HTTP, "
                    + "which this app does not allow.");
        }
        return parseXml(fetchBytes(feedUrl), feedUrl, show).episodes;
    }

    /** Resolves an HTTPS episode enclosure URL directly without proxying. */
    public StreamSource resolve(MediaItem episode) throws IOException {
        if (episode == null || episode.id == null || episode.id.trim().length() == 0) {
            throw new IOException("This episode has no audio file.");
        }
        String url = episode.id.trim();
        if (!PodcastFeed.isHttpOrHttpsUrl(url)) {
            throw new IOException("This episode has no audio file link.");
        }
        if (!PodcastFeed.isHttpsUrl(url)) {
            throw new IOException("This episode's audio is served over plain HTTP, "
                    + "which this app does not allow.");
        }
        StreamSource source = new StreamSource();
        source.url = url;
        String mime = mimeByEpisode.get(url);
        if (mime == null || mime.length() == 0) {
            mime = PodcastFeed.guessAudioMime(url);
        }
        source.mimeType = mime;
        source.hls = PodcastFeed.isHlsStream(url, mime);
        source.sourceLabel = "Podcast feed";
        return source;
    }

    /** Parses raw RSS 2.0 or Atom 1.0 XML bytes into show metadata + playable episodes. */
    public ParsedFeed parseXml(byte[] body, String feedUrl, MediaItem fallbackShow)
            throws IOException {
        if (body == null || body.length == 0) {
            throw new IOException("The podcast feed returned an empty response.");
        }
        List<MediaItem> episodes = new ArrayList<>();
        XmlPullParser parser = Xml.newPullParser();
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            parser.setInput(new ByteArrayInputStream(body), null);
            String channelTitle = "";
            String channelAuthor = "";
            String channelImage = "";
            Draft draft = null;
            String field = null;
            int depth = 0;
            int itemDepth = -1;
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    depth++;
                    String name = local(parser.getName());
                    if (("item".equals(name) || "entry".equals(name))
                            && draft == null && episodes.size() < MAX_EPISODES) {
                        draft = new Draft();
                        itemDepth = depth;
                        field = null;
                        event = parser.next();
                        continue;
                    }
                    if ("enclosure".equals(name) && draft != null) {
                        String url = attribute(parser, "url");
                        String type = attribute(parser, "type");
                        if (url.length() > 0 && draft.enclosure.length() == 0
                                && PodcastFeed.isSupportedEnclosureType(type, url)) {
                            draft.enclosure = url;
                            draft.enclosureType = type;
                        }
                        field = null;
                        event = parser.next();
                        continue;
                    }
                    if ("link".equals(name) && draft != null) {
                        // Atom feeds publish audio enclosures via <link rel="enclosure" href="…"/>.
                        String rel = attribute(parser, "rel");
                        String href = attribute(parser, "href");
                        String type = attribute(parser, "type");
                        if ("enclosure".equalsIgnoreCase(rel) && href.length() > 0
                                && draft.enclosure.length() == 0
                                && PodcastFeed.isSupportedEnclosureType(type, href)) {
                            draft.enclosure = href;
                            draft.enclosureType = type;
                        }
                        field = null;
                        event = parser.next();
                        continue;
                    }
                    if ("image".equals(name) || "logo".equals(name) || "icon".equals(name)) {
                        String href = attribute(parser, "href");
                        if (href.length() > 0) {
                            if (draft == null) {
                                if (channelImage.length() == 0) {
                                    channelImage = href;
                                }
                            } else if (draft.thumb.length() == 0) {
                                draft.thumb = href;
                            }
                            field = null;
                            event = parser.next();
                            continue;
                        }
                    }
                    field = name;
                } else if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT) {
                    if (field != null) {
                        String text = parser.getText();
                        if (text != null && text.trim().length() > 0) {
                            String trimmed = text.trim();
                            if (draft == null) {
                                if ("title".equals(field) && channelTitle.length() == 0) {
                                    channelTitle = trimmed;
                                } else if (("author".equals(field) || "name".equals(field)
                                        || "managingEditor".equals(field))
                                        && channelAuthor.length() == 0) {
                                    channelAuthor = trimmed;
                                } else if (("url".equals(field) || "logo".equals(field)
                                        || "icon".equals(field))
                                        && channelImage.length() == 0
                                        && PodcastFeed.isHttpOrHttpsUrl(trimmed)) {
                                    channelImage = trimmed;
                                }
                            } else {
                                applyField(draft, field, trimmed);
                            }
                        }
                        field = null;
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    String endName = local(parser.getName());
                    if (draft != null && depth == itemDepth
                            && ("item".equals(endName) || "entry".equals(endName))) {
                        MediaItem episode = toEpisode(draft, fallbackShow, channelTitle, channelImage);
                        if (episode != null) {
                            episodes.add(episode);
                        }
                        draft = null;
                        itemDepth = -1;
                    }
                    field = null;
                    depth--;
                }
                event = parser.next();
            }

            if (episodes.isEmpty() && channelTitle.length() == 0 && channelAuthor.length() == 0) {
                throw new IOException("This feed has no episodes this app can play.");
            }
            MediaItem show = new MediaItem();
            show.kind = MediaItem.KIND_PODCAST;
            show.id = feedUrl == null ? "" : feedUrl.trim();
            String fallbackTitle = fallbackShow != null && fallbackShow.title != null
                    ? fallbackShow.title : "";
            show.title = channelTitle.length() > 0 ? channelTitle
                    : (fallbackTitle.length() > 0 ? fallbackTitle : hostOf(show.id));
            String fallbackAuthor = fallbackShow != null && fallbackShow.author != null
                    ? fallbackShow.author : "";
            show.author = channelAuthor.length() > 0 ? channelAuthor : fallbackAuthor;
            String fallbackThumb = fallbackShow != null && fallbackShow.thumbnailUrl != null
                    ? fallbackShow.thumbnailUrl : "";
            show.thumbnailUrl = channelImage.length() > 0 ? channelImage : fallbackThumb;
            return new ParsedFeed(show, episodes);
        } catch (XmlPullParserException error) {
            throw new IOException("This show's feed is not readable XML.", error);
        } catch (RuntimeException error) {
            throw new IOException("This show's feed could not be read.", error);
        }
    }

    private static final class Draft {
        String title = "";
        String author = "";
        String guid = "";
        String date = "";
        String thumb = "";
        String enclosure = "";
        String enclosureType = "";
        long seconds = -1L;
    }

    private static void applyField(Draft draft, String field, String text) {
        if ("title".equals(field)) {
            if (draft.title.length() == 0) {
                draft.title = text;
            }
        } else if ("guid".equals(field) || "id".equals(field)) {
            if (draft.guid.length() == 0) {
                draft.guid = text;
            }
        } else if ("pubDate".equals(field) || "published".equals(field)
                || "updated".equals(field) || "date".equals(field)) {
            if (draft.date.length() == 0) {
                draft.date = text;
            }
        } else if ("duration".equals(field)) {
            if (draft.seconds < 0L) {
                draft.seconds = PodcastFeed.parseDurationSeconds(text);
            }
        } else if ("author".equals(field) || "creator".equals(field)) {
            if (draft.author.length() == 0) {
                draft.author = text;
            }
        } else if ("url".equals(field) && PodcastFeed.isHttpOrHttpsUrl(text)) {
            if (draft.thumb.length() == 0) {
                draft.thumb = text;
            }
        }
    }

    private MediaItem toEpisode(Draft draft, MediaItem show, String channelTitle,
                                String channelImage) {
        String id = draft.enclosure;
        if (id.length() == 0 && PodcastFeed.isHttpOrHttpsUrl(draft.guid)
                && PodcastFeed.guessAudioMime(draft.guid).length() > 0) {
            id = draft.guid;
        }
        if (id.length() == 0) {
            return null;
        }
        MediaItem episode = new MediaItem();
        episode.id = id;
        episode.kind = MediaItem.KIND_EPISODE;
        episode.title = draft.title.length() > 0 ? draft.title : "(untitled episode)";
        String showTitle = show != null && show.title != null ? show.title : "";
        episode.author = showTitle.length() > 0 ? showTitle
                : (channelTitle.length() > 0 ? channelTitle : draft.author);
        episode.date = PodcastFeed.formatPublishDate(draft.date);
        if (draft.seconds > 0L) {
            episode.setDurationSec(draft.seconds);
        }
        String showThumb = show != null && show.thumbnailUrl != null ? show.thumbnailUrl : "";
        episode.thumbnailUrl = draft.thumb.length() > 0 ? draft.thumb
                : (showThumb.length() > 0 ? showThumb : channelImage);
        if (draft.enclosureType.length() > 0) {
            mimeByEpisode.put(id, draft.enclosureType);
        }
        return episode;
    }

    private byte[] fetchBytes(String initialUrl) throws IOException {
        String currentUrl = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!PodcastFeed.isHttpsUrl(currentUrl)) {
                throw new IOException("This podcast feed redirected to plain HTTP, "
                        + "which this app does not allow.");
            }
            HttpURLConnection connection = null;
            InputStream input = null;
            try {
                URL url = URI.create(currentUrl).toURL();
                connection = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept",
                        "application/rss+xml, application/atom+xml, application/xml, text/xml, */*");
                connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9");

                int code = connection.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.trim().length() == 0) {
                        throw new IOException("Podcast feed returned an empty redirect.");
                    }
                    currentUrl = URI.create(currentUrl).resolve(location.trim()).toString();
                    continue;
                }
                boolean ok = code >= 200 && code < 300;
                input = ok ? connection.getInputStream() : connection.getErrorStream();
                byte[] body = readFully(input, MAX_FEED_BYTES);
                if (!ok) {
                    throw new IOException("HTTP " + code + " from " + hostOf(currentUrl));
                }
                return body;
            } finally {
                if (input != null) {
                    try {
                        input.close();
                    } catch (IOException ignored) {
                    }
                }
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw new IOException("Too many redirects while loading podcast feed.");
    }

    private static byte[] readFully(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[16 * 1024];
        int read;
        while ((read = input.read(chunk)) > 0) {
            buffer.write(chunk, 0, read);
            if (buffer.size() >= maxBytes) {
                break;
            }
        }
        return buffer.toByteArray();
    }

    private static String local(String name) {
        if (name == null) {
            return "";
        }
        int colon = name.lastIndexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static String attribute(XmlPullParser parser, String name) {
        String value = parser.getAttributeValue(null, name);
        if (value == null && name.length() > 0) {
            for (int i = 0; i < parser.getAttributeCount(); i++) {
                String candidate = local(parser.getAttributeName(i));
                if (name.equalsIgnoreCase(candidate)) {
                    String found = parser.getAttributeValue(i);
                    return found == null ? "" : found.trim();
                }
            }
            return "";
        }
        return value == null ? "" : value.trim();
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (RuntimeException ignored) {
            return url;
        }
    }
}
