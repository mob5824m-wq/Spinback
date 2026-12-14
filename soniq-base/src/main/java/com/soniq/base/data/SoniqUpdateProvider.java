package com.soniq.base.data;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Zero-dependency read-only {@link ContentProvider} that exposes downloaded
 * update APKs from {@code <cacheDir>/soniq_updates/} to the Android system
 * package installer via {@code content://<applicationId>.soniq.update/<name>}.
 *
 * <p>Replaces {@code androidx.core.content.FileProvider} so {@code :soniq-base}
 * keeps its zero-runtime-dependency guarantee while honouring Android 7+ strict
 * URI rules.
 */
public final class SoniqUpdateProvider extends ContentProvider {

    public static final String MIME_APK = "application/vnd.android.package-archive";
    static final String SUBDIR = "soniq_updates";

    public static String authority(Context context) {
        return context.getPackageName() + ".soniq.update";
    }

    public static File updatesDirectory(Context context) {
        return new File(context.getApplicationContext().getCacheDir(), SUBDIR);
    }

    /** Mints a {@code content://} URI for a verified APK inside the update cache folder. */
    public static Uri uriForFile(Context context, File file) throws IOException {
        if (context == null || file == null) {
            throw new IOException("Missing update file.");
        }
        File root = updatesDirectory(context).getCanonicalFile();
        File target = file.getCanonicalFile();
        String rootPrefix = root.getPath().endsWith(File.separator)
                ? root.getPath()
                : root.getPath() + File.separator;
        if (!target.getPath().startsWith(rootPrefix) || !target.isFile()) {
            throw new IOException("Update APK is outside the managed update cache.");
        }
        return new Uri.Builder()
                .scheme("content")
                .authority(authority(context))
                .appendPath(target.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return MIME_APK;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolveFile(uri);
        } catch (FileNotFoundException missing) {
            throw new IllegalArgumentException("Update APK not found: " + uri, missing);
        }
        String[] columns = projection != null ? projection : new String[]{
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE
        };
        String[] names = new String[columns.length];
        Object[] values = new Object[columns.length];
        int count = 0;
        for (int i = 0; i < columns.length; i++) {
            String column = columns[i];
            if (OpenableColumns.DISPLAY_NAME.equals(column)) {
                names[count] = OpenableColumns.DISPLAY_NAME;
                values[count] = file.getName();
                count++;
            } else if (OpenableColumns.SIZE.equals(column)) {
                names[count] = OpenableColumns.SIZE;
                values[count] = Long.valueOf(file.length());
                count++;
            }
        }
        String[] trimmedNames = new String[count];
        Object[] trimmedValues = new Object[count];
        System.arraycopy(names, 0, trimmedNames, 0, count);
        System.arraycopy(values, 0, trimmedValues, 0, count);
        MatrixCursor cursor = new MatrixCursor(trimmedNames, 1);
        cursor.addRow(trimmedValues);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new SecurityException("SoniqUpdateProvider is read-only.");
        }
        File file = resolveFile(uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("SoniqUpdateProvider is read-only.");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("SoniqUpdateProvider is read-only.");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("SoniqUpdateProvider is read-only.");
    }

    private File resolveFile(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        if (context == null || uri == null) {
            throw new FileNotFoundException("Invalid update URI.");
        }
        String name = uri.getLastPathSegment();
        if (name == null || name.length() == 0
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || "..".equals(name) || ".".equals(name)) {
            throw new FileNotFoundException("Invalid update filename.");
        }
        try {
            File root = updatesDirectory(context).getCanonicalFile();
            File candidate = new File(root, name).getCanonicalFile();
            String rootPrefix = root.getPath().endsWith(File.separator)
                    ? root.getPath()
                    : root.getPath() + File.separator;
            if (!candidate.getPath().startsWith(rootPrefix) || !candidate.isFile()) {
                throw new FileNotFoundException("Update file does not exist.");
            }
            return candidate;
        } catch (IOException error) {
            throw new FileNotFoundException("Could not resolve update file: " + error.getMessage());
        }
    }
}
