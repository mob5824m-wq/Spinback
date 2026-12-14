package com.soniq.base.data;

import java.util.List;
import java.util.Locale;

/**
 * Pure model and decision rules for mandatory automatic APK updates from GitHub
 * Releases. Kept free of Android and {@code org.json} classes so every version,
 * repository-slug, ABI-selection and APK-validation rule is unit-tested on the
 * JVM.
 */
public final class AppUpdate {

    private static final String[] KNOWN_ABIS = {
            "arm64-v8a", "armeabi-v7a", "x86_64", "x86"
    };

    /** One release asset advertised by the GitHub Releases API. */
    public static final class AssetCandidate {
        public final String name;
        public final String downloadUrl;
        public final long sizeBytes;

        public AssetCandidate(String name, String downloadUrl, long sizeBytes) {
            this.name = name == null ? "" : name.trim();
            this.downloadUrl = downloadUrl == null ? "" : downloadUrl.trim();
            this.sizeBytes = Math.max(0L, sizeBytes);
        }
    }

    public final String version;
    public final String tagName;
    public final String apkName;
    public final String downloadUrl;
    public final String releasePageUrl;
    public final long sizeBytes;
    public final String releaseNotes;

    public AppUpdate(String version, String tagName, String apkName,
                     String downloadUrl, String releasePageUrl,
                     long sizeBytes, String releaseNotes) {
        this.version = normalizeVersion(version);
        this.tagName = tagName == null ? "" : tagName.trim();
        this.apkName = apkName == null ? "" : apkName.trim();
        this.downloadUrl = isHttpsUrl(downloadUrl) ? downloadUrl.trim() : "";
        this.releasePageUrl = isHttpsUrl(releasePageUrl) ? releasePageUrl.trim() : "";
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.releaseNotes = releaseNotes == null ? "" : releaseNotes.trim();
    }

    /** True when the release carries a direct HTTPS APK asset to download. */
    public boolean hasApkDownload() {
        return downloadUrl.length() > 0;
    }

    /**
     * Extracts {@code "owner/repo"} from a bare slug, a GitHub web URL, a
     * {@code .git} remote (HTTPS or SSH) or a GitHub Releases API URL. Returns
     * {@code ""} when the input does not name a valid GitHub repository.
     */
    public static String extractGithubSlug(String repoOrUrl) {
        if (repoOrUrl == null) {
            return "";
        }
        String value = repoOrUrl.trim();
        if (value.length() == 0) {
            return "";
        }
        String candidate = "";
        String lower = value.toLowerCase(Locale.US);
        if (lower.startsWith("https://api.github.com/repos/")) {
            candidate = firstTwoSegments(value.substring("https://api.github.com/repos/".length()));
        } else if (lower.startsWith("https://github.com/")) {
            candidate = firstTwoSegments(value.substring("https://github.com/".length()));
        } else if (lower.startsWith("git@github.com:")) {
            candidate = firstTwoSegments(value.substring("git@github.com:".length()));
        } else if (lower.startsWith("ssh://git@github.com/")) {
            candidate = firstTwoSegments(value.substring("ssh://git@github.com/".length()));
        } else if (value.indexOf("://") < 0 && value.indexOf('@') < 0) {
            candidate = exactTwoSegments(value);
        }
        if (candidate.length() == 0) {
            return "";
        }
        int slash = candidate.indexOf('/');
        String owner = candidate.substring(0, slash);
        String repo = stripGitSuffix(candidate.substring(slash + 1));
        if (!isValidSlugPart(owner) || !isValidSlugPart(repo)) {
            return "";
        }
        return owner + "/" + repo;
    }

