package com.dowetechnologies.taximeter;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.*;
import android.print.*;
import android.widget.LinearLayout;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.*;

final class Records {
    static final int BACKUP = 401, RESTORE = 402, CSV = 403, TEXT = 404, IMPORT = 405, PRESET = 406, XML = 407;
    private final MainActivity app;
    private final Meter meter;

    Records(MainActivity app) { this.app = app; meter = app.meter; }

    void history() {
        LinearLayout list = app.screen("Hire history", "history");
        if (meter.hires.length() == 0) app.item(list, "No completed hires", "Finished trips and receipts appear here.", null);
        for (int i = meter.hires.length() - 1; i >= 0; i--) {
            Meter.Trip trip = new Meter.Trip(meter.hires.optJSONObject(i));
            app.item(list, formatDate(trip.data.optLong("started")),
                    trip.preset.optString("name") + "  ·  " + MainActivity.distance(trip) + "  ·  " + money(trip, trip.total()),
                    () -> receipt(trip));
        }
    }

    void totals() {
        LinearLayout list = app.screen("Totals", "totals");
        long since = meter.prefs.getLong("totalsSince", 0);
        if (since != 0) app.item(list, "Since last reset", formatDate(since), null);
        Map<String, long[]> totals = new LinkedHashMap<>();
        for (int i = 0; i < meter.hires.length(); i++) {
            Meter.Trip trip = new Meter.Trip(meter.hires.optJSONObject(i));
            if (trip.data.optLong("ended") < since) continue;
            long[] total = totals.computeIfAbsent(trip.currency(), key -> new long[4]);
            total[0]++;
            total[1] += trip.total();
            total[2] += trip.tip();
            total[3] += trip.tax();
        }
        for (var entry : totals.entrySet()) {
            String currency = entry.getKey();
            long[] value = entry.getValue();
            app.item(list, currency + Meter.digits(value[1]), value[0] + " hires   ·   Tips " + currency + Meter.digits(value[2])
                    + "   ·   Tax " + currency + Meter.digits(value[3]), null);
        }
        if (totals.isEmpty()) app.item(list, "No hires in this period", "", null);
        app.add(list, app.button("Reset totals", false, () -> new AlertDialog.Builder(app).setTitle("Reset totals?")
                .setMessage("Hire history and receipts will be kept.")
                .setNegativeButton("Cancel", null).setPositiveButton("Reset", (d, w) -> {
                    meter.prefs.edit().putLong("totalsSince", System.currentTimeMillis()).apply();
                    meter.event("Totals reset");
                    totals();
                }).show()), 10);
    }

    void events() {
        LinearLayout list = app.screen("Event log", "events");
        if (meter.events.length() == 0) app.item(list, "No meter events", "", null);
        for (int i = meter.events.length() - 1; i >= 0; i--) {
            JSONObject item = meter.events.optJSONObject(i);
            app.item(list, item.optString("text"), formatDate(item.optLong("at")), null);
        }
    }

    void receipt(Meter.Trip trip) {
        LinearLayout list = app.screen("Trip receipt", "receipt");
        Bitmap logo = Company.logo(meter.prefs);
        if (logo != null) {
            android.widget.ImageView image = new android.widget.ImageView(app);
            image.setImageBitmap(logo);
            image.setScaleType(android.widget.ImageView.ScaleType.FIT_START);
            image.setContentDescription("Company logo");
            list.addView(image, new LinearLayout.LayoutParams(app.dp(150), app.dp(80)));
        }
        for (String line : Company.receiptLines(meter.prefs)) app.add(list, app.text(line, 15, MainActivity.WHITE, false), 5);
        app.item(list, money(trip, trip.total()), trip.preset.optString("name") + "  ·  " + formatDate(trip.data.optLong("started")), null);
        for (String line : lines(trip)) app.add(list, app.text(line, 15, MainActivity.WHITE, false), 8);
        app.add(list, app.button("Share receipt PDF", true, () -> {
            try {
                File file = file("Taxi-Meter-receipt-" + trip.data.optString("id") + ".pdf");
                writePdf(trip, file);
                share(file, "application/pdf", "Taxi Meter receipt");
            } catch (IOException e) { app.toast("Could not create the receipt PDF."); }
        }), 18);
        app.add(list, app.button("Print receipt", false, () -> print(trip)), 8);
    }

