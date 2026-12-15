package com.dowetechnologies.taximeter;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

public final class BookingReminder extends BroadcastReceiver {
    static final int NOTIFICATION_REQUEST = 203;
    static final String BOOKING_PREF = "pickupBookings";
    private static final String ACTION = "com.dowetechnologies.taximeter.PICKUP_REMINDER";
    private static final String CHANNEL = "pickup_reminders";
    private static final String[] KINDS = {"30", "10", "leave"};

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("meter", Context.MODE_PRIVATE);
    }

    static boolean notificationsAllowed(Context context) {
        return context.getSystemService(NotificationManager.class).areNotificationsEnabled()
                && (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED);
    }

    static boolean exactAllowed(Context context) {
        return Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static long reminderAt(long pickup, int drive, String kind) {
        if (pickup <= 0) return 0;
        if (kind.equals("leave")) return drive > 0 ? pickup - TimeUnit.MINUTES.toMillis(drive) : 0;
        int minutes = kind.equals("30") ? 30 : 10;
        return drive == minutes ? 0 : pickup - TimeUnit.MINUTES.toMillis(minutes);
    }

    static void scheduleAll(Context context) {
        try {
            JSONArray queue = Bookings.readQueue(preferences(context));
            for (int i = 0; i < queue.length(); i++) schedule(context, queue.getJSONObject(i));
        } catch (org.json.JSONException | IllegalStateException error) {
            android.util.Log.w("BookingReminder", "Could not read bookings for reminders", error);
        }
    }

    static void schedule(Context context, JSONObject booking) {
        if (booking.optBoolean("pickedUp") || !notificationsAllowed(context)) return;
        String id = booking.optString("id");
        long pickup = booking.optLong("pickupAt");
        long now = System.currentTimeMillis();
        if (id.isEmpty() || pickup <= now) return;
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        SharedPreferences saved = preferences(context);
        for (String kind : KINDS) {
            long when = reminderAt(pickup, booking.optInt("driveMinutes"), kind);
            if (when == 0 || (!kind.equals("leave") && when <= now) || saved.getLong(sentKey(id, kind), -1) == when) continue;
            long trigger = Math.max(when, now);
            PendingIntent reminder = alarmIntent(context, id, kind, when, PendingIntent.FLAG_UPDATE_CURRENT);
            try {
                if (exactAllowed(context)) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, reminder);
                    continue;
                }
            } catch (SecurityException ignored) {
                // Exact access can change between checking and scheduling.
            }
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, reminder);
        }
    }

    static void cancel(Context context, String id) {
        var edit = preferences(context).edit();
        var alarms = context.getSystemService(AlarmManager.class);
        var notifications = context.getSystemService(NotificationManager.class);
        for (String kind : KINDS) {
            PendingIntent pending = alarmIntent(context, id, kind, 0, PendingIntent.FLAG_NO_CREATE);
            if (pending != null) {
                alarms.cancel(pending);
                pending.cancel();
            }
            notifications.cancel(id + "/" + kind, 1);
            edit.remove(sentKey(id, kind));
        }
        edit.apply();
    }

    private static String sentKey(String id, String kind) { return "bookingSent:" + id + ":" + kind; }

    private static PendingIntent alarmIntent(Context context, String id, String kind, long when, int flags) {
        Intent intent = new Intent(context, BookingReminder.class).setAction(ACTION)
                .setData(new Uri.Builder().scheme("taximeter-booking").authority("reminder").appendPath(id).appendPath(kind).build())
                .putExtra("when", when);
        return PendingIntent.getBroadcast(context, 0, intent, flags | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (!ACTION.equals(intent.getAction())) {
            scheduleAll(context);
            return;
        }
        Uri data = intent.getData();
        if (data == null || data.getPathSegments().size() != 2 || !notificationsAllowed(context)) return;
        String id = data.getPathSegments().get(0);
        String kind = data.getPathSegments().get(1);
        long expected = intent.getLongExtra("when", 0);
        SharedPreferences saved = preferences(context);
        try {
            JSONArray queue = Bookings.readQueue(saved);
            for (int i = 0; i < queue.length(); i++) {
                JSONObject booking = queue.getJSONObject(i);
                if (!id.equals(booking.optString("id"))) continue;
                if (booking.optBoolean("pickedUp")) return;
                long pickup = booking.optLong("pickupAt");
                int drive = booking.optInt("driveMinutes");
                long now = System.currentTimeMillis();
                if (expected != 0 && expected <= now && pickup > now && expected == reminderAt(pickup, drive, kind)
                        && saved.getLong(sentKey(id, kind), -1) != expected) {
                    notifyPickup(context, booking, id, kind, drive, pickup, now);
                    saved.edit().putLong(sentKey(id, kind), expected).apply();
                }
                return;
            }
        } catch (org.json.JSONException | IllegalStateException error) {
            android.util.Log.w("BookingReminder", "Could not verify the pickup reminder", error);
        }
    }

    private static void notifyPickup(Context context, JSONObject booking, String id, String kind, int drive, long pickup, long now) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Pickup reminders", NotificationManager.IMPORTANCE_HIGH));
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("openBookings", true);
        PendingIntent tap = PendingIntent.getActivity(context, 13, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        long minutesLeft = (pickup - now + 59_999) / 60_000;
        String title = kind.equals("leave") ? "Leave now for your pickup" : "Pickup in " + minutesLeft + " min";
        String detail = booking.optString("pickup") + " · " + Bookings.dateTime(pickup)
                + (kind.equals("leave") ? " · " + drive + " min estimated drive" : "");
        manager.notify(id + "/" + kind, 1, new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_meter).setContentTitle(title).setContentText(detail)
                .setStyle(new Notification.BigTextStyle().bigText(detail)).setContentIntent(tap)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build());
    }
}