    /**
     * Resolves a repository slug, git remote or HTTPS endpoint into the
     * {@code releases/latest} JSON API URL. Plain {@code http://} is always
     * rejected.
     */
    public static String latestReleaseApiUrl(String repoOrUrl) {
        if (repoOrUrl == null) {
            return "";
        }
        String trimmed = repoOrUrl.trim();
        if (trimmed.length() == 0) {
            return "";
        }
        String slug = extractGithubSlug(trimmed);
        if (slug.length() > 0) {
            return "https://api.github.com/repos/" + slug + "/releases/latest";
        }
        if (isHttpsUrl(trimmed)) {
            return trimmed;
        }
        return "";
    }

    /** Human-facing GitHub Releases page for a configured repository, or {@code ""}. */
    public static String releasePageFallbackUrl(String repoOrUrl) {
        String slug = extractGithubSlug(repoOrUrl);
        return slug.length() > 0 ? "https://github.com/" + slug + "/releases/latest" : "";
    }

    /**
     * Strips a leading {@code v}/{@code V} prefix from a SemVer string
     * ({@code "v0.2.0"} → {@code "0.2.0"}). Returns {@code ""} if the value
     * does not start with a numeric version segment.
     */
    public static String normalizeVersion(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if (value.length() >= 2
                && (value.charAt(0) == 'v' || value.charAt(0) == 'V')
                && Character.isDigit(value.charAt(1))) {
            value = value.substring(1);
        }
        if (value.length() == 0 || !Character.isDigit(value.charAt(0))) {
            return "";
        }
        return value;
    }

    /**
     * Decides whether an installed app version must update to {@code remoteTagOrVersion}.
     *
     * <p>Soniq's tag-derived versioning (root {@code build.gradle.kts}) stamps
     * a tagged release commit as {@code X.Y.Z}, commits <i>after</i> that tag
     * as {@code X.Y.Z-SNAPSHOT}, and an untagged repo as {@code 0.0.0-SNAPSHOT}:
     * <ul>
     *   <li>{@code 0.1.0} installed vs {@code v0.2.0} remote → update required.</li>
     *   <li>{@code 0.1.0-SNAPSHOT} installed (commits after {@code v0.1.0}) vs
     *       {@code v0.1.0} remote → up to date (never force a downgrade).</li>
     *   <li>{@code 0.1.0-SNAPSHOT} installed vs {@code v0.1.1} remote → update required.</li>
     *   <li>{@code 0.2.0-rc.1} or {@code 0.2.0-test.1-SNAPSHOT} installed vs
     *       {@code v0.2.0} stable remote → update required (final supersedes pre-release).</li>
     *   <li>Remote pre-releases ({@code v0.2.0-rc.1}) are never forced as mandatory updates.</li>
     * </ul>
     */
    public static boolean isUpdateRequired(String installedVersion, String remoteTagOrVersion) {
        ParsedVersion installed = ParsedVersion.parse(installedVersion);
        ParsedVersion remote = ParsedVersion.parse(remoteTagOrVersion);
        if (installed == null || remote == null) {
            return false;
        }
        // Only stable releases (no pre-release suffix) are enforced automatically.
        if (remote.suffix.length() > 0 || !remote.hasPositiveNumber()) {
            return false;
        }
        int count = Math.max(installed.numbers.length, remote.numbers.length);
        for (int i = 0; i < count; i++) {
            int localPart = i < installed.numbers.length ? installed.numbers[i] : 0;
            int remotePart = i < remote.numbers.length ? remote.numbers[i] : 0;
            if (remotePart > localPart) {
                return true;
            }
            if (remotePart < localPart) {
                return false;
            }
        }
        // Numeric segments match (e.g. both are 0.2.0).
        if (installed.suffix.length() == 0) {
            return false;
        }
        if ("snapshot".equalsIgnoreCase(installed.suffix)) {
            // In Soniq builds, X.Y.Z-SNAPSHOT is built from commits *after* tag vX.Y.Z.
            return false;
        }
        // Any pre-release suffix (rc.1, beta.1, test.1, test.1-SNAPSHOT) is superseded by final X.Y.Z.
        return true;
    }

