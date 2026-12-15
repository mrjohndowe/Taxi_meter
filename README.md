# Taxi Meter

Taxi Meter is a native Android app for tracking taxi and private-hire fares. It runs on Android 8.0 and later. The dark meter uses seven-segment digits and adapts to portrait, landscape, and multi-window layouts.

## Android previews

[Portrait layout](docs/screenshots/meter-portrait-layout.png) · [Landscape layout](docs/screenshots/meter-landscape-layout.png)

![Landscape meter layout with an example fare, tariff and extras](docs/screenshots/meter-landscape-layout.png)

## Build

Open this project in Android Studio with JDK 17 and Android SDK Platform 37. On Windows, run `gradlew.bat :app:assembleDebug`. The debug APK is produced at `app/build/outputs/apk/debug/app-debug.apk`.

## GitHub releases

Each push builds a debug APK. A push to `main` publishes the first successful build of each APK version as a GitHub Release, with generated notes and a file such as `Taxi-Meter-1.1.0-debug.apk`. The workflow creates the matching tag when needed. A manual tag push also works when the tag matches the APK version, such as `v1.1.0` for version `1.1.0`. Update `versionName` and increment `versionCode` in `app/build.gradle` to publish another version. Repeated builds of a version keep its existing release asset.

## Dispatch dashboard

The Pages dashboard shows available drivers and drivers on a hire. It refreshes every ten seconds and removes a pin from the map when its last fix is 90 seconds old. The roster still shows drivers who are offline or whose location is stale.

![Dispatch dashboard showing sample drivers in Pueblo, Colorado](docs/screenshots/dispatch-desktop.png)

[Mobile preview](docs/screenshots/dispatch-mobile.png)

1. In **GitHub → Settings → Pages**, select **GitHub Actions** as the source. Push the dispatch files to `main` or run **Deploy Dispatch Dashboard** from Actions. The expected project URL is [Taxi Meter Dispatch](https://mrjohndowe.github.io/Taxi_meter/).
2. In your Supabase project, run [dispatch.sql](supabase/dispatch.sql) in the SQL Editor. Add a dispatcher account under **Authentication → Users**. If only administrators should add accounts, disable public signup in the project's authentication settings.
3. On the dispatch dashboard, sign in with that account using the Supabase project URL and its `sb_publishable_…` key. Select **Add driver** and privately share the pairing code with the driver. Each dispatcher account manages its own roster.
4. On Android, open **Menu → Dispatch sharing**, paste the code, grant precise location, and select **Start sharing**. Sharing continues between hires until the driver selects **Stop sharing**. Removing a driver from the dashboard revokes that driver's pairing code.

Dispatch stores only the most recent location for each driver. The dashboard requires sign-in to read locations. Drivers send no fares, receipts, or trip history to dispatch.

## Run a hire

1. Open **Menu → Settings & presets**. Choose a preset or configure one in **Custom preset wizard**. The city presets contain example rates.
2. Tap **Start hire**. Grant precise location for distance metering. If you only need a clock, set the tariff's billing mode to **Time only**.
3. Add extras, a discount, or a tip. **Stop meter** pauses charging. **Resume hire** continues the same hire.
4. Choose **Finish & save hire** to keep the trip and open its receipt. Share the receipt PDF or send it to Android Print Service. The menu also has CSV and plain-text hire exports, totals, and the event log.

To change the meter display, open **Menu → Settings & presets → LED color**. Preview a named color or enter a custom hex color, then select **Apply**. Choose **Use preset color** to follow the active meter preset again.

Turn on **Menu → Settings & presets → Dashboard mode** for side-by-side fare and extras displays, elapsed trip time, distance, and tariff. **Hire** starts a trip, **Stop** pauses it, and **Vacant** confirms finishing and saving it. Turn Dashboard mode off to return to the standard meter.

Turn on **Menu → Settings & presets → Force landscape** to lock Taxi Meter to landscape.

## Phone bookings

When a customer calls, open **Bookings → Add booking** on the Android meter. Enter the customer's name, pickup address, pickup date and time, and your estimated drive time in minutes. Add a callback number or destination if available.

Taxi Meter reminds the driver 30 minutes and 10 minutes before pickup and calculates a leave-by alert from the drive estimate. It combines alerts that fall at the same time. Reminders whose advance window already passed are skipped, but the leave-by alert can still fire immediately for a pending pickup. Use **Bookings → Reminder permissions** to enable notifications and precise timing. Android can delay reminders when precise timing is off.

The queue lists calls in the order they were entered. **Open next pickup** selects the oldest call whose pickup is due. A future booking keeps its place in call order and becomes eligible when its scheduled time arrives. Open a booking to call back, get directions, edit it, or remove it after pickup or cancellation. The pickup queue is stored on that device.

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

This version uses Android GPS and stores its hires locally. It includes sample presets and accepts user-provided catalogs. Supabase receives live driver location only when dispatch sharing is turned on. Use Android sharing to send exports through your chosen email app.

The included rates are for setup and demonstration. Verify your actual tariff configuration and meter accuracy before charging passengers.

