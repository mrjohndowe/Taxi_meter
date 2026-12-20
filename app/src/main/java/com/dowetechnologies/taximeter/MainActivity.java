package com.dowetechnologies.taximeter;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.*;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.time.ZonedDateTime;
import java.util.Locale;

public final class MainActivity extends Activity {
    static final int BG = 0xff101317, PANEL = 0xff191E24, SCREEN = 0xff0C0F12;
    static final int WHITE = 0xffF4F6F8, MUTED = 0xffA5AFBA, LINE = 0xff343D48, GREEN = 0xff83EB9C;
    final Handler handler = new Handler(Looper.getMainLooper());
    Meter meter;
    Setup setup;
    Records records;
    Shifts shifts;
    private Bookings bookings;
    int accent;
    private LinearLayout root, body;
    private ScrollView scroll;
    private TextView status, signal, metrics, breakdown;
    private TextView elapsed, distanceReadout, dashboardTariff;
    private TextView dispatchStatus, dispatchToggle, bookingToggle;
    private ImageButton dispatchIndicator;
    private LedView fare, rate, extra;
    private boolean meterHasTrip, meterHiring;
    private boolean locked, speechReady, keepScreen;
    private TextToSpeech speech;
    private ToneGenerator keyTone;
    private String page = "";
    private long touchAt;
    private AppUpdater updater;
    private String permissionBookingId;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        meter = Meter.get(this);
        updater = new AppUpdater(this);
        applyMeterOrientation();
        setup = new Setup(this);
        records = new Records(this);
        shifts = new Shifts(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        if (saved != null) {
            locked = saved.getBoolean("locked");
            permissionBookingId = saved.getString("permissionBookingId");
        }
        getWindow().getDecorView().setOnApplyWindowInsetsListener((view, insets) -> {
            if (root != null) fitInsets(insets);
            return insets;
        });
        if (!shifts.active()) shifts.startScreen();
        else if (saved != null && meter.trip != null && !meter.trip.data.optString("bookingId").isEmpty()) showMeter();
        else if (getIntent().getBooleanExtra("openBookings", false) && !locked) showBookings();
        else if (getIntent().getBooleanExtra("openDispatch", false)) showDispatch(); else showMeter();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra("openBookings", false)) {
            if (locked) showMeter(); else showBookings();
        } else if (intent.getBooleanExtra("openDispatch", false)) showDispatch();
    }

    private void fitInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            int types = WindowInsets.Type.displayCutout();
            if (!landscapeMeter()) types |= WindowInsets.Type.systemBars();
            var bars = insets.getInsets(types);
            var keyboard = insets.getInsets(WindowInsets.Type.ime());
            root.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
        }
    }

    private boolean landscapeMeter() {
        return page.equals("meter") && !isInMultiWindowMode()
                && getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private void applyMeterFullscreen() {
        boolean fullscreen = landscapeMeter();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller == null) return;
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (fullscreen) controller.hide(WindowInsets.Type.systemBars());
            else controller.show(WindowInsets.Type.systemBars());
        } else {
            getWindow().getDecorView().setSystemUiVisibility(fullscreen
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY : 0);
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) applyMeterFullscreen();
    }

    @Override public void onMultiWindowModeChanged(boolean inMultiWindowMode, Configuration configuration) {
        super.onMultiWindowModeChanged(inMultiWindowMode, configuration);
        if (meter != null && page.equals("meter")) showMeter();
    }

    @Override protected void onResume() {
        super.onResume();
        touchAt = SystemClock.elapsedRealtime();
        BookingReminder.scheduleAll(this);
        updater.onResume();
    }

    @Override protected void onStart() {
        super.onStart();
        // In split-screen Maps may have focus while the meter is still visible.
        handler.removeCallbacks(refresh);
        handler.post(refresh);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(refresh);
        super.onStop();
    }

    void applyMeterOrientation() {
        int orientation = meter.prefs.getBoolean(Meter.LANDSCAPE_PREF, false)
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        if (getRequestedOrientation() != orientation) setRequestedOrientation(orientation);
    }
    @Override protected void onPause() {
        updater.onPause();
        brightness(-1);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("locked", locked);
        out.putString("permissionBookingId", permissionBookingId);
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        if (speech != null) speech.shutdown();
        if (keyTone != null) keyTone.release();
        super.onDestroy();
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        touchAt = SystemClock.elapsedRealtime();
        brightness(-1);
        return super.dispatchTouchEvent(event);
    }

    @Override public void onBackPressed() {
        if (!page.equals("meter")) showMeter();
        else super.onBackPressed();
    }

    int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    boolean wide() { return getResources().getConfiguration().screenWidthDp >= 590; }
    String money(long cents) { return (meter.trip == null ? meter.preset().optString("currency") : meter.trip.currency()) + Meter.digits(cents); }

    GradientDrawable shape(int color, int border, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (border != 0) drawable.setStroke(dp(1), border);
        return drawable;
    }

    LinearLayout stack() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); return l; }

    TextView text(String content, float size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    TextView button(String label, boolean primary, Runnable action) {
        boolean compact = landscapeMeter();
        boolean meterButton = page.equals("meter");
        TextView button = text(compact ? label.toUpperCase(Locale.ROOT) : label, compact ? 11 : 14,
                primary ? BG : WHITE, true);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(48));
        if (compact) {
            StateListDrawable face = new StateListDrawable();
            face.addState(new int[]{android.R.attr.state_pressed}, primary ? keyFace(blendWithBlack(accent), accent, 0xff72877d)
                    : keyFace(0xff242b31, 0xff12171a, 0xff62717b));
            face.addState(new int[0], primary ? keyFace(accent, blendWithBlack(accent), 0xff72877d)
                    : keyFace(0xff3f474e, 0xff22282e, 0xff65717b));
            button.setBackground(new InsetDrawable(face, dp(2), dp(8), dp(2), dp(8)));
            button.setPadding(dp(9), dp(9), dp(9), dp(9));
        } else {
            button.setPadding(dp(12), dp(6), dp(12), dp(6));
            button.setBackground(shape(primary ? accent : PANEL, primary ? 0 : LINE, 11));
            android.util.TypedValue ripple = new android.util.TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            button.setForeground(getDrawable(ripple.resourceId));
        }
        if (meterButton) button.setSoundEffectsEnabled(false);
        button.setFocusable(true);
        button.setOnClickListener(v -> {
            if (meterButton) playKeySound(primary);
            action.run();
        });
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        return button;
    }

    private GradientDrawable keyFace(int top, int bottom, int rim) {
        GradientDrawable face = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        face.setStroke(dp(1), rim);
        face.setCornerRadius(dp(4));
        return face;
    }

    private static int blendWithBlack(int color) {
        return Color.rgb(Color.red(color) * 4 / 5, Color.green(color) * 4 / 5, Color.blue(color) * 4 / 5);
    }

    private void playKeySound(boolean mainKey) {
        if (!meter.prefs.getBoolean(Meter.SOUND_PREF, true)) return;
        try {
            if (keyTone == null) keyTone = new ToneGenerator(AudioManager.STREAM_MUSIC, 30);
            keyTone.startTone(mainKey ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_BEEP, 75);
        } catch (RuntimeException ignored) {
            // Meter controls are available even when the audio output is unavailable.
        }
    }

    void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        parent.addView(child, lp);
    }

    void weight(LinearLayout parent, View child, int left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.leftMargin = dp(left);
        parent.addView(child, lp);
    }

    void pad(View view, int horizontal, int vertical) { view.setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical)); }

    LinearLayout screen(String title, String key) {
        page = key;
        accent = Color.parseColor((meter.trip == null ? meter.preset() : meter.trip.preset).optString("accent"));
        root = stack();
        root.setBackgroundColor(BG);
        setContentView(root);
        applyMeterFullscreen();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsets insets = root.getRootWindowInsets();
            if (insets != null) fitInsets(insets);
        }
        root.requestApplyInsets();
        boolean main = key.equals("meter");
        LinearLayout bar = row();
        pad(bar, 16, landscapeMeter() ? 0 : 9);
        if (!main) bar.addView(button("‹  Back", false, this::showMeter));
        TextView heading = text(title, landscapeMeter() ? 17 : main ? 23 : 21, WHITE, true);
        if (!main) heading.setPadding(dp(14), 0, 0, 0);
        bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        dispatchIndicator = null;
        if (main) {
            dispatchIndicator = new ImageButton(this);
            dispatchIndicator.setImageResource(R.drawable.ic_dispatch);
            dispatchIndicator.setBackground(shape(SCREEN, LINE, 6));
            dispatchIndicator.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            dispatchIndicator.setSoundEffectsEnabled(false);
            dispatchIndicator.setOnClickListener(view -> {
                if (canEdit()) { playKeySound(false); showDispatch(); }
            });
            LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(dp(48), dp(48));
            icon.rightMargin = dp(6);
            bar.addView(dispatchIndicator, icon);
        }
        if (main) bar.addView(button(locked ? "Unlock" : "Menu", false, () -> {
            if (locked) { locked = false; showMeter(); }
            else showMenu();
        }));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        scroll = new ScrollView(this);
        scroll.setFillViewport(main);
        scroll.setClipToPadding(false);
        body = stack();
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        pad(body, landscapeMeter() ? 12 : wide() ? 24 : 16, landscapeMeter() ? 4 : 10);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (main && meter.prefs.getBoolean("awake", true)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        keepScreen = main && meter.prefs.getBoolean("dim", false);
        return body;
    }

    void item(LinearLayout parent, String title, String detail, Runnable action) {
        LinearLayout content = stack();
        pad(content, 14, 13);
        content.setBackground(shape(PANEL, LINE, 11));
        content.setMinimumHeight(dp(50));
        content.addView(text(title, 16, WHITE, true));
        if (!detail.isEmpty()) add(content, text(detail, 13, MUTED, false), 5);
        if (action != null) {
            content.setFocusable(true);
            content.setOnClickListener(view -> action.run());
        }
        add(parent, content, 8);
    }

    void showMeter() {
        if (shifts != null && !shifts.active()) { shifts.startScreen(); return; }
        String company = meter.prefs.getString(Company.NAME, "");
        LinearLayout main = screen(company.isEmpty() ? "Taxi Meter" : company, "meter");
        JSONObject profile = meter.trip == null ? meter.preset() : meter.trip.preset;
        String override = Meter.normalizeLedColor(meter.prefs.getString(Meter.LED_COLOR_PREF, ""));
        int ledColor = override == null ? accent : Color.parseColor(override);
        LinearLayout head = row();
        TextView name = text(profile.optString("name"), 15, WHITE, true);
        head.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        signal = text("", 13, MUTED, true);
        signal.setSoundEffectsEnabled(false);
        signal.setOnClickListener(v -> { playKeySound(false); gpsSettings(); });
        head.addView(signal);
        add(main, head, 0);

        meterHasTrip = meter.trip != null;
        meterHiring = meterHasTrip && meter.trip.state().equals("hired");
        boolean booked = meterHasTrip && !meter.trip.data.optString("bookingId").isEmpty();
        if (booked && isInMultiWindowMode()) {
            showSplitBookedMeter(main, profile.optString("currency"), ledColor);
            updateReading();
            return;
        }
        if (booked) addBookedRoute(main);
        if (landscapeMeter() && meter.prefs.getBoolean(Meter.PANEL_PREF, false)) {
            showMeterPanel(main, profile.optString("currency"), ledColor);
            updateReading();
            return;
        }
        if (meter.prefs.getBoolean(Meter.DASHBOARD_PREF, false)) {
            showDashboard(main, profile.optString("currency"), ledColor);
            updateReading();
            return;
        }
        elapsed = distanceReadout = dashboardTariff = null;
        boolean compact = landscapeMeter();
        boolean sideBySide = compact || wide();
        LinearLayout arrangement = sideBySide ? row() : stack();
        arrangement.setGravity(compact ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        if (compact) {
            arrangement.setMinimumHeight(dp(212));
            main.addView(arrangement, new LinearLayout.LayoutParams(-1, 0, 1));
        } else add(main, arrangement, 12);

        LinearLayout display = stack();
        pad(display, 15, 13);
        display.setBackground(shape(SCREEN, LINE, 17));
        LinearLayout controls = stack();
        if (sideBySide) {
            arrangement.addView(display, new LinearLayout.LayoutParams(0, -2, 3));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 2);
            lp.leftMargin = dp(14);
            arrangement.addView(controls, lp);
        } else {
            add(arrangement, display, 0);
            add(arrangement, controls, 12);
        }

        LinearLayout titleLine = row();
        TextView total = text("TOTAL FARE", 12, MUTED, true);
        total.setLetterSpacing(.12f);
        titleLine.addView(total, new LinearLayout.LayoutParams(0, -2, 1));
        status = text("", 12, ledColor, true);
        titleLine.addView(status);
        add(display, titleLine, 0);

        LinearLayout amount = row();
        amount.addView(text(profile.optString("currency"), 26, ledColor, true));
        fare = new LedView(this, ledColor, 6);
        amount.addView(fare, new LinearLayout.LayoutParams(0, dp(compact ? 105 : wide() ? 122 : 104), 1));
        add(display, amount, 6);
        breakdown = text("", 12, MUTED, false);
        add(display, breakdown, 3);

        LinearLayout smaller = row();
        int compactHeight = sideBySide ? 41 : 35;
        rate = addReadout(smaller, "Tariff", 2, compactHeight, ledColor, this::chooseTariff);
        extra = addReadout(smaller, "Extras", 5, compactHeight, ledColor, () -> editTrip(this::showExtras));
        add(display, smaller, 12);

        String primary = !meterHasTrip ? "Start hire" : meterHiring ? "Stop meter" : "Resume hire";
        add(controls, button(locked ? "Controls locked" : primary, !locked, () -> {
            if (!canEdit()) return;
            if (meterHiring) stopHire(); else beginHire();
        }), 0);
        addHireActions(controls);
        if (meterHasTrip) {
            add(controls, button("Finish & save hire", false, () -> editTrip(this::confirmFinish)), 7);
        }
        metrics = text("", 13, MUTED, false);
        add(controls, metrics, 11);
        updateReading();
    }

    private void addBookedRoute(LinearLayout main) {
        Meter.Trip trip = meter.trip;
        String passenger = trip.data.optString("passenger").trim();
        String destination = trip.data.optString("destination").trim();
        if (!passenger.isEmpty()) {
            TextView who = text("Passenger: " + passenger, 13, WHITE, true);
            who.setMaxLines(1);
            who.setEllipsize(android.text.TextUtils.TruncateAt.END);
            add(main, who, 4);
        }
        TextView where = text("Destination: " + (destination.isEmpty() ? "Not set" : destination), 13, WHITE, true);
        where.setMaxLines(2);
        where.setEllipsize(android.text.TextUtils.TruncateAt.END);
        add(main, where, 3);
        LinearLayout actions = row();
        weight(actions, button(destination.isEmpty() ? "Set destination" : "Directions", false,
                () -> editTrip(this::openBookedNavigation)), 0);
        if (!destination.isEmpty()) {
            weight(actions, button("Floating meter", false, () -> editTrip(this::openFloatingNavigation)), 7);
        }
        add(main, actions, 3);
    }

    private void showSplitBookedMeter(LinearLayout main, String currency, int color) {
        // Compact, scrollable real meter, not a copy of the fare calculation.
        LinearLayout display = stack();
        pad(display, 9, 5);
        display.setBackground(shape(SCREEN, LINE, 9));
        LinearLayout heading = row();
        heading.addView(text("TOTAL FARE", 11, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1));
        status = text("", 11, color, true);
        heading.addView(status);
        add(display, heading, 0);
        LinearLayout total = row();
        total.addView(text(currency, 23, color, true));
        fare = new LedView(this, color, 6);
        total.addView(fare, new LinearLayout.LayoutParams(0, dp(61), 1));
        add(display, total, 2);
        LinearLayout readings = row();
        rate = addReadout(readings, "Tariff", 2, 23, color, this::chooseTariff);
        extra = addReadout(readings, "Extras", 5, 23, color, () -> editTrip(this::showExtras));
        add(display, readings, 3);
        breakdown = text("", 11, MUTED, false);
        add(display, breakdown, 3);
        metrics = text("", 11, MUTED, false);
        add(display, metrics, 2);
        elapsed = distanceReadout = dashboardTariff = null;
        add(main, display, 5);
        LinearLayout controls = row();
        weight(controls, button(meterHiring ? "Stop meter" : "Resume", true,
                () -> editTrip(() -> { if (meterHiring) stopHire(); else beginHire(); })), 0);
        weight(controls, button("Finish & save", false, () -> editTrip(this::confirmFinish)), 5);
        weight(controls, button("Extras", false, () -> editTrip(this::showExtras)), 5);
        add(main, controls, 4);
        addBookedRoute(main);
    }

    private void showMeterPanel(LinearLayout main, String currency, int color) {
        root.setBackgroundColor(Color.BLACK);
        LinearLayout panel = stack();
        pad(panel, 9, 4);
        panel.setBackground(shape(SCREEN, LINE, 8));
        add(main, panel, 4);

        LinearLayout details = row();
        rate = addReadout(details, "Rate", 2, 38, color, this::chooseTariff);
        extra = addReadout(details, "Extras " + currency, 5, 38, color, () -> editTrip(this::showExtras));
        add(panel, details, 0);

        LinearLayout controls = row();
        addTripControls(controls);
        weight(controls, button(meterHasTrip ? "Extras" : "Bookings", false,
                meterHasTrip ? () -> editTrip(this::showExtras) : this::showBookings), 7);
        weight(controls, button("Receipts", false, records::history), 7);
        add(panel, controls, 3);

        LinearLayout readings = row();
        LinearLayout total = row();
        total.addView(text(currency, 24, color, true));
        fare = new LedView(this, color, 6);
        total.addView(fare, new LinearLayout.LayoutParams(0, dp(70), 1));
        LinearLayout farePanel = stack();
        farePanel.addView(text("TOTAL FARE", 12, MUTED, true));
        add(farePanel, total, 2);
        readings.addView(farePanel, new LinearLayout.LayoutParams(0, -2, 3));
        LinearLayout trip = stack();
        pad(trip, 7, 3);
        status = text("", 12, color, true);
        elapsed = text("", 14, WHITE, true);
        distanceReadout = text("", 14, WHITE, true);
        dashboardTariff = null;
        trip.addView(status);
        add(trip, text("TRIP TIME", 10, MUTED, true), 4);
        add(trip, elapsed, 2);
        add(trip, text("DISTANCE", 10, MUTED, true), 4);
        add(trip, distanceReadout, 2);
        readings.addView(trip, new LinearLayout.LayoutParams(0, -2, 2));
        add(panel, readings, 4);
        breakdown = text("", 11, MUTED, false);
        metrics = text("", 11, MUTED, false);
        add(panel, breakdown, 2);
        add(panel, metrics, 2);
    }

    private void showDashboard(LinearLayout main, String currency, int color) {
        boolean compact = landscapeMeter();
        LinearLayout readingsPanel = main;
        LinearLayout controlsPanel = main;
        if (compact) {
            LinearLayout console = row();
            console.setGravity(Gravity.CENTER_VERTICAL);
            console.setMinimumHeight(dp(224));
            controlsPanel = stack();
            readingsPanel = stack();
            pad(controlsPanel, 8, 6);
            pad(readingsPanel, 9, 8);
            controlsPanel.setBackground(shape(PANEL, LINE, 6));
            readingsPanel.setBackground(shape(SCREEN, LINE, 6));
            console.addView(controlsPanel, new LinearLayout.LayoutParams(0, -2, 2));
            LinearLayout.LayoutParams readingSpace = new LinearLayout.LayoutParams(0, -2, 3);
            readingSpace.leftMargin = dp(10);
            console.addView(readingsPanel, readingSpace);
            main.addView(console, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        rate = null;
        status = text("", 13, color, true);
        add(readingsPanel, status, compact ? 0 : 8);

        LinearLayout amounts = row();
        int height = compact ? 68 : wide() ? 84 : 66;
        fare = addReadout(amounts, "Total fare (" + currency + ")", 6, height, color, null);
        extra = addReadout(amounts, "Extras (" + currency + ")", 5, height, color, () -> editTrip(this::showExtras));
        add(readingsPanel, amounts, 8);

        LinearLayout readings = row();
        elapsed = addDashboardReading(readings, "Trip time", null);
        distanceReadout = addDashboardReading(readings, "Distance", null);
        dashboardTariff = addDashboardReading(readings, "Tariff", this::chooseTariff);
        add(readingsPanel, readings, 8);

        LinearLayout controls = row();
        addTripControls(controls);
        add(controlsPanel, controls, compact ? 0 : 10);
        addHireActions(controlsPanel);
        if (compact) {
            LinearLayout shortcuts = row();
            weight(shortcuts, button(meterHasTrip ? "Bookings" : "Dispatch", false,
                    meterHasTrip ? this::showBookings : this::showDispatch), 0);
            weight(shortcuts, button("GPS", false, this::gpsSettings), 7);
            weight(shortcuts, button("Settings", false, () -> { if (canEdit()) setup.open(); }), 7);
            add(controlsPanel, shortcuts, 3);
        }

        breakdown = text("", 12, MUTED, false);
        add(readingsPanel, breakdown, 8);
        metrics = text("", 13, MUTED, false);
        add(readingsPanel, metrics, 4);
    }

    private void addTripControls(LinearLayout controls) {
        addDashboardControl(controls, "Vacant", !meterHasTrip, meterHasTrip, () -> editTrip(this::confirmFinish));
        addDashboardControl(controls, meterHiring ? "Hired" : meterHasTrip ? "Resume" : "Hire", meterHiring, !meterHiring, () -> {
            if (canEdit()) beginHire();
        });
        addDashboardControl(controls, meterHasTrip && !meterHiring ? "Stopped" : "Stop",
                meterHasTrip && !meterHiring, meterHiring, () -> editTrip(this::stopHire));
    }

    private TextView addDashboardReading(LinearLayout parent, String label, Runnable action) {
        LinearLayout cell = stack();
        pad(cell, 10, 8);
        cell.setBackground(shape(PANEL, LINE, 9));
        cell.addView(text(label, 12, MUTED, true));
        TextView value = text("", 16, WHITE, true);
        add(cell, value, 4);
        if (action != null) {
            cell.setFocusable(true);
            cell.setSoundEffectsEnabled(false);
            cell.setOnClickListener(view -> { playKeySound(false); action.run(); });
        }
        weight(parent, cell, parent.getChildCount() == 0 ? 0 : 8);
        return value;
    }

    private void addDashboardControl(LinearLayout parent, String label, boolean active, boolean available, Runnable action) {
        TextView control = button(label, active, action);
        control.setEnabled(available && !locked);
        if (!active && !control.isEnabled()) control.setAlpha(.55f);
        weight(parent, control, parent.getChildCount() == 0 ? 0 : 7);
    }

    private void chooseTariff() {
        if (canEdit()) setup.tariffPicker();
    }

    private void addHireActions(LinearLayout controls) {
        if (!meterHasTrip) {
            LinearLayout actions = row();
            weight(actions, button("Hire history", false, records::history), 0);
            weight(actions, button("Bookings", false, this::showBookings), 7);
            add(controls, actions, 7);
            return;
        }
        LinearLayout actions = row();
        weight(actions, button("Discount", false, () -> editTrip(this::discount)), 0);
        weight(actions, button("Tip", false, () -> editTrip(() -> amountDialog("Tip", meter.trip.data.optDouble("tip", 0), 100000, amountValue -> {
            Meter.put(meter.trip.data, "tip", amountValue);
            meter.event("Tip updated");
            showMeter();
        }))), 7);
        weight(actions, button("Extras", false, () -> editTrip(this::showExtras)), 7);
        add(controls, actions, 7);
    }

    private LedView addReadout(LinearLayout parent, String name, int digits, int height, int color, Runnable action) {
        LinearLayout block = stack();
        pad(block, 10, landscapeMeter() ? 4 : 7);
        block.setBackground(shape(PANEL, LINE, 9));
        TextView label = text(name, 12, WHITE, true);
        block.addView(label);
        LedView readout = new LedView(this, color, digits);
        block.addView(readout, new LinearLayout.LayoutParams(-1, dp(height)));
        if (action != null) {
            block.setFocusable(true);
            block.setContentDescription(name + " settings");
            block.setSoundEffectsEnabled(false);
            block.setOnClickListener(v -> { playKeySound(false); action.run(); });
        }
        weight(parent, block, parent.getChildCount() == 0 ? 0 : 8);
        return readout;
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (page.equals("meter")) {
                updateReading();
                Meter.Trip trip = meter.trip;
                if (trip != null && trip.state().equals("hired") && trip.data.optBoolean("navigationPending")
                        && TripService.active != null && hasWindowFocus()) {
                    Meter.put(trip.data, "navigationPending", false);
                    meter.checkpoint();
                    if (!trip.data.optString("destination").trim().isEmpty()) openBookedNavigation();
                    else toast("Fare started. Set a destination to begin directions.");
                }
            }
            if (page.equals("dispatch")) refreshDispatch();
            if (page.equals("bookings")) bookings.refresh();
            if (keepScreen && SystemClock.elapsedRealtime() - touchAt > 30000) brightness(.13f);
            handler.postDelayed(this, 500);
        }
    };

    private void updateReading() {
        Meter.Trip trip = meter.trip;
        boolean hiring = trip != null && trip.state().equals("hired");
        if (meterHasTrip != (trip != null) || meterHiring != hiring) {
            showMeter();
            return;
        }
        String nextStatus = trip == null ? "●  FOR HIRE" : hiring ? "●  HIRED" : "●  STOPPED";
        if (!nextStatus.contentEquals(status.getText())) status.setText(nextStatus);
        boolean connected = DispatchSharingService.connected();
        String connection = connected ? "Dispatch connected" : "Dispatch disconnected";
        if (!connection.equals(dispatchIndicator.getContentDescription())) {
            dispatchIndicator.setColorFilter(connected ? 0xff52ddff : MUTED);
            dispatchIndicator.setContentDescription(connection);
            dispatchIndicator.setTooltipText(connection);
        }
        TripService service = TripService.active;
        signal.setText(service == null ? TripService.available(this) ? "GPS ready" : "GPS off" : service.signal());
        signal.setTextColor(service != null && service.fixed() ? GREEN : MUTED);
        int index = (trip == null ? meter.manual : trip.data.optInt("tariff")) + 1;
        long amount = trip == null ? 0 : trip.total();
        long extrasAmount = trip == null ? 0 : trip.extras();
        fare.show(Meter.digits(amount), "Total fare " + money(amount));
        extra.show(Meter.digits(extrasAmount), "Extras " + money(extrasAmount));
        if (rate != null) rate.show(Integer.toString(index), "Tariff " + index);
        breakdown.setText(trip == null ? "Ready for the next hire" : "Metered " + money(trip.fare())
                + (trip.discount() > 0 ? "   −" + money(trip.discount()) : "")
                + (trip.tax() > 0 ? "   Tax " + money(trip.tax()) : "")
                + (trip.tip() > 0 ? "   Tip " + money(trip.tip()) : ""));
        JSONObject profile = trip == null ? meter.preset() : trip.preset;
        JSONObject tariff = trip == null ? profile.optJSONArray("tariffs").optJSONObject(meter.manual) : trip.currentRate();
        long elapsedSeconds = trip == null ? 0 : (long) trip.data.optDouble("seconds", 0);
        if (elapsed != null) {
            elapsed.setText(String.format(Locale.US, "%02d:%02d:%02d", elapsedSeconds / 3600, elapsedSeconds / 60 % 60, elapsedSeconds % 60));
            distanceReadout.setText(trip == null ? distance(0, profile.optString("units")) : distance(trip));
            if (dashboardTariff != null) dashboardTariff.setText(Integer.toString(index));
        }
        if (trip == null) metrics.setText(tariff.optString("name") + "  ·  Flag drop " + money(Meter.cents(tariff.optDouble("flag"))));
        else {
            metrics.setText(elapsed != null ? tariff.optString("name") : distance(trip) + "   ·   "
                    + String.format(Locale.US, "%d:%02d", elapsedSeconds / 60, elapsedSeconds % 60) + "   ·   " + tariff.optString("name"));
        }
    }

    static String distance(Meter.Trip trip) {
        return distance(trip.data.optDouble("meters", 0), trip.preset.optString("units"));
    }

    private static String distance(double meters, String units) {
        double divisor = units.equals("mi") ? 1609.344 : units.equals("km") ? 1000 : units.equals("yd") ? .9144 : 1;
        return String.format(Locale.US, units.matches("yd|m") ? "%.0f %s" : "%.2f %s", meters / divisor, units);
    }

    private void brightness(float value) {
        WindowManager.LayoutParams params = getWindow().getAttributes();
        if (params.screenBrightness != value) {
            params.screenBrightness = value;
            getWindow().setAttributes(params);
        }
    }

    private boolean canEdit() {
        if (!locked) return true;
        toast("Unlock the meter to use its controls.");
        return false;
    }

    private void editTrip(Runnable action) {
        if (!canEdit()) return;
        if (meter.trip == null) { toast("Start a hire first."); return; }
        action.run();
    }

    private void beginHire() { beginHire(null); }

    void beginBookedHire(String bookingId) {
        if (!canEdit()) return;
        beginHire(bookingId);
    }

    private void beginHire(String bookingId) {
        if (bookingId != null) {
            JSONObject booking = Bookings.find(meter.prefs, bookingId);
            if (meter.trip != null) { toast("Finish the current hire before picking up another passenger."); return; }
            if (booking == null || booking.optBoolean("pickedUp")) { toast("This booking is no longer awaiting pickup."); return; }
        }
        int fallback = meter.manual;
        JSONObject profile = meter.trip == null ? meter.preset() : meter.trip.preset;
        boolean auto = meter.trip == null ? meter.prefs.getBoolean("automatic", false) : meter.trip.data.optBoolean("automatic");
        android.location.Location fix = auto ? TripService.recentFix(this, meter.prefs.getInt("accuracy", 25)) : null;
        int index = meter.trip != null ? meter.trip.data.optInt("tariff")
                : auto ? Meter.automaticRate(profile, fallback, ZonedDateTime.now(),
                        fix == null ? null : fix.getLatitude(), fix == null ? null : fix.getLongitude()) : fallback;
        boolean timeOnly = !auto && profile.optJSONArray("tariffs").optJSONObject(index).optString("mode").equals("time");
        if (!timeOnly && !TripService.available(this)) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && !meter.prefs.getBoolean("askedGps", false)) {
                meter.prefs.edit().putBoolean("askedGps", true).apply();
                permissionBookingId = bookingId;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 201);
                return;
            }
            new AlertDialog.Builder(this).setTitle("Precise GPS unavailable")
                    .setMessage("Enable location and grant precise access for distance metering. In distance-or-waiting mode, metered increments begin after a GPS fix.")
                    .setNegativeButton("Cancel", null)
                    .setNeutralButton("GPS settings", (d, w) -> gpsSettings())
                    .setPositiveButton("Continue", (d, w) -> startServiceForHire(profile, index, fallback, auto, bookingId)).show();
            return;
        }
        startServiceForHire(profile, index, fallback, auto, bookingId);
    }

    private void startServiceForHire(JSONObject profile, int index, int fallback, boolean automatic, String bookingId) {
        JSONObject booking = bookingId == null ? null : Bookings.find(meter.prefs, bookingId);
        if (bookingId != null && (meter.trip != null || booking == null || booking.optBoolean("pickedUp"))) {
            toast("The booking or current hire has changed. Reopen the pickup queue.");
            return;
        }
        boolean resume = meter.trip != null;
        if (resume) Meter.put(meter.trip.data, "state", "hired");
        else {
            meter.trip = Meter.Trip.start(profile, index, fallback, automatic, System.currentTimeMillis());
            if (booking != null) {
                Meter.put(meter.trip.data, "bookingId", bookingId);
                Meter.put(meter.trip.data, "passenger", booking.optString("name", "").trim());
                Meter.put(meter.trip.data, "destination", booking.optString("destination", "").trim());
                Meter.put(meter.trip.data, "navigationPending", true);
            }
        }
        meter.event(resume ? "Hire resumed" : "Hire started");
        try {
            startForegroundService(new Intent(this, TripService.class));
            speak(resume ? "Hire resumed" : "Hire started");
        } catch (RuntimeException e) {
            Meter.put(meter.trip.data, "state", "stopped");
            meter.event("Android could not start the meter");
            toast("Android could not start the meter.");
        }
        showMeter();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 201) {
            String bookingId = permissionBookingId;
            permissionBookingId = null;
            beginHire(bookingId);
        }
        if (request == BookingReminder.NOTIFICATION_REQUEST) BookingReminder.scheduleAll(this);
        if (request == 202) {
            if (TripService.available(this)) startDispatch(false);
            else toast("Turn on precise location and GPS to start sharing.");
        }
    }

    private void openBookedNavigation() {
        Meter.Trip trip = meter.trip;
        if (trip == null || trip.data.optString("bookingId").isEmpty()) return;
        if (!trip.state().equals("hired")) { toast("Resume the meter before starting directions."); return; }
        String destination = trip.data.optString("destination").trim();
        if (destination.isEmpty()) {
            EditText address = new EditText(this);
            address.setSingleLine(true);
            address.setHint("Drop-off address");
            address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Passenger destination")
                    .setView(address).setNegativeButton("Cancel", null).setPositiveButton("Navigate", null).create();
            dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String value = address.getText().toString().trim();
                if (value.isEmpty()) { address.setError("Enter the drop-off address."); return; }
                if (meter.trip != trip || !trip.state().equals("hired")) { dialog.dismiss(); return; }
                Meter.put(trip.data, "destination", value);
                meter.checkpoint();
                dialog.dismiss();
                showMeter();
                openBookedNavigation();
            }));
            dialog.show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 32 || isInMultiWindowMode()) {
            // Android 12L+ can open an adjacent activity directly from fullscreen.
            // The device/window manager decides divider position and whether a target supports split screen.
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(
                        "google.navigation:q=" + android.net.Uri.encode(destination) + "&mode=d"))
                        .setPackage("com.google.android.apps.maps")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT));
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // The floating display can also launch browser directions.
            }
        }
        openFloatingNavigation();
    }

    private void openFloatingNavigation() {
        Meter.Trip trip = meter.trip;
        if (trip == null || !trip.state().equals("hired")) { toast("Resume the meter before starting directions."); return; }
        if (trip.data.optString("destination").trim().isEmpty()) { openBookedNavigation(); return; }
        startActivity(new Intent(this, NavigationMeterActivity.class)
                .putExtra(NavigationMeterActivity.TRIP_ID, trip.data.optString("id")));
    }

    private void stopHire() {
        if (meter.trip == null || !meter.trip.state().equals("hired")) return;
        if (TripService.active != null) TripService.active.tallyTime();
        Meter.put(meter.trip.data, "state", "stopped");
        stopService(new Intent(this, TripService.class));
        meter.event("Meter stopped");
        speak("Meter stopped. Total " + money(meter.trip.total()));
        showMeter();
    }

    private void confirmFinish() {
        new AlertDialog.Builder(this).setTitle("Finish this hire?")
                .setPositiveButton("Finish hire", (dialog, which) -> {
                    stopHire();
                    Meter.Trip completed = meter.trip;
                    meter.finish();
                    Bookings.completeHire(this, completed);
                    if (!meter.prefs.getBoolean("lastTariff", true)) { meter.manual = 0; meter.save(); }
                    records.receipt(completed);
                }).setNegativeButton("Keep hire", null).show();
    }

    private void showExtras() {
        LinearLayout list = screen("Extras", "extras");
        JSONArray items = meter.trip.preset.optJSONArray("extras");
        if (items.length() == 0) add(list, text("No extras in this preset.", 15, MUTED, false), 8);
        for (int i = 0; i < items.length(); i++) {
            final int index = i;
            JSONObject item = items.optJSONObject(i);
            LinearLayout tile = stack();
            pad(tile, 12, 10);
            tile.setBackground(shape(PANEL, LINE, 11));
            add(tile, text(item.optString("name"), 16, WHITE, true), 0);
            String unit = item.optBoolean("percent") ? item.optDouble("value") + "% of fare" : money(Meter.cents(item.optDouble("value"))) + " each";
            add(tile, text(unit + "   ·   " + money(meter.trip.extra(i)), 13, MUTED, false), 5);
            LinearLayout counter = row();
            TextView minus = button("−", false, () -> changeExtra(index, -1));
            minus.setContentDescription("Remove " + item.optString("name"));
            weight(counter, minus, 0);
            TextView count = text(Integer.toString(meter.trip.quantity(i)), 18, WHITE, true);
            count.setGravity(Gravity.CENTER);
            weight(counter, count, 7);
            TextView plus = button("+", false, () -> changeExtra(index, 1));
            plus.setContentDescription("Add " + item.optString("name"));
            weight(counter, plus, 7);
            add(tile, counter, 8);
            add(list, tile, 8);
        }
    }

    private void changeExtra(int index, int delta) {
        boolean percent = meter.trip.preset.optJSONArray("extras").optJSONObject(index).optBoolean("percent");
        int count = Math.max(0, Math.min(percent ? 1 : 99, meter.trip.quantity(index) + delta));
        Meter.put(meter.trip.data.optJSONObject("extras"), Integer.toString(index), count);
        meter.checkpoint();
        int position = scroll.getScrollY();
        showExtras();
        ScrollView updated = scroll;
        updated.post(() -> updated.scrollTo(0, position));
    }

    private void discount() {
        String[] choices = {"Student · 5%", "Senior · 10%", "Loyalty · " + money(50), "Custom amount", "Custom percent", "No discount"};
        new AlertDialog.Builder(this).setTitle("Discount").setItems(choices, (d, item) -> {
            switch (item) {
                case 0 -> applyDiscount(5, true);
                case 1 -> applyDiscount(10, true);
                case 2 -> applyDiscount(.50, false);
                case 3 -> amountDialog("Discount amount", 0, 100000, value -> applyDiscount(value, false));
                case 4 -> amountDialog("Discount percent", 0, 100, value -> applyDiscount(value, true));
                default -> applyDiscount(0, false);
            }
        }).show();
    }

    private void applyDiscount(double amount, boolean percentage) {
        Meter.put(meter.trip.data, "discount", amount);
        Meter.put(meter.trip.data, "discountPercent", percentage);
        meter.event("Discount updated");
        showMeter();
    }

    void amountDialog(String label, double initial, double max, java.util.function.DoubleConsumer action) {
        LinearLayout box = stack();
        pad(box, 18, 10);
        EditText input = field(box, label, Double.toString(initial), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(label).setView(box)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                double value = Meter.number(Meter.object("amount", input.getText().toString()), "amount", 0, max);
                action.accept(value);
                dialog.dismiss();
            } catch (IllegalArgumentException error) { input.setError(error.getMessage()); }
        }));
        dialog.show();
    }

    EditText field(LinearLayout form, String name, String initial, int type) {
        add(form, text(name, 13, MUTED, true), 12);
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(type);
        input.setText(initial);
        input.setTextSize(16);
        input.setContentDescription(name);
        add(form, input, 1);
        return input;
    }

    void gpsSettings() {
        String[] entries = {"Android location settings", "Taxi Meter permissions", "Maximum fix uncertainty (" + meter.prefs.getInt("accuracy", 25) + " m)"};
        new AlertDialog.Builder(this).setTitle("GPS and calibration").setItems(entries, (d, item) -> {
            if (item == 0) startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            if (item == 1) startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName())));
            if (item == 2) amountDialog("Maximum uncertainty in meters (5–100)", meter.prefs.getInt("accuracy", 25), 100, value -> {
                if (value < 5) throw new IllegalArgumentException("Enter at least 5 meters.");
                meter.prefs.edit().putInt("accuracy", (int) value).apply();
                meter.event("GPS accuracy filter updated");
            });
        }).show();
    }

    private void showMenu() {
        String[] entries = {"Settings & presets", "Hire history", "Totals", "Event log", "Export hire logs", "Backup", "Restore", "GPS settings", "Lock meter controls", "About Taxi Meter", "Dispatch sharing", "Bookings", "Check for updates", "End shift"};
        new AlertDialog.Builder(this).setTitle("Taxi Meter").setItems(entries, (d, item) -> {
            switch (item) {
                case 0 -> setup.open();
                case 1 -> records.history();
                case 2 -> records.totals();
                case 3 -> records.events();
                case 4 -> records.exportLogs();
                case 5 -> records.backup();
                case 6 -> records.restore();
                case 7 -> gpsSettings();
                case 8 -> { locked = true; showMeter(); }
                case 9 -> new AlertDialog.Builder(this).setTitle(versionTitle())
                        .setMessage("Configure your own tariffs, track hires and share itemized receipts. The included city presets contain sample rates.")
                        .setPositiveButton("Close", null).show();
                case 10 -> showDispatch();
                case 11 -> showBookings();
                case 12 -> updater.check(true);
                case 13 -> shifts.endShift();
            }
        }).show();
    }

    private void showBookings() {
        if (!canEdit()) return;
        try { if (bookings == null) bookings = new Bookings(this); }
        catch (IllegalStateException error) { toast(error.getMessage()); return; }
        bookings.open();
    }

    private String versionTitle() {
        try { return "Taxi Meter " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException error) { return "Taxi Meter"; }
    }

    private void showDispatch() {
        LinearLayout list = screen("Dispatch sharing", "dispatch");
        boolean paired = meter.prefs.contains(DispatchSharingService.CONFIG_KEY);
        add(list, text("Receive website bookings on duty, with optional live GPS sharing. The connection can stay active with the screen off.", 15, MUTED, false), 5);
        dispatchStatus = text("", 15, WHITE, true);
        add(list, dispatchStatus, 16);
        if (paired) {
            dispatchToggle = button("Start GPS and bookings", true, () -> {
                if (DispatchSharingService.active != null) {
                    stopService(new Intent(this, DispatchSharingService.class));
                } else startDispatch(false);
            });
            add(list, dispatchToggle, 14);
            bookingToggle = button("Start bookings only", false, () -> startDispatch(true));
            add(list, bookingToggle, 8);
        } else dispatchToggle = bookingToggle = null;
        add(list, button(paired ? "Replace pairing code" : "Paste pairing code", false, this::pairDispatch), 8);
        if (paired) add(list, button("Forget pairing", false, () -> {
            if (DispatchSharingService.active != null) { toast("Stop sharing first."); return; }
            meter.prefs.edit().remove(DispatchSharingService.CONFIG_KEY).apply();
            DispatchSharingService.status = "Sharing off";
            showDispatch();
        }), 8);
        refreshDispatch();
    }

    private void refreshDispatch() {
        if (dispatchToggle != null) {
            boolean running = DispatchSharingService.active != null;
            dispatchToggle.setText(running ? "Stop dispatch connection" : "Start GPS and bookings");
            bookingToggle.setVisibility(running ? View.GONE : View.VISIBLE);
        }
        dispatchStatus.setText(dispatchToggle == null ? "Pair with your dispatcher"
                : DispatchSharingService.status + "\n" + DispatchSharingService.bookingStatus);
    }

    private void pairDispatch() {
        if (DispatchSharingService.active != null) { toast("Stop sharing first."); return; }
        LinearLayout form = stack();
        pad(form, 18, 8);
        EditText code = field(form, "Dispatcher pairing code", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Pair with dispatch").setView(form)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = code.getText().toString().trim();
            try {
                new DispatchSharingService.Pairing(value);
                meter.prefs.edit().putString(DispatchSharingService.CONFIG_KEY, value).apply();
                DispatchSharingService.status = "Sharing off";
                dialog.dismiss();
                showDispatch();
            } catch (IllegalArgumentException error) { code.setError("Paste a valid pairing code from your dispatcher."); }
        }));
        dialog.show();
    }

    private void startDispatch(boolean bookingsOnly) {
        if (!meter.prefs.contains(DispatchSharingService.CONFIG_KEY) || DispatchSharingService.active != null) return;
        if (!bookingsOnly && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 202);
            return;
        }
        if (!bookingsOnly && !TripService.available(this)) { toast("Turn on GPS to start sharing."); return; }
        try {
            DispatchSharingService.status = "Starting location sharing…";
            startForegroundService(new Intent(this, DispatchSharingService.class)
                    .putExtra(DispatchSharingService.BOOKINGS_ONLY, bookingsOnly));
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    && !meter.prefs.getBoolean("askedPickupNotification", false)) {
                meter.prefs.edit().putBoolean("askedPickupNotification", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, BookingReminder.NOTIFICATION_REQUEST);
            }
        } catch (RuntimeException error) {
            DispatchSharingService.status = "Android could not start the dispatch connection.";
        }
    }

    void speak(String message) {
        if (!meter.prefs.getBoolean("speech", false)) return;
        if (speechReady) { speech.speak(message, TextToSpeech.QUEUE_FLUSH, null, "meter"); return; }
        if (speech == null) speech = new TextToSpeech(this, statusCode -> {
            speechReady = statusCode == TextToSpeech.SUCCESS;
            if (speechReady) speak(message);
        });
    }

    void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result == RESULT_OK && data != null && data.getData() != null) {
            if (request == Company.LOGO_REQUEST) setup.saveCompanyLogo(data.getData());
            else records.handleFile(request, data.getData());
        }
    }
}