    /**
     * Picks the best installable APK asset from a GitHub Release for this
     * device's supported ABIs. Ignores AARs, JARs, checksums, unsigned APKs,
     * non-HTTPS URLs, and APKs built exclusively for an unsupported ABI.
     */
    public static AssetCandidate selectBestApk(List<AssetCandidate> assets, String[] supportedAbis) {
        if (assets == null || assets.isEmpty()) {
            return null;
        }
        AssetCandidate best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < assets.size(); i++) {
            AssetCandidate candidate = assets.get(i);
            if (candidate == null) {
                continue;
            }
            String lowerName = candidate.name.toLowerCase(Locale.US);
            if (!lowerName.endsWith(".apk") || !isHttpsUrl(candidate.downloadUrl)) {
                continue;
            }
            if (lowerName.contains("unsigned")) {
                continue;
            }
            String assetAbi = detectAbi(lowerName);
            int score;
            if (assetAbi.length() > 0) {
                int abiRank = abiIndex(supportedAbis, assetAbi);
                if (abiRank < 0) {
                    continue;
                }
                score = 1000 - (abiRank * 100);
            } else {
                score = 600;
            }
            if (lowerName.contains("release")) {
                score += 50;
            }
            if (lowerName.contains("debug")) {
                score -= 100;
            }
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    /** True when the downloaded file begins with a ZIP/APK local-file header ({@code PK\003\004}). */
    public static boolean isValidApkHeader(byte[] header, int length) {
        return header != null
                && header.length >= 4
                && length >= 4
                && header[0] == 0x50
                && header[1] == 0x4B
                && header[2] == 0x03
                && header[3] == 0x04;
    }

    /** Deterministic, path-traversal-safe cache filename for a release version. */
    public static String safeApkFileName(String version) {
        String normalized = normalizeVersion(version);
        if (normalized.length() == 0) {
            normalized = "latest";
        }
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < normalized.length() && clean.length() < 48; i++) {
            char c = normalized.charAt(i);
            if ((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || c == '.' || c == '-' || c == '_') {
                clean.append(c);
            } else {
                clean.append('_');
            }
        }
        String result = clean.toString();
        while (result.contains("..")) {
            result = result.replace("..", ".");
        }
        return "soniq-update-" + (result.length() == 0 ? "latest" : result) + ".apk";
    }

    /** Formats a GitHub Release markdown body into concise plain text for the update gate. */
    public static String summarizeNotes(String markdown, int maxChars) {
        if (markdown == null) {
            return "";
        }
        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.length() == 0) {
            return "";
        }
        String[] lines = normalized.split("\n");
        StringBuilder out = new StringBuilder();
        int blankRun = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            while (line.startsWith("#")) {
                line = line.substring(1).trim();
            }
            if (line.length() == 0) {
                blankRun++;
                if (blankRun == 1 && out.length() > 0) {
                    out.append('\n');
                }
                continue;
            }
            blankRun = 0;
            if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
                out.append('\n');
            } else if (out.length() > 0) {
                out.append('\n');
            }
            out.append(line);
        }
        String cleaned = out.toString().trim();
        if (maxChars > 1 && cleaned.length() > maxChars) {
            return cleaned.substring(0, maxChars - 1).trim() + "…";
        }
        return cleaned;
    }

    static boolean isHttpsUrl(String url) {
        if (url == null) {
            return false;
        }
        String trimmed = url.trim();
        return trimmed.length() > "https://".length()
                && trimmed.toLowerCase(Locale.US).startsWith("https://");
    }

    private static String detectAbi(String lowerFileName) {
        // Check x86_64 before x86 so "app-x86_64.apk" is never misread as 32-bit x86.
        for (int i = 0; i < KNOWN_ABIS.length; i++) {
            String abi = KNOWN_ABIS[i];
            if ("x86".equals(abi)) {
                String stripped = lowerFileName.replace("x86_64", "");
                if (containsToken(stripped, "x86")) {
                    return "x86";
                }
            } else if (lowerFileName.contains(abi)) {
                return abi;
            }
        }
        return "";
    }

    private static boolean containsToken(String text, String token) {
        int index = text.indexOf(token);
        while (index >= 0) {
            boolean leftBoundary = index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1));
            int end = index + token.length();
            boolean rightBoundary = end >= text.length()
                    || !Character.isLetterOrDigit(text.charAt(end));
            if (leftBoundary && rightBoundary) {
                return true;
            }
            index = text.indexOf(token, index + 1);
        }
        return false;
    }

    private static int abiIndex(String[] supportedAbis, String abi) {
        if (supportedAbis == null || supportedAbis.length == 0) {
            // Unknown device ABI list: allow rather than falsely rejecting every ABI build.
            return 0;
        }
        for (int i = 0; i < supportedAbis.length; i++) {
            if (abi.equalsIgnoreCase(supportedAbis[i])) {
                return i;
            }
        }
        return -1;
    }

    private static String firstTwoSegments(String path) {
        String clean = stripQueryAndFragment(path);
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        String[] parts = clean.split("/");
        if (parts.length < 2 || parts[0].length() == 0 || parts[1].length() == 0) {
            return "";
        }
        return parts[0] + "/" + parts[1];
    }

    private static String exactTwoSegments(String path) {
        String clean = path.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        String[] parts = clean.split("/");
        if (parts.length != 2 || parts[0].length() == 0 || parts[1].length() == 0) {
            return "";
        }
        return parts[0] + "/" + parts[1];
    }

    private static String stripQueryAndFragment(String value) {
        int q = value.indexOf('?');
        int h = value.indexOf('#');
        int cut = -1;
        if (q >= 0 && h >= 0) {
            cut = Math.min(q, h);
        } else if (q >= 0) {
            cut = q;
        } else if (h >= 0) {
            cut = h;
        }
        return cut >= 0 ? value.substring(0, cut) : value;
    }

    private static String stripGitSuffix(String repo) {
        return repo.endsWith(".git") ? repo.substring(0, repo.length() - 4) : repo;
    }

    private static boolean isValidSlugPart(String part) {
        if (part == null || part.length() == 0 || part.length() > 100
                || ".".equals(part) || "..".equals(part)) {
            return false;
        }
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static final class ParsedVersion {
        final int[] numbers;
        final String suffix;

        private ParsedVersion(int[] numbers, String suffix) {
            this.numbers = numbers;
            this.suffix = suffix;
        }

        boolean hasPositiveNumber() {
            for (int i = 0; i < numbers.length; i++) {
                if (numbers[i] > 0) {
                    return true;
                }
            }
            return false;
        }

        static ParsedVersion parse(String raw) {
            String normalized = normalizeVersion(raw);
            if (normalized.length() == 0) {
                return null;
            }
            // Strip build metadata (+...) per SemVer.
            int plus = normalized.indexOf('+');
            if (plus >= 0) {
                normalized = normalized.substring(0, plus);
            }
            String numericPart = normalized;
            String suffix = "";
            int dash = normalized.indexOf('-');
            if (dash >= 0) {
                numericPart = normalized.substring(0, dash);
                suffix = normalized.substring(dash + 1).trim();
            }
            String[] tokens = numericPart.split("\\.");
            if (tokens.length == 0) {
                return null;
            }
            int[] numbers = new int[tokens.length];
            for (int i = 0; i < tokens.length; i++) {
                if (tokens[i].length() == 0 || tokens[i].length() > 9) {
                    return null;
                }
                for (int j = 0; j < tokens[i].length(); j++) {
                    if (!Character.isDigit(tokens[i].charAt(j))) {
                        return null;
                    }
                }
                try {
                    numbers[i] = Integer.parseInt(tokens[i]);
                } catch (NumberFormatException invalid) {
                    return null;
                }
            }
            return new ParsedVersion(numbers, suffix);
        }
    }
}
