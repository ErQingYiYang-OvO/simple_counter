package com.simplecounter.mobile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.regex.Pattern;

public final class ExportProvider extends ContentProvider {
    static final String AUTHORITY = "com.simplecounter.mobile.exports";
    static final String MIME_TYPE = "text/csv";
    static final String DIRECTORY = "exports";
    private static final Pattern FILE_NAME = Pattern.compile("计数-.{1,80}\\.csv");

    @Override
    public boolean onCreate() {
        return true;
    }

    private File file(Uri uri) {
        String name = uri.getLastPathSegment();
        if (!AUTHORITY.equals(uri.getAuthority()) || uri.getPathSegments().size() != 1
                || name == null || !FILE_NAME.matcher(name).matches()
                || name.contains("/") || name.contains("\\")) {
            throw new IllegalArgumentException("Invalid export URI");
        }
        return new File(new File(getContext().getCacheDir(), DIRECTORY), name);
    }

    @Override
    public String getType(Uri uri) {
        file(uri);
        return MIME_TYPE;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        File file = file(uri);
        String[] columns = projection == null
                ? new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor results = new MatrixCursor(columns, 1);
        if (file.isFile()) {
            MatrixCursor.RowBuilder row = results.newRow();
            for (String column : columns) {
                switch (column) {
                    case OpenableColumns.DISPLAY_NAME:
                        row.add(file.getName());
                        break;
                    case OpenableColumns.SIZE:
                        row.add(file.length());
                        break;
                    default:
                        row.add(null);
                }
            }
        }
        return results;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("Read-only export");
        }
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
