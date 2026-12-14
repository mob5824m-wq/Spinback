package com.soniq.base.data;

import org.junit.Assert;
import org.junit.Test;

public final class PodcastFeedTest {

    @Test
    public void parsesSecondsMmSsAndHhMmSsDurations() {
        Assert.assertEquals(3600L, PodcastFeed.parseDurationSeconds("3600"));
        Assert.assertEquals(2525L, PodcastFeed.parseDurationSeconds("42:05"));
        Assert.assertEquals(3723L, PodcastFeed.parseDurationSeconds("01:02:03"));
        Assert.assertEquals(1800L, PodcastFeed.parseDurationSeconds("1800.5"));
        // Single integer > 24h treated as milliseconds.
        Assert.assertEquals(2400L, PodcastFeed.parseDurationSeconds("2400000"));
        Assert.assertEquals(-1L, PodcastFeed.parseDurationSeconds(""));
        Assert.assertEquals(-1L, PodcastFeed.parseDurationSeconds(null));
        Assert.assertEquals(-1L, PodcastFeed.parseDurationSeconds("not-a-duration"));
    }

    @Test
    public void formatsRfc822AndIso8601PublishDates() {
        Assert.assertEquals("Nov 24, 2026",
                PodcastFeed.formatPublishDate("Tue, 24 Nov 2026 12:00:00 +0000"));
        Assert.assertEquals("Nov 24, 2026",
                PodcastFeed.formatPublishDate("2026-11-24T15:30:00Z"));
        Assert.assertEquals("Nov 24, 2026",
                PodcastFeed.formatPublishDate("2026-11-24T15:30:00+00:00"));
        Assert.assertEquals("Nov 24, 2026",
                PodcastFeed.formatPublishDate("2026-11-24"));
        Assert.assertEquals("", PodcastFeed.formatPublishDate("yesterday"));
        Assert.assertEquals("", PodcastFeed.formatPublishDate(null));
    }

    @Test
    public void guessesAudioMimeAndDetectsHls() {
        Assert.assertEquals("audio/mpeg",
                PodcastFeed.guessAudioMime("https://cdn.example.com/ep1.mp3?token=abc"));
        Assert.assertEquals("audio/mp4",
                PodcastFeed.guessAudioMime("https://cdn.example.com/ep1.m4a#t=10"));
        Assert.assertEquals("audio/ogg",
                PodcastFeed.guessAudioMime("https://cdn.example.com/ep1.opus"));
        Assert.assertEquals("application/vnd.apple.mpegurl",
                PodcastFeed.guessAudioMime("https://cdn.example.com/live.m3u8"));
        Assert.assertTrue(PodcastFeed.isHlsStream("https://cdn.example.com/ep.m3u8", ""));
        Assert.assertTrue(PodcastFeed.isHlsStream("https://cdn.example.com/stream",
                "application/x-mpegURL"));
        Assert.assertFalse(PodcastFeed.isHlsStream("https://cdn.example.com/ep.mp3", "audio/mpeg"));
    }

    @Test
    public void validatesAndNormalisesHttpsFeedUrls() {
        Assert.assertEquals("https://feeds.example.com/podcast.xml",
                PodcastFeed.validateHttpsFeedUrl("https://feeds.example.com/podcast.xml"));
        Assert.assertEquals("https://feeds.example.com/podcast.xml",
                PodcastFeed.validateHttpsFeedUrl("feeds.example.com/podcast.xml"));
        Assert.assertEquals("https://feeds.example.com/podcast.xml",
                PodcastFeed.validateHttpsFeedUrl("feed://feeds.example.com/podcast.xml"));
        Assert.assertEquals("https://feeds.example.com/podcast.xml",
                PodcastFeed.validateHttpsFeedUrl("itpc://feeds.example.com/podcast.xml"));
    }

    @Test
    public void rejectsCleartextOrMalformedFeedUrls() {
        try {
            PodcastFeed.validateHttpsFeedUrl("http://feeds.example.com/podcast.xml");
            Assert.fail("Expected plain HTTP feed URL to be rejected");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("HTTP"));
        }
        try {
            PodcastFeed.validateHttpsFeedUrl("   ");
            Assert.fail("Expected empty feed URL to be rejected");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().length() > 0);
        }
        try {
            PodcastFeed.validateHttpsFeedUrl("not a url");
            Assert.fail("Expected malformed feed URL to be rejected");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().length() > 0);
        }
    }

    @Test
    public void filtersNonAudioEnclosures() {
        Assert.assertTrue(PodcastFeed.isSupportedEnclosureType("audio/mpeg", "https://x/ep.mp3"));
        Assert.assertTrue(PodcastFeed.isSupportedEnclosureType("", "https://x/ep"));
        Assert.assertFalse(PodcastFeed.isSupportedEnclosureType("application/pdf", "https://x/notes.pdf"));
        Assert.assertFalse(PodcastFeed.isSupportedEnclosureType("video/mp4", "https://x/video.mp4"));
    }
}
