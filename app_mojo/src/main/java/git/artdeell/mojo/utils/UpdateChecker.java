package git.artdeell.mojo.utils;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import git.artdeell.mojo.BuildConfig;
import git.artdeell.mojo.R;
import git.artdeell.mojo.prefs.LauncherPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Checks a small JSON file for a newer launcher build, then downloads and installs it from inside the app.
 * Expected JSON: {"versionCode": 123, "versionName": "1.2.3", "changelog": "...",
 * "apkUrl_arm64-v8a": "https://.../arm64.apk", "apkUrl_armeabi-v7a": "https://.../arm32.apk",
 * "sha256_arm64-v8a": "optional", "sha256_armeabi-v7a": "optional",
 * "apkUrl": "single APK fallback", "sha256": "optional", "url": "https://... (fallback page)"}
 */
public final class UpdateChecker {
    private static final String TAG = "UpdateChecker";
    /** update.json is attached as an asset to every GitHub release, so "latest" always points to the newest one. */
    private static final String UPDATE_URL = "https://github.com/Novz1221/mojo-Extended/releases/latest/download/update.json";
    private static final long MIN_INTERVAL_MS = 6L * 60 * 60 * 1000;
    private static final String PREF_ENABLED = "checkLauncherUpdate";
    private static final String PREF_LAST_CHECK = "updateLastCheck";
    private static final String PREF_SKIPPED = "updateSkippedCode";
    private static final String APK_DIR = "updates";
    private static final String APK_NAME = "update.apk";

    private UpdateChecker() {}

    /**
     * @param force ignore the check interval and the skipped version (manual check)
     */
    public static void check(Activity activity, boolean force) {
        SharedPreferences prefs = LauncherPreferences.DEFAULT_PREF;
        if (BuildConfig.BUILD_TYPE.equals("gplay")) return;
        if (prefs != null && !force) {
            if (!prefs.getBoolean(PREF_ENABLED, true)) return;
            if (System.currentTimeMillis() - prefs.getLong(PREF_LAST_CHECK, 0) < MIN_INTERVAL_MS) return;
        }
        new Thread(() -> {
            try {
                JSONObject info = new JSONObject(new String(readAll(open(UPDATE_URL)), "UTF-8"));
                if (prefs != null) prefs.edit().putLong(PREF_LAST_CHECK, System.currentTimeMillis()).apply();
                int code = info.getInt("versionCode");
                if (code <= BuildConfig.VERSION_CODE) return;
                if (prefs != null && !force && prefs.getInt(PREF_SKIPPED, 0) == code) return;
                activity.runOnUiThread(() -> showDialog(activity, info, code, prefs));
            } catch (Exception e) {
                Log.w(TAG, "Update check failed: " + e);
            }
        }, "UpdateChecker").start();
    }

    private static HttpURLConnection open(String address) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        return conn;
    }

    private static byte[] readAll(HttpURLConnection conn) throws Exception {
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private static void showDialog(Activity activity, JSONObject info, int code, SharedPreferences prefs) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        String name = info.optString("versionName", String.valueOf(code));
        String changelog = info.optString("changelog", "");
        String message = activity.getString(R.string.update_available_message, name, BuildConfig.VERSION_NAME)
                + (changelog.isEmpty() ? "" : "\n\n" + changelog);
        new AlertDialog.Builder(activity)
                .setTitle(R.string.update_available_title)
                .setMessage(message)
                .setPositiveButton(R.string.update_download, (d, w) -> startUpdate(activity, info))
                .setNegativeButton(R.string.update_later, null)
                .setNeutralButton(R.string.update_skip, (d, w) -> {
                    if (prefs != null) prefs.edit().putInt(PREF_SKIPPED, code).apply();
                })
                .show();
    }

    private static void startUpdate(Activity activity, JSONObject info) {
        String apkUrl = "";
        String sha256 = "";
        // Prefer the build for the CPU architecture of this device: apkUrl_arm64-v8a, apkUrl_armeabi-v7a
        for (String abi : Build.SUPPORTED_ABIS) {
            if (info.has("apkUrl_" + abi)) {
                apkUrl = info.optString("apkUrl_" + abi, "");
                sha256 = info.optString("sha256_" + abi, "");
                break;
            }
        }
        if (apkUrl.isEmpty()) {
            apkUrl = info.optString("apkUrl", "");
            sha256 = info.optString("sha256", "");
        }
        // Only https links are accepted from the JSON file
        if (!apkUrl.startsWith("https://")) {
            openPage(activity, info.optString("url", ""));
            return;
        }
        if (!ensureInstallPermission(activity)) return;
        downloadAndInstall(activity, apkUrl, sha256);
    }

    /** Android 8+ needs the per-app "install unknown apps" permission. */
    private static boolean ensureInstallPermission(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.getPackageManager().canRequestPackageInstalls()) {
            return true;
        }
        Toast.makeText(activity, R.string.update_allow_install, Toast.LENGTH_LONG).show();
        activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.getPackageName())));
        return false;
    }

    private static void openPage(Activity activity, String url) {
        if (!url.startsWith("https://")) return;
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Log.w(TAG, "Cannot open update url: " + e);
        }
    }

    private static void downloadAndInstall(Activity activity, String apkUrl, String sha256) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, 0);
        TextView status = new TextView(activity);
        status.setText(R.string.update_downloading);
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        box.addView(status);
        box.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle(R.string.update_available_title)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancelled.set(true))
                .show();

        new Thread(() -> {
            File apk = new File(new File(activity.getCacheDir(), APK_DIR), APK_NAME);
            try {
                download(apkUrl, apk, cancelled, (done, total) -> activity.runOnUiThread(() -> {
                    if (total > 0) {
                        bar.setIndeterminate(false);
                        bar.setMax(100);
                        bar.setProgress((int) (done * 100 / total));
                    }
                }));
                if (cancelled.get()) {
                    apk.delete();
                    return;
                }
                if (!sha256.isEmpty() && !sha256.equalsIgnoreCase(sha256Of(apk))) {
                    apk.delete();
                    throw new IllegalStateException("Checksum mismatch");
                }
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    install(activity, apk);
                });
            } catch (Exception e) {
                Log.e(TAG, "Update download failed", e);
                apk.delete();
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    if (!activity.isFinishing()) Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_LONG).show();
                });
            }
        }, "UpdateDownload").start();
    }

    private interface Progress {
        void onProgress(long done, long total);
    }

    private static void download(String address, File target, AtomicBoolean cancelled, Progress progress) throws Exception {
        File dir = target.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("Cannot create " + dir);
        HttpURLConnection conn = open(address);
        try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(target)) {
            long total = conn.getContentLengthLong();
            long done = 0;
            long lastReport = 0;
            byte[] buf = new byte[16384];
            int n;
            while (!cancelled.get() && (n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastReport > 200) {
                    lastReport = now;
                    progress.onProgress(done, total);
                }
            }
            progress.onProgress(done, total);
        } finally {
            conn.disconnect();
        }
    }

    private static String sha256Of(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) digest.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : digest.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void install(Activity activity, File apk) {
        if (activity.isFinishing()) return;
        try {
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".updateprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Cannot start the installer", e);
            Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_LONG).show();
        }
    }
}
