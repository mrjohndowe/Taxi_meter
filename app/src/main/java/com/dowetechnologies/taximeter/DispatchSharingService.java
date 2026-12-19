package com.dowetechnologies.taximeter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONException;

import java.io.IOException;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

public final class DispatchSharingService extends Service implements LocationListener {
    static final String CONFIG_KEY = "dispatch_pairing";
    static final String BOOKINGS_ONLY = "bookingsOnly";
    private static final long INTERVAL_MS = 10000;
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private static final ExecutorService INBOX = Executors.newSingleThreadExecutor();
    static DispatchSharingService active;
    static String status = "Sharing off";
    static String bookingStatus = "Booking reception off";
    static boolean connected() { return active != null && active.bookingConnected; }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LocationManager manager;
    private Location fix;
    private Meter meter;
    private Pairing pairing;
    private boolean inFlight;
    private boolean sharing;
    boolean bookingsOnly;
    private long nextReport;
    private boolean checkingBookings;
    private boolean bookingConnected;

    private static final class PairingRejected extends IOException { }

    static final class Pairing {
        final URI endpoint;
        final String key;
        final String token;

        Pairing(String code) {
            JSONObject settings = Meter.parse(code);
            URI base = URI.create(settings.optString("url"));
            key = settings.optString("key");
            token = settings.optString("token");
            String host = base.getHost();
            String path = base.getPath();
            if (!"https".equals(base.getScheme()) || host == null || !host.matches("[a-z0-9-]+\\.supabase\\.co")
                    || base.getPort() != -1 || base.getRawUserInfo() != null || base.getRawQuery() != null
                    || base.getRawFragment() != null || (path != null && !path.isEmpty() && !path.equals("/"))
                    || !key.matches("sb_publishable_[A-Za-z0-9_-]{12,200}") || !token.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Paste the pairing code from the dispatcher.");
            }
            endpoint = base.resolve("/rest/v1/rpc/report_dispatch_location");
        }

        boolean report(String state, Location position) throws IOException {
            Object latitude = position == null ? JSONObject.NULL : position.getLatitude();
            Object longitude = position == null ? JSONObject.NULL : position.getLongitude();
            Object accuracy = position == null ? JSONObject.NULL : position.getAccuracy();
            return call("report_dispatch_location", Meter.object("p_token", token, "p_status", state, "p_latitude", latitude,
                    "p_longitude", longitude, "p_accuracy_m", accuracy)).trim().equals("true");
        }

