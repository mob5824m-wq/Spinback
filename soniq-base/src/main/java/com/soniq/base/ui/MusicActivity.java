package com.soniq.base.ui;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import com.soniq.base.data.AppUpdate;
import com.soniq.base.data.AppUpdateClient;
import com.soniq.base.data.Downloads;
import com.soniq.base.data.EpisodeProgress;
import com.soniq.base.data.Library;
import com.soniq.base.data.PodcastFeedClient;
import com.soniq.base.model.MediaItem;
import com.soniq.base.data.Settings;
import com.soniq.base.SoniqApp;
import com.soniq.base.provider.MusicProvider;
import com.soniq.base.playback.PlaybackService;
import com.soniq.base.ui.screens.CollectionSheet;
import com.soniq.base.ui.screens.HomeScreen;
import com.soniq.base.ui.screens.LibraryScreen;
import com.soniq.base.ui.screens.PlayerSheet;
import com.soniq.base.ui.screens.PodcastsScreen;
import com.soniq.base.ui.screens.QueueSheet;
import com.soniq.base.ui.screens.RecapSheet;
import com.soniq.base.ui.screens.Screen;
import com.soniq.base.ui.screens.SearchScreen;
import com.soniq.base.ui.screens.SettingsScreen;
import com.soniq.base.ui.screens.UpdateGateSheet;
import com.soniq.base.ui.views.BottomNav;
import com.soniq.base.ui.views.MiniPlayer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The framework's single-activity UI: Home / Search / Library / Settings tabs,
 * the mini player and the full-screen player / queue / collection sheets. All
 * catalogue access goes through the app's {@link MusicProvider} (see
 * {@link SoniqApp#createProvider()}).
 *
 * <p>Apps subclass this as their launcher activity and override
 * {@link #onHandleViewIntent(Uri)} for provider-specific deep links.
 *
 * <p>Edge-to-edge is enabled and insets are applied manually; targetSdk 35
 * otherwise forces content under the system bars.
 */
public class MusicActivity extends android.app.Activity implements Host {

    private static final int REQUEST_NOTIFICATIONS = 4101;
    private static final long UPDATE_RECHECK_INTERVAL_MS = 15L * 60L * 1000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3);

    private Library library;
    private Settings settings;
    private Downloads downloads;
    private MusicProvider provider;
    private AppUpdateClient updateClient;

    private LinearLayout column;
    private FrameLayout contentContainer;
    private FrameLayout overlay;
    private MiniPlayer miniPlayer;
    private BottomNav bottomNav;
    private PlayerSheet playerSheet;
    private QueueSheet queueSheet;
    private CollectionSheet collectionSheet;
    private RecapSheet recapSheet;
    private UpdateGateSheet updateGateSheet;
    private boolean updateCheckInFlight;
    private long lastUpdateCheckRealtime;

    private HomeScreen homeScreen;
    private SearchScreen searchScreen;
    private LibraryScreen libraryScreen;
    private PodcastsScreen podcastsScreen;
    private SettingsScreen settingsScreen;
    private Screen currentScreen;
    private Tab tab = Tab.HOME;

    private PlaybackService service;
    private boolean bound;
    private volatile boolean destroyed;
    private Downloads.CancellationSignal activeDownloadSignal;
    private Future<?> activeDownloadTask;
    private List<MediaItem> pendingQueue;
    private int pendingIndex;
    private boolean pendingRestore;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (destroyed) {
                return;
            }
            if (miniPlayer != null) {
                miniPlayer.update(service);
            }
            if (playerSheet != null && playerSheet.isShowing()) {
                playerSheet.update();
            }
            main.postDelayed(this, 500L);
        }
    };

    private final PlaybackService.Listener playbackListener = new PlaybackService.Listener() {
        @Override
        public void onPlaybackChanged() {
            if (destroyed) {
                return;
            }
            if (miniPlayer != null) {
                miniPlayer.update(service);
            }
            if (playerSheet != null && playerSheet.isShowing()) {
                playerSheet.update();
            }
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((PlaybackService.LocalBinder) binder).service();
            bound = true;
            if (destroyed) {
                service.removeListener(playbackListener);
                return;
            }
            service.addListener(playbackListener);
            if (isBlockedByMandatoryUpdate() || AppUpdateClient.hasPendingMandatoryUpdate(MusicActivity.this)) {
                pendingRestore = false;
                pendingQueue = null;
                service.pauseForMandatoryUpdate();
                return;
            }
            if (pendingRestore) {
                pendingRestore = false;
                service.restoreQueue();
                openPlayer();
            } else if (pendingQueue != null) {
                service.play(pendingQueue, pendingIndex);
                pendingQueue = null;
            }
            if (miniPlayer != null) {
                miniPlayer.update(service);
            }
            if (tab == Tab.HOME && homeScreen != null && service.current() != null) {
                homeScreen.refresh();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            if (service != null) {
                service.removeListener(playbackListener);
            }
            service = null;
            bound = false;
        }
    };

    /* ================================================================ lifecycle */

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        library = new Library(this);
        settings = new Settings(this);
        downloads = new Downloads(this);
        provider = SoniqApp.providerOf(this);
        updateClient = new AppUpdateClient(this);

        setContentView(buildRoot());
        enableEdgeToEdge();

        Intent serviceIntent = new Intent(this, PlaybackService.class);
        try {
            startService(serviceIntent);
        } catch (IllegalStateException ignored) {
            // Android 12+ can reject startService during launch edge cases;
            // bindService(BIND_AUTO_CREATE) still creates and binds the service.
        }
        bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.window.OnBackInvokedDispatcher dispatcher = getOnBackInvokedDispatcher();
            if (dispatcher != null) {
                dispatcher.registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        new android.window.OnBackInvokedCallback() {
                            @Override
                            public void onBackInvoked() {
                                handleBack();
                            }
                        });
            }
        }
        switchTab(Tab.HOME);
        main.postDelayed(ticker, 500L);
        AppUpdate persistedUpdate = updateClient.pendingMandatoryUpdate();
        if (persistedUpdate != null) {
            engageMandatoryUpdateGate(persistedUpdate);
        } else {
            requestNotificationPermissionOnce();
            handleIntent(getIntent());
        }
        checkForUpdates(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (updateClient != null) {
            AppUpdate pending = updateClient.pendingMandatoryUpdate();
            if (pending == null && isBlockedByMandatoryUpdate()) {
                updateGateSheet.hide();
                syncOverlayAccessibility();
            } else if (pending != null && !isBlockedByMandatoryUpdate()) {
                engageMandatoryUpdateGate(pending);
            }
        }
        if (isBlockedByMandatoryUpdate()) {
            updateGateSheet.onHostResumed();
            return;
        }
        if (lastUpdateCheckRealtime > 0L
                && SystemClock.elapsedRealtime() - lastUpdateCheckRealtime >= UPDATE_RECHECK_INTERVAL_MS) {
            checkForUpdates(false);
        }
        if (miniPlayer != null) {
            miniPlayer.update(service);
        }
        if (playerSheet != null && playerSheet.isShowing()) {
            playerSheet.update();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        main.removeCallbacks(ticker);
        if (activeDownloadSignal != null) {
            activeDownloadSignal.cancel();
        }
        if (activeDownloadTask != null) {
            activeDownloadTask.cancel(true);
        }
        if (service != null) {
            service.removeListener(playbackListener);
        }
        if (playerSheet != null) {
            playerSheet.release();
        }
        if (collectionSheet != null) {
            collectionSheet.release();
        }
        if (recapSheet != null) {
            recapSheet.release();
        }
        if (updateGateSheet != null) {
            updateGateSheet.release();
        }
        if (homeScreen != null) {
            homeScreen.release();
        }
        if (searchScreen != null) {
            searchScreen.release();
        }
        if (libraryScreen != null) {
            libraryScreen.release();
        }
        if (podcastsScreen != null) {
            podcastsScreen.release();
        }
        if (settingsScreen != null) {
            settingsScreen.release();
        }
        if (bound) {
            unbindService(connection);
            bound = false;
        }
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    private void handleBack() {
        if (isBlockedByMandatoryUpdate()) {
            // Mandatory updates cannot be dismissed; Back closes the activity.
            finish();
            return;
        }
        if (overlay != null) {
            for (int i = overlay.getChildCount() - 1; i >= 0; i--) {
                View sheetView = overlay.getChildAt(i);
                if (sheetView.getVisibility() != View.VISIBLE) {
                    continue;
                }
                if (recapSheet != null && sheetView == recapSheet.view()) {
                    recapSheet.hide();
                    syncOverlayAccessibility();
                    return;
                }
                if (queueSheet != null && sheetView == queueSheet.view()) {
                    queueSheet.hide();
                    syncOverlayAccessibility();
                    return;
                }
                if (collectionSheet != null && sheetView == collectionSheet.view()) {
                    collectionSheet.hide();
                    syncOverlayAccessibility();
                    return;
                }
                if (playerSheet != null && sheetView == playerSheet.view()) {
                    playerSheet.hide();
                    syncOverlayAccessibility();
                    return;
                }
            }
        }
        if (tab == Tab.LIBRARY && libraryScreen != null && libraryScreen.closeOpenPlaylist()) {
            return;
        }
        if (tab != Tab.HOME) {
            switchTab(Tab.HOME);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            finish();
        } else {
            super.onBackPressed();
        }
    }

    private void syncOverlayAccessibility() {
        if (column == null) {
            return;
        }
        boolean updateBlocking = isBlockedByMandatoryUpdate();
        boolean anyOverlayVisible = updateBlocking
                || (playerSheet != null && playerSheet.isShowing())
                || (collectionSheet != null && collectionSheet.isShowing())
                || (queueSheet != null && queueSheet.isShowing())
                || (recapSheet != null && recapSheet.isShowing());
        column.setImportantForAccessibility(anyOverlayVisible
                ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    private void enableEdgeToEdge() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.setSystemBarsAppearance(Theme.LIGHT_SYSTEM_BARS
                                ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS : 0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | (Theme.LIGHT_SYSTEM_BARS
                                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        }
    }

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Theme.BG);

        column = Ui.column(this);
        contentContainer = new FrameLayout(this);
        column.addView(contentContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        miniPlayer = new MiniPlayer(this, new MiniPlayer.Listener() {
            @Override
            public void onOpenPlayer() {
                openPlayer();
            }

            @Override
            public void onToggle() {
                if (service != null) {
                    service.toggle();
                }
            }

            @Override
            public void onNext() {
                if (service != null) {
                    service.next();
                }
            }
        });
        miniPlayer.setVisibility(View.GONE);
        column.addView(miniPlayer);

        bottomNav = new BottomNav(this, new BottomNav.Listener() {
            @Override
            public void onTabSelected(Tab selected) {
                switchTab(selected);
            }
        });
        column.addView(bottomNav);

        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay = new FrameLayout(this);
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        playerSheet = new PlayerSheet(this);
        overlay.addView(playerSheet.view(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        collectionSheet = new CollectionSheet(this);
        overlay.addView(collectionSheet.view(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        queueSheet = new QueueSheet(this);
        overlay.addView(queueSheet.view(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        recapSheet = new RecapSheet(this);
        overlay.addView(recapSheet.view(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        updateGateSheet = new UpdateGateSheet(this, new Runnable() {
            @Override
            public void run() {
                checkForUpdates(true);
            }
        });
        overlay.addView(updateGateSheet.view(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                syncOverlayAccessibility();
            }
        });

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                int top;
                int bottom;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.graphics.Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    top = bars.top;
                    bottom = bars.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                column.setPadding(0, top, 0, bottom);
                // Pad each sheet's root instead of the transparent overlay container so
                // sheet backgrounds/gradients draw edge-to-edge behind system bars.
                playerSheet.view().setPadding(0, top, 0, bottom);
                collectionSheet.view().setPadding(0, top, 0, bottom);
                queueSheet.view().setPadding(0, top, 0, bottom);
                recapSheet.view().setPadding(0, top, 0, bottom);
                updateGateSheet.view().setPadding(0, top, 0, bottom);
                return insets;
            }
        });
        root.requestApplyInsets();
        return root;
    }

    private void switchTab(Tab selected) {
        tab = selected;
        currentScreen = screenFor(selected);
        contentContainer.removeAllViews();
        currentScreen.refresh();
        contentContainer.addView(currentScreen.view());
        bottomNav.setSelected(selected);
    }

    private Screen screenFor(Tab selected) {
        switch (selected) {
            case SEARCH:
                if (searchScreen == null) {
                    searchScreen = new SearchScreen(this);
                }
                return searchScreen;
            case LIBRARY:
                if (libraryScreen == null) {
                    libraryScreen = new LibraryScreen(this);
                }
                return libraryScreen;
            case PODCASTS:
                if (podcastsScreen == null) {
                    podcastsScreen = new PodcastsScreen(this);
                }
                return podcastsScreen;
            case SETTINGS:
                if (settingsScreen == null) {
                    settingsScreen = new SettingsScreen(this);
                }
                return settingsScreen;
            case HOME:
            default:
                if (homeScreen == null) {
                    homeScreen = new HomeScreen(this);
                }
                return homeScreen;
        }
    }

    private void requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (settings.notificationsAsked()) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            settings.setNotificationsAsked(true);
            return;
        }
        settings.setNotificationsAsked(true);
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                REQUEST_NOTIFICATIONS);
    }

    /* ==================================================================== Host */

    @Override
    public Context context() {
        return this;
    }

    @Override
    public boolean isAlive() {
        return !destroyed;
    }

    @Override
    public PlaybackService service() {
        return service;
    }

    @Override
    public Library library() {
        return library;
    }

    @Override
    public Settings settings() {
        return settings;
    }

    @Override
    public Downloads downloads() {
        return downloads;
    }

    @Override
    public MusicProvider provider() {
        return provider;
    }

    @Override
    public Handler main() {
        return main;
    }

    @Override
    public ExecutorService io() {
        return io;
    }

    @Override
    public void play(List<MediaItem> items, int index) {
        if (isBlockedByMandatoryUpdate()) {
            return;
        }
        List<MediaItem> playable = new ArrayList<>();
        int mapped = 0;
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                MediaItem item = items.get(i);
                if (item != null && !item.isBrowsable() && item.isPlayable()) {
                    if (i <= index) {
                        mapped = playable.size();
                    }
                    playable.add(item);
                }
            }
        }
        if (playable.isEmpty()) {
            showToast("Open an album or playlist to load its songs first.");
            return;
        }
        if (mapped >= playable.size()) {
            mapped = playable.size() - 1;
        }
        if (service == null) {
            pendingQueue = playable;
            pendingIndex = mapped;
            showToast("Preparing playback…");
            return;
        }
        service.play(playable, mapped);
    }

    @Override
    public void playSingle(MediaItem item) {
        if (item == null) {
            return;
        }
        List<MediaItem> single = new ArrayList<>();
        single.add(item);
        play(single, 0);
    }

    @Override
    public void addToQueue(MediaItem item) {
        if (item == null || isBlockedByMandatoryUpdate()) {
            return;
        }
        if (service == null) {
            showToast("Playback is still starting…");
            return;
        }
        service.addToQueue(item);
        showToast("Added to queue: " + item.title);
    }

    @Override
    public void quickPlay() {
        if (isBlockedByMandatoryUpdate()) {
            return;
        }
        List<MediaItem> liked = library.list(Library.LIKED);
        if (!liked.isEmpty()) {
            play(liked, 0);
            return;
        }
        showToast("Finding something to play…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                final List<MediaItem> found = new ArrayList<>();
                try {
                    List<MediaItem> picks = provider.quickPicks();
                    if (picks == null || picks.isEmpty()) {
                        picks = provider.search("popular music", MusicProvider.FILTER_SONGS);
                    }
                    if (picks != null) {
                        for (MediaItem item : picks) {
                            if (item != null && !item.isBrowsable() && item.isPlayable()) {
                                found.add(item);
                            }
                        }
                    }
                } catch (final Exception error) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            showToast("Quick play unavailable: " + error.getMessage());
                        }
                    });
                    return;
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAlive()) {
                            return;
                        }
                        if (found.isEmpty()) {
                            showToast("No quick picks were returned.");
                            return;
                        }
                        play(found, 0);
                    }
                });
            }
        });
    }

    @Override
    public void openCollection(MediaItem item) {
        if (item == null || isBlockedByMandatoryUpdate()) {
            return;
        }
        if (item.isArtist()) {
            collectionSheet.view().bringToFront();
            collectionSheet.show(item);
            syncOverlayAccessibility();
            return;
        }
        if (item.isLocalPlaylist()) {
            switchTab(Tab.LIBRARY);
            if (libraryScreen != null) {
                libraryScreen.openLocalPlaylist(item);
            }
            return;
        }
        collectionSheet.view().bringToFront();
        collectionSheet.show(item);
        syncOverlayAccessibility();
    }

    @Override
    public void openArtist(MediaItem item) {
        if (item != null && !isBlockedByMandatoryUpdate()) {
            collectionSheet.view().bringToFront();
            collectionSheet.show(item);
            syncOverlayAccessibility();
        }
    }

    @Override
    public void openPlayer() {
        if (isBlockedByMandatoryUpdate()) {
            return;
        }
        playerSheet.view().bringToFront();
        playerSheet.show();
        syncOverlayAccessibility();
    }

    @Override
    public void openInsights() {
        if (isBlockedByMandatoryUpdate()) {
            return;
        }
        recapSheet.view().bringToFront();
        recapSheet.show();
        syncOverlayAccessibility();
    }

    @Override
    public void openLibrary() {
        switchTab(Tab.LIBRARY);
    }

    @Override
    public void openPodcasts() {
        switchTab(Tab.PODCASTS);
    }

    @Override
    public void addPodcastFeed() {
        if (isBlockedByMandatoryUpdate() || !isAlive()) {
            return;
        }
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("https://example.com/podcast/feed.xml");
        input.setSingleLine(true);
        input.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Add podcast RSS feed")
                .setMessage("Paste a public https:// RSS or Atom podcast feed URL to subscribe "
                        + "directly.")
                .setView(input)
                .setPositiveButton("Subscribe", null)
                .setNegativeButton("Cancel", null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface dialogInterface) {
                final Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                positive.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        final String url = input.getText().toString().trim();
                        if (url.length() == 0) {
                            showToast("Paste a podcast RSS feed URL first.");
                            return;
                        }
                        positive.setEnabled(false);
                        positive.setText("Checking…");
                        io.execute(new Runnable() {
                            @Override
                            public void run() {
                                MediaItem fetchedShow = null;
                                String failureValue = null;
                                try {
                                    fetchedShow = PodcastFeedClient.shared().fetchShow(url);
                                } catch (IOException error) {
                                    failureValue = error.getMessage();
                                }
                                final MediaItem show = fetchedShow;
                                final String failure = failureValue;
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!isAlive() || !dialog.isShowing()) {
                                            return;
                                        }
                                        positive.setEnabled(true);
                                        positive.setText("Subscribe");
                                        if (show == null) {
                                            showToast("Could not add feed: "
                                                    + (failure == null ? "invalid RSS feed" : failure));
                                            return;
                                        }
                                        if (!library.contains(Library.PODCASTS, show)) {
                                            library.toggle(Library.PODCASTS, show);
                                        }
                                        showToast("Subscribed to " + show.title);
                                        dialog.dismiss();
                                        refreshCurrentScreen();
                                        openCollection(show);
                                    }
                                });
                            }
                        });
                    }
                });
            }
        });
        dialog.show();
    }

    @Override
    public void openSearch(String query) {
        openSearch(query, null);
    }

    @Override
    public void openSearch(String query, String filter) {
        switchTab(Tab.SEARCH);
        if (searchScreen != null) {
            if (filter != null && filter.length() > 0) {
                searchScreen.setFilter(filter);
            }
            if (query != null && query.trim().length() > 0) {
                searchScreen.submit(query.trim());
            }
        }
    }

    @Override
    public void restoreSession() {
        if (isBlockedByMandatoryUpdate()) {
            return;
        }
        if (service == null) {
            pendingRestore = true;
            showToast("Resuming playback…");
            return;
        }
        service.restoreQueue();
        openPlayer();
    }

    @Override
    public void showQueue() {
        if (isBlockedByMandatoryUpdate()) {
            return;
        }
        queueSheet.view().bringToFront();
        queueSheet.show();
        syncOverlayAccessibility();
    }

    @Override
    public void showTrackMenu(final MediaItem item) {
        if (item == null || isBlockedByMandatoryUpdate()) {
            return;
        }
        if (item.isPodcast()) {
            // A show is "saved" by subscribing, which lives in its own list.
            final boolean subscribed = library.contains(Library.PODCASTS, item);
            String[] options = {subscribed ? "Unsubscribe" : "Subscribe", "Open"};
            new AlertDialog.Builder(this)
                    .setTitle(item.title)
                    .setItems(options, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            if (which == 0) {
                                boolean now = library.toggle(Library.PODCASTS, item);
                                showToast(now ? "Subscribed to " + item.title
                                        : "Unsubscribed from " + item.title);
                                refreshCurrentScreen();
                            } else {
                                openCollection(item);
                            }
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        if (item.isBrowsable()) {
            boolean saved = library.contains(Library.COLLECTIONS, item)
                    || library.contains(Library.ARTISTS, item);
            String[] options = {saved ? "Remove from library" : "Save to library",
                    item.isArtist() ? "Open artist" : "Open"};
            new AlertDialog.Builder(this)
                    .setTitle(item.title)
                    .setItems(options, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            if (which == 0) {
                                if (item.isArtist()) {
                                    library.toggle(Library.ARTISTS, item);
                                    showToast(library.contains(Library.ARTISTS, item)
                                            ? "Artist saved" : "Artist removed");
                                } else {
                                    library.toggle(Library.COLLECTIONS, item);
                                    showToast(library.contains(Library.COLLECTIONS, item)
                                            ? "Saved to library" : "Removed from library");
                                }
                                refreshCurrentScreen();
                            } else if (item.isArtist()) {
                                openArtist(item);
                            } else {
                                openCollection(item);
                            }
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }

        if (item.isEpisode()) {
            final EpisodeProgress progress = new EpisodeProgress(this);
            final boolean played = progress.isPlayed(item.identity());
            final boolean offline = downloads.isDownloaded(item);
            String[] options = {
                    "Play episode",
                    "Add to queue",
                    offline ? "Downloaded" : "Download offline",
                    played ? "Mark as unplayed" : "Mark as played"
            };
            new AlertDialog.Builder(this)
                    .setTitle(item.title)
                    .setItems(options, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            switch (which) {
                                case 0:
                                    playSingle(item);
                                    break;
                                case 1:
                                    addToQueue(item);
                                    break;
                                case 2:
                                    if (!offline) {
                                        download(item);
                                    } else {
                                        showToast("Already downloaded.");
                                    }
                                    break;
                                case 3:
                                    progress.markPlayed(item.identity(), !played);
                                    showToast(!played ? "Marked as played" : "Marked as unplayed");
                                    refreshCurrentScreen();
                                    break;
                                default:
                                    break;
                            }
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }

        final boolean liked = library.contains(Library.LIKED, item);
        final boolean offline = downloads.isDownloaded(item);
        String[] options = {liked ? "Remove from Liked Songs" : "Add to Liked Songs",
                "Add to playlist", offline ? "Downloaded" : "Download offline",
                "Add to queue", "Go to artist", "Start radio"};
        new AlertDialog.Builder(this)
                .setTitle(item.title)
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        switch (which) {
                            case 0:
                                toggleLike(item);
                                break;
                            case 1:
                                addToPlaylist(item);
                                break;
                            case 2:
                                if (!offline) {
                                    download(item);
                                } else {
                                    showToast("Already downloaded.");
                                }
                                break;
                            case 3:
                                addToQueue(item);
                                break;
                            case 4:
                                if (item.author.length() > 0) {
                                    openArtistByName(item.author);
                                } else {
                                    showToast("No artist is listed for this track.");
                                }
                                break;
                            case 5:
                                startRadio(item);
                                break;
                            default:
                                break;
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void toggleLike(MediaItem item) {
        if (item == null) {
            return;
        }
        boolean liked = library.toggle(Library.LIKED, item);
        showToast(liked ? "Added to Liked Songs" : "Removed from Liked Songs");
        refreshCurrentScreen();
        if (playerSheet != null) {
            playerSheet.update();
        }
    }

    @Override
    public boolean isLiked(MediaItem item) {
        return item != null && library.contains(Library.LIKED, item);
    }

    @Override
    public void download(final MediaItem item) {
        if (item == null || !isAlive()) {
            return;
        }
        if (activeDownloadSignal != null) {
            showToast(activeDownloadSignal.isCancelled()
                    ? "The cancelled download is still stopping. Try again in a moment."
                    : "A download is already running. Cancel it before starting another.");
            return;
        }
        if (item.localUri.length() > 0) {
            showToast("This song is already offline.");
            return;
        }
        if (item.id.length() == 0) {
            showToast("Play an online song first.");
            return;
        }
        if (downloads.isDownloaded(item)) {
            showToast("Already downloaded.");
            return;
        }

        final Downloads.CancellationSignal cancellation = new Downloads.CancellationSignal();
        activeDownloadSignal = cancellation;
        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Downloading")
                .setMessage(item.title)
                .setView(bar)
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialogInterface, int which) {
                        cancellation.cancel();
                        showToast("Cancelling download…");
                    }
                })
                .setCancelable(true)
                .create();
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialogInterface) {
                cancellation.cancel();
            }
        });
        dialog.show();

        try {
            activeDownloadTask = io.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        final MediaItem saved = downloads.downloadSync(item,
                                new Downloads.Callback() {
                                    @Override
                                    public void onProgress(final int percent, final long done,
                                                           final long total) {
                                        if (!isAlive() || cancellation.isCancelled()) {
                                            return;
                                        }
                                        main.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                if (!isAlive() || cancellation.isCancelled()
                                                        || !dialog.isShowing()) {
                                                    return;
                                                }
                                                if (percent >= 0) {
                                                    bar.setProgress(percent);
                                                } else if (total > 0) {
                                                    bar.setProgress((int) Math.min(99L,
                                                            done * 100L / total));
                                                }
                                            }
                                        });
                                    }
                                }, cancellation);
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!isAlive()) {
                                    return;
                                }
                                clearDownloadRequest(cancellation);
                                if (dialog.isShowing()) {
                                    dialog.dismiss();
                                }
                                if (cancellation.isCancelled()) {
                                    showToast("Download finished as cancellation arrived; kept offline.");
                                    refreshCurrentScreen();
                                    return;
                                }
                                showToast("Saved offline: " + saved.title);
                                refreshCurrentScreen();
                            }
                        });
                    } catch (final Exception error) {
                        final boolean cancelled = cancellation.isCancelled()
                                || Thread.currentThread().isInterrupted();
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!isAlive()) {
                                    return;
                                }
                                clearDownloadRequest(cancellation);
                                if (dialog.isShowing()) {
                                    dialog.dismiss();
                                }
                                if (cancelled) {
                                    showToast("Download cancelled.");
                                } else {
                                    String message = error.getMessage();
                                    showToast("Download failed: "
                                            + (message == null ? "invalid audio or network error" : message));
                                }
                            }
                        });
                    }
                }
            });
        } catch (RuntimeException rejected) {
            cancellation.cancel();
            clearDownloadRequest(cancellation);
            dialog.dismiss();
            showToast("A download could not be started.");
        }
    }

    private void clearDownloadRequest(Downloads.CancellationSignal signal) {
        if (activeDownloadSignal == signal) {
            activeDownloadSignal = null;
            activeDownloadTask = null;
        }
    }

    @Override
    public void addToPlaylist(final MediaItem item) {
        if (item == null) {
            return;
        }
        if (item.isPodcast()) {
            boolean subscribed = library.toggle(Library.PODCASTS, item);
            showToast(subscribed ? "Subscribed to " + item.title
                    : "Unsubscribed from " + item.title);
            refreshCurrentScreen();
            return;
        }
        if (item.isBrowsable()) {
            String key = item.isArtist() ? Library.ARTISTS : Library.COLLECTIONS;
            boolean saved = library.toggle(key, item);
            showToast(saved ? "Saved to library" : "Removed from library");
            refreshCurrentScreen();
            return;
        }
        final List<MediaItem> playlists = library.playlists();
        String[] labels = new String[playlists.size() + 1];
        labels[0] = "+ New playlist…";
        for (int i = 0; i < playlists.size(); i++) {
            labels[i + 1] = playlists.get(i).title;
        }
        new AlertDialog.Builder(this)
                .setTitle("Add to playlist")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            createPlaylistDialog(item);
                        } else {
                            MediaItem playlist = playlists.get(which - 1);
                            boolean added = library.addToPlaylist(playlist.id, item);
                            showToast(added
                                    ? "Added to " + playlist.title
                                    : "Already in " + playlist.title);
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void createPlaylist() {
        createPlaylistDialog(null);
    }

    private void createPlaylistDialog(final MediaItem firstTrack) {
        final EditText input = new EditText(this);
        input.setHint("Playlist name");
        input.setSingleLine(true);
        input.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        new AlertDialog.Builder(this)
                .setTitle("New local playlist")
                .setView(input)
                .setPositiveButton("Create", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String name = input.getText().toString().trim();
                        if (name.length() == 0 || name.length() > 100) {
                            showToast("Use a name between 1 and 100 characters.");
                            return;
                        }
                        MediaItem playlist = library.createPlaylist(name, firstTrack);
                        if (playlist != null) {
                            showToast("Created " + playlist.title);
                        }
                        refreshCurrentScreen();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void openArtistByName(final String name) {
        showToast("Finding " + name + "…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                final List<MediaItem> artists;
                try {
                    artists = provider.search(name, MusicProvider.FILTER_ARTISTS);
                } catch (final Exception error) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            showToast("Artist unavailable: " + error.getMessage());
                        }
                    });
                    return;
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAlive()) {
                            return;
                        }
                        if (artists.isEmpty()) {
                            showToast("No artist profile was found.");
                        } else {
                            openArtist(artists.get(0));
                        }
                    }
                });
            }
        });
    }

    @Override
    public void startRadio(final MediaItem item) {
        if (item == null) {
            return;
        }
        if (item.isEpisode()) {
            // Radio is a music concept; an episode is not a sensible seed.
            showToast("Radio isn't available for podcast episodes.");
            return;
        }
        showToast("Building radio from " + item.title + "…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                final List<MediaItem> radio = new ArrayList<>();
                final String[] failure = new String[1];
                radio.add(item);
                try {
                    // Provider mix first; a title search is the generic fallback.
                    List<MediaItem> seeds = provider.radio(item);
                    if (seeds == null || seeds.isEmpty()) {
                        String seed = (item.author.length() > 0 ? item.author + " " : "")
                                + item.title;
                        seeds = provider.search(seed, MusicProvider.FILTER_SONGS);
                    }
                    for (MediaItem seedItem : seeds) {
                        if (seedItem == null) {
                            continue;
                        }
                        if (!seedItem.isBrowsable() && !seedItem.isEpisode()
                                && !seedItem.identity().equals(item.identity())) {
                            radio.add(seedItem);
                        }
                        if (radio.size() >= 30) {
                            break;
                        }
                    }
                } catch (Exception error) {
                    failure[0] = error.getMessage();
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAlive()) {
                            return;
                        }
                        if (failure[0] != null) {
                            showToast("Radio unavailable: " + failure[0]);
                            return;
                        }
                        if (radio.size() == 1) {
                            showToast("No similar tracks were found; playing only this song.");
                        }
                        play(radio, 0);
                        if (service != null) {
                            service.setShuffle(true);
                        }
                    }
                });
            }
        });
    }

    @Override
    public void showToast(final String message) {
        if (!isAlive() || message == null || message.length() == 0) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                if (isAlive()) {
                    Toast.makeText(MusicActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    @Override
    public void shareText(final String chooserTitle, final String text) {
        if (!isAlive() || text == null || text.length() == 0) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!isAlive()) {
                    return;
                }
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("text/plain");
                share.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(share,
                        chooserTitle == null ? "Share" : chooserTitle));
            }
        });
    }

    @Override
    public void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        } else {
            showToast("Notifications are already allowed.");
        }
    }

    @Override
    public void checkForUpdates(final boolean manual) {
        if (!isAlive() || updateClient == null || updateCheckInFlight) {
            return;
        }
        updateCheckInFlight = true;
        if (manual && !isBlockedByMandatoryUpdate()) {
            showToast("Checking for updates…");
        }
        io.execute(new Runnable() {
            @Override
            public void run() {
                AppUpdateClient.CheckResult checkResult = null;
                String errorText = null;
                try {
                    checkResult = updateClient.checkLatest();
                } catch (IOException failure) {
                    errorText = failure.getMessage();
                } catch (RuntimeException unexpected) {
                    errorText = unexpected.getMessage();
                }
                final AppUpdateClient.CheckResult result = checkResult;
                final String failureMessage = errorText;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        updateCheckInFlight = false;
                        if (!isAlive()) {
                            return;
                        }
                        if (result == null) {
                            if (isBlockedByMandatoryUpdate()) {
                                updateGateSheet.onRecheckFailed(failureMessage);
                            } else if (manual) {
                                showToast("Update check failed: "
                                        + (failureMessage == null ? "network error" : failureMessage));
                            }
                            return;
                        }
                        lastUpdateCheckRealtime = SystemClock.elapsedRealtime();
                        if (result.status == AppUpdateClient.CheckResult.UPDATE_REQUIRED
                                && result.update != null) {
                            engageMandatoryUpdateGate(result.update);
                            return;
                        }
                        if (isBlockedByMandatoryUpdate()) {
                            updateGateSheet.hide();
                            syncOverlayAccessibility();
                        }
                        if (manual) {
                            if (result.status == AppUpdateClient.CheckResult.NOT_CONFIGURED) {
                                showToast("Automatic updates are not configured for this build.");
                            } else {
                                String ver = result.installedVersion.length() > 0
                                        ? result.installedVersion : "current";
                                showToast("You're on the latest version (" + ver + ").");
                            }
                        }
                    }
                });
            }
        });
    }

    private boolean isBlockedByMandatoryUpdate() {
        return updateGateSheet != null && updateGateSheet.isShowing();
    }

    private void engageMandatoryUpdateGate(AppUpdate update) {
        if (update == null || !isAlive()) {
            return;
        }
        pendingRestore = false;
        pendingQueue = null;
        if (recapSheet != null && recapSheet.isShowing()) {
            recapSheet.hide();
        }
        if (queueSheet != null && queueSheet.isShowing()) {
            queueSheet.hide();
        }
        if (collectionSheet != null && collectionSheet.isShowing()) {
            collectionSheet.hide();
        }
        if (playerSheet != null && playerSheet.isShowing()) {
            playerSheet.hide();
        }
        if (service != null) {
            service.pauseForMandatoryUpdate();
        }
        updateGateSheet.show(update, AppUpdateClient.installedVersionName(this));
        syncOverlayAccessibility();
    }

    @Override
    public void refreshCurrentScreen() {
        if (currentScreen != null) {
            currentScreen.refresh();
        }
        if (queueSheet != null && queueSheet.isShowing()) {
            queueSheet.render();
        }
        if (playerSheet != null && playerSheet.isShowing()) {
            playerSheet.update();
        }
    }

    /* ============================================================== deep links */

    private void handleIntent(Intent intent) {
        if (intent == null || intent.getData() == null || isBlockedByMandatoryUpdate()) {
            return;
        }
        try {
            onHandleViewIntent(intent.getData());
        } catch (Exception error) {
            showToast("Could not open link: " + error.getMessage());
        }
    }

    /**
     * Hook for provider-specific links. The framework declares no URL filters;
     * an app adds {@code VIEW} intent filters for its service and turns the
     * {@link Uri} into a track ({@link #playSingle}) or a collection
     * ({@link #openCollection}) here. Called on the main thread.
     */
    protected void onHandleViewIntent(Uri data) {
    }
}
