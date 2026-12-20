# Taxi Meter

[Logo](docs/screenshots/dispatch-logo.png)

Taxi Meter is a native Android app for tracking taxi and private-hire fares. It runs on Android 8.0 and later. The dark meter uses seven-segment digits and adapts to portrait, landscape, and multi-window layouts.

## Android previews

[Portrait layout](docs/screenshots/meter-portrait-layout.png) · [Landscape layout](docs/screenshots/meter-landscape-layout.png)

![Landscape meter layout with an example fare, tariff and extras](docs/screenshots/meter-landscape-layout.png)

## Build

Open this project in Android Studio with JDK 17 and Android SDK Platform 37. On Windows, run `gradlew.bat :app:assembleDebug`. The debug APK is produced at `app/build/outputs/apk/debug/app-debug.apk`.

## GitHub releases

Each push builds an APK. On `main` or a matching version tag, the workflow publishes a signed APK once per version. Increment both `versionName` (in `major.minor.patch` format) and `versionCode` in `app/build.gradle` for each release.

Use the same private signing keystore and alias for every release. In **GitHub → Settings → Secrets and variables → Actions**, add these repository secrets:

- `TAXIMETER_KEYSTORE_BASE64` with the base64-encoded keystore file
- `TAXIMETER_KEYSTORE_PASSWORD`, `TAXIMETER_KEY_ALIAS`, and `TAXIMETER_KEY_PASSWORD`

Add the key's SHA-256 certificate fingerprint as the repository variable `TAXIMETER_SIGNING_CERT_SHA256`. Find it with `keytool -list -v -keystore path/to/keystore -alias your-alias`. Keep a private backup of the key. CI verifies the APK against the fingerprint before publishing. With no signing configuration, CI provides a test artifact and skips the release.