        String call(String procedure, JSONObject input) throws IOException {
            byte[] data = input.toString().getBytes(StandardCharsets.UTF_8);
            HttpsURLConnection connection = (HttpsURLConnection) endpoint.resolve(procedure).toURL().openConnection();
            try {
                connection.setRequestMethod("POST");
                connection.setRequestProperty("apikey", key);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                connection.setFixedLengthStreamingMode(data.length);
                connection.setDoOutput(true);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(data);
                }
                int code = connection.getResponseCode();
                if (code == 204) return "";
                if (code == 404) throw new FileNotFoundException("Dispatch endpoint unavailable.");
                if (code == 401 || code == 403) throw new PairingRejected();
                if (code != 200) throw new IOException("Dispatch request failed (HTTP " + code + ").");
                try (InputStream response = connection.getInputStream()) {
                    return Records.read(response);
                }
            } finally {
                connection.disconnect();
            }
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (sharing) return START_NOT_STICKY;
        meter = Meter.get(this);
        try {
            pairing = new Pairing(meter.prefs.getString(CONFIG_KEY, ""));
            bookingsOnly = intent != null && intent.getBooleanExtra(BOOKINGS_ONLY, false);
            if (!bookingsOnly && !TripService.available(this)) throw new IllegalStateException("Precise GPS is unavailable.");
            NotificationManager notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel("dispatch", "Dispatch connection", NotificationManager.IMPORTANCE_LOW));
            Intent open = new Intent(this, MainActivity.class).putExtra("openDispatch", true)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent display = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification notice = new Notification.Builder(this, "dispatch")
                    .setSmallIcon(R.drawable.ic_meter).setOngoing(true).setContentIntent(display)
                    .setContentTitle(bookingsOnly ? "Taxi Meter is receiving bookings" : "Taxi Meter dispatch sharing is on")
                    .setContentText("Open Taxi Meter to manage the dispatch connection.").build();
            if (Build.VERSION.SDK_INT >= 29) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
                if (bookingsOnly) type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
                startForeground(2, notice, type);
            } else startForeground(2, notice);
            if (!bookingsOnly) {
                manager = getSystemService(LocationManager.class);
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0, this);
            }
            sharing = true;
            active = this;
            status = bookingsOnly ? "GPS sharing off" : "Waiting for a GPS fix";
            bookingStatus = "Connecting to booking inbox…";
            handler.post(ticker);
        } catch (RuntimeException error) {
            status = "Dispatch connection could not start.";
            bookingStatus = "Check the pairing code and try again.";
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!sharing) return;
            checkBookings();
            long elapsed = SystemClock.elapsedRealtime();
            if (bookingsOnly) {
                handler.postDelayed(this, 2000);
                return;
            }
            if (fix == null || SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos() > 25_000_000_000L) {
                status = "Waiting for a GPS fix";
            } else if (!inFlight && elapsed >= nextReport) {
                sendPosition();
            }
            handler.postDelayed(this, 2000);
        }
    };

    private void checkBookings() {
        if (checkingBookings) return;
        checkingBookings = true;
        INBOX.execute(() -> {
            try {
                JSONObject request = Meter.object("p_token", pairing.token);
                JSONArray incoming;
                boolean verified;
                boolean useEvents = false;
                try {
                    incoming = new JSONArray(pairing.call("dispatch_booking_event_inbox", request));
                    useEvents = true;
                    verified = true;
                } catch (FileNotFoundException missingInbox) {
                    try { incoming = new JSONArray(pairing.call("dispatch_booking_inbox", request)); verified = true; }
                    catch (FileNotFoundException legacyInbox) { incoming = new JSONArray(pairing.call("pending_dispatch_bookings", request)); verified = incoming.length() > 0; }
                }
                JSONArray batch = incoming;
                boolean eventProtocol = useEvents;
                boolean pairingVerified = verified;
                handler.post(() -> {
                    if (!sharing) return;
                    bookingConnected = pairingVerified;
                    JSONArray accepted;
                    try { accepted = eventProtocol ? DispatchBookings.receiveEvents(this, batch) : DispatchBookings.receive(this, batch); }
                    catch (IllegalStateException error) {
                        checkingBookings = false;
                        bookingStatus = "The pickup queue could not be opened.";
                        android.util.Log.w("TaxiMeter", "Could not open the dispatch pickup queue");
                        return;
                    }
                    if (accepted.length() == 0) {
                        if (batch.length() > 0) bookingStatus = "Could not save the pending booking. Retrying.";
                        else bookingStatus = pairingVerified ? "Connected to the booking inbox"
                                : "Checking for bookings. Update Supabase to verify this connection.";
                        checkingBookings = false;
                        return;
                    }
                    INBOX.execute(() -> {
                        String result = "Booking received and confirmed";
                        try { pairing.call(eventProtocol ? "ack_dispatch_booking_events" : "ack_dispatch_bookings", Meter.object("p_token", pairing.token, "p_ids", accepted)); }
                        catch (IOException error) { result = "Booking saved. Retrying delivery confirmation."; }
                        String updatedStatus = result;
                        handler.post(() -> {
                            checkingBookings = false;
                            if (sharing) bookingStatus = updatedStatus;
                        });
                    });
                });
            } catch (IOException | JSONException error) {
                handler.post(() -> {
                    checkingBookings = false;
                    if (!sharing) return;
                    bookingConnected = false;
                    if (error instanceof PairingRejected) {
                        status = "Pairing revoked or invalid";
                        stopSelf();
                        return;
                    }
                    bookingStatus = error instanceof FileNotFoundException
                            ? "Booking inbox unavailable. Ask dispatch to update Supabase."
                            : "Booking inbox unreachable. Retrying.";
                });
            }
        });
    }

    @Override public void onLocationChanged(Location location) {
        if (!sharing || !location.hasAccuracy() || location.getAccuracy() > 250) return;
        long age = SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos();
        if (age < 0 || age > 25_000_000_000L) return;
        fix = location;
        if (!inFlight && SystemClock.elapsedRealtime() >= nextReport) sendPosition();
    }

    private void sendPosition() {
        inFlight = true;
        nextReport = SystemClock.elapsedRealtime() + INTERVAL_MS;
        Location position = new Location(fix);
        String state = meter.trip != null && meter.trip.state().equals("hired") ? "on_hire" : "available";
        WRITER.execute(() -> {
            try {
                boolean accepted = pairing.report(state, position);
                handler.post(() -> {
                    if (!sharing) return;
                    inFlight = false;
                    status = accepted ? "Location shared with dispatch" : "Pairing revoked or invalid";
                    if (!accepted) stopSelf();
                });
            } catch (IOException error) {
                handler.post(() -> {
                    if (!sharing) return;
                    inFlight = false;
                    status = "Dispatch is unreachable. Retrying…";
                });
            }
        });
    }

    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) { fix = null; }
    @Override public void onStatusChanged(String provider, int state, android.os.Bundle extras) {}

    @Override public void onDestroy() {
        if (active == this) active = null;
        handler.removeCallbacks(ticker);
        if (manager != null) manager.removeUpdates(this);
        if (sharing) {
            sharing = false;
            if (!status.equals("Pairing revoked or invalid")) status = "Sharing off";
            bookingStatus = "Booking reception off";
            if (!bookingsOnly) {
                WRITER.execute(() -> {
                    try { pairing.report("offline", null); }
                    catch (IOException ignored) { /* Dispatch expires the last fix if the phone is offline. */ }
                });
            }
        }
        super.onDestroy();
    }
}
