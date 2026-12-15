package com.dowetechnologies.taximeter;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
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

final class Bookings {
    private static final String PREF = "pickupBookings";
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT);
    private final MainActivity app;
    private final JSONArray queue;
    private LinearLayout list;
    private int shownNext = -1;

    Bookings(MainActivity app) {
        this.app = app;
        try { queue = new JSONArray(app.meter.prefs.getString(PREF, "[]")); }
        catch (JSONException error) { throw new IllegalStateException("Could not read the pickup queue.", error); }
    }

    void open() {
        LinearLayout screen = app.screen("Pickup bookings", "bookings");
        app.add(screen, app.button("Add booking", true, () -> edit(-1)), 0);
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
        if (shownNext != nextReady(queue, now)) render(now);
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
        TextView scheduled = app.button(pickupLabel(scheduledAt[0]), false, () -> {});
        scheduled.setOnClickListener(view -> schedule(scheduledAt, (TextView) view));
        scheduled.setContentDescription("Pickup time, " + pickupLabel(scheduledAt[0]));
        app.add(form, scheduled, 12);
        app.add(form, app.button("Set pickup to ASAP", false, () -> setPickupTime(scheduled, scheduledAt, 0)), 6);

        ScrollView scroll = new ScrollView(app);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle(index < 0 ? "Add pickup booking" : "Edit pickup booking")
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String customer = name.getText().toString().trim();
            String address = pickup.getText().toString().trim();
            if (customer.isEmpty()) { name.setError("Enter the customer name."); return; }
            if (address.isEmpty()) { pickup.setError("Enter the pickup address."); return; }
            JSONObject updated = Meter.object("name", customer, "phone", phone.getText().toString().trim(),
                    "pickup", address, "destination", destination.getText().toString().trim(),
                    "pickupAt", scheduledAt[0], "receivedAt", booking.optLong("receivedAt", System.currentTimeMillis()));
            try { queue.put(index < 0 ? queue.length() : index, updated); }
            catch (JSONException error) { throw new IllegalStateException(error); }
            save();
            dialog.dismiss();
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
                + (destination.isEmpty() ? "" : "\nDestination: " + destination), 16, MainActivity.WHITE, false), 0);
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
                    queue.remove(index);
                    save();
                }).show();
    }

    private void save() {
        app.meter.prefs.edit().putString(PREF, queue.toString()).apply();
        render(System.currentTimeMillis());
    }

    private void launch(Intent intent) {
        try { app.startActivity(intent); }
        catch (ActivityNotFoundException error) { app.toast("No app is available for this action."); }
    }

    private static String pickupLabel(long millis) {
        return millis == 0 ? "Pickup ASAP" : "Pickup " + dateTime(millis);
    }

    private static String dateTime(long millis) {
        return DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }
}
