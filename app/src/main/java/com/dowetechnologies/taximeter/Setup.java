package com.dowetechnologies.taximeter;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.text.Editable;
import android.text.InputType;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.net.ssl.HttpsURLConnection;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import android.util.Base64;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;

final class Setup {
    private static final int TEXT = InputType.TYPE_CLASS_TEXT;
    private static final int NUM = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
    final MainActivity app;
    final Meter meter;
    private boolean unlocked;
    private ImageView companyLogo;

    Setup(MainActivity app) { this.app = app; meter = app.meter; }

    void open() {
        if (meter.prefs.contains("pin") && !unlocked) { pin(false); return; }
        settings();
    }

    private void settings() {
        LinearLayout list = app.screen("Settings & presets", "settings");
        app.item(list, "Meter preset", meter.preset().optString("name"), this::presetPicker);
        String ledColor = meter.prefs.getString(Meter.LED_COLOR_PREF, "");
        app.item(list, "LED color", ledColor.isEmpty() ? "Use the meter preset color" : ledColor, this::chooseLedColor);
        toggle(list, "Dashboard mode", "Show fare and extras side by side with trip readings and controls", Meter.DASHBOARD_PREF, false, false);
        toggle(list, "Meter panel layout", "Use the full-width LED meter panel in landscape", Meter.PANEL_PREF, false, false);
        app.item(list, "Company profile", "Company name, address, phone number and receipt logo", this::companyProfile);
        toggle(list, "Force landscape", "Keep Taxi Meter in landscape", Meter.LANDSCAPE_PREF, false, false);
        toggle(list, "Meter key sounds", "Play short beeps when you tap the meter controls", Meter.SOUND_PREF, true, false);
        app.item(list, "Custom preset wizard", "Edit rates, schedules, geofences and extras", this::editProfile);
        app.item(list, "Import preset files", "Taxi Meter JSON catalog", () -> app.records.open(Records.IMPORT, "application/json"));
        app.item(list, "Download a preset catalog", "Load a compatible JSON file from an HTTPS URL", this::download);
        app.item(list, "Export current preset", "Save a portable JSON catalog", () -> app.records.create(Records.PRESET, "application/json", "Taxi-Meter-preset.json"));
        toggle(list, "Automatic tariffs", "Use scheduled or location-based tariffs", "automatic", false, true);
        toggle(list, "Keep last tariff", "Reuse the selected tariff for the next hire", "lastTariff", true, true);
        toggle(list, "Keep display awake", "Keep the meter visible while the app is open", "awake", true, false);
        toggle(list, "Dim when idle", "Lower screen brightness after 30 seconds", "dim", false, false);
        toggle(list, "Speak meter changes", "Announce hire status and total when stopped", "speech", false, false);
        app.item(list, "GPS settings", "Precision and location access", app::gpsSettings);
        app.item(list, meter.prefs.contains("pin") ? "Remove settings PIN" : "Set a settings PIN", "Protect presets and settings", () -> pin(true));
        if (meter.prefs.contains("pin")) app.item(list, "Lock settings now", "", () -> { unlocked = false; app.showMeter(); });
    }

