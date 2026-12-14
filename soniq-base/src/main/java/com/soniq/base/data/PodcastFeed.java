package com.soniq.base.data;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Pure helpers for open RSS 2.0 / Atom podcast feeds: duration strings
 * ({@code <itunes:duration>}), RFC-822 / ISO-8601 publish dates, enclosure
 * audio MIME detection and HTTPS URL validation.
 *
 * <p>Kept free of Android and XML/JSON classes so every rule is unit-tested on
 * the JVM.
 */
public final class PodcastFeed {

    private static final String[] DATE_PATTERNS = {
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, d MMM yyyy HH:mm:ss Z",
            "EEE, d MMM yyyy HH:mm:ss zzz",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd"
    };

    private PodcastFeed() {
    }

    /** True for a non-empty {@code https://} URL. */
    public static boolean isHttpsUrl(String url) {
        if (url == null) {
            return false;
        }
        String trimmed = url.trim();
        return trimmed.length() > "https://".length()
                && trimmed.toLowerCase(Locale.US).startsWith("https://");
    }

    /** True for {@code http://} or {@code https://}. */
    public static boolean isHttpOrHttpsUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.US);
        return lower.startsWith("https://") || lower.startsWith("http://");
    }

    /**
     * Normalises a user-entered podcast RSS feed URL. Adds {@code https://}
     * when the listener omitted a scheme (e.g. {@code "feeds.example.com/show.xml"}),
     * rejects plain {@code http://} with a clear explanation, and rejects
     * non-URL inputs.
     *
     * @throws IllegalArgumentException with a user-readable message when invalid
     */
    public static String validateHttpsFeedUrl(String raw) {
        if (raw == null || raw.trim().length() == 0) {
            throw new IllegalArgumentException("Enter a podcast RSS feed URL.");
        }
        String value = raw.trim();
        String lower = value.toLowerCase(Locale.US);
        if (lower.startsWith("http://")) {
            throw new IllegalArgumentException(
                    "This podcast feed uses plain HTTP; use an https:// feed URL.");
        }
        if (lower.startsWith("feed://")) {
            value = "https://" + value.substring("feed://".length());
            lower = value.toLowerCase(Locale.US);
        } else if (lower.startsWith("itpc://")) {
            value = "https://" + value.substring("itpc://".length());
            lower = value.toLowerCase(Locale.US);
        } else if (!lower.contains("://")) {
            value = "https://" + value;
            lower = value.toLowerCase(Locale.US);
        }
        if (!lower.startsWith("https://")) {
            throw new IllegalArgumentException("Unsupported feed URL scheme.");
        }
        String rest = value.substring("https://".length());
        int slash = rest.indexOf('/');
        String host = slash >= 0 ? rest.substring(0, slash) : rest;
        if (host.length() == 0 || host.indexOf('.') < 0 || host.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("That does not look like a valid podcast feed URL.");
        }
        return value;
    }

    /**
     * Parses an {@code <itunes:duration>} value ({@code "3600"},
     * {@code "42:05"}, {@code "01:02:03"}, or millisecond values > 24 h) into
     * whole seconds, or {@code -1} when missing/unparseable.
     */
    public static long parseDurationSeconds(String raw) {
        if (raw == null) {
            return -1L;
        }
        String value = raw.trim();
        if (value.length() == 0) {
            return -1L;
        }
        long total = 0L;
        int parts = 0;
        String[] chunks = value.split(":");
        if (chunks.length > 3) {
            return -1L;
        }
        for (int i = 0; i < chunks.length; i++) {
            String token = chunks[i].trim();
            int dot = token.indexOf('.');
            if (dot > 0) {
                token = token.substring(0, dot);
            }
            if (token.length() == 0) {
                return -1L;
            }
            try {
                total = total * 60L + Long.parseLong(token);
            } catch (NumberFormatException error) {
                return -1L;
            }
            parts++;
        }
        if (parts == 0) {
            return -1L;
        }
        if (parts == 1 && total > 86400L) {
            // Single large integers in some feeds are milliseconds rather than seconds.
            total = total / 1000L;
        }
        return total > 0L ? total : -1L;
    }

    /** Formats common RSS/Atom publish date strings as {@code "MMM d, yyyy"}, or {@code ""}. */
    public static String formatPublishDate(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if (value.length() == 0) {
            return "";
        }
        // Normalise ISO-8601 "+00:00" / "-05:00" timezone colon for SimpleDateFormat Z.
        String candidate = normalizeIsoOffset(value);
        for (int i = 0; i < DATE_PATTERNS.length; i++) {
            SimpleDateFormat input = new SimpleDateFormat(DATE_PATTERNS[i], Locale.US);
            input.setLenient(true);
            ParsePosition position = new ParsePosition(0);
            Date parsed = input.parse(candidate, position);
            if (parsed != null && position.getIndex() >= candidate.length() - 1) {
                return new SimpleDateFormat("MMM d, yyyy", Locale.US).format(parsed);
            }
        }
        return "";
    }

    /** Infers an audio MIME type from an enclosure URL path when the feed omits {@code type}. */
    public static String guessAudioMime(String url) {
        if (url == null) {
            return "";
        }
        String lower = url.trim().toLowerCase(Locale.US);
        int query = lower.indexOf('?');
        if (query >= 0) {
            lower = lower.substring(0, query);
        }
        int fragment = lower.indexOf('#');
        if (fragment >= 0) {
            lower = lower.substring(0, fragment);
        }
        if (lower.endsWith(".m4a") || lower.endsWith(".mp4") || lower.endsWith(".m4b")) {
            return "audio/mp4";
        }
        if (lower.endsWith(".aac")) {
            return "audio/aac";
        }
        if (lower.endsWith(".ogg") || lower.endsWith(".opus") || lower.endsWith(".oga")) {
            return "audio/ogg";
        }
        if (lower.endsWith(".wav")) {
            return "audio/wav";
        }
        if (lower.endsWith(".m3u8")) {
            return "application/vnd.apple.mpegurl";
        }
        if (lower.endsWith(".mp3")) {
            return "audio/mpeg";
        }
        return "";
    }

    /** True when the enclosure MIME or URL indicates an HLS playlist ({@code .m3u8}). */
    public static boolean isHlsStream(String url, String mimeType) {
        String lowerMime = mimeType == null ? "" : mimeType.toLowerCase(Locale.US);
        String lowerUrl = url == null ? "" : url.toLowerCase(Locale.US);
        return lowerMime.contains("mpegurl") || lowerUrl.contains(".m3u8");
    }

    /** True when an Atom/RSS enclosure MIME type is playable audio (or unspecified). */
    public static boolean isSupportedEnclosureType(String mimeType, String url) {
        String clean = mimeType == null ? "" : mimeType.trim().toLowerCase(Locale.US);
        if (clean.length() == 0) {
            return true;
        }
        if (clean.startsWith("audio/") || clean.contains("mpegurl")
                || "application/ogg".equals(clean)
                || "application/octet-stream".equals(clean)) {
            return true;
        }
        if (clean.startsWith("video/") || clean.startsWith("application/pdf")
                || clean.startsWith("image/") || clean.startsWith("text/html")) {
            return false;
        }
        return true;
    }

    private static String normalizeIsoOffset(String value) {
        int len = value.length();
        if (len >= 25 && value.indexOf('T') >= 0
                && value.charAt(len - 3) == ':'
                && (value.charAt(len - 6) == '+' || value.charAt(len - 6) == '-')) {
            return value.substring(0, len - 3) + value.substring(len - 2);
        }
        return value;
    }
}
