package com.dowetechnologies.taximeter;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.time.*;
import java.util.*;

final class Meter {
    static final String LED_COLOR_PREF = "ledColor";
    static final String DASHBOARD_PREF = "dashboardMode";
    static final String LANDSCAPE_PREF = "forceLandscape";
    static final String SOUND_PREF = "meterKeySounds";
    static final String PANEL_PREF = "meterPanelLayout";
    static final String[] EXTRA_NAMES = {"Extra passenger", "Bag", "Toll", "Airport fee", "Station fee", "Card payment", "Check payment"};
    static final double[] EXTRA_DEFAULTS = {.20, .10, 1, 1.60, .50, 10, 1};

    static JSONObject object(Object... pairs) {
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return result;
    }

    static void put(JSONObject target, String key, Object value) {
        try { target.put(key, value); }
        catch (JSONException e) { throw new IllegalArgumentException(e); }
    }

    static JSONObject parse(String text) {
        try { return new JSONObject(text); }
        catch (JSONException e) { throw new IllegalArgumentException("Invalid JSON"); }
    }

    static String normalizeLedColor(String input) {
        String color = input.trim();
        if (!color.matches("#?[0-9a-fA-F]{6}")) return null;
        return (color.startsWith("#") ? color : "#" + color).toUpperCase(Locale.ROOT);
    }

    static JSONArray array(Object... values) {
        JSONArray result = new JSONArray();
        for (Object value : values) result.put(value);
        return result;
    }

    static long cents(double value) { return Math.round(Math.max(0, value) * 100); }
    static String digits(long cents) { return String.format(Locale.US, "%d.%02d", cents / 100, cents % 100); }

    static JSONObject tariff(String name, double flag, double mile, double hour) {
        return object("name", name, "flag", flag, "included", 0, "step", .10, "mile", mile,
                "hour", hour, "minimum", flag, "tax", 0, "mode", "either");
    }

    static JSONObject profile(String name, String currency, String accent, String units, JSONObject... rates) {
        JSONArray extras = new JSONArray();
        for (int i = 0; i < EXTRA_NAMES.length; i++) {
            extras.put(object("name", EXTRA_NAMES[i], "value", EXTRA_DEFAULTS[i], "percent", i == 5));
        }
        return object("name", name, "currency", currency, "accent", accent, "units", units,
                "tariffs", array((Object[]) rates), "extras", extras);
    }

    static JSONArray examples() {
        return array(
                profile("Custom", "$", "#FFCB66", "mi", tariff("Standard", 2.50, 1, 20)),
                profile("Chicago sample", "$", "#FF685E", "mi", tariff("Standard", 3.25, 2, 24)),
                profile("Columbus sample", "$", "#83EB9C", "mi", tariff("Standard", 3.45, 2, 24)),
                profile("Los Angeles sample", "$", "#FF685E", "mi", tariff("Standard", 3.10, 2, 24)),
                profile("New York City sample", "$", "#9BBAFF", "mi", tariff("Standard", 3, 2, 24)),
                profile("Berlin sample", "€", "#FF685E", "km", tariff("Standard", 3.40, 2, 24))
        );
    }

