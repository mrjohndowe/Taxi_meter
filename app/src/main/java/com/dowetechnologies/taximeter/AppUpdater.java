package com.dowetechnologies.taximeter;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

final class AppUpdater {
    static final String APK = "taximeter-update.apk";
    static final String APK_TYPE = "application/vnd.android.package-archive";
    private static final String REPO = "mrjohndowe/Taxi_meter";
    private static final String PENDING = "pendingUpdateInstall";
    private static final String CHECKED = "lastUpdateCheck";
    private static final long DAY = 86_400_000;
    private static final long MAX_APK = 100 * 1024 * 1024;
    private static final ExecutorService NETWORK = Executors.newSingleThreadExecutor();
    private final MainActivity app;
    private boolean busy;
    private boolean resumed;

    private record Release(String version, String url, String digest, long size) {}

    AppUpdater(MainActivity app) { this.app = app; }

    void onPause() { resumed = false; }

    void onResume() {
        resumed = true;
        if (app.meter.prefs.getBoolean(PENDING, false)) {
            if (app.getPackageManager().canRequestPackageInstalls()) install();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - app.meter.prefs.getLong(CHECKED, 0) >= DAY) check(false);
    }

    void check(boolean manual) {
        if (busy) { if (manual) app.toast("An update check or download is already running."); return; }
        if (manual && app.meter.prefs.getBoolean(PENDING, false) && apk().isFile()) {
            install();
            return;
        }
        busy = true;
        app.meter.prefs.edit().putLong(CHECKED, System.currentTimeMillis()).apply();
        NETWORK.execute(() -> {
            try {
                PackageInfo installed = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                Release release = latest(installed.versionName);
                finish(() -> {
                    if (release == null) { if (manual) app.toast("Taxi Meter is up to date."); return; }
                    new AlertDialog.Builder(app).setTitle("Taxi Meter " + release.version + " is available")
                            .setMessage("Download the update and confirm installation in Android. Your bookings and settings stay on this device.")
                            .setNegativeButton("Later", null)
                            .setPositiveButton("Download and install", (dialog, which) -> download(release)).show();
                });
            } catch (Exception error) {
                finish(() -> { if (manual) app.toast("Could not check GitHub for updates. Try again when online."); });
            }
        });
    }

    private static Release latest(String installedVersion) throws Exception {
        HttpsURLConnection connection = connect("https://api.github.com/repos/" + REPO + "/releases/latest");
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        JSONObject latest;
        try {
            if (connection.getResponseCode() == 404) return null;
            try (InputStream input = connection.getInputStream()) { latest = new JSONObject(Records.read(input)); }
        } finally { connection.disconnect(); }
        String tag = latest.getString("tag_name");
        if (!tag.matches("v[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}")) throw new IOException("Unsupported release tag.");
        String version = tag.substring(1);
        if (!isNewer(version, installedVersion)) return null;
        String file = "Taxi-Meter-" + version + "-debug.apk";
        String url = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + file;
        JSONArray assets = latest.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!file.equals(asset.optString("name")) || !url.equals(asset.optString("browser_download_url"))) continue;
            String digest = asset.optString("digest");
            long size = asset.optLong("size");
            if (digest.matches("sha256:[0-9a-f]{64}") && size > 0 && size <= MAX_APK)
                return new Release(version, url, digest.substring(7), size);
        }
        throw new IOException("No verified Android APK is attached to this release.");
    }

    private static boolean isNewer(String available, String installed) {
        String[] current = installed.split("\\.");
        if (current.length != 3) return true;
        String[] next = available.split("\\.");
        for (int i = 0; i < next.length; i++) {
            if (!current[i].matches("[0-9]{1,9}")) return true;
            int result = Integer.compare(Integer.parseInt(next[i]), Integer.parseInt(current[i]));
            if (result != 0) return result > 0;
        }
        return false;
    }

    private void download(Release release) {
        if (busy) return;
        busy = true;
        app.toast("Downloading Taxi Meter " + release.version + "…");
        NETWORK.execute(() -> {
            File partial = new File(app.getCacheDir(), "taximeter-update-partial.apk");
            try {
                HttpsURLConnection connection = connect(release.url);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(partial)) {
                    byte[] buffer = new byte[32768];
                    int count;
                    long total = 0;
                    while ((count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > release.size) throw new IOException("APK size exceeds the release metadata.");
                        digest.update(buffer, 0, count);
                        output.write(buffer, 0, count);
                    }
                    if (total != release.size || !MessageDigest.isEqual(digest.digest(), parseDigest(release.digest)))
                        throw new IOException("The downloaded APK did not match GitHub's checksum.");
                } finally { connection.disconnect(); }
                validate(partial, release.version);
                if (!partial.renameTo(apk())) throw new IOException("Could not save the update.");
                app.meter.prefs.edit().putBoolean(PENDING, true).apply();
                finish(this::install);
            } catch (Exception error) {
                String message = error instanceof UpdateException ? error.getMessage() : "Could not download and verify the update.";
                finish(() -> app.toast(message));
            } finally { partial.delete(); }
        });
    }

    private static byte[] parseDigest(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }

    private File apk() { return new File(app.getCacheDir(), APK); }

    private void install() {
        try {
            validate(apk(), null);
            if (!app.getPackageManager().canRequestPackageInstalls()) {
                app.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", app.getPackageName(), null)));
                return;
            }
            Uri uri = Uri.parse("content://" + app.getPackageName() + ".exports/" + APK);
            app.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            app.meter.prefs.edit().remove(PENDING).apply();
        } catch (UpdateException error) {
            app.meter.prefs.edit().remove(PENDING).apply();
            app.toast(error.getMessage());
        } catch (Exception error) {
            app.toast("Android could not open the installer.");
        }
    }

    private void validate(File file, String version) throws Exception {
        PackageManager manager = app.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo installed = manager.getPackageInfo(app.getPackageName(), flags);
        PackageInfo archive = manager.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        if (archive == null || !app.getPackageName().equals(archive.packageName)
                || (version != null && !version.equals(archive.versionName)) || versionCode(archive) <= versionCode(installed))
            throw new UpdateException("This APK is not a newer Taxi Meter update.");
        Signature[] installedSigners = signatures(installed);
        Signature[] archiveSigners = signatures(archive);
        if (installedSigners == null || archiveSigners == null || installedSigners.length == 0
                || !new HashSet<>(Arrays.asList(installedSigners)).equals(new HashSet<>(Arrays.asList(archiveSigners))))
            throw new UpdateException("This update uses a different signing key. Your installed app and data are untouched.");
    }

    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static Signature[] signatures(PackageInfo info) {
        if (Build.VERSION.SDK_INT < 28) return info.signatures;
        return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    private void finish(Runnable result) {
        app.runOnUiThread(() -> {
            busy = false;
            if (resumed && !app.isFinishing() && !app.isDestroyed()) result.run();
        });
    }

    private static HttpsURLConnection connect(String url) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("User-Agent", "Taxi-Meter-Android");
        return connection;
    }

    private static final class UpdateException extends Exception {
        UpdateException(String message) { super(message); }
    }
}
