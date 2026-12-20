package com.dowetechnologies.taximeter;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.*;
import android.os.*;
import java.time.ZonedDateTime;

public final class TripService extends Service implements LocationListener {
    static TripService active;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Meter meter;
    private LocationManager locations;
    private PowerManager.WakeLock wakeLock;
    private Location previous;
    private double speed;
    private long tickAt;
    private boolean gps, hadFix;

    static boolean available(Context context) {
        LocationManager manager = context.getSystemService(LocationManager.class);
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                && manager != null && manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
    }

    static Location recentFix(Context context, int accuracy) {
        if (!available(context)) return null;
        try {
            Location fix = context.getSystemService(LocationManager.class).getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (fix == null || !fix.hasAccuracy() || fix.getAccuracy() > accuracy) return null;
            long age = SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos();
            return age >= 0 && age < 8_000_000_000L ? fix : null;
        } catch (SecurityException e) { return null; }
    }

    boolean fixed() {
        return previous != null && SystemClock.elapsedRealtimeNanos() - previous.getElapsedRealtimeNanos() < 8_000_000_000L;
    }

    String signal() {
        if (!gps) return "GPS off";
        return fixed() ? "GPS ±" + Math.round(previous.getAccuracy()) + " m" : "Seeking GPS";
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        meter = Meter.get(this);
        if (meter.trip == null || !meter.trip.state().equals("hired")) { stopSelf(); return START_NOT_STICKY; }
        if (active == this) return START_NOT_STICKY;
        active = this;
        locations = getSystemService(LocationManager.class);
        gps = available(this);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("hire", "Active hire", NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, "hire")
                .setContentTitle("Taxi Meter • Hire in progress")
                .setContentText(gps ? "Timing and GPS metering active" : "Meter running")
                .setSmallIcon(R.drawable.ic_meter).setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification, gps
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(1, notification);
            if (gps) {
                wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TaxiMeter:activeHire");
                wakeLock.acquire();
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, this);
            }
        } catch (RuntimeException e) {
            Meter.put(meter.trip.data, "state", "stopped");
            meter.event("Meter stopped because Android could not start trip tracking");
            stopSelf();
            return START_NOT_STICKY;
        }
        tickAt = SystemClock.elapsedRealtime();
        Bookings.recordPickup(this, meter.trip);
        handler.postDelayed(ticker, 1000);
        return START_NOT_STICKY;
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!running()) { stopSelf(); return; }
            tallyTime();
            boolean fix = fixed();
            if (fix != hadFix) {
                hadFix = fix;
                meter.event(fix ? "GPS fix acquired" : "GPS signal lost");
            }
            updateTariff();
            meter.checkpoint();
            handler.postDelayed(this, 1000);
        }
    };

    private boolean running() { return meter != null && meter.trip != null && meter.trip.state().equals("hired"); }

    void tallyTime() {
        if (!running()) return;
        long now = SystemClock.elapsedRealtime();
        double seconds = Math.max(0, now - tickAt) / 1000.0;
        tickAt = now;
        meter.trip.accrue(0, seconds, fixed() && speed < crossover());
    }

    private double crossover() {
        var rate = meter.trip.currentRate();
        double perDistance = rate.optDouble("mile");
        double unit = meter.trip.preset.optString("units").matches("km|m") ? 1000 : 1609.344;
        return perDistance > 0 ? Math.max(1, rate.optDouble("hour") * unit / (3600 * perDistance)) : Double.POSITIVE_INFINITY;
    }

    @Override public void onLocationChanged(Location location) {
        if (!running() || !location.hasAccuracy() || location.getAccuracy() > meter.prefs.getInt("accuracy", 25)) return;
        long age = SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos();
        if (age < 0 || age > 8_000_000_000L) return;
        if (previous != null) {
            double seconds = (location.getElapsedRealtimeNanos() - previous.getElapsedRealtimeNanos()) / 1e9;
            if (seconds <= 0) return;
            double distance = previous.distanceTo(location);
            if (seconds <= 8 && distance / seconds <= 75) {
                tallyTime();
                speed = location.hasSpeed() ? location.getSpeed() : distance / seconds;
                if (speed >= 1 && distance >= 1) meter.trip.accrue(distance, 0, speed < crossover());
            } else speed = 0;
        }
        previous = location;
        updateTariff();
        meter.checkpoint();
    }

    private void updateTariff() {
        var trip = meter.trip;
        if (!trip.data.optBoolean("automatic")) return;
        boolean fix = fixed();
        if (!fix && trip.currentRate().has("radius")) return;
        int next = Meter.automaticRate(trip.preset, trip.data.optInt("fallback"), ZonedDateTime.now(),
                fix ? previous.getLatitude() : null, fix ? previous.getLongitude() : null);
        if (next != trip.data.optInt("tariff")) {
            Meter.put(trip.data, "tariff", next);
            meter.event("Auto tariff changed to " + trip.currentRate().optString("name"));
        }
    }

    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) { previous = null; speed = 0; }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    @Override public void onDestroy() {
        handler.removeCallbacks(ticker);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (locations != null) locations.removeUpdates(this);
        if (active == this) active = null;
        if (running()) {
            Meter.put(meter.trip.data, "state", "stopped");
            meter.event("Tracking service ended. Hire paused.");
        }
        super.onDestroy();
    }
}
