package com.spinback.gplaymusic;

import com.soniq.base.data.PodcastFeed;
import com.soniq.base.data.PodcastFeedClient;
import com.soniq.base.model.MediaItem;
import com.soniq.base.model.StreamSource;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Public podcasts with no account, no API key and no sign-in.
 *
 * <p>Combines Apple's public iTunes podcast directory (for keyword search and
 * the top-podcasts chart) with the framework's built-in RSS/Atom reader
 * ({@link PodcastFeedClient}) for episode lists and direct {@code <enclosure>}
 * streaming.
 */
public final class PublicPodcastsApi {

    /** iTunes Search: {@code ?media=podcast&entity=podcast&term=…}. */
    public static final String SEARCH_ENDPOINT = "https://itunes.apple.com/search";
    /** iTunes Lookup, used to turn chart ids into feed addresses. */
    public static final String LOOKUP_ENDPOINT = "https://itunes.apple.com/lookup";
    /** Apple's public "top podcasts" chart (no key, no account). */
    public static final String TOP_CHART_ENDPOINT =
            "https://rss.applemarketingtools.com/api/v2/us/podcasts/top/25/podcasts.json";

    /** Used when the listener opens the Podcasts chip with an empty query. */
    public static final String DISCOVER_TERM = "podcasts";

    private static final String DISPLAY_SOURCE = "Apple Podcasts";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) Spinback/1.0";
    private static final int CONNECT_TIMEOUT_MS = 14000;
    private static final int READ_TIMEOUT_MS = 25000;
    private static final int MAX_JSON_BYTES = 4 * 1024 * 1024;

    private final PodcastFeedClient feeds = PodcastFeedClient.shared();

    /** The podcast catalogue's display name, e.g. for the Podcasts tab subtitle. */
    public String displaySource() {
        return DISPLAY_SOURCE;
    }

    /* ------------------------------------------------------------- discovery */

    /** Shows matching a keyword, newest iTunes ranking first. */
    public List<MediaItem> searchShows(String term, int limit) throws IOException {
        String query = term == null ? "" : term.trim();
        if (query.length() == 0) {
            query = DISCOVER_TERM;
        }
        int cap = Math.max(1, Math.min(limit, 50));
        String url = SEARCH_ENDPOINT
                + "?media=podcast&entity=podcast&limit=" + cap
                + "&term=" + URLEncoder.encode(query, "UTF-8");
        JSONObject root = json(getBytes(url, MAX_JSON_BYTES));
        return showsFrom(root.optJSONArray("results"));
    }

    /**
     * Apple's public top-podcasts chart, resolved to feed addresses so every
     * show can be opened. Falls back to a keyword search if the chart is
     * unavailable, and only throws when both attempts fail.
     */
    public List<MediaItem> featuredShows() throws IOException {
        IOException chartFailure = null;
        try {
            List<MediaItem> chart = chartShows();
            if (!chart.isEmpty()) {
                return chart;
            }
        } catch (IOException error) {
            chartFailure = error;
        }
        try {
            return searchShows(DISCOVER_TERM, 25);
        } catch (IOException error) {
            if (chartFailure != null) {
                error.addSuppressed(chartFailure);
            }
            throw error;
        }
    }

    private List<MediaItem> chartShows() throws IOException {
        JSONObject root = json(getBytes(TOP_CHART_ENDPOINT, MAX_JSON_BYTES));
        JSONObject feed = root.optJSONObject("feed");
        JSONArray entries = feed == null ? null : feed.optJSONArray("results");
        if (entries == null || entries.length() == 0) {
            throw new IOException("The podcast chart was empty.");
        }
        StringBuilder ids = new StringBuilder();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            String id = entry == null ? "" : entry.optString("id", "").trim();
            if (id.length() == 0 || !isDigits(id)) {
                continue;
            }
            if (ids.length() > 0) {
                ids.append(',');
            }
            ids.append(id);
        }
        if (ids.length() == 0) {
            throw new IOException("The podcast chart had no show ids.");
        }
        String url = LOOKUP_ENDPOINT + "?entity=podcast&id=" + ids;
        return showsFrom(json(getBytes(url, MAX_JSON_BYTES)).optJSONArray("results"));
    }

    /** Turns iTunes show records into browsable {@link MediaItem#KIND_PODCAST} items. */
    private List<MediaItem> showsFrom(JSONArray results) {
        List<MediaItem> shows = new ArrayList<>();
        if (results == null) {
            return shows;
        }
        for (int i = 0; i < results.length(); i++) {
            JSONObject record = results.optJSONObject(i);
            if (record == null) {
                continue;
            }
            String feedUrl = record.optString("feedUrl", "").trim();
            String title = firstOf(record, "collectionName", "trackName");
            if (feedUrl.length() == 0 || !PodcastFeed.isHttpOrHttpsUrl(feedUrl)
                    || title.length() == 0) {
                continue;
            }
            MediaItem show = new MediaItem();
            show.id = feedUrl;
            show.kind = MediaItem.KIND_PODCAST;
            show.title = title;
            show.author = firstOf(record, "artistName", "collectionCensoredName");
            show.thumbnailUrl = firstOf(record, "artworkUrl600", "artworkUrl100", "artworkUrl60");
            shows.add(show);
        }
        return shows;
    }

    /* -------------------------------------------------------------- episodes */

    /** The episodes in a show's public RSS/Atom feed, parsed by {@link PodcastFeedClient}. */
    public List<MediaItem> episodes(MediaItem show) throws IOException {
        return feeds.episodes(show);
    }

    /** Streams an episode's enclosure URL directly; nothing is proxied. */
    public StreamSource resolve(MediaItem episode) throws IOException {
        return feeds.resolve(episode);
    }

    /* --------------------------------------------------------------- helpers */

    private JSONObject json(byte[] body) throws IOException {
        if (body == null || body.length == 0) {
            throw new IOException("The podcast directory returned an empty response.");
        }
        try {
            return new JSONObject(new String(body, "UTF-8"));
        } catch (Exception error) {
            throw new IOException("The podcast directory returned unexpected data.", error);
        }
    }

    private static String firstOf(JSONObject record, String... keys) {
        for (String key : keys) {
            String value = record.optString(key, "").trim();
            if (value.length() > 0) {
                return value;
            }
        }
        return "";
    }

    private static boolean isDigits(String value) {
        if (value == null || value.length() == 0) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /* ------------------------------------------------------------------ HTTP */

    private byte[] getBytes(String url, int maxBytes) throws IOException {
        if (url == null || url.length() == 0) {
            throw new IOException("Empty request URL");
        }
        HttpURLConnection connection = null;
        InputStream input = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", "application/json, */*");
            connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9");

            int code = connection.getResponseCode();
            boolean ok = code >= 200 && code < 400;
            input = ok ? connection.getInputStream() : connection.getErrorStream();
            byte[] body = readFully(input, Math.max(1024, maxBytes));
            if (!ok) {
                throw new IOException("HTTP " + code + " from " + hostOf(url));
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

    private static byte[] readFully(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[16384];
        int read;
        while ((read = input.read(chunk)) > 0) {
            buffer.write(chunk, 0, read);
            if (buffer.size() >= maxBytes) {
                break;
            }
        }
        return buffer.toByteArray();
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception ignored) {
            return url;
        }
    }
}
