# Taxi Meter

Taxi Meter is a native Android app for tracking taxi and private-hire fares. It runs on Android 8.0 and later. The dark meter uses seven-segment digits and adapts to portrait, landscape, and multi-window layouts.

## Build

Open this project in Android Studio with JDK 17 and Android SDK Platform 37. On Windows, run `gradlew.bat :app:assembleDebug`. The debug APK is produced at `app/build/outputs/apk/debug/app-debug.apk`.

## Run a hire

1. Open **Menu → Settings & presets**. Choose a preset or configure one in **Custom preset wizard**. The city presets contain example rates.
2. Tap **Start hire**. Grant precise location for distance metering. If you only need a clock, set the tariff's billing mode to **Time only**.
3. Add extras, a discount, or a tip. **Stop meter** pauses charging. **Resume hire** continues the same hire.
4. Choose **Finish & save hire** to keep the trip and open its receipt. Share the receipt PDF or send it to Android Print Service. The menu also has CSV and plain-text hire exports, totals, and the event log.

## Set rates and extras

A preset can contain up to ten tariffs. A tariff can charge by distance or waiting time, by distance plus time, or by time alone. The trip's starting tariff sets the flag drop, included distance, minimum fare, increment, and tax. Later tariff changes affect additional metered charges. Discounts apply to the fare and extras, then tax applies to the discounted amount, and tips are added last.

Automatic selection uses the device's local time. Supply a date, a daily time range, or a circular geofence. A daily end time earlier than its start crosses midnight. Matching tariffs with later effective dates take precedence. Ties go to the tariff later in the preset. The manually selected tariff is the fallback. Location rules require a usable GPS fix.

Export a preset from Settings to get an editable JSON catalog. Import a catalog from a file or an HTTPS URL. A catalog with matching preset names updates those local entries after confirmation. Exporting a settings backup keeps preset and display preferences. Export hire logs separately to retain your trip records outside the app.

Use this XML format for **Preset wizard → Import extras XML**.

```xml
<extras>
    <extra name="Airport fee" value="1.60" type="fixed"/>
    <extra name="Card fee" value="5" type="percent"/>
</extras>
```

## Integration scope

This version uses Android GPS and stores its hires locally. It includes sample presets and accepts user-provided catalogs. It has no connection to Planet Coops' tariff feed, cloud tracking, dispatch API, POS providers, or Bluetooth and OBD hardware. Use Android sharing to send exports through your chosen email app.

The included rates are for setup and demonstration. Verify your actual tariff configuration and meter accuracy before charging passengers.

