package com.soniq.base.ui.screens;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.soniq.base.data.AppUpdate;
import com.soniq.base.data.AppUpdateClient;
import com.soniq.base.data.Downloads;
import com.soniq.base.data.NetworkPolicy;
import com.soniq.base.data.SoniqUpdateProvider;
import com.soniq.base.playback.NetworkStatus;
import com.soniq.base.ui.A11y;
import com.soniq.base.ui.AdaptiveUi;
import com.soniq.base.ui.Host;
import com.soniq.base.ui.Theme;
import com.soniq.base.ui.Ui;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.Future;

/**
 * Full-screen, non-dismissible mandatory update gate.
 *
 * <p>When a newer stable GitHub Release exists, this sheet covers the app UI,
 * automatically downloads and verifies the release APK, and launches the
 * Android system package installer. The listener cannot dismiss the gate or
 * start playback until the app has been updated.
 */
public final class UpdateGateSheet {

    private final Host host;
    private final AppUpdateClient client;
    private final Runnable onRecheckRequested;

    private final FrameLayout root;
    private final TextView subtitleView;
    private final TextView statusView;
    private final ProgressBar progressBar;
    private final LinearLayout notesCard;
    private final TextView notesTitleView;
    private final TextView notesBodyView;
    private final TextView primaryButton;
    private final TextView secondaryButton;

    private AppUpdate currentUpdate;
    private String installedVersion = "";
    private File readyApkFile;
    private AppUpdateClient.CancellationSignal activeSignal;
    private Future<?> activeTask;
    private boolean downloading;
    private boolean meteredConsentGranted;
    private boolean awaitingMeteredWifi;
    private boolean awaitingInstallPermission;
    private String autoLaunchedForVersion = "";
    private int generation;