For a first install, download the APK from [GitHub Releases](https://github.com/mrjohndowe/Taxi_meter/releases/latest). Taxi Meter checks for updates when opened, at most once per day. **Menu → Check for updates** checks immediately. The app verifies the download, package ID, version code, and signing certificate before opening the Android installer. Allow installs from Taxi Meter if Android prompts you, then confirm the update. Compatible updates install in place and preserve app data.

The published v1.3.0 APK uses certificate fingerprint `09707f7896a000ab137f50412a1883ea896bc30b94635c4b82aca5d0174ff54f`. Updating that APK in place requires the matching private key. If the original key is unavailable, installing the first APK under a new signing key requires a one-time reinstall. Use **Backup** to export settings and **Export hire logs** to save ride records beforehand. Record any open pickups separately.

## Dispatch dashboard

The Pages dashboard shows available drivers and drivers on a hire. It refreshes every ten seconds and removes a pin from the map when its last fix is 90 seconds old. The roster still shows drivers who are offline or whose location is stale.

![Dispatch dashboard showing sample drivers in Pueblo, Colorado](docs/screenshots/dispatch-desktop.png)

[Mobile preview](docs/screenshots/dispatch-mobile.png)

1. In Supabase, run [dispatch.sql](supabase/dispatch.sql) in the SQL Editor. Enable email signups under **Authentication** and set the Site URL to the dispatch site so confirmation links return there.
2. Add **DISPATCH_SUPABASE_URL** and **DISPATCH_SUPABASE_PUBLISHABLE_KEY** as repository secrets under **GitHub → Settings → Secrets and variables → Actions → Secrets**. The Pages workflow injects the project URL and publishable key into the deployed page. Use the `sb_publishable_` key assigned to browser clients.
3. In **GitHub → Settings → Pages**, select **GitHub Actions** as the source. Deploy the dispatch site from Actions. The repository's site is [Taxi Meter Dispatch](https://mrjohndowe.github.io/Taxi_meter/).
4. Create a dispatch account, confirm your email if prompted, then sign in and choose **Register as dispatcher** to name your company. Existing dispatchers sign in with their current email and register their company once. The drivers and bookings under that account remain in its fleet.
5. In **Driver keys → Company invite**, generate an invite code for drivers. Each driver creates their own account, chooses **Register as driver**, enters the company code, and copies the pairing code shown after joining. Dispatchers issue any replacement pairing keys under **Driver keys**.
6. On Android, paste the pairing code under **Dispatch sharing**. Select **Start bookings only**, or select **Start GPS and bookings** and allow precise location to share a live position. Allow notifications for booking alerts.
7. Select **Send booking** on the site and enter the pickup date, time, address, and estimated drive time. Scheduled times use the dispatcher's device time zone. Offline phones receive pending bookings when they reconnect. Use **Remove** in **Recent booking deliveries** to remove a booking from dispatch. A driver can cancel a booking already saved to their phone from the app's booking list.

Dispatch stores the most recent driver location and booking details. The dashboard requires dispatcher sign-in. Drivers can receive only bookings addressed to their paired driver ID.

For an existing dispatch installation, rerun [dispatch.sql](supabase/dispatch.sql) before deploying the arrival deadline field. Enter a destination and an optional **Arrive at destination by** date and time after pickup. The deadline appears in the dispatch delivery list and on the driver's phone.

On the dispatch form, enter both times to calculate **Estimated trip drive** in minutes. Changing either time then shifts the other by that trip duration. You can also enter one time and the duration to calculate the missing time. **Driver’s estimated drive to pickup** sets the driver’s leave-by reminder.

Open **Driver keys** from the fleet map to issue, rotate, or revoke keys for your drivers. Supabase stores key hashes. Copy a new pairing code before closing it, then send it privately to the driver. Rotating or revoking a key disconnects the old phone and keeps the driver's profile and bookings. Rerun [dispatch.sql](supabase/dispatch.sql) to enable key management on an existing project.

Install Taxi Meter v1.4.2 or later for bookings-only reception and the dispatch connection indicator. Rerun [dispatch.sql](supabase/dispatch.sql) to enable pairing verification for the indicator. **Delivered to phone** means the phone has saved and acknowledged the booking.

## Run a hire

1. Open **Menu → Settings & presets**. Choose a preset or configure one in **Custom preset wizard**. The city presets contain example rates.
2. Tap **Start hire**. Grant precise location for distance metering. If you only need a clock, set the tariff's billing mode to **Time only**.
3. Add extras, a discount, or a tip. **Stop meter** pauses charging. **Resume hire** continues the same hire.
4. Choose **Finish & save hire** to keep the trip and open its receipt. Share the receipt PDF or send it to Android Print Service. The menu also has CSV and plain-text hire exports, totals, and the event log.

To change the meter display, open **Menu → Settings & presets → LED color**. Preview a named color or enter a custom hex color, then select **Apply**. Choose **Use preset color** to follow the active meter preset again.

Turn on **Menu → Settings & presets → Dashboard mode** for side-by-side fare and extras displays, elapsed trip time, distance, and tariff. **Hire** starts a trip, **Stop** pauses it, and **Vacant** confirms finishing and saving it. Turn Dashboard mode off to return to the standard meter.

Turn on **Menu → Settings & presets → Force landscape** to lock Taxi Meter to landscape. The landscape meter hides the Android system bars and uses compact meter keys. In Dashboard mode, the keys and shortcuts sit beside the fare display. Swipe inward from the edge to show the bars. Turn **Meter key sounds** off in the same settings screen to mute the key beeps.

Turn on **Meter panel layout** for the optional landscape display with rate and extras above the meter keys and total fare below. Open **Company profile** to set the name shown on the meter and add the address, phone number, and logo to the receipt screen, shared PDFs, and printed receipts.

## Phone bookings

When a customer calls, open **Bookings → Add booking** on the Android meter. Enter the customer's name, pickup address, pickup date and time, and your estimated drive time in minutes. Add a callback number or destination if available.

Taxi Meter reminds the driver 30 minutes and 10 minutes before pickup and calculates a leave-by alert from the drive estimate. It combines alerts that fall at the same time. Reminders whose advance window already passed are skipped, but the leave-by alert can still fire immediately for a pending pickup. Use **Bookings → Reminder permissions** to enable notifications and precise timing. Android can delay reminders when precise timing is off.

The queue lists calls in the order they were entered. **Open next pickup** selects the oldest call whose pickup is due. Add an optional arrival deadline when a customer needs to reach a destination by a certain time. **Picked up · Start fare** starts a new linked hire at the selected tariff’s flag drop and cancels pickup reminders only after the metering service starts. The booking remains **En route** until **Finish & save hire**; another booking cannot replace an active hire. If the destination is supplied, Taxi Meter opens driving directions in Google Maps automatically, requesting Android split-screen on 12L and later. The upper pane in portrait retains the live meter and fare controls, passenger name and destination; Android controls the divider and pane orientation. If the device does not honor the adjacent launch, return to Taxi Meter and choose **Floating meter** for a live fare, elapsed time and distance in Picture-in-picture. Older Android versions default to the floating meter. Tap the floating window to expand it, then **Return to full meter** for stop/finish controls. No Maps API key is needed. A linked hire without a destination starts normally: use **Set destination** to enter the address and start directions. If Google Maps is unavailable, the app attempts a browser directions link; navigation may require a further tap. If Picture-in-picture is disabled or unsupported, enable it in Android settings or explicitly choose to open directions without the floating fare. Dismissing the floating window does not stop a hire; reopen Taxi Meter to end it.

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

This version uses Android GPS and stores hires locally. It includes sample presets and accepts user-provided catalogs. Dispatch sharing enables location reporting and incoming bookings through Supabase. Use Android sharing to send exports through your chosen email app.

The included rates are for setup and demonstration. Verify your actual tariff configuration and meter accuracy before charging passengers.