    static void validateProfile(JSONObject input) {
        if (input == null || input.optString("name").trim().isEmpty() || input.optString("name").length() > 80
                || !input.optString("currency").matches("[\\p{Sc}A-Z]{1,4}")
                || !input.optString("accent").matches("#[0-9a-fA-F]{6}")
                || !Arrays.asList("mi", "km", "yd", "m").contains(input.optString("units"))) {
            throw new IllegalArgumentException("Check the preset name, currency, accent and distance unit.");
        }
        JSONArray rates = input.optJSONArray("tariffs");
        JSONArray extras = input.optJSONArray("extras");
        if (rates == null || rates.length() < 1 || rates.length() > 10 || extras == null || extras.length() > 40)
            throw new IllegalArgumentException("Use 1–10 tariffs and up to 40 extras.");
        for (int i = 0; i < rates.length(); i++) {
            JSONObject rate = rates.optJSONObject(i);
            if (rate == null || rate.optString("name").trim().isEmpty() || rate.optString("name").length() > 80
                    || !Arrays.asList("either", "both", "time").contains(rate.optString("mode")))
                throw new IllegalArgumentException("A tariff needs a name and a valid billing mode.");
            for (String key : new String[]{"flag", "included", "step", "mile", "hour", "minimum", "tax"})
                number(rate, key, key.equals("step") ? .01 : 0, key.equals("tax") ? 100 : 100000);
            try {
                if (!rate.optString("effective").isEmpty()) LocalDate.parse(rate.optString("effective"));
                String start = rate.optString("from"), end = rate.optString("until");
                if (!start.isEmpty() || !end.isEmpty()) { LocalTime.parse(start); LocalTime.parse(end); }
            } catch (DateTimeException e) { throw new IllegalArgumentException("Use YYYY-MM-DD and HH:MM for tariff schedules."); }
            if (rate.has("radius")) {
                number(rate, "radius", 10, 100000);
                number(rate, "latitude", -90, 90);
                number(rate, "longitude", -180, 180);
            }
        }
        for (int i = 0; i < extras.length(); i++) {
            JSONObject extra = extras.optJSONObject(i);
            if (extra == null || extra.optString("name").trim().isEmpty() || extra.optString("name").length() > 80
                    || !(extra.opt("percent") instanceof Boolean)) throw new IllegalArgumentException("Each extra needs a name and type.");
            number(extra, "value", 0, extra.optBoolean("percent") ? 100 : 100000);
        }
    }

