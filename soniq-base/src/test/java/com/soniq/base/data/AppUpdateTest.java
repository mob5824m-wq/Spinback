package com.soniq.base.data;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class AppUpdateTest {

    @Test
    public void extractsGithubSlugFromSlugsRemotesAndUrls() {
        Assert.assertEquals("mob5824m-wq/Soniq-Base-Android",
                AppUpdate.extractGithubSlug("mob5824m-wq/Soniq-Base-Android"));
        Assert.assertEquals("mob5824m-wq/Soniq-Base-Android",
                AppUpdate.extractGithubSlug("https://github.com/mob5824m-wq/Soniq-Base-Android.git"));
        Assert.assertEquals("mob5824m-wq/Soniq-Base-Android",
                AppUpdate.extractGithubSlug("git@github.com:mob5824m-wq/Soniq-Base-Android.git"));
        Assert.assertEquals("mob5824m-wq/Soniq-Base-Android",
                AppUpdate.extractGithubSlug("ssh://git@github.com/mob5824m-wq/Soniq-Base-Android.git"));
        Assert.assertEquals("mob5824m-wq/My-App",
                AppUpdate.extractGithubSlug("https://api.github.com/repos/mob5824m-wq/My-App/releases/latest"));
        Assert.assertEquals("mob5824m-wq/My-App",
                AppUpdate.extractGithubSlug("https://github.com/mob5824m-wq/My-App/releases"));
    }

    @Test
    public void rejectsMalformedOrCleartextEndpoints() {
        Assert.assertEquals("", AppUpdate.extractGithubSlug(null));
        Assert.assertEquals("", AppUpdate.extractGithubSlug("   "));
        Assert.assertEquals("", AppUpdate.extractGithubSlug("just-one-segment"));
        Assert.assertEquals("", AppUpdate.extractGithubSlug("a/b/c"));
        Assert.assertEquals("", AppUpdate.extractGithubSlug("../etc"));
        Assert.assertEquals("", AppUpdate.latestReleaseApiUrl("http://github.com/owner/repo"));
        Assert.assertEquals("", AppUpdate.latestReleaseApiUrl("http://example.com/releases.json"));
    }

    @Test
    public void buildsLatestReleaseApiAndFallbackUrls() {
        Assert.assertEquals("https://api.github.com/repos/owner/music-app/releases/latest",
                AppUpdate.latestReleaseApiUrl("owner/music-app"));
        Assert.assertEquals("https://api.github.com/repos/owner/music-app/releases/latest",
                AppUpdate.latestReleaseApiUrl("git@github.com:owner/music-app.git"));
        Assert.assertEquals("https://github.com/owner/music-app/releases/latest",
                AppUpdate.releasePageFallbackUrl("owner/music-app"));
        Assert.assertEquals("https://updates.example.com/api/releases/latest",
                AppUpdate.latestReleaseApiUrl("https://updates.example.com/api/releases/latest"));
    }

    @Test
    public void requiresUpdateWhenRemoteStableReleaseIsNewer() {
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.1.0", "v0.2.0"));
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.1.0", "0.1.1"));
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.9.9", "v1.0.0"));
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.0.0-SNAPSHOT", "v0.1.0"));
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.1.0-SNAPSHOT", "v0.2.0"));
    }

    @Test
    public void doesNotDowngradeEqualOrPostTagSnapshotBuilds() {
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.2.0", "v0.2.0"));
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.2.0", "v0.1.9"));
        // Soniq stamps commits after tag v0.2.0 as 0.2.0-SNAPSHOT: must not loop on v0.2.0.
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.2.0-SNAPSHOT", "v0.2.0"));
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.1.1-test.1-SNAPSHOT", "v0.1.0"));
    }

    @Test
    public void finalReleaseSupersedesSameVersionPrerelease() {
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.2.0-rc.1", "v0.2.0"));
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.1.1-test.1", "v0.1.1"));
        Assert.assertTrue(AppUpdate.isUpdateRequired("0.1.1-test.1-SNAPSHOT", "v0.1.1"));
    }

    @Test
    public void remotePrereleaseOrUnknownVersionIsNeverForced() {
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.1.0", "v0.2.0-rc.1"));
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.1.0", "v0.1.1-test.1"));
        Assert.assertFalse(AppUpdate.isUpdateRequired("Unknown", "v0.2.0"));
        Assert.assertFalse(AppUpdate.isUpdateRequired("", "v0.2.0"));
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.1.0", ""));
        Assert.assertFalse(AppUpdate.isUpdateRequired("0.1.0", "v0.0.0"));
    }

    @Test
    public void selectsReleaseApkAndSkipsAarsJarsAndUnsigned() {
        List<AppUpdate.AssetCandidate> assets = Arrays.asList(
                new AppUpdate.AssetCandidate("soniq-base-0.2.0-release.aar",
                        "https://github.com/o/r/releases/download/v0.2.0/soniq-base-0.2.0-release.aar", 200_000L),
                new AppUpdate.AssetCandidate("soniq-base-0.2.0-sources.jar",
                        "https://github.com/o/r/releases/download/v0.2.0/soniq-base-0.2.0-sources.jar", 90_000L),
                new AppUpdate.AssetCandidate("soniq-music-app-0.2.0-release-unsigned.apk",
                        "https://github.com/o/r/releases/download/v0.2.0/unsigned.apk", 4_000_000L),
                new AppUpdate.AssetCandidate("soniq-music-app-0.2.0-debug.apk",
                        "https://github.com/o/r/releases/download/v0.2.0/debug.apk", 5_000_000L),
                new AppUpdate.AssetCandidate("soniq-music-app-0.2.0-release.apk",
                        "https://github.com/o/r/releases/download/v0.2.0/release.apk", 4_200_000L)
        );
        AppUpdate.AssetCandidate chosen = AppUpdate.selectBestApk(assets, new String[]{"arm64-v8a"});
        Assert.assertNotNull(chosen);
        Assert.assertEquals("soniq-music-app-0.2.0-release.apk", chosen.name);
        Assert.assertEquals(4_200_000L, chosen.sizeBytes);
    }

    @Test
    public void selectsMatchingDeviceAbiAndSkipsIncompatibleAbis() {
        List<AppUpdate.AssetCandidate> assets = new ArrayList<>();
        assets.add(new AppUpdate.AssetCandidate("app-x86_64-release.apk",
                "https://github.com/o/r/releases/download/v1.0.0/x86_64.apk", 3_000_000L));
        assets.add(new AppUpdate.AssetCandidate("app-armeabi-v7a-release.apk",
                "https://github.com/o/r/releases/download/v1.0.0/arm32.apk", 3_100_000L));
        assets.add(new AppUpdate.AssetCandidate("app-arm64-v8a-release.apk",
                "https://github.com/o/r/releases/download/v1.0.0/arm64.apk", 3_200_000L));

        AppUpdate.AssetCandidate arm64Choice = AppUpdate.selectBestApk(
                assets, new String[]{"arm64-v8a", "armeabi-v7a"});
        Assert.assertNotNull(arm64Choice);
        Assert.assertEquals("app-arm64-v8a-release.apk", arm64Choice.name);

        // Device only supports 32-bit x86: must not pick x86_64 or ARM builds.
        Assert.assertNull(AppUpdate.selectBestApk(assets, new String[]{"x86"}));
        Assert.assertNull(AppUpdate.selectBestApk(Collections.<AppUpdate.AssetCandidate>emptyList(),
                new String[]{"arm64-v8a"}));
    }

    @Test
    public void validatesZipApkHeaderAndSafeFileNames() {
        Assert.assertTrue(AppUpdate.isValidApkHeader(new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00}, 5));
        Assert.assertFalse(AppUpdate.isValidApkHeader(new byte[]{'<', 'h', 't', 'm', 'l'}, 5));
        Assert.assertFalse(AppUpdate.isValidApkHeader(new byte[]{0x50, 0x4B, 0x03, 0x04}, 3));
        Assert.assertEquals("soniq-update-0.2.0.apk", AppUpdate.safeApkFileName("v0.2.0"));
        Assert.assertFalse(AppUpdate.safeApkFileName("1.0/../../bad").contains("/"));
        Assert.assertFalse(AppUpdate.safeApkFileName("1.0..2").contains(".."));
    }

    @Test
    public void summarizesMarkdownReleaseNotes() {
        String notes = "### Added\r\n- Automatic updates\r\n\r\n\r\n### Fixed\r\n- Crash on startup";
        String summary = AppUpdate.summarizeNotes(notes, 200);
        Assert.assertTrue(summary.contains("Added"));
        Assert.assertTrue(summary.contains("- Automatic updates"));
        Assert.assertFalse(summary.contains("###"));
        Assert.assertEquals("Short…", AppUpdate.summarizeNotes("Short notes here", 6));
    }
}