    private void chooseLedColor() {
        String[][] palette = {
                {"Use preset color", ""}, {"Amber", "#FFCB66"}, {"Red", "#FF6868"},
                {"Green", "#7CFF9C"}, {"Blue", "#79B5FF"}, {"Cyan", "#63E5F4"},
                {"Purple", "#C495FF"}, {"White", "#F4F6F8"}, {"Custom hex color", null}
        };
        String current = meter.prefs.getString(Meter.LED_COLOR_PREF, "");
        String preset = (meter.trip == null ? meter.preset() : meter.trip.preset).optString("accent");
        int customIndex = palette.length - 1;
        String[] labels = new String[palette.length];
        String selected = palette[customIndex][0];
        for (int i = 0; i < palette.length; i++) {
            labels[i] = palette[i][0];
            if (current.equals(palette[i][1])) selected = labels[i];
        }

        LinearLayout form = app.stack();
        app.pad(form, 18, 8);
        LedView preview = new LedView(app, Color.parseColor(current.isEmpty() ? preset : current), 5);
        preview.setBackground(app.shape(MainActivity.SCREEN, MainActivity.LINE, 10));
        preview.show("12.50", "LED preview, 12.50");
        form.addView(preview, new LinearLayout.LayoutParams(-1, app.dp(84)));
        Spinner choice = spinner(form, "Color", labels, selected);
        LinearLayout custom = app.stack();
        EditText hex = app.field(custom, "Hex color (#RRGGBB)", current.isEmpty() ? preset : current, TEXT);
        app.add(form, custom, 0);

        Runnable updatePreview = () -> {
            int index = choice.getSelectedItemPosition();
            custom.setVisibility(index == customIndex ? View.VISIBLE : View.GONE);
            String color = index == customIndex ? Meter.normalizeLedColor(hex.getText().toString()) : palette[index][1];
            preview.setColor(Color.parseColor(color == null || color.isEmpty() ? preset : color));
        };
        choice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { updatePreview.run(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        hex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) { updatePreview.run(); }
            @Override public void afterTextChanged(Editable value) {}
        });
        updatePreview.run();

