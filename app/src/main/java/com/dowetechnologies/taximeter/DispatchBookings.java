package com.dowetechnologies.taximeter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

final class DispatchBookings {
    private static final String RECEIPTS = "dispatchBookingReceipts";
    private static final String CHANNEL = "dispatch_bookings";

    static JSONArray receive(Context context, JSONArray incoming) {
        JSONArray accepted = new JSONArray();
        if (incoming.length() == 0) return accepted;
        SharedPreferences prefs = BookingReminder.preferences(context);
        JSONArray queue = Bookings.readQueue(prefs);
        Set<String> seen = new HashSet<>(prefs.getStringSet(RECEIPTS, Collections.emptySet()));
        for (int i = 0; i < queue.length(); i++) seen.add(queue.optJSONObject(i).optString("id"));
        int oldLength = queue.length();
        for (int i = 0; i < incoming.length(); i++) {
            try {
                JSONObject row = incoming.getJSONObject(i);
                String id = row.getString("id");
                if (!seen.contains(id)) {
                    queue.put(Meter.object("id", id, "name", row.getString("customer"),
                            "phone", row.optString("phone", ""), "pickup", row.getString("pickup"),
                            "destination", row.optString("destination", ""), "driveMinutes", row.getInt("drive_minutes"),
                            "pickupAt", parseTime(row.getString("pickup_at")), "receivedAt", parseTime(row.getString("created_at")),
                            "arriveBy", row.isNull("arrive_by") ? 0 : parseTime(row.getString("arrive_by"))));
                    seen.add(id);
                }
                accepted.put(id);
            } catch (JSONException | DateTimeParseException error) {
                Log.w("TaxiMeter", "Invalid dispatch booking fields");
            }
        }
        if (accepted.length() == 0 || !prefs.edit().putString(BookingReminder.BOOKING_PREF, queue.toString())
                .putStringSet(RECEIPTS, seen).commit()) return new JSONArray();
        for (int i = oldLength; i < queue.length(); i++) BookingReminder.schedule(context, queue.optJSONObject(i));
        if (queue.length() > oldLength) notifyDriver(context, queue.length() - oldLength);
        return accepted;
    }

    private static long parseTime(String value) {
        return OffsetDateTime.parse(value).toInstant().toEpochMilli();
    }

    private static void notifyDriver(Context context, int count) {
        if (!BookingReminder.notificationsAllowed(context)) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Dispatch bookings", NotificationManager.IMPORTANCE_HIGH));
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("openBookings", true);
        PendingIntent action = PendingIntent.getActivity(context, 204, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        manager.notify(204, new Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_meter)
                .setContentTitle(count == 1 ? "New dispatch booking" : count + " new dispatch bookings")
                .setContentText("Open your pickup queue.").setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(action).setAutoCancel(true).build());
    }
}
