package com.spinback.gplaymusic;

import android.os.Build;
import android.util.Log;

import com.soniq.base.SoniqApp;
import com.soniq.base.provider.MusicProvider;
import com.soniq.base.ui.Theme;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Application entry point: wires the Google Play Music themed provider into
 * the Soniq Base framework, applies the Google Play Music palette, and writes
 * uncaught exceptions to {@code Android/data/com.spinback.gplaymusic/files/last-crash.txt}
 * so release crashes remain readable without adb attached.
 *
 * <p>Uses warm light surfaces and an orange accent inspired by the original
 * Google Play Music redesign. Music comes from YouTube Music and podcasts from
 * Apple's public directory.
 */
public final class SpinbackApp extends SoniqApp {

    private static final String TAG = "Spinback";
    /** Written on a crash to {@code Android/data/<package>/files/last-crash.txt}. */
    public static final String CRASH_FILE = "last-crash.txt";
    /** Fallback GitHub repository slug when built outside a git checkout. */
    public static final String DEFAULT_UPDATE_REPO = "mob5824m-wq/Spinback";

    /** Google Play Music orange (2016–2020 identity). */
    public static final int GPLAY_ORANGE = 0xFFBF360C;
    /** Warm amber companion from the same orange family. */
    public static final int GPLAY_AMBER = 0xFFFF9800;

    @Override
    public void onCreate() {
        installCrashLog();
        super.onCreate();
        // Must run before any view is built; views read Theme fields when
        // they are constructed.
        Theme.customize(GPLAY_ORANGE, GPLAY_AMBER);
        Theme.BG = 0xFFF5F5F5;
        Theme.SURFACE = 0xFFFFFFFF;
        Theme.SURFACE_HIGH = 0xFFF0EFED;
        Theme.OUTLINE = 0xFFD8D6D3;
        Theme.TEXT = 0xFF212121;
        Theme.TEXT_DIM = 0xFF5F5F5F;
        Theme.TEXT_FAINT = 0xFF707070;
        Theme.LIGHT_SYSTEM_BARS = true;
        Theme.HOME_LABEL = "Listen Now";
        Theme.HOME_TITLE = "Listen Now";
        Theme.SEARCH_LABEL = "Explore";
        Theme.LIBRARY_LABEL = "My Music";
    }

    @Override
    protected MusicProvider createProvider() {
        return new GooglePlayMusicProvider(this);
    }

    @Override
    public String updateRepository() {
        String configured = super.updateRepository();
        return configured.length() > 0 ? configured : DEFAULT_UPDATE_REPO;
    }

    private void installCrashLog() {
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable failure) {
                writeCrash(thread, failure);
                if (previous != null) {
                    previous.uncaughtException(thread, failure);
                }
            }
        });
    }

    private void writeCrash(Thread thread, Throwable failure) {
        try {
            Log.e(TAG, "Uncaught exception on " + thread.getName(), failure);
        } catch (Throwable ignored) {
            // Logging must never be the reason a crash goes unreported.
        }
        try {
            File directory = getExternalFilesDir(null);
            if (directory == null) {
                directory = getFilesDir();
            }
            File target = new File(directory, CRASH_FILE);
            StringWriter trace = new StringWriter();
            PrintWriter writer = new PrintWriter(trace);
            writer.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date()));
            writer.println("Android " + Build.VERSION.RELEASE
                    + " (API " + Build.VERSION.SDK_INT + "), "
                    + Build.MANUFACTURER + " " + Build.MODEL);
            writer.println("Thread: " + thread.getName());
            writer.println();
            failure.printStackTrace(writer);
            writer.flush();
            FileWriter out = new FileWriter(target, false);
            try {
                out.write(trace.toString());
            } finally {
                out.close();
            }
            Log.e(TAG, "Crash written to " + target.getAbsolutePath());
        } catch (Throwable ignored) {
            // Nothing useful left to do, and the crash handler must not crash.
        }
    }
}
