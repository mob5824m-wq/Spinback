package com.soniq.base.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;

import com.soniq.base.SoniqApp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks the app's GitHub Releases endpoint for newer versions, persists a
 * pending mandatory update across offline restarts until installed, and streams
 * the verified release APK into {@link SoniqUpdateProvider}'s cache folder.
 */
public final class AppUpdateClient {

    public interface ProgressCallback {
        void onProgress(int percent, long downloadedBytes, long totalBytes);
    }

    /** Cancellation handle for an in-flight update check or APK download. */
    public static final class CancellationSignal {
        private volatile boolean cancelled;
        private volatile HttpURLConnection activeConnection;

        public void cancel() {
            cancelled = true;
            HttpURLConnection connection = activeConnection;
            if (connection != null) {
                connection.disconnect();
            }
        }

        public boolean isCancelled() {
            return cancelled;
        }

        private void check() throws InterruptedIOException {
            if (cancelled || Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Update cancelled");
            }
        }

        private void attach(HttpURLConnection connection) throws InterruptedIOException {
            activeConnection = connection;
            if (cancelled) {
                connection.disconnect();
                throw new InterruptedIOException("Update cancelled");
            }
        }

        private void detach(HttpURLConnection connection) {
            if (activeConnection == connection) {
                activeConnection = null;
            }
        }
    }

    /** Outcome of a GitHub Release check. */
    public static final class CheckResult {
        public static final int UP_TO_DATE = 0;
        public static final int UPDATE_REQUIRED = 1;
        public static final int NOT_CONFIGURED = 2;

        public final int status;
        public final String installedVersion;
        public final AppUpdate update;

        private CheckResult(int status, String installedVersion, AppUpdate update) {
            this.status = status;
            this.installedVersion = installedVersion == null ? "" : installedVersion;
            this.update = update;
        }

        public static CheckResult upToDate(String installedVersion) {
            return new CheckResult(UP_TO_DATE, installedVersion, null);
        }

        public static CheckResult notConfigured(String installedVersion) {
            return new CheckResult(NOT_CONFIGURED, installedVersion, null);
        }

        public static CheckResult required(String installedVersion, AppUpdate update) {
            return new CheckResult(UPDATE_REQUIRED, installedVersion, update);
        }
    }

    private static final String PREFS = "soniq_app_update";
    private static final String KEY_VERSION = "req_version";
    private static final String KEY_TAG = "req_tag";
    private static final String KEY_APK_NAME = "req_apk_name";
    private static final String KEY_DOWNLOAD_URL = "req_download_url";
    private static final String KEY_PAGE_URL = "req_page_url";
    private static final String KEY_SIZE_BYTES = "req_size_bytes";
    private static final String KEY_NOTES = "req_notes";

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 25_000;
    private static final int MAX_JSON_BYTES = 512 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final long MIN_APK_BYTES = 1024L;
    private static final int NOTES_MAX_CHARS = 700;

    private final Context context;
    private final SharedPreferences prefs;

