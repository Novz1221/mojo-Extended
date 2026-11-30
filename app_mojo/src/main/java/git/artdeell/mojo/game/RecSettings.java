package git.artdeell.mojo.game;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Pengaturan perekam layar yang disimpan permanen, jadi tidak perlu diatur ulang tiap masuk game.
 * Dibaca oleh {@link ScreenRecorder} dan diubah dari panel "Screen recording" di bar sosial.
 */
public final class RecSettings {
    private static final String PREFS = "recorder_ui";

    private RecSettings() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Fitur nyala: tombol rekam muncul di sebelah bar sosial. */
    public static boolean enabled(Context c) {
        return sp(c).getBoolean("enabled", false);
    }

    public static void setEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean("enabled", on).apply();
    }

    /** ScreenRecorder.SRC_GAME (0) atau SRC_FULL (1). */
    public static int source(Context c) {
        return sp(c).getInt("source", ScreenRecorder.SRC_GAME);
    }

    public static void setSource(Context c, int v) {
        sp(c).edit().putInt("source", v).apply();
    }

    /** ScreenRecorder.AUD_OFF / AUD_ALL (game + musik) / AUD_GAME / AUD_MUSIC. */
    public static int audio(Context c) {
        return sp(c).getInt("audio", ScreenRecorder.AUD_OFF);
    }

    public static void setAudio(Context c, int v) {
        sp(c).edit().putInt("audio", v).apply();
    }

    /** 30, 45, 60, 90 atau 120. */
    public static int fps(Context c) {
        return sp(c).getInt("fps", 30);
    }

    public static void setFps(Context c, int v) {
        sp(c).edit().putInt("fps", v).apply();
    }

    /** Tinggi video: 480, 720 atau 1080. */
    public static int resolution(Context c) {
        return sp(c).getInt("res", 720);
    }

    public static void setResolution(Context c, int v) {
        sp(c).edit().putInt("res", v).apply();
    }
}