        ScrollView scroll = new ScrollView(app);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle("LED color").setView(scroll)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int index = choice.getSelectedItemPosition();
            String color = index == customIndex ? Meter.normalizeLedColor(hex.getText().toString()) : palette[index][1];
            if (color == null) {
                hex.setError("Enter six hexadecimal digits, such as #FFCB66.");
                return;
            }
            meter.prefs.edit().putString(Meter.LED_COLOR_PREF, color).apply();
            dialog.dismiss();
            settings();
        }));
        dialog.show();
    }

    private void companyProfile() {
        if (!allowed()) return;
        LinearLayout list = app.screen("Company profile", "company");
        EditText name = app.field(list, "Company name", meter.prefs.getString(Company.NAME, ""), TEXT);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        EditText address = app.field(list, "Company address", meter.prefs.getString(Company.ADDRESS, ""), TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(300)});
        EditText phone = app.field(list, "Company phone number", meter.prefs.getString(Company.PHONE, ""), InputType.TYPE_CLASS_PHONE);
        phone.setFilters(new InputFilter[]{new InputFilter.LengthFilter(50)});
        app.add(list, app.button("Save company details", true, () -> {
            meter.prefs.edit().putString(Company.NAME, name.getText().toString().trim())
                    .putString(Company.ADDRESS, address.getText().toString().trim())
                    .putString(Company.PHONE, phone.getText().toString().trim()).apply();
            app.toast("Company details saved.");
        }), 12);
        companyLogo = new ImageView(app);
        companyLogo.setContentDescription("Company logo");
        companyLogo.setScaleType(ImageView.ScaleType.FIT_START);
        list.addView(companyLogo, new LinearLayout.LayoutParams(app.dp(140), app.dp(80)));
        refreshCompanyLogo();
        app.add(list, app.button("Choose company logo", false, () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
            try { app.startActivityForResult(pick, Company.LOGO_REQUEST); }
            catch (android.content.ActivityNotFoundException error) { app.toast("Android's file picker is unavailable."); }
        }), 8);
        app.add(list, app.button("Remove company logo", false, () -> {
            meter.prefs.edit().remove(Company.LOGO).apply();
            refreshCompanyLogo();
        }), 6);
    }

    void saveCompanyLogo(Uri uri) {
        if (!allowed()) return;
        try {
            String logo = Company.readLogo(app.getContentResolver(), uri);
            meter.prefs.edit().putString(Company.LOGO, logo).apply();
            if (companyLogo != null) refreshCompanyLogo();
            app.toast("Company logo saved.");
        } catch (IOException | RuntimeException error) {
            app.toast("Could not read that image. Choose another logo.");
        }
    }

    private void refreshCompanyLogo() {
        var logo = Company.logo(meter.prefs);
        companyLogo.setImageBitmap(logo);
        companyLogo.setVisibility(logo == null ? View.GONE : View.VISIBLE);
    }

    private void toggle(LinearLayout list, String title, String detail, String key, boolean fallback, boolean changesFare) {
        app.item(list, title, detail + " · " + (meter.prefs.getBoolean(key, fallback) ? "On" : "Off"), () -> {
            if (changesFare && !idle()) return;
            meter.prefs.edit().putBoolean(key, !meter.prefs.getBoolean(key, fallback)).apply();
            if (key.equals(Meter.LANDSCAPE_PREF)) app.applyMeterOrientation();
            settings();
        });
    }

    private void pin(boolean change) {
        if (change && meter.prefs.contains("pin") && unlocked) {
            new AlertDialog.Builder(app).setTitle("Remove the settings PIN?").setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove", (d, w) -> {
                        meter.prefs.edit().remove("pin").remove("salt").apply();
                        settings();
                    }).show();
            return;
        }
        LinearLayout body = app.stack();
        app.pad(body, 18, 8);
        EditText input = app.field(body, "PIN (4–12 digits)", "", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle(change ? "Set settings PIN" : "Unlock settings")
                .setView(body).setNegativeButton("Cancel", null).setPositiveButton("Continue", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString();
            if (!value.matches("[0-9]{4,12}")) { input.setError("Enter 4–12 digits."); return; }
            byte[] salt = new byte[16];
            if (change) {
                new SecureRandom().nextBytes(salt);
                meter.prefs.edit().putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                        .putString("pin", digest(value, salt)).apply();
            } else {
                salt = Base64.decode(meter.prefs.getString("salt", ""), Base64.NO_WRAP);
                String expected = meter.prefs.getString("pin", "");
                if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), digest(value, salt).getBytes(StandardCharsets.UTF_8))) {
                    input.setError("Incorrect PIN."); return;
                }
            }
            unlocked = true;
            dialog.dismiss();
            settings();
        }));
        dialog.show();
    }

    private static String digest(String pin, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, 120000, 256);
        try {
            return Base64.encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(), Base64.NO_WRAP);
        } catch (Exception e) { throw new IllegalStateException(e); }
        finally { spec.clearPassword(); }
    }

    private boolean idle() {
        if (meter.trip == null) return true;
        app.toast("Finish the current hire before changing presets.");
        return false;
    }

    boolean allowed() {
        if (!meter.prefs.contains("pin") || unlocked) return true;
        app.toast("Unlock Settings before changing preset data.");
        return false;
    }

    private void presetPicker() {
        if (!idle()) return;
        String[] options = new String[meter.presets.length()];
        for (int i = 0; i < options.length; i++) options[i] = meter.presets.optJSONObject(i).optString("name");
        new AlertDialog.Builder(app).setTitle("Choose preset").setSingleChoiceItems(options, meter.selected, (d, index) -> {
            meter.selected = index;
            meter.manual = 0;
            meter.event("Preset changed to " + meter.preset().optString("name"));
            d.dismiss();
            settings();
        }).setNegativeButton("Close", null).show();
    }

    void tariffPicker() {
        if (meter.trip != null && meter.trip.data.optBoolean("automatic")) {
            app.toast("Automatic tariffs are active for this hire.");
            return;
        }
        if (!allowed()) return;
        JSONArray rates = (meter.trip == null ? meter.preset() : meter.trip.preset).optJSONArray("tariffs");
        String[] names = new String[rates.length()];
        for (int i = 0; i < names.length; i++) names[i] = (i + 1) + " · " + rates.optJSONObject(i).optString("name");
        int current = meter.trip == null ? meter.manual : meter.trip.data.optInt("tariff");
        new AlertDialog.Builder(app).setTitle("Manual tariff").setSingleChoiceItems(names, current, (d, index) -> {
            if (meter.trip == null || meter.prefs.getBoolean("lastTariff", true)) meter.manual = index;
            if (meter.trip != null) {
                if (TripService.active != null) TripService.active.tallyTime();
                Meter.put(meter.trip.data, "tariff", index);
            }
            meter.event("Manual tariff selected: " + names[index]);
            d.dismiss();
            app.showMeter();
        }).setNegativeButton("Cancel", null).show();
    }

    private void editProfile() {
        if (!idle()) return;
        LinearLayout list = app.screen("Preset wizard", "wizard");
        JSONObject profile = Meter.parse(meter.preset().toString());
        int selected = meter.selected;
        EditText name = app.field(list, "Preset name", profile.optString("name"), TEXT);
        EditText currency = app.field(list, "Currency symbol or code", profile.optString("currency"), TEXT);
        EditText color = app.field(list, "LED color (hex)", profile.optString("accent"), TEXT);
        Spinner units = spinner(list, "Distance display", new String[]{"mi", "km", "yd", "m"}, profile.optString("units"));
        app.add(list, app.button("Save preset details", true, () -> validate(() -> {
            Meter.put(profile, "name", name.getText().toString().trim());
            Meter.put(profile, "currency", currency.getText().toString().trim());
            Meter.put(profile, "accent", color.getText().toString().trim());
            Meter.put(profile, "units", units.getSelectedItem().toString());
            replace(selected, profile);
        })), 13);
        JSONArray rates = profile.optJSONArray("tariffs");
        for (int i = 0; i < rates.length(); i++) {
            int index = i;
            JSONObject rate = rates.optJSONObject(i);
            app.item(list, "Tariff " + (i + 1) + " · " + rate.optString("name"),
                    "Flag " + app.money(Meter.cents(rate.optDouble("flag"))) + " · " + rate.optString("mode"),
                    () -> editRate(selected, index));
        }
        if (rates.length() < 10) app.add(list, app.button("Add tariff", false, () -> editRate(selected, rates.length())), 8);
        app.item(list, "Extras pricing", "Edit the fare add-ons for this preset", () -> editExtras(selected));
        app.item(list, "Import extras XML", "Replace this preset’s extras from an XML file",
                () -> app.records.open(Records.XML, "text/xml"));
    }

    private void replace(int index, JSONObject profile) {
        Meter.validateProfile(profile);
        try { meter.presets.put(index, profile); }
        catch (JSONException e) { throw new IllegalStateException(e); }
        meter.manual = Math.min(meter.manual, profile.optJSONArray("tariffs").length() - 1);
        meter.event("Preset updated");
        editProfile();
    }

    private Spinner spinner(LinearLayout form, String label, String[] options, String selection) {
        app.add(form, app.text(label, 13, MainActivity.MUTED, true), 12);
        Spinner spinner = new Spinner(app);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(app, android.R.layout.simple_spinner_dropdown_item, options);
        spinner.setAdapter(adapter);
        spinner.setSelection(Math.max(0, java.util.Arrays.asList(options).indexOf(selection)));
        spinner.setContentDescription(label);
        app.add(form, spinner, 3);
        return spinner;
    }

    private void editRate(int selected, int index) {
        JSONObject preset = Meter.parse(meter.presets.optJSONObject(selected).toString());
        JSONArray tariffs = preset.optJSONArray("tariffs");
        boolean existing = index < tariffs.length();
        JSONObject rate = existing ? tariffs.optJSONObject(index) : Meter.tariff("Tariff " + (index + 1), 2.50, 1, 20);
        LinearLayout form = app.screen("Tariff " + (index + 1), "rate");
        EditText name = app.field(form, "Tariff name", rate.optString("name"), TEXT);
        String distanceUnit = preset.optString("units").matches("km|m") ? "kilometer" : "mile";
        String[] labels = {"Flag drop", "Included distance (meters)", "Meter increment", "Amount per " + distanceUnit,
                "Amount per hour", "Minimum fare before extras", "Tax (%)"};
        String[] keys = {"flag", "included", "step", "mile", "hour", "minimum", "tax"};
        EditText[] values = new EditText[keys.length];
        for (int i = 0; i < keys.length; i++) values[i] = app.field(form, labels[i], rate.optString(keys[i]), NUM);
        Spinner mode = spinner(form, "Billing mode", new String[]{"Distance or waiting", "Distance plus time", "Time only"},
                switch (rate.optString("mode")) { case "both" -> "Distance plus time"; case "time" -> "Time only"; default -> "Distance or waiting"; });
        EditText effective = app.field(form, "Effective date (YYYY-MM-DD, optional)", rate.optString("effective"), TEXT);
        EditText from = app.field(form, "Daily start (HH:MM, optional)", rate.optString("from"), TEXT);
        EditText until = app.field(form, "Daily end (HH:MM, optional)", rate.optString("until"), TEXT);
        EditText radius = app.field(form, "Geofence radius (meters, optional)", rate.optString("radius"), NUM);
        int coordinateType = NUM | InputType.TYPE_NUMBER_FLAG_SIGNED;
        EditText latitude = app.field(form, "Geofence latitude", rate.optString("latitude"), coordinateType);
        EditText longitude = app.field(form, "Geofence longitude", rate.optString("longitude"), coordinateType);
        app.add(form, app.button("Save tariff", true, () -> validate(() -> {
            Meter.put(rate, "name", name.getText().toString().trim());
            for (int i = 0; i < keys.length; i++) Meter.put(rate, keys[i], values[i].getText().toString());
            Meter.put(rate, "mode", new String[]{"either", "both", "time"}[mode.getSelectedItemPosition()]);
            Meter.put(rate, "effective", effective.getText().toString().trim());
            Meter.put(rate, "from", from.getText().toString().trim());
            Meter.put(rate, "until", until.getText().toString().trim());
            rate.remove("latitude"); rate.remove("longitude"); rate.remove("radius");
            if (radius.length() > 0) {
                Meter.put(rate, "radius", radius.getText().toString());
                Meter.put(rate, "latitude", latitude.getText().toString());
                Meter.put(rate, "longitude", longitude.getText().toString());
            }
            try { tariffs.put(index, rate); } catch (JSONException e) { throw new IllegalStateException(e); }
            replace(selected, preset);
        })), 15);
        if (existing && tariffs.length() > 1) app.add(form, app.button("Remove tariff", false, () ->
                new AlertDialog.Builder(app).setTitle("Remove this tariff?").setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove", (d, w) -> { tariffs.remove(index); replace(selected, preset); }).show()), 8);
    }

    private void editExtras(int selected) {
        LinearLayout list = app.screen("Extras pricing", "extraPrices");
        JSONObject profile = Meter.parse(meter.presets.optJSONObject(selected).toString());
        JSONArray items = profile.optJSONArray("extras");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            String name = item.optString("name");
            app.item(list, name, item.optBoolean("percent") ? item.optString("value") + "%" : app.money(Meter.cents(item.optDouble("value"))),
                    () -> app.amountDialog(name, item.optDouble("value"), item.optBoolean("percent") ? 100 : 100000, amount -> {
                        Meter.put(item, "value", amount);
                        try { meter.presets.put(selected, profile); } catch (JSONException e) { throw new IllegalStateException(e); }
                        meter.event("Extras pricing updated");
                        editExtras(selected);
                    }));
        }
    }

    void importCatalog(String json) {
        if (!allowed() || !idle()) return;
        JSONArray catalog = Meter.parse(json).optJSONArray("presets");
        if (catalog == null || catalog.length() == 0 || catalog.length() > 500)
            throw new IllegalArgumentException("Expected a catalog containing 1–500 presets.");
        JSONArray combined = Meter.parse(Meter.object("presets", meter.presets).toString()).optJSONArray("presets");
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject incoming = catalog.optJSONObject(i);
            Meter.validateProfile(incoming);
            int index = combined.length();
            for (int j = 0; j < combined.length(); j++) {
                if (incoming.optString("name").equalsIgnoreCase(combined.optJSONObject(j).optString("name"))) { index = j; break; }
            }
            try { combined.put(index, incoming); } catch (JSONException e) { throw new IllegalArgumentException(e); }
        }
        new AlertDialog.Builder(app).setTitle("Import " + catalog.length() + " preset(s)?")
                .setMessage("Matching preset names will be updated.")
                .setNegativeButton("Cancel", null).setPositiveButton("Import", (d, w) -> {
                    if (!idle()) return;
                    meter.presets = combined;
                    meter.manual = 0;
                    meter.event("Preset catalog imported");
                    settings();
                }).show();
    }

    void importExtras(String xml) throws Exception {
        if (!allowed() || !idle()) return;
        JSONObject profile = Meter.parse(meter.preset().toString());
        JSONArray extras = new JSONArray();
        XmlPullParser reader = Xml.newPullParser();
        reader.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        reader.setInput(new StringReader(xml));
        boolean rootSeen = false;
        for (int token = reader.getEventType(); token != XmlPullParser.END_DOCUMENT; token = reader.nextToken()) {
            if (token == XmlPullParser.DOCDECL) throw new IllegalArgumentException("Document declarations are unsupported.");
            if (token != XmlPullParser.START_TAG) continue;
            if (reader.getDepth() == 1 && reader.getName().equals("extras")) { rootSeen = true; continue; }
            if (reader.getDepth() != 2 || !reader.getName().equals("extra"))
                throw new IllegalArgumentException("Expected an extras element with extra entries.");
            String type = reader.getAttributeValue(null, "type");
            if (!"percent".equals(type) && !"fixed".equals(type)) throw new IllegalArgumentException("Use fixed or percent for each extra.");
            extras.put(Meter.object("name", reader.getAttributeValue(null, "name"),
                    "value", reader.getAttributeValue(null, "value"), "percent", "percent".equals(type)));
        }
        if (!rootSeen) throw new IllegalArgumentException("Missing extras element.");
        Meter.put(profile, "extras", extras);
        replace(meter.selected, profile);
    }

    private void download() {
        if (!idle()) return;
        LinearLayout form = app.stack();
        app.pad(form, 16, 8);
        EditText input = app.field(form, "HTTPS catalog URL", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(app).setTitle("Download catalog").setView(form).setNegativeButton("Cancel", null)
                .setPositiveButton("Download", (d, w) -> {
                    String url = input.getText().toString().trim();
                    app.toast("Downloading preset catalog…");
                    new Thread(() -> {
                        HttpsURLConnection connection = null;
                        try {
                            URL target = new URI(url).toURL();
                            if (!"https".equals(target.getProtocol()) || target.getUserInfo() != null)
                                throw new IllegalArgumentException("Enter an HTTPS URL without credentials.");
                            connection = (HttpsURLConnection) target.openConnection();
                            connection.setInstanceFollowRedirects(false);
                            connection.setConnectTimeout(8000);
                            connection.setReadTimeout(8000);
                            if (connection.getResponseCode() != 200) throw new IOException("Catalog server returned HTTP " + connection.getResponseCode());
                            String contents;
                            try (InputStream stream = connection.getInputStream()) { contents = Records.read(stream); }
                            app.runOnUiThread(() -> { if (!app.isDestroyed()) validate(() -> importCatalog(contents)); });
                        } catch (Exception e) {
                            app.runOnUiThread(() -> { if (!app.isDestroyed()) app.toast("Download failed. Check the catalog URL and connection."); });
                        } finally { if (connection != null) connection.disconnect(); }
                    }, "Catalog download").start();
                }).show();
    }

    private void validate(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException e) { app.toast(e.getMessage()); }
    }
}
