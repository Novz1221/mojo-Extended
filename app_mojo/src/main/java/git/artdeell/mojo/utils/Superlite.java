package git.artdeell.mojo.utils;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

/**
 * Mode Superlite: UI dibuat sesederhana mungkin dan fitur eksklusif Mojo Extended dimatikan supaya
 * memakai lebih sedikit RAM. Dinyalakan dari tombol SUPERLITE di menu utama launcher.
 *
 * Yang dimatikan: animasi launcher, tombol Sosial, dan di dalam game: bar sosial (chat, voice,
 * perekam layar), lirik, kursor kustom, serta tampilan menu samping dibuat polos.
 */
public final class Superlite {
    public static final String KEY = "superlite";

    private Superlite() {}

    public static boolean isOn(Context context) {
        try {
            return prefs(context).getBoolean(KEY, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void set(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY, on).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
    }
}