    public AppUpdateClient(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Installed {@code PackageInfo.versionName}, or {@code ""} if unavailable. */
    public static String installedVersionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName.trim();
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return "";
        }
    }

    /**
     * True when a mandatory update has been discovered and the installed APK
     * has not yet reached that version. Automatically clears persisted state
     * and cached APK files once the new version is running.
     */
    public static boolean hasPendingMandatoryUpdate(Context context) {
        return new AppUpdateClient(context).pendingMandatoryUpdate() != null;
    }

    /**
     * Returns the persisted mandatory {@link AppUpdate} if still newer than the
     * installed app, or {@code null} once satisfied.
     */
    public AppUpdate pendingMandatoryUpdate() {
        String requiredVersion = prefs.getString(KEY_VERSION, "");
        if (requiredVersion == null || requiredVersion.length() == 0) {
            return null;
        }
        String installed = installedVersionName(context);
        if (!AppUpdate.isUpdateRequired(installed, requiredVersion)) {
            clearPendingUpdateAndCache();
            return null;
        }
        return new AppUpdate(
                requiredVersion,
                prefs.getString(KEY_TAG, ""),
                prefs.getString(KEY_APK_NAME, ""),
                prefs.getString(KEY_DOWNLOAD_URL, ""),
                prefs.getString(KEY_PAGE_URL, ""),
                prefs.getLong(KEY_SIZE_BYTES, 0L),
                prefs.getString(KEY_NOTES, ""));
    }

    /** Configured GitHub {@code owner/repo} or release endpoint for this app. */
    public String configuredRepository() {
        return SoniqApp.updateRepositoryOf(context);
    }

    /** Queries the app's GitHub Releases API on a worker thread. */
    public CheckResult checkLatest() throws IOException {
        String installed = installedVersionName(context);
        // Reconcile any previously completed update first so cache space is freed.
        pendingMandatoryUpdate();

        String configured = configuredRepository();
        String apiUrl = AppUpdate.latestReleaseApiUrl(configured);
        if (apiUrl.length() == 0) {
            return CheckResult.notConfigured(installed);
        }

        HttpURLConnection connection = null;
        InputStream input = null;
        try {
            connection = openHttpsWithRedirects(apiUrl, "application/vnd.github+json", null);
            int code = connection.getResponseCode();
            if (code == 404) {
                // Repository has no published stable release yet.
                clearPendingUpdateAndCache();
                return CheckResult.upToDate(installed);
            }
            input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String body = new String(readLimited(input, MAX_JSON_BYTES), "UTF-8");
            if (code < 200 || code >= 300) {
                throw new IOException("Update check HTTP " + code
                        + (body.trim().length() > 0 ? ": " + ListenBrainzApi.summarize(body) : ""));
            }
            JSONObject release = parseLatestStableRelease(body);
            if (release == null) {
                clearPendingUpdateAndCache();
                return CheckResult.upToDate(installed);
            }
            String tag = release.optString("tag_name", "").trim();
            if (tag.length() == 0) {
                tag = release.optString("name", "").trim();
            }
            if (!AppUpdate.isUpdateRequired(installed, tag)) {
                clearPendingUpdateAndCache();
                return CheckResult.upToDate(installed);
            }

            List<AppUpdate.AssetCandidate> candidates = new ArrayList<>();
            JSONArray assets = release.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    candidates.add(new AppUpdate.AssetCandidate(
                            asset.optString("name", ""),
                            asset.optString("browser_download_url", ""),
                            asset.optLong("size", 0L)));
                }
            }
            AppUpdate.AssetCandidate chosen = AppUpdate.selectBestApk(
                    candidates, Build.SUPPORTED_ABIS);
            String htmlUrl = release.optString("html_url", "").trim();
            if (!AppUpdate.isHttpsUrl(htmlUrl)) {
                htmlUrl = AppUpdate.releasePageFallbackUrl(configured);
            }
            String notes = AppUpdate.summarizeNotes(release.optString("body", ""), NOTES_MAX_CHARS);
            AppUpdate update = new AppUpdate(
                    AppUpdate.normalizeVersion(tag),
                    tag,
                    chosen != null ? chosen.name : "",
                    chosen != null ? chosen.downloadUrl : "",
                    htmlUrl,
                    chosen != null ? chosen.sizeBytes : 0L,
                    notes);
            persistPendingUpdate(update);
            return CheckResult.required(installed, update);
        } catch (JSONException malformed) {
            throw new IOException("Malformed release metadata: " + malformed.getMessage());
        } finally {
            closeQuietly(input);
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** Returns an already-downloaded, magic-verified APK for {@code update}, or {@code null}. */
    public File findReadyApk(AppUpdate update) {
        if (update == null || update.version.length() == 0) {
            return null;
        }
        File dir = SoniqUpdateProvider.updatesDirectory(context);
        File target = new File(dir, AppUpdate.safeApkFileName(update.version));
        if (!isVerifiedApkFile(target, update.sizeBytes)) {
            return null;
        }
        return target;
    }

    /**
     * Downloads {@code update.downloadUrl} into the private update cache,
     * validates its ZIP/APK header and byte length, and returns the ready file.
     */
    public File downloadApk(AppUpdate update, ProgressCallback callback,
                            CancellationSignal signal) throws IOException {
        if (update == null || !update.hasApkDownload()) {
            throw new IOException("No installable APK asset is attached to release "
                    + (update == null ? "" : update.tagName) + ".");
        }
        if (signal != null) {
            signal.check();
        }
        File existing = findReadyApk(update);
        if (existing != null) {
            if (callback != null) {
                long len = existing.length();
                callback.onProgress(100, len, len);
            }
            return existing;
        }

        File dir = SoniqUpdateProvider.updatesDirectory(context);
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Could not create update cache directory.");
        }
        String finalName = AppUpdate.safeApkFileName(update.version);
        cleanDirectoryExcept(dir, finalName);

        File target = new File(dir, finalName);
        File partial = new File(dir, finalName + ".part");
        if (partial.exists()) {
            // Always start clean so a corrupt partial response cannot poison the archive.
            partial.delete();
        }

        HttpURLConnection connection = null;
        InputStream input = null;
        FileOutputStream output = null;
        boolean completed = false;
        try {
            connection = openHttpsWithRedirects(
                    update.downloadUrl, "application/octet-stream", signal);
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("APK download failed (HTTP " + code + ").");
            }
            long headerLength = connection.getContentLengthLong();
            long expectedTotal = headerLength > 0L ? headerLength : update.sizeBytes;
            input = connection.getInputStream();
            output = new FileOutputStream(partial);

            byte[] buffer = new byte[16 * 1024];
            byte[] magic = new byte[4];
            int magicFilled = 0;
            long downloaded = 0L;
            long lastNotifyMs = 0L;
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (signal != null) {
                    signal.check();
                }
                if (read == 0) {
                    continue;
                }
                if (magicFilled < 4) {
                    int copy = Math.min(4 - magicFilled, read);
                    System.arraycopy(buffer, 0, magic, magicFilled, copy);
                    magicFilled += copy;
                    if (magicFilled == 4 && !AppUpdate.isValidApkHeader(magic, 4)) {
                        throw new IOException("Downloaded file is not a valid Android APK package.");
                    }
                }
                output.write(buffer, 0, read);
                downloaded += read;

                if (callback != null) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastNotifyMs >= 100L) {
                        lastNotifyMs = now;
                        int pct = expectedTotal > 0L
                                ? (int) Math.min(99L, (downloaded * 100L) / expectedTotal)
                                : -1;
                        callback.onProgress(pct, downloaded, expectedTotal);
                    }
                }
            }
            output.flush();
            try {
                output.getFD().sync();
            } catch (IOException ignored) {
            }
            output.close();
            output = null;

            if (downloaded < MIN_APK_BYTES || !AppUpdate.isValidApkHeader(magic, magicFilled)) {
                throw new IOException("Downloaded APK is incomplete or corrupted.");
            }
            if (headerLength > 0L && downloaded != headerLength) {
                throw new IOException("APK download truncated ("
                        + Downloads.formatBytes(downloaded) + " of "
                        + Downloads.formatBytes(headerLength) + ").");
            }
            if (target.exists() && !target.delete()) {
                throw new IOException("Could not replace previous cached APK.");
            }
            if (!partial.renameTo(target)) {
                throw new IOException("Could not finalize downloaded update APK.");
            }
            completed = true;
            if (callback != null) {
                callback.onProgress(100, downloaded, downloaded);
            }
            return target;
        } finally {
            closeQuietly(output);
            closeQuietly(input);
            if (connection != null) {
                if (signal != null) {
                    signal.detach(connection);
                }
                connection.disconnect();
            }
            if (!completed && partial.exists()) {
                partial.delete();
            }
        }
    }

    private HttpURLConnection openHttpsWithRedirects(String initialUrl, String accept,
                                                     CancellationSignal signal) throws IOException {
        String currentUrl = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (signal != null) {
                signal.check();
            }
            if (!AppUpdate.isHttpsUrl(currentUrl)) {
                throw new IOException("Refusing non-HTTPS update URL.");
            }
            URL url = URI.create(currentUrl).toURL();
            HttpURLConnection connection = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            if (signal != null) {
                signal.attach(connection);
            }
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("User-Agent", ListenBrainzApi.userAgentFor(context));

            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                if (signal != null) {
                    signal.detach(connection);
                }
                connection.disconnect();
                if (location == null || location.trim().length() == 0) {
                    throw new IOException("Update server sent an empty redirect.");
                }
                URI resolved = URI.create(currentUrl).resolve(location.trim());
                currentUrl = resolved.toString();
                continue;
            }
            return connection;
        }
        throw new IOException("Too many redirects while fetching update.");
    }

    private static JSONObject parseLatestStableRelease(String jsonText) throws JSONException {
        if (jsonText == null) {
            return null;
        }
        String trimmed = jsonText.trim();
        if (trimmed.length() == 0) {
            return null;
        }
        if (trimmed.startsWith("[")) {
            JSONArray list = new JSONArray(trimmed);
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item != null
                        && !item.optBoolean("draft", false)
                        && !item.optBoolean("prerelease", false)) {
                    return item;
                }
            }
            return null;
        }
        JSONObject single = new JSONObject(trimmed);
        if (single.optBoolean("draft", false) || single.optBoolean("prerelease", false)) {
            return null;
        }
        return single;
    }

    private void persistPendingUpdate(AppUpdate update) {
        prefs.edit()
                .putString(KEY_VERSION, update.version)
                .putString(KEY_TAG, update.tagName)
                .putString(KEY_APK_NAME, update.apkName)
                .putString(KEY_DOWNLOAD_URL, update.downloadUrl)
                .putString(KEY_PAGE_URL, update.releasePageUrl)
                .putLong(KEY_SIZE_BYTES, update.sizeBytes)
                .putString(KEY_NOTES, update.releaseNotes)
                .apply();
    }

    private void clearPendingUpdateAndCache() {
        prefs.edit()
                .remove(KEY_VERSION)
                .remove(KEY_TAG)
                .remove(KEY_APK_NAME)
                .remove(KEY_DOWNLOAD_URL)
                .remove(KEY_PAGE_URL)
                .remove(KEY_SIZE_BYTES)
                .remove(KEY_NOTES)
                .apply();
        File dir = SoniqUpdateProvider.updatesDirectory(context);
        cleanDirectoryExcept(dir, null);
    }

    private static boolean isVerifiedApkFile(File file, long expectedBytes) {
        if (file == null || !file.isFile() || file.length() < MIN_APK_BYTES) {
            return false;
        }
        if (expectedBytes > 0L && file.length() != expectedBytes) {
            return false;
        }
        FileInputStream input = null;
        try {
            input = new FileInputStream(file);
            byte[] header = new byte[4];
            int read = input.read(header);
            return AppUpdate.isValidApkHeader(header, read);
        } catch (IOException error) {
            return false;
        } finally {
            closeQuietly(input);
        }
    }

    private static void cleanDirectoryExcept(File dir, String keepName) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (int i = 0; i < files.length; i++) {
            File entry = files[i];
            if (keepName != null && keepName.equals(entry.getName())) {
                continue;
            }
            entry.delete();
        }
    }

    private static byte[] readLimited(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = input.read(chunk)) > 0) {
            int remaining = maxBytes - out.size();
            if (remaining <= 0) {
                break;
            }
            out.write(chunk, 0, Math.min(read, remaining));
        }
        return out.toByteArray();
    }

    private static void closeQuietly( java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
        }
    }
}
