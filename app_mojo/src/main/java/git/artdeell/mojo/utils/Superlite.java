package git.artdeell.mojo.utils;

import android.content.Context;

import androidx.preference.PreferenceManager;

/**
 * Mode Superlite sudah dinonaktifkan: tombolnya dihapus dari menu utama, jadi mode ini tidak
 * pernah aktif dan semua pengecekan {@link #isOn} di kode lain tidak berpengaruh.
 * Sisa pengaturan lama (kalau pernah dinyalakan) dibersihkan lewat {@link #reset}.
 */
public final class Superlite {
    private Superlite() {}

    public static boolean isOn(Context context) {
        return false;
    }

    /** Hapus pengaturan Superlite lama supaya tidak tertinggal di preferensi. */
    public static void reset(Context context) {
        try {
            PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext())
                    .edit().remove("superlite").apply();
        } catch (Throwable ignored) { }
    }
}