    static double number(JSONObject item, String key, double min, double max) {
        double value = item.optDouble(key, Double.NaN);
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException("Invalid " + key + " (allowed " + min + "–" + max + ").");
        }
        return value;
    }

    static int automaticRate(JSONObject profile, int fallback, ZonedDateTime now, Double latitude, Double longitude) {
        JSONArray rates = profile.optJSONArray("tariffs");
        int best = -1;
        LocalDate bestDate = LocalDate.MIN;
        for (int i = 0; i < rates.length(); i++) {
            JSONObject rate = rates.optJSONObject(i);
            String dateText = rate.optString("effective");
            String from = rate.optString("from");
            boolean fenced = rate.has("radius");
            if (dateText.isEmpty() && from.isEmpty() && !fenced) continue;
            LocalDate date = dateText.isEmpty() ? LocalDate.MIN : LocalDate.parse(dateText);
            if (date.isAfter(now.toLocalDate())) continue;
            if (!from.isEmpty()) {
                LocalTime start = LocalTime.parse(from), end = LocalTime.parse(rate.optString("until"));
                LocalTime time = now.toLocalTime();
                boolean active = start.equals(end) || (start.isBefore(end)
                        ? !time.isBefore(start) && time.isBefore(end)
                        : !time.isBefore(start) || time.isBefore(end));
                if (!active) continue;
            }
            if (fenced && (latitude == null || distance(latitude, longitude,
                    rate.optDouble("latitude"), rate.optDouble("longitude")) > rate.optDouble("radius"))) continue;
            if (best < 0 || date.compareTo(bestDate) >= 0) { best = i; bestDate = date; }
        }
        return best < 0 ? fallback : best;
    }

    static double distance(double lat1, double lon1, double lat2, double lon2) {
        double dlat = Math.toRadians(lat2 - lat1), dlon = Math.toRadians(lon2 - lon1);
        double a = Math.pow(Math.sin(dlat / 2), 2) + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dlon / 2), 2);
        return 12742000 * Math.asin(Math.sqrt(Math.min(1, a)));
    }

    static final class Trip {
        final JSONObject data;
        final JSONObject preset;
        final JSONObject initialRate;

        Trip(JSONObject data) {
            this.data = data;
            preset = data.optJSONObject("preset");
            initialRate = preset.optJSONArray("tariffs").optJSONObject(data.optInt("initial"));
        }

        static Trip start(JSONObject preset, int index, int fallback, boolean automatic, long now) {
            return new Trip(object("id", UUID.randomUUID().toString(), "preset", parse(preset.toString()),
                    "initial", index, "tariff", index, "fallback", fallback, "automatic", automatic,
                    "started", now, "state", "hired", "extras", object()));
        }

        String state() { return data.optString("state"); }
        JSONObject currentRate() { return preset.optJSONArray("tariffs").optJSONObject(data.optInt("tariff")); }
        String currency() { return preset.optString("currency"); }

        void accrue(double meters, double seconds, boolean waiting) {
            JSONObject rate = currentRate();
            String mode = rate.optString("mode");
            if (mode.equals("time")) meters = 0;
            double previous = data.optDouble("meters", 0);
            double included = initialRate.optDouble("included");
            double billable = Math.max(0, previous + meters - included) - Math.max(0, previous - included);
            double length = Arrays.asList("km", "m").contains(preset.optString("units")) ? 1000 : 1609.344;
            double charge = waiting && mode.equals("either") ? 0 : rate.optDouble("mile") * billable / length;
            if (waiting || mode.equals("both") || mode.equals("time")) {
                charge += rate.optDouble("hour") * seconds / 3600;
                put(data, "waiting", data.optDouble("waiting", 0) + seconds);
            }
            put(data, "meters", previous + meters);
            put(data, "seconds", data.optDouble("seconds", 0) + seconds);
            put(data, "charge", data.optDouble("charge", 0) + charge);
        }

        long fare() {
            double step = cents(initialRate.optDouble("step"));
            long increments = (long) Math.floor((data.optDouble("charge", 0) * 100 + 1e-7) / step);
            return Math.max(cents(initialRate.optDouble("minimum")), cents(initialRate.optDouble("flag")) + (long) step * increments);
        }

        int quantity(int index) { return data.optJSONObject("extras").optInt(Integer.toString(index)); }
        long extra(int index) {
            JSONObject item = preset.optJSONArray("extras").optJSONObject(index);
            double value = item.optDouble("value");
            return item.optBoolean("percent") ? Math.round(fare() * value / 100 * quantity(index))
                    : cents(value) * quantity(index);
        }

        long extras() {
            long total = 0;
            for (int i = 0; i < preset.optJSONArray("extras").length(); i++) total += extra(i);
            return total;
        }

        long discount() {
            return Math.min(subtotal(), data.optBoolean("discountPercent")
                    ? Math.round(subtotal() * data.optDouble("discount", 0) / 100)
                    : cents(data.optDouble("discount", 0)));
        }

        long subtotal() { return fare() + extras(); }
        long tax() { return Math.round((subtotal() - discount()) * initialRate.optDouble("tax") / 100); }
        long tip() { return cents(data.optDouble("tip", 0)); }
        long total() { return subtotal() - discount() + tax() + tip(); }
    }

    private static Meter instance;
    final SharedPreferences prefs;
    JSONArray presets, hires, events;
    Trip trip;
    int selected, manual;

    static Meter get(Context context) {
        if (instance == null) instance = new Meter(context.getApplicationContext());
        return instance;
    }

    private Meter(Context context) {
        prefs = context.getSharedPreferences("meter", Context.MODE_PRIVATE);
        JSONObject saved = parse(prefs.getString("store", "{}"));
        presets = saved.optJSONArray("presets") == null ? examples() : saved.optJSONArray("presets");
        hires = saved.optJSONArray("hires") == null ? array() : saved.optJSONArray("hires");
        events = saved.optJSONArray("events") == null ? array() : saved.optJSONArray("events");
        selected = saved.optInt("selected");
        manual = saved.optInt("manual");
        String activeTrip = prefs.getString("activeTrip", "");
        JSONObject recovered = activeTrip.isEmpty() ? saved.optJSONObject("trip") : parse(activeTrip);
        if (recovered != null) {
            trip = new Trip(recovered);
            if (trip.state().equals("hired")) {
                put(trip.data, "state", "stopped");
                event("Interrupted hire recovered with meter stopped");
            }
        }
    }

    JSONObject preset() { return presets.optJSONObject(selected); }
    JSONObject snapshot() {
        return object("presets", presets, "hires", hires, "events", events, "selected", selected,
                "manual", manual);
    }

    private SharedPreferences.Editor withActiveTrip(SharedPreferences.Editor edit) {
        return trip == null ? edit.remove("activeTrip") : edit.putString("activeTrip", trip.data.toString());
    }

    void save() { withActiveTrip(prefs.edit().putString("store", snapshot().toString())).apply(); }

    void checkpoint() { withActiveTrip(prefs.edit()).apply(); }

    void event(String description) {
        if (events.length() >= 300) events.remove(0);
        events.put(object("at", System.currentTimeMillis(), "text", description));
        save();
    }

    void finish() {
        put(trip.data, "ended", System.currentTimeMillis());
        hires.put(trip.data);
        trip = null;
        event("Hire completed");
    }
}