    private static List<String> lines(Meter.Trip trip) {
        List<String> rows = new ArrayList<>();
        rows.add("Trip " + trip.data.optString("id"));
        rows.add("Distance · " + MainActivity.distance(trip));
        long secs = (long) trip.data.optDouble("seconds", 0);
        rows.add("Meter time · " + (secs / 60) + "m " + (secs % 60) + "s");
        rows.add("Metered fare · " + money(trip, trip.fare()));
        var extras = trip.preset.optJSONArray("extras");
        for (int i = 0; i < extras.length(); i++) {
            if (trip.quantity(i) > 0) rows.add(extras.optJSONObject(i).optString("name") + " × " + trip.quantity(i) + " · " + money(trip, trip.extra(i)));
        }
        if (trip.discount() > 0) rows.add("Discount · −" + money(trip, trip.discount()));
        if (trip.tax() > 0) rows.add("Tax · " + money(trip, trip.tax()));
        if (trip.tip() > 0) rows.add("Tip · " + money(trip, trip.tip()));
        return rows;
    }

    private static String money(Meter.Trip trip, long cents) { return trip.currency() + Meter.digits(cents); }
    private static String formatDate(long epoch) { return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(epoch)); }

    private void writePdf(Meter.Trip trip, File file) throws IOException {
        try (OutputStream stream = new FileOutputStream(file)) {
            writePdf(trip, stream, 612, 792, Collections.singletonList(PageRange.ALL_PAGES));
        }
    }

    private void writePdf(Meter.Trip trip, OutputStream output, int width, int height, List<PageRange> ranges) throws IOException {
        List<String> body = Company.receiptLines(meter.prefs);
        body.addAll(lines(trip));
        Bitmap logo = Company.logo(meter.prefs);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(11);
        List<String> wrapped = new ArrayList<>();
        body.add("Total fare · " + money(trip, trip.total()));
        for (String row : body) {
            String remaining = row;
            while (!remaining.isEmpty()) {
                int count = Math.max(1, paint.breakText(remaining, true, width - 72, null));
                wrapped.add(remaining.substring(0, count));
                remaining = remaining.substring(count);
            }
        }
        int rowsPerPage = Math.max(1, (height - 140) / 17);
        int pages = (wrapped.size() + rowsPerPage - 1) / rowsPerPage;
        PdfDocument document = new PdfDocument();
        try {
            for (int pageIndex = 0; pageIndex < pages; pageIndex++) {
                final int current = pageIndex;
                if (ranges.stream().noneMatch(range -> current >= range.getStart() && current <= range.getEnd())) continue;
                PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(width, height, pageIndex + 1).create());
                Canvas canvas = page.getCanvas();
                paint.setColor(0xff101317);
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                paint.setTextSize(Math.min(23, (width - (logo == null ? 72 : 132)) / 9f));
                canvas.drawText("Taxi Meter Receipt", 36, 56, paint);
                if (logo != null) {
                    float scale = 48f / Math.max(logo.getWidth(), logo.getHeight());
                    float right = width - 36f;
                    canvas.drawBitmap(logo, null,
                            new RectF(right - logo.getWidth() * scale, 37, right, 37 + logo.getHeight() * scale), paint);
                }
                paint.setTypeface(Typeface.DEFAULT);
                paint.setTextSize(11);
                canvas.drawText(formatDate(trip.data.optLong("started")), 36, 78, paint);
                canvas.drawLine(36, 94, width - 36, 94, paint);
                int end = Math.min(wrapped.size(), (pageIndex + 1) * rowsPerPage);
                float y = 115;
                for (int i = pageIndex * rowsPerPage; i < end; i++, y += 17)
                    canvas.drawText(wrapped.get(i), 36, y, paint);
                document.finishPage(page);
            }
            document.writeTo(output);
        } finally {
            document.close();
            if (logo != null) logo.recycle();
        }
    }

    private void print(Meter.Trip trip) {
        PrintManager manager = app.getSystemService(PrintManager.class);
        manager.print("Taxi Meter receipt", new PrintDocumentAdapter() {
            private PrintAttributes attributes;
            @Override public void onLayout(PrintAttributes old, PrintAttributes next, CancellationSignal cancel,
                                           LayoutResultCallback callback, Bundle extras) {
                if (cancel.isCanceled()) { callback.onLayoutCancelled(); return; }
                attributes = next;
                callback.onLayoutFinished(new PrintDocumentInfo.Builder("Taxi-Meter-receipt.pdf")
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN).build(), !next.equals(old));
            }

            @Override public void onWrite(PageRange[] pages, ParcelFileDescriptor destination, CancellationSignal cancel, WriteResultCallback callback) {
                if (cancel.isCanceled()) { callback.onWriteCancelled(); return; }
                try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(destination)) {
                    var size = attributes.getMediaSize();
                    int width = size == null ? 612 : size.getWidthMils() * 72 / 1000;
                    int height = size == null ? 792 : size.getHeightMils() * 72 / 1000;
                    writePdf(trip, output, width, height, Arrays.asList(pages));
                    callback.onWriteFinished(pages);
                } catch (IOException | RuntimeException e) { callback.onWriteFailed("Could not write receipt."); }
            }
        }, new PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.NA_LETTER).build());
    }

    void exportLogs() {
        String[] actions = {"Share CSV", "Share plain text", "Save CSV", "Save plain text"};
        new AlertDialog.Builder(app).setTitle("Export hire logs").setItems(actions, (d, index) -> {
            if (index >= 2) {
                create(index == 2 ? CSV : TEXT, index == 2 ? "text/csv" : "text/plain", index == 2 ? "Taxi-Meter-hires.csv" : "Taxi-Meter-hires.txt");
                return;
            }
            try {
                File export = file(index == 0 ? "Taxi-Meter-hires.csv" : "Taxi-Meter-hires.txt");
                try (OutputStream stream = new FileOutputStream(export)) {
                    stream.write(log(index == 0).getBytes(StandardCharsets.UTF_8));
                }
                share(export, index == 0 ? "text/csv" : "text/plain", "Taxi Meter hire logs");
            } catch (IOException e) { app.toast("Could not export hire logs."); }
        }).show();
    }

    private static String csv(String value) {
        String trimmed = value.trim();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private String log(boolean csv) {
        StringBuilder out = new StringBuilder();
        if (csv) out.append("id,started,ended,preset,currency,meters,duration_seconds,fare,extras,discount,tax,tip,total\r\n");
        for (int i = 0; i < meter.hires.length(); i++) {
            Meter.Trip trip = new Meter.Trip(meter.hires.optJSONObject(i));
            JSONObject raw = trip.data;
            if (csv) out.append(csv(raw.optString("id"))).append(',').append(csv(java.time.Instant.ofEpochMilli(raw.optLong("started")).toString()))
                    .append(',').append(csv(java.time.Instant.ofEpochMilli(raw.optLong("ended")).toString()))
                    .append(',').append(csv(trip.preset.optString("name"))).append(',').append(csv(trip.currency()))
                    .append(',').append(raw.optDouble("meters", 0)).append(',').append((long) raw.optDouble("seconds", 0))
                    .append(',').append(Meter.digits(trip.fare())).append(',').append(Meter.digits(trip.extras())).append(',')
                    .append(Meter.digits(trip.discount())).append(',').append(Meter.digits(trip.tax())).append(',')
                    .append(Meter.digits(trip.tip())).append(',').append(Meter.digits(trip.total())).append("\r\n");
            else out.append(formatDate(raw.optLong("started"))).append(" · ").append(trip.preset.optString("name"))
                    .append('\n').append(String.join("\n", lines(trip))).append("\nTotal · ").append(money(trip, trip.total())).append("\n\n");
        }
        return out.toString();
    }

    private File file(String name) throws IOException {
        File directory = new File(app.getCacheDir(), ExportProvider.DIRECTORY);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create export directory.");
        return new File(directory, name);
    }

    private void share(File file, String type, String title) {
        Uri uri = new Uri.Builder().scheme("content").authority(app.getPackageName() + ".exports").appendPath(file.getName()).build();
        Intent share = new Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        share.setClipData(ClipData.newRawUri(title, uri));
        app.startActivity(Intent.createChooser(share, title));
    }

    void create(int action, String mime, String name) {
        launch(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
                .putExtra(Intent.EXTRA_TITLE, name), action);
    }

    void open(int action, String mime) {
        launch(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{mime, "text/plain", "application/octet-stream"}), action);
    }

    private void launch(Intent intent, int action) {
        try { app.startActivityForResult(intent, action); }
        catch (ActivityNotFoundException e) { app.toast("Android’s file picker is unavailable."); }
    }

    void backup() { create(BACKUP, "application/json", "Taxi-Meter-backup.json"); }
    void restore() {
        if (!app.setup.allowed()) return;
        if (meter.trip != null) { app.toast("Finish the current hire before restoring settings."); return; }
        open(RESTORE, "application/json");
    }

    void handleFile(int request, Uri uri) {
        if (request < BACKUP || request > XML) return;
        try {
            if (request == RESTORE || request == IMPORT || request == XML) {
                String data;
                try (InputStream stream = app.getContentResolver().openInputStream(uri)) { data = read(stream); }
                if (request == RESTORE) restoreSettings(data);
                if (request == IMPORT) app.setup.importCatalog(data);
                if (request == XML) app.setup.importExtras(data);
                return;
            }
            String content = switch (request) {
                case BACKUP -> backupContent();
                case PRESET -> Meter.object("presets", Meter.array(meter.preset())).toString(2);
                case CSV -> log(true);
                default -> log(false);
            };
            try (OutputStream stream = app.getContentResolver().openOutputStream(uri, "wt")) {
                if (stream == null) throw new IOException("File is unavailable.");
                stream.write(content.getBytes(StandardCharsets.UTF_8));
            }
            app.toast("File saved.");
        } catch (Exception e) {
            app.toast(e.getMessage() == null ? "Could not process the file." : e.getMessage());
        }
    }

    private String backupContent() throws JSONException {
        JSONObject options = Meter.object("accuracy", meter.prefs.getInt("accuracy", 25),
                Meter.LED_COLOR_PREF, meter.prefs.getString(Meter.LED_COLOR_PREF, ""));
        for (String key : new String[]{"automatic", "lastTariff", "awake", "dim", "speech", Meter.DASHBOARD_PREF, Meter.LANDSCAPE_PREF, Meter.SOUND_PREF, Meter.PANEL_PREF})
            Meter.put(options, key, meter.prefs.getBoolean(key, key.equals("awake") || key.equals("lastTariff") || key.equals(Meter.SOUND_PREF)));
        for (String key : Company.FIELDS) Meter.put(options, key, meter.prefs.getString(key, ""));
        return Meter.object("format", "taxi-meter-settings-v1", "presets", meter.presets,
                "selected", meter.selected, "manual", meter.manual, "options", options).toString(2);
    }

    private void restoreSettings(String contents) {
        JSONObject backup = Meter.parse(contents);
        JSONArray profiles = backup.optJSONArray("presets");
        JSONObject settings = backup.optJSONObject("options");
        if (!backup.optString("format").equals("taxi-meter-settings-v1") || profiles == null || profiles.length() == 0
                || profiles.length() > 1000 || settings == null) throw new IllegalArgumentException("Choose a Taxi Meter settings backup.");
        for (int i = 0; i < profiles.length(); i++) Meter.validateProfile(profiles.optJSONObject(i));
        int selection = backup.optInt("selected", -1), tariff = backup.optInt("manual", -1);
        JSONObject profile = profiles.optJSONObject(selection);
        int accuracy = settings.optInt("accuracy", 25);
        String savedColor = settings.optString(Meter.LED_COLOR_PREF, "");
        String ledColor = savedColor.isEmpty() ? "" : Meter.normalizeLedColor(savedColor);
        if (profile == null || profile.optJSONArray("tariffs").optJSONObject(tariff) == null || accuracy < 5 || accuracy > 100)
            throw new IllegalArgumentException("Invalid settings in backup.");
        if (ledColor == null) throw new IllegalArgumentException("Invalid LED color in backup.");
        new AlertDialog.Builder(app).setTitle("Restore meter settings?")
                .setMessage("This replaces the current presets and display preferences.")
                .setNegativeButton("Cancel", null).setPositiveButton("Restore", (dialog, which) -> {
                    if (!app.setup.allowed() || meter.trip != null) return;
                    var edit = meter.prefs.edit().putInt("accuracy", accuracy);
                    for (String key : new String[]{"automatic", "lastTariff", "awake", "dim", "speech", Meter.DASHBOARD_PREF, Meter.LANDSCAPE_PREF, Meter.SOUND_PREF, Meter.PANEL_PREF})
                        if (settings.has(key)) edit.putBoolean(key, settings.optBoolean(key));
                    for (String key : Company.FIELDS)
                        if (settings.has(key)) edit.putString(key, settings.optString(key));
                    if (settings.has(Meter.LED_COLOR_PREF)) edit.putString(Meter.LED_COLOR_PREF, ledColor);
                    edit.apply();
                    app.applyMeterOrientation();
                    meter.presets = profiles;
                    meter.selected = selection;
                    meter.manual = tariff;
                    meter.event("Settings restored from backup");
                    app.showMeter();
                }).show();
    }

    static String read(InputStream input) throws IOException {
        if (input == null) throw new IOException("File is unavailable.");
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (result.size() + count > 2 * 1024 * 1024) throw new IOException("File exceeds 2 MB.");
            result.write(buffer, 0, count);
        }
        return new String(result.toByteArray(), StandardCharsets.UTF_8);
    }
}
