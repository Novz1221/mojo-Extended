package git.artdeell.mojo.utils;

import android.content.Context;

import git.artdeell.mojo.contentbrowser.ImageLoader;
import git.artdeell.mojo.social.Avatars;

/**
 * Menjaga pemakaian RAM proses launcher tetap kecil: batas cache gambar, dan pelepasan cache saat
 * launcher tidak terlihat (misalnya saat game berjalan di proses lain atau sistem kekurangan memori).
 */
public final class MemoryDiet {
    private static final int NORMAL_CAP = 8 * 1024 * 1024;
    private static final int LITE_CAP = 2 * 1024 * 1024;

    private MemoryDiet() {}

    /** Pasang batas cache sesuai mode (Superlite memakai batas lebih kecil). */
    public static void applyLimits(Context context) {
        long heapShare = Runtime.getRuntime().maxMemory() / 16;
        int cap = Superlite.isOn(context) ? LITE_CAP : (int) Math.min(NORMAL_CAP, heapShare);
        ImageLoader.setLimit(cap);
    }

    /** Buang semua cache yang bisa dibuat ulang. hardGc = minta pembersihan memori juga. */
    public static void trim(boolean hardGc) {
        ImageLoader.clear();
        Avatars.clear();
        if (hardGc) Runtime.getRuntime().gc();
    }
}
