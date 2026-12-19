package com.example.backport;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/** A tiny read-only provider used to hand an APK to the installer/share sheet. */
public final class PatchedApkProvider extends ContentProvider {
    private static final String[] PROJECTION = {
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE
    };

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode) && !"rw".equals(mode) && !"rwt".equals(mode)) {
            throw new FileNotFoundException("Read-only provider");
        }
        File file;
        try {
            file = resolve(uri);
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        if (!file.isFile()) {
            throw new FileNotFoundException(file.getPath());
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolve(uri);
        } catch (IOException e) {
            return null;
        }
        if (!file.isFile()) {
            return null;
        }
        MatrixCursor cursor = new MatrixCursor(PROJECTION, 1);
        cursor.addRow(new Object[]{file.getName(), file.length()});
        return cursor;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    public static Uri uriForFile(android.content.Context context, File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(context.getPackageName() + ".files")
                .appendPath("patched")
                .appendPath(file.getName())
                .build();
    }

    private File resolve(Uri uri) throws IOException {
        List<String> segments = uri.getPathSegments();
        if (segments.size() != 2 || !"patched".equals(segments.get(0))) {
            throw new IOException("Unknown APK path");
        }
        File directory = new File(getContext().getCacheDir(), "patched").getCanonicalFile();
        File file = new File(directory, segments.get(1)).getCanonicalFile();
        String directoryPath = directory.getPath();
        if (!file.getPath().startsWith(directoryPath + File.separator)) {
            throw new IOException("Invalid APK path");
        }
        return file;
    }
}
