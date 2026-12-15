package com.dowetechnologies.taximeter;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.InputType;
import android.text.format.DateFormat;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.UUID;

final class Bookings {
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT);
    private final MainActivity app;
    private JSONArray queue;
    private String loadedQueue;
    private LinearLayout list;
    private int shownNext = -1;

    Bookings(MainActivity app) {
        this.app = app;
        reloadQueue();
    }

    private boolean reloadQueue() {
        String stored = app.meter.prefs.getString(BookingReminder.BOOKING_PREF, "[]");
        if (stored.equals(loadedQueue)) return false;
        queue = readQueue(app.meter.prefs);
        loadedQueue = app.meter.prefs.getString(BookingReminder.BOOKING_PREF, "[]");
        return true;
    }

    static JSONArray readQueue(SharedPreferences preferences) {
        try {
            JSONArray queue = new JSONArray(preferences.getString(BookingReminder.BOOKING_PREF, "[]"));
            boolean updated = false;
            for (int i = 0; i < queue.length(); i++) {
                JSONObject booking = queue.getJSONObject(i);
                if (!booking.optString("id").isEmpty()) continue;
                booking.put("id", UUID.randomUUID().toString());
                updated = true;
            }
            if (updated) preferences.edit().putString(BookingReminder.BOOKING_PREF, queue.toString()).apply();
            return queue;
        } catch (JSONException error) { throw new IllegalStateException("Could not read the pickup queue.", error); }
    }

    void open() {
        reloadQueue();
        LinearLayout screen = app.screen("Pickup bookings", "bookings");
        app.add(screen, app.button("Add booking", true, () -> edit(-1)), 0);
        app.add(screen, app.button("Reminder permissions", false, this::reminderPermissions), 7);
        list = app.stack();
        app.add(screen, list, 8);
        render(System.currentTimeMillis());
    }

    static int nextReady(JSONArray queue, long now) {
        for (int i = 0; i < queue.length(); i++) {
            if (queue.optJSONObject(i).optLong("pickupAt") <= now) return i;
        }
        return -1;
    }

    void refresh() {
        long now = System.currentTimeMillis();
        if (reloadQueue() || shownNext != nextReady(queue, now)) render(now);
    }

    private void render(long now) {
        shownNext = nextReady(queue, now);
        list.removeAllViews();
        if (queue.length() == 0) {
            app.add(list, app.text("No pickups in the queue.", 15, MainActivity.MUTED, false), 8);
            return;
        }
        if (shownNext >= 0) {
            int next = shownNext;
            app.add(list, app.button("Open next pickup", true, () -> showBooking(next)), 0);
        }
        for (int i = 0; i < queue.length(); i++) {
            int index = i;
            JSONObject booking = queue.optJSONObject(i);
            String heading = (i + 1) + ". " + booking.optString("name");
            if (i == shownNext) heading += " · Next pickup";
            app.item(list, heading, booking.optString("pickup") + "\n" + pickupLabel(booking.optLong("pickupAt"))
                    + " · Call received " + dateTime(booking.optLong("receivedAt")), () -> showBooking(index));
        }
    }

    private void edit(int index) {
        JSONObject booking = index < 0 ? new JSONObject() : queue.optJSONObject(index);
        LinearLayout form = app.stack();
        app.pad(form, 16, 8);
        int text = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
        EditText name = app.field(form, "Customer name", booking.optString("name"), text);
        EditText phone = app.field(form, "Phone (optional)", booking.optString("phone"), InputType.TYPE_CLASS_PHONE);
        EditText pickup = app.field(form, "Pickup address", booking.optString("pickup"), text);
        EditText destination = app.field(form, "Destination (optional)", booking.optString("destination"), text);
        long[] scheduledAt = {booking.optLong("pickupAt")};
        TextView scheduled = app.button(scheduledAt[0] == 0 ? "Choose pickup date and time" : pickupLabel(scheduledAt[0]), false, () -> {});
        scheduled.setOnClickListener(view -> schedule(scheduledAt, (TextView) view));
        scheduled.setContentDescription(scheduled.getText());
        app.add(form, scheduled, 12);
        EditText drive = app.field(form, "Estimated drive to pickup (minutes)", booking.has("driveMinutes")
                ? booking.optString("driveMinutes") : "", InputType.TYPE_CLASS_NUMBER);

        ScrollView scroll = new ScrollView(app);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle(index < 0 ? "Add pickup booking" : "Edit pickup booking")
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String customer = name.getText().toString().trim();
            String address = pickup.getText().toString().trim();
            if (customer.isEmpty()) { name.setError("Enter the customer name."); return; }
            if (address.isEmpty()) { pickup.setError("Enter the pickup address."); return; }
            if (scheduledAt[0] <= 0) { scheduled.setError("Select a pickup date and time."); return; }
            int minutes;
            try { minutes = Integer.parseInt(drive.getText().toString().trim()); }
            catch (NumberFormatException error) { minutes = 0; }
            if (minutes < 1 || minutes > 1440) { drive.setError("Enter an estimate from 1 to 1440 minutes."); return; }
            String id = index < 0 ? UUID.randomUUID().toString() : booking.optString("id");
            if (index >= 0 && (booking.optLong("pickupAt") != scheduledAt[0] || booking.optInt("driveMinutes") != minutes)) {
                BookingReminder.cancel(app, id);
            }
            JSONObject updated = Meter.object("name", customer, "phone", phone.getText().toString().trim(),
                    "pickup", address, "destination", destination.getText().toString().trim(),
                    "pickupAt", scheduledAt[0], "driveMinutes", minutes, "id", id,
                    "receivedAt", booking.optLong("receivedAt", System.currentTimeMillis()));
            reloadQueue();
            try { queue.put(index < 0 ? queue.length() : index, updated); }
            catch (JSONException error) { throw new IllegalStateException(error); }
            save();
            dialog.dismiss();
            BookingReminder.schedule(app, updated);
            if (scheduledAt[0] > System.currentTimeMillis() && Build.VERSION.SDK_INT >= 33
                    && app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    && !app.meter.prefs.getBoolean("askedPickupNotification", false)) {
                app.meter.prefs.edit().putBoolean("askedPickupNotification", true).apply();
                app.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, BookingReminder.NOTIFICATION_REQUEST);
            }
        }));
        dialog.show();
    }

    private void schedule(long[] scheduledAt, TextView scheduled) {
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime initial = scheduledAt[0] == 0 ? ZonedDateTime.now(zone).plusMinutes(15)
                : Instant.ofEpochMilli(scheduledAt[0]).atZone(zone);
        DatePickerDialog date = new DatePickerDialog(app, (picker, year, month, day) -> {
            LocalDate chosen = LocalDate.of(year, month + 1, day);
            new TimePickerDialog(app, (time, hour, minute) -> {
                long millis = chosen.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli();
                setPickupTime(scheduled, scheduledAt, millis);
            }, initial.getHour(), initial.getMinute(), DateFormat.is24HourFormat(app)).show();
        }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
        date.show();
    }

    private void setPickupTime(TextView button, long[] scheduledAt, long millis) {
        scheduledAt[0] = millis;
        button.setError(null);
        button.setText(pickupLabel(millis));
        button.setContentDescription("Pickup time, " + pickupLabel(millis));
    }

    private void showBooking(int index) {
        JSONObject booking = queue.optJSONObject(index);
        String phone = booking.optString("phone");
        String destination = booking.optString("destination");
        String pickup = booking.optString("pickup");
        LinearLayout detail = app.stack();
        app.pad(detail, 16, 8);
        app.add(detail, app.text(pickupLabel(booking.optLong("pickupAt")) + "\nPickup: " + pickup
                + (destination.isEmpty() ? "" : "\nDestination: " + destination)
                + (booking.optInt("driveMinutes") > 0 ? "\nLeave by: " + dateTime(BookingReminder.reminderAt(booking.optLong("pickupAt"), booking.optInt("driveMinutes"), "leave")) : ""), 16, MainActivity.WHITE, false), 0);
        if (!phone.isEmpty()) app.add(detail, app.button("Call " + phone, false,
                () -> launch(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)))), 8);
        app.add(detail, app.button("Directions to pickup", false,
                () -> launch(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(pickup))))), 8);

        ScrollView scroll = new ScrollView(app);
        scroll.addView(detail);
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle(booking.optString("name")).setView(scroll)
                .setPositiveButton("Picked up", (d, which) -> remove(index, "Mark this customer as picked up?"))
                .setNegativeButton("Close", null).setNeutralButton("Edit", (d, which) -> edit(index)).create();
        app.add(detail, app.button("Cancel booking", false, () -> {
            dialog.dismiss();
            remove(index, "Cancel this pickup booking?");
        }), 8);
        dialog.show();
    }

    private void remove(int index, String title) {
        new AlertDialog.Builder(app).setTitle(title).setMessage("This removes the booking from the pickup queue.")
                .setNegativeButton("Keep booking", null).setPositiveButton("Remove", (d, which) -> {
                    reloadQueue();
                    JSONObject booking = (JSONObject) queue.remove(index);
                    save();
                    BookingReminder.cancel(app, booking.optString("id"));
                }).show();
    }

    private void save() {
        loadedQueue = queue.toString();
        app.meter.prefs.edit().putString(BookingReminder.BOOKING_PREF, loadedQueue).apply();
        render(System.currentTimeMillis());
    }

    private void launch(Intent intent) {
        try { app.startActivity(intent); }
        catch (ActivityNotFoundException error) { app.toast("No app is available for this action."); }
    }

    private void reminderPermissions() {
        boolean notifications = BookingReminder.notificationsAllowed(app);
        boolean exact = BookingReminder.exactAllowed(app);
        new AlertDialog.Builder(app).setTitle("Pickup reminder permissions")
                .setItems(new String[]{"Notifications · " + (notifications ? "On" : "Off"),
                        "Precise timing · " + (exact ? "On" : "Off")}, (dialog, choice) -> {
                    if (choice == 0) launch(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, app.getPackageName()));
                    else if (Build.VERSION.SDK_INT >= 31) launch(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.fromParts("package", app.getPackageName(), null)));
                    else app.toast("Precise timing is available.");
                }).show();
    }

    private static String pickupLabel(long millis) {
        return millis == 0 ? "Pickup ASAP" : "Pickup " + dateTime(millis);
    }

    static String dateTime(long millis) {
        return DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }
}
