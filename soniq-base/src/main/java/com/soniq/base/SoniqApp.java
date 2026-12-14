package com.soniq.base;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

import com.soniq.base.provider.MusicProvider;

/**
 * Base {@code Application} for apps built on Soniq Base. Subclasses create
 * their {@link MusicProvider} once; the framework's service, activity, downloads
 * and scrobbling all read it from here.
 *
 * <pre>{@code
 * public final class MyApp extends SoniqApp {
 *     @Override protected MusicProvider createProvider() {
 *         return new MyProvider(this);
 *     }
 * }
 * }</pre>
 *
 * Declare the subclass with {@code android:name} in the app manifest.
 */
public abstract class SoniqApp extends Application {

    /**
     * Optional {@code <meta-data>} key naming the app's {@code "owner/repo"}
     * (or HTTPS {@code releases/latest} URL) for mandatory automatic APK updates.
     */
    public static final String META_UPDATE_GITHUB_REPO = "com.soniq.base.UPDATE_GITHUB_REPO";

    private MusicProvider provider;

    /**
     * Creates the provider. Override to do your own start-up work, but call
     * {@code super.onCreate()} first: the framework reads the provider from
     * here for the rest of the process lifetime.
     */
    @Override
    public void onCreate() {
        super.onCreate();
        provider = createProvider();
        if (provider == null) {
            throw new IllegalStateException("createProvider() returned null");
        }
    }

    /** Creates the app's music source. Called once, on the main thread, at startup. */
    protected abstract MusicProvider createProvider();

    public final MusicProvider provider() {
        return provider;
    }

    /**
     * GitHub {@code "owner/repo"} (or full HTTPS {@code releases/latest} API URL)
     * checked on launch for mandatory automatic APK updates.
     *
     * <p>By default reads {@link #META_UPDATE_GITHUB_REPO} from manifest
     * {@code <meta-data>}, falling back to {@code @string/soniq_update_github_repo}
     * (which Soniq's Gradle build populates automatically from {@code GITHUB_REPOSITORY}
     * or {@code git remote get-url origin}). Subclasses may also override this directly.
     */
    public String updateRepository() {
        return readConfiguredUpdateRepository(this);
    }

    /** Returns the update repository configured by the host {@link SoniqApp}. */
    public static String updateRepositoryOf(Context context) {
        if (context == null) {
            return "";
        }
        Context app = context.getApplicationContext();
        if (app instanceof SoniqApp) {
            String value = ((SoniqApp) app).updateRepository();
            return value == null ? "" : value.trim();
        }
        return readConfiguredUpdateRepository(app != null ? app : context);
    }

    private static String readConfiguredUpdateRepository(Context context) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    context.getPackageName(), PackageManager.GET_META_DATA);
            Bundle meta = info != null ? info.metaData : null;
            if (meta != null) {
                String fromMeta = meta.getString(META_UPDATE_GITHUB_REPO);
                if (fromMeta != null && fromMeta.trim().length() > 0) {
                    return fromMeta.trim();
                }
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        try {
            String fromResource = context.getString(R.string.soniq_update_github_repo);
            return fromResource == null ? "" : fromResource.trim();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /** The provider for the process; fails loudly if the app is not a {@link SoniqApp}. */
    public static MusicProvider providerOf(Context context) {
        Context app = context.getApplicationContext();
        if (app instanceof SoniqApp) {
            MusicProvider provider = ((SoniqApp) app).provider();
            if (provider != null) {
                return provider;
            }
        }
        throw new IllegalStateException("The Application must extend com.soniq.base.SoniqApp "
                + "and return a MusicProvider from createProvider().");
    }
}