    public UpdateGateSheet(Host host, Runnable onRecheckRequested) {
        this.host = host;
        this.client = new AppUpdateClient(host.context());
        this.onRecheckRequested = onRecheckRequested;

        Context context = host.context();
        root = new FrameLayout(context);
        root.setVisibility(View.GONE);
        root.setClickable(true);
        root.setFocusable(true);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Theme.blendOverBg(Theme.ACCENT, 0x2E), Theme.BG, Theme.BG}));

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout outer = Ui.column(context);
        outer.setGravity(Gravity.CENTER_VERTICAL);
        int side = Math.max(dp(20), AdaptiveUi.horizontalMargin(context));
        outer.setPadding(side, dp(24), side, dp(28));

        TextView kicker = Ui.text(context, "MANDATORY AUTOMATIC UPDATE", 11f, Theme.ACCENT, true);
        outer.addView(kicker);

        TextView heading = Ui.text(context, "Update required", 30f, Theme.TEXT, true);
        heading.setPadding(0, dp(6), 0, 0);
        outer.addView(heading);

        subtitleView = Ui.text(context, "", 14f, Theme.TEXT_DIM, false);
        subtitleView.setPadding(0, dp(8), 0, dp(18));
        outer.addView(subtitleView);

        // Progress + live status card.
        LinearLayout statusCard = Ui.column(context);
        statusCard.setBackground(Ui.rounded(context, Theme.SURFACE, 16f));
        statusCard.setPadding(dp(16), dp(16), dp(16), dp(16));

        progressBar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barParams.bottomMargin = dp(12);
        statusCard.addView(progressBar, barParams);

        statusView = Ui.text(context, "Preparing automatic update…", 13f, Theme.TEXT, false);
        statusCard.addView(statusView);
        outer.addView(statusCard, Ui.matchWrap());

        // Release notes card (shown when the GitHub Release includes notes).
        notesCard = Ui.column(context);
        notesCard.setBackground(Ui.rounded(context, Theme.SURFACE, 16f));
        notesCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        notesCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams notesParams = Ui.matchWrap();
        notesParams.topMargin = dp(14);
        notesTitleView = Ui.text(context, "What's new", 13f, Theme.TEXT, true);
        notesBodyView = Ui.text(context, "", 12f, Theme.TEXT_DIM, false);
        notesBodyView.setPadding(0, dp(6), 0, 0);
        notesCard.addView(notesTitleView);
        notesCard.addView(notesBodyView);
        outer.addView(notesCard, notesParams);

        // Primary action button (48dp+ accessible pill).
        primaryButton = buildActionButton(context, true);
        LinearLayout.LayoutParams primaryParams = Ui.matchWrap();
        primaryParams.topMargin = dp(20);
        outer.addView(primaryButton, primaryParams);

        // Secondary fallback button (GitHub Release page when needed).
        secondaryButton = buildActionButton(context, false);
        secondaryButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams secondaryParams = Ui.matchWrap();
        secondaryParams.topMargin = dp(10);
        outer.addView(secondaryButton, secondaryParams);

        scroll.addView(outer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public View view() {
        return root;
    }

    public boolean isShowing() {
        return root.getVisibility() == View.VISIBLE;
    }

    /** Displays or refreshes the mandatory update gate and starts auto-downloading if needed. */
    public void show(AppUpdate update, String currentInstalledVersion) {
        if (!host.isAlive() || update == null) {
            return;
        }
        boolean sameVersion = currentUpdate != null
                && currentUpdate.version.equals(update.version)
                && currentUpdate.downloadUrl.equals(update.downloadUrl);
        this.currentUpdate = update;
        this.installedVersion = currentInstalledVersion == null ? "" : currentInstalledVersion;

        root.setVisibility(View.VISIBLE);
        root.bringToFront();
        renderHeader();

        if (sameVersion && downloading) {
            return;
        }
        if (!sameVersion) {
            cancelDownload();
            readyApkFile = null;
            meteredConsentGranted = false;
            awaitingMeteredWifi = false;
            awaitingInstallPermission = false;
        }
        evaluateAndAdvance(true);
    }

    public void hide() {
        cancelDownload();
        root.setVisibility(View.GONE);
    }

    public void release() {
        cancelDownload();
    }

    /**
     * Called when {@code MusicActivity.onResume()} runs while blocked: completes
     * installation automatically after the listener grants unknown-app install
     * permission, or starts downloading if Wi-Fi just connected.
     */
    public void onHostResumed() {
        if (!isShowing() || currentUpdate == null || downloading) {
            return;
        }
        if (readyApkFile != null && readyApkFile.isFile()) {
            boolean shouldAutoLaunch = awaitingInstallPermission && canRequestInstalls();
            if (shouldAutoLaunch) {
                awaitingInstallPermission = false;
            }
            presentReadyToInstall(readyApkFile, shouldAutoLaunch);
            return;
        }
        if (awaitingMeteredWifi && allowsAutoDownloadNow()) {
            awaitingMeteredWifi = false;
            startDownload();
        }
    }

    /** Surfaces a recheck failure when a release had no APK attached yet. */
    public void onRecheckFailed(String message) {
        if (!isShowing() || downloading) {
            return;
        }
        progressBar.setVisibility(View.GONE);
        setStatus("Could not re-check GitHub Releases: "
                + (message == null || message.length() == 0 ? "network error" : message));
        configurePrimary("Check again", true, new Runnable() {
            @Override
            public void run() {
                requestRecheck();
            }
        });
        configureReleasePageFallback(true);
    }

    private void evaluateAndAdvance(boolean allowAutoLaunch) {
        if (currentUpdate == null) {
            return;
        }
        if (!currentUpdate.hasApkDownload()) {
            progressBar.setVisibility(View.GONE);
            setStatus("Version " + currentUpdate.version
                    + " is published on GitHub, but its APK asset is still uploading or missing.");
            configurePrimary("Check again", true, new Runnable() {
                @Override
                public void run() {
                    requestRecheck();
                }
            });
            configureReleasePageFallback(true);
            return;
        }

        File cached = client.findReadyApk(currentUpdate);
        if (cached != null) {
            readyApkFile = cached;
            boolean firstLaunch = allowAutoLaunch
                    && !currentUpdate.version.equals(autoLaunchedForVersion);
            presentReadyToInstall(cached, firstLaunch);
            return;
        }

        if (!meteredConsentGranted && !allowsAutoDownloadNow()) {
            awaitingMeteredWifi = true;
            progressBar.setVisibility(View.GONE);
            String sizeText = currentUpdate.sizeBytes > 0L
                    ? " (" + Downloads.formatBytes(currentUpdate.sizeBytes) + ")"
                    : "";
            setStatus("Wi-Fi only is enabled and this device is on "
                    + NetworkStatus.label(host.context())
                    + ". Connect to Wi-Fi or tap below to download the mandatory update"
                    + sizeText + " now.");
            configurePrimary("Download & install update", true, new Runnable() {
                @Override
                public void run() {
                    meteredConsentGranted = true;
                    awaitingMeteredWifi = false;
                    startDownload();
                }
            });
            configureReleasePageFallback(false);
            return;
        }

        startDownload();
    }

    private void startDownload() {
        if (currentUpdate == null || downloading) {
            return;
        }
        cancelDownload();
        final AppUpdate targetUpdate = currentUpdate;
        final int request = ++generation;
        final AppUpdateClient.CancellationSignal signal = new AppUpdateClient.CancellationSignal();
        activeSignal = signal;
        downloading = true;

        progressBar.setVisibility(View.VISIBLE);
        progressBar.setIndeterminate(true);
        progressBar.setProgress(0);
        String sizeSuffix = targetUpdate.sizeBytes > 0L
                ? " (" + Downloads.formatBytes(targetUpdate.sizeBytes) + ")"
                : "";
        setStatus("Downloading " + appLabel() + " " + targetUpdate.version + sizeSuffix + "…");
        configurePrimary("Downloading update…", false, null);
        configureReleasePageFallback(false);

        activeTask = host.io().submit(new Runnable() {
            @Override
            public void run() {
                try {
                    final File downloaded = client.downloadApk(targetUpdate,
                            new AppUpdateClient.ProgressCallback() {
                                @Override
                                public void onProgress(final int percent,
                                                       final long downloadedBytes,
                                                       final long totalBytes) {
                                    host.main().post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (!host.isAlive() || request != generation) {
                                                return;
                                            }
                                            updateProgressUi(percent, downloadedBytes, totalBytes);
                                        }
                                    });
                                }
                            }, signal);
                    host.main().post(new Runnable() {
                        @Override
                        public void run() {
                            if (!host.isAlive() || request != generation) {
                                return;
                            }
                            downloading = false;
                            activeSignal = null;
                            activeTask = null;
                            readyApkFile = downloaded;
                            boolean shouldAuto = !targetUpdate.version.equals(autoLaunchedForVersion);
                            presentReadyToInstall(downloaded, shouldAuto);
                        }
                    });
                } catch (final IOException failure) {
                    if (signal.isCancelled()) {
                        return;
                    }
                    host.main().post(new Runnable() {
                        @Override
                        public void run() {
                            if (!host.isAlive() || request != generation) {
                                return;
                            }
                            downloading = false;
                            activeSignal = null;
                            activeTask = null;
                            presentDownloadFailure(failure.getMessage());
                        }
                    });
                }
            }
        });
    }

    private void updateProgressUi(int percent, long downloadedBytes, long totalBytes) {
        progressBar.setVisibility(View.VISIBLE);
        if (percent >= 0) {
            progressBar.setIndeterminate(false);
            progressBar.setProgress(Math.min(100, percent));
            setStatus("Downloading update… " + percent + "% ("
                    + Downloads.formatBytes(downloadedBytes)
                    + (totalBytes > 0L ? " / " + Downloads.formatBytes(totalBytes) : "")
                    + ")");
        } else {
            progressBar.setIndeterminate(true);
            setStatus("Downloading update… " + Downloads.formatBytes(downloadedBytes));
        }
    }

    private void presentDownloadFailure(String errorMessage) {
        progressBar.setVisibility(View.GONE);
        String detail = errorMessage == null || errorMessage.trim().length() == 0
                ? "network error"
                : errorMessage.trim();
        setStatus("Automatic download failed: " + detail
                + "\nCheck your connection and tap Retry to continue updating.");
        configurePrimary("Retry download", true, new Runnable() {
            @Override
            public void run() {
                meteredConsentGranted = true;
                startDownload();
            }
        });
        configureReleasePageFallback(true);
    }

    private void presentReadyToInstall(final File apkFile, boolean autoLaunchInstaller) {
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setIndeterminate(false);
        progressBar.setProgress(100);

        if (!canRequestInstalls()) {
            setStatus("Update " + currentUpdate.version + " is downloaded and verified. "
                    + "Allow \"" + appLabel() + "\" to install app updates in Android Settings, "
                    + "then return here to finish.");
            configurePrimary("Allow & install update", true, new Runnable() {
                @Override
                public void run() {
                    openUnknownSourcesSettings();
                }
            });
            configureReleasePageFallback(true);
            return;
        }

        setStatus("Update " + currentUpdate.version + " is downloaded and ready. "
                + "Confirm the installation prompt to continue using " + appLabel() + ".");
        configurePrimary("Install update", true, new Runnable() {
            @Override
            public void run() {
                launchPackageInstaller(apkFile);
            }
        });
        configureReleasePageFallback(true);

        if (autoLaunchInstaller) {
            autoLaunchedForVersion = currentUpdate.version;
            launchPackageInstaller(apkFile);
        }
    }

    private void launchPackageInstaller(File apkFile) {
        try {
            Uri contentUri = SoniqUpdateProvider.uriForFile(host.context(), apkFile);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(contentUri, SoniqUpdateProvider.MIME_APK);
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            host.context().startActivity(install);
        } catch (Exception error) {
            setStatus("Could not open Android's package installer ("
                    + (error.getMessage() == null ? "installer unavailable" : error.getMessage())
                    + "). Use the GitHub Release button below to install the APK directly.");
            configureReleasePageFallback(true);
        }
    }

    private void openUnknownSourcesSettings() {
        awaitingInstallPermission = true;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + host.context().getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            host.context().startActivity(intent);
        } catch (Exception fallback) {
            try {
                Intent generic = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                generic.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                host.context().startActivity(generic);
            } catch (Exception error) {
                awaitingInstallPermission = false;
                host.showToast("Open Android Settings → Install unknown apps to allow updates.");
            }
        }
    }

    private void requestRecheck() {
        if (onRecheckRequested != null) {
            progressBar.setVisibility(View.VISIBLE);
            progressBar.setIndeterminate(true);
            setStatus("Checking GitHub Releases…");
            configurePrimary("Checking…", false, null);
            onRecheckRequested.run();
        }
    }

    private void renderHeader() {
        String app = appLabel();
        String current = installedVersion.length() > 0 ? installedVersion : "older build";
        subtitleView.setText(app + " " + currentUpdate.version
                + " is available (installed: " + current + "). "
                + "All Soniq apps update automatically — install this update to continue.");
        if (currentUpdate.releaseNotes.length() > 0) {
            notesTitleView.setText("What's new in " + currentUpdate.version);
            notesBodyView.setText(currentUpdate.releaseNotes);
            notesCard.setVisibility(View.VISIBLE);
        } else {
            notesCard.setVisibility(View.GONE);
        }
    }

    private void configurePrimary(String label, boolean enabled, final Runnable action) {
        primaryButton.setText(label);
        primaryButton.setEnabled(enabled);
        primaryButton.setClickable(enabled && action != null);
        primaryButton.setFocusable(enabled && action != null);
        primaryButton.setAlpha(enabled ? 1f : 0.6f);
        primaryButton.setBackground(enabled
                ? Ui.ripple(host.context(), Theme.ACCENT, 24f)
                : Ui.rounded(host.context(), Theme.SURFACE_HIGH, 24f));
        primaryButton.setTextColor(enabled ? Color.WHITE : Theme.TEXT_DIM);
        A11y.label(primaryButton, label);
        primaryButton.setOnClickListener(enabled && action != null
                ? new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        action.run();
                    }
                }
                : null);
    }

    private void configureReleasePageFallback(boolean visible) {
        final String pageUrl = currentUpdate != null ? currentUpdate.releasePageUrl : "";
        if (!visible || pageUrl.length() == 0) {
            secondaryButton.setVisibility(View.GONE);
            secondaryButton.setOnClickListener(null);
            return;
        }
        String label = "Open GitHub Release";
        secondaryButton.setText(label);
        secondaryButton.setVisibility(View.VISIBLE);
        A11y.label(secondaryButton, label);
        secondaryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                try {
                    Intent browser = new Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl));
                    browser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    host.context().startActivity(browser);
                } catch (Exception error) {
                    host.showToast("No browser available to open " + pageUrl);
                }
            }
        });
    }

    private void setStatus(String message) {
        statusView.setText(message);
        A11y.announceState(statusView, message);
    }

    private boolean canRequestInstalls() {
        try {
            return host.context().getPackageManager().canRequestPackageInstalls();
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    private boolean allowsAutoDownloadNow() {
        NetworkPolicy policy = new NetworkPolicy(host.settings().wifiOnly());
        return policy.allowsDownload(NetworkStatus.currentType(host.context()));
    }

    private void cancelDownload() {
        generation++;
        downloading = false;
        if (activeSignal != null) {
            activeSignal.cancel();
            activeSignal = null;
        }
        if (activeTask != null) {
            activeTask.cancel(true);
            activeTask = null;
        }
    }

    private TextView buildActionButton(Context context, boolean primary) {
        TextView button = Ui.text(context, "", 14f,
                primary ? Color.WHITE : Theme.TEXT, true);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(A11y.minTouchPixels(context));
        button.setPadding(dp(20), dp(14), dp(20), dp(14));
        button.setBackground(Ui.ripple(context,
                primary ? Theme.ACCENT : Theme.SURFACE_HIGH, 24f));
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }

    private String appLabel() {
        try {
            CharSequence label = host.context().getApplicationInfo()
                    .loadLabel(host.context().getPackageManager());
            if (label != null && label.length() > 0) {
                return label.toString();
            }
        } catch (RuntimeException ignored) {
        }
        return host.provider().displayName();
    }

    private int dp(float value) {
        return Ui.dp(host.context(), value);
    }
}
