package com.dowetechnologies.taximeter;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

public final class ExportProvider extends ContentProvider {
    static final String DIRECTORY = "exports";
    @Override public boolean onCreate() { return true; }

    private File file(Uri uri) {
        String name = uri.getLastPathSegment();
        if (uri.getPathSegments().size() == 1 && AppUpdater.APK.equals(name)) {
            return new File(getContext().getCacheDir(), name);
        }
        if (uri.getPathSegments().size() != 1 || name == null || !name.matches("[a-zA-Z0-9_-]+\\.(pdf|txt|csv)"))
            throw new IllegalArgumentException("Unknown export.");
        return new File(new File(getContext().getCacheDir(), DIRECTORY), name);
    }

    @Override public String getType(Uri uri) {
        String name = file(uri).getName();
        if (AppUpdater.APK.equals(name)) return AppUpdater.APK_TYPE;
        return name.endsWith(".pdf") ? "application/pdf" : name.endsWith(".csv") ? "text/csv" : "text/plain";
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read-only export.");
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        File file = file(uri);
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor result = new MatrixCursor(columns);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = file.getName();
            if (OpenableColumns.SIZE.equals(columns[i])) row[i] = file.length();
        }
        result.addRow(row);
        return result;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
