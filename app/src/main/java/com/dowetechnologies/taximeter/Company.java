package com.dowetechnologies.taximeter;

import android.content.ContentResolver;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

final class Company {
    static final int LOGO_REQUEST = 408;
    static final String NAME = "companyName", ADDRESS = "companyAddress", PHONE = "companyPhone", LOGO = "companyLogo";
    static final String[] FIELDS = {NAME, ADDRESS, PHONE, LOGO};
    private static final int LOGO_SIZE = 256;

    static List<String> receiptLines(SharedPreferences prefs) {
        List<String> lines = new ArrayList<>();
        for (String field : new String[]{NAME, ADDRESS, PHONE}) {
            for (String line : prefs.getString(field, "").split("\\r?\\n")) {
                if (!line.trim().isEmpty()) lines.add(line.trim());
            }
        }
        return lines;
    }

    static Bitmap logo(SharedPreferences prefs) {
        String value = prefs.getString(LOGO, "");
        if (value.isEmpty() || value.length() > 400_000) return null;
        try {
            byte[] bytes = Base64.decode(value, Base64.DEFAULT);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth > LOGO_SIZE || bounds.outHeight > LOGO_SIZE) return null;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    static String readLogo(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = resolver.openInputStream(uri)) { BitmapFactory.decodeStream(input, null, options); }
        int largest = Math.max(options.outWidth, options.outHeight);
        if (largest <= 0) throw new IOException("Unsupported image.");
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (largest / options.inSampleSize > LOGO_SIZE * 2) options.inSampleSize *= 2;
        Bitmap source;
        try (InputStream input = resolver.openInputStream(uri)) { source = BitmapFactory.decodeStream(input, null, options); }
        if (source == null) throw new IOException("Could not decode image.");
        float scale = Math.min(1f, (float) LOGO_SIZE / Math.max(source.getWidth(), source.getHeight()));
        Bitmap logo = Bitmap.createScaledBitmap(source, Math.max(1, Math.round(source.getWidth() * scale)),
                Math.max(1, Math.round(source.getHeight() * scale)), true);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (!logo.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("Could not save image.");
            return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP);
        } finally {
            if (logo != source) logo.recycle();
            source.recycle();
        }
    }
}
