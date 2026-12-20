package com.dowetechnologies.taximeter;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** A read-only, live meter over the driver's navigation app. The TripService
 * remains the sole source of fare, distance and time; PiP never starts a hire. */
public final class NavigationMeterActivity extends Activity {
    static final String TRIP_ID = "navigationTripId";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Meter meter;
    private String tripId;
    private boolean launchPending, leavingForMaps;
    private TextView status, amount, metrics;
    private LinearLayout content;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        meter = Meter.get(this);
        tripId = getIntent().getStringExtra(TRIP_ID);
        if (trip() == null) { finish(); return; }
        launchPending = saved == null;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setPip(false);
        render(isInPictureInPictureMode());
    }

    @Override protected void onStart() {
        super.onStart();
        if (trip() != null) handler.post(tick);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(tick);
        super.onStop();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || isInPictureInPictureMode()) return;
        if (leavingForMaps) {
            leavingForMaps = false;
            setPip(false);
        }
        if (launchPending) {
            launchPending = false;
            handler.post(() -> {
                if (hasWindowFocus() && !isFinishing()) navigate();
            });
        }
    }

    private Meter.Trip trip() {
        Meter.Trip active = meter == null ? null : meter.trip;
        return active != null && tripId != null && tripId.equals(active.data.optString("id")) ? active : null;
    }

    private boolean pipAvailable() {
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false;
        AppOpsManager operations = getSystemService(AppOpsManager.class);
        if (operations == null) return true;
        int mode = operations.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                android.os.Process.myUid(), getPackageName());
        return mode != AppOpsManager.MODE_IGNORED && mode != AppOpsManager.MODE_ERRORED;
    }

    private void setPip(boolean autoEnter) {
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
        PictureInPictureParams.Builder params = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(16, 9));
        if (Build.VERSION.SDK_INT >= 31) params.setAutoEnterEnabled(autoEnter).setSeamlessResizeEnabled(false);
        try { setPictureInPictureParams(params.build()); }
        catch (IllegalStateException | IllegalArgumentException ignored) { }
    }

    private void navigate() {
        Meter.Trip active = trip();
        if (active == null || !"hired".equals(active.state())) {
            returnToMeter();
            return;
        }
        String address = active.data.optString("destination").trim();
        if (address.isEmpty()) { returnToMeter(); return; }
        if (!pipAvailable()) {
            new AlertDialog.Builder(this).setTitle("Floating meter unavailable")
                    .setMessage("Enable Picture-in-picture for Taxi Meter in Android settings to keep the fare visible over directions. The fare is already running.")
                    .setNegativeButton("Keep meter", (d, w) -> returnToMeter())
                    .setPositiveButton("Open directions anyway", (d, w) -> launchMaps(address, false)).show();
            return;
        }
        launchMaps(address, true);
    }

    private void launchMaps(String address, boolean floating) {
        leavingForMaps = floating;
        setPip(floating);
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("google.navigation:q=" + Uri.encode(address) + "&mode=d"))
                    .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            try {
                Uri link = Uri.parse("https://www.google.com/maps/dir/").buildUpon()
                        .appendQueryParameter("api", "1").appendQueryParameter("destination", address)
                        .appendQueryParameter("travelmode", "driving").appendQueryParameter("dir_action", "navigate").build();
                startActivity(new Intent(Intent.ACTION_VIEW, link).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                leavingForMaps = false;
                setPip(false);
                showError();
            }
        } catch (SecurityException error) {
            leavingForMaps = false;
            setPip(false);
            showError();
        }
    }

    private void showError() {
        new AlertDialog.Builder(this).setTitle("Navigation unavailable")
                .setMessage("Install or enable Google Maps, or try directions again. Your fare is still running.")
                .setPositiveButton("OK", null).show();
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT < 31 && leavingForMaps && pipAvailable()) {
            try { enterPictureInPictureMode(new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9)).build()); }
            catch (IllegalStateException | IllegalArgumentException ignored) { }
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip, Configuration config) {
        super.onPictureInPictureModeChanged(inPip, config);
        if (trip() == null) { finish(); return; }
        if (!inPip) {
            leavingForMaps = false;
            setPip(false);
        }
        render(inPip);
    }

    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private TextView label(float size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }
    private void add(View view, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        content.addView(view, lp);
    }

    private void render(boolean pip) {
        Meter.Trip active = trip();
        if (active == null) { finish(); return; }
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setBackgroundColor(0xff101317);
        content.setPadding(dp(pip ? 5 : 22), dp(pip ? 3 : 18), dp(pip ? 5 : 22), dp(pip ? 3 : 18));
        status = label(pip ? 12 : 16, 0xff83eb9c, true);
        String override = Meter.normalizeLedColor(meter.prefs.getString(Meter.LED_COLOR_PREF, ""));
        int color = Color.parseColor(override == null ? active.preset.optString("accent") : override);
        amount = label(pip ? 25 : 48, color, true);
        amount.setSingleLine(true);
        amount.setAutoSizeTextTypeUniformWithConfiguration(pip ? 12 : 20, pip ? 28 : 48, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        metrics = label(pip ? 10 : 15, Color.WHITE, false);
        add(status, 0);
        add(amount, pip ? 2 : 14);
        add(metrics, pip ? 2 : 10);
        if (!pip) {
            TextView destination = label(16, Color.WHITE, false);
            destination.setText("Destination: " + active.data.optString("destination"));
            add(destination, 20);
            Button directions = new Button(this);
            directions.setText("Open driving directions");
            directions.setOnClickListener(v -> navigate());
            add(directions, 14);
            Button full = new Button(this);
            full.setText("Return to full meter");
            full.setOnClickListener(v -> returnToMeter());
            add(full, 8);
        }
        setContentView(content);
        update();
    }

    private void update() {
        Meter.Trip active = trip();
        if (active == null) { finish(); return; }
        if (amount == null) return;
        status.setText("hired".equals(active.state()) ? "HIRED · TOTAL FARE" : "STOPPED · TOTAL FARE");
        amount.setText(active.currency() + Meter.digits(active.total()));
        long seconds = (long) active.data.optDouble("seconds", 0);
        metrics.setText(MainActivity.distance(active) + "  ·  " + String.format(Locale.US,
                "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60));
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            update();
            if (!isFinishing()) handler.postDelayed(this, 500);
        }
    };

    private void returnToMeter() {
        leavingForMaps = false;
        setPip(false);
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
}
