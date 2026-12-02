package git.artdeell.mojo.game;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.util.Size;

import androidx.annotation.RequiresApi;
import androidx.preference.PreferenceManager;

import git.artdeell.mojo.Tools;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Kursor mouse kustom: gambar (png, webp, jpg/foto) atau animasi (gif, webp animasi).
 * File dari pemilih file disalin ke penyimpanan aplikasi, lalu dipakai oleh {@link GameCursorView}.
 */
public final class CustomCursor {
    public static final String PREF_PATH = "customCursorPath";
    public static final String PREF_NAME = "customCursorName";

    /** File lebih besar dari ini ditolak (animasi besar memakan banyak memori). */
    private static final long MAX_BYTES = 12L * 1024 * 1024;
    /** Gambar didecode paling tinggi segini; digambar mengecil ke ukuran kursor, jadi tetap tajam saat diperbesar. */
    private static final int DECODE_HEIGHT_PX = 128;

    public static final class Loaded {
        public final Drawable drawable;
        public final boolean animated;
        public final int width, height;

        Loaded(Drawable drawable, boolean animated, int width, int height) {
            this.drawable = drawable;
            this.animated = animated;
            this.width = Math.max(1, width);
            this.height = Math.max(1, height);
        }
    }

    private CustomCursor() {}

    private static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "custom_cursor");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /** @return file kursor kustom yang sedang dipakai, atau null kalau memakai kursor bawaan */
    public static File currentFile(Context context) {
        try {
            String path = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_PATH, null);
            if (path == null || path.isEmpty()) return null;
            File file = new File(path);
            return file.isFile() ? file : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** @return nama yang ditampilkan di pengaturan, atau null kalau memakai kursor bawaan */
    public static String currentName(Context context) {
        if (currentFile(context) == null) return null;
        return PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_NAME, "kursor");
    }

    /** Kembali ke kursor bawaan. */
    public static void clear(Context context) {
        File[] files = dir(context).listFiles();
        if (files != null) {
            for (File f : files) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .remove(PREF_PATH).remove(PREF_NAME).apply();
    }

    /**
     * Salin gambar pilihan pengguna dan jadikan kursor. Jalankan di thread latar.
     * @return nama yang ditampilkan (nama file, plus keterangan animasi)
     */
    public static String importFrom(Context context, Uri uri) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String name = Tools.getFileName(context, uri);
        if (name == null || name.isEmpty()) name = "kursor";

        File dir = dir(context);
        File tmp = new File(dir, "import.tmp");
        long total = 0;
        try (InputStream in = resolver.openInputStream(uri); OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IOException("File tidak bisa dibuka");
            byte[] buffer = new byte[16384];
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BYTES) throw new IOException("Ukuran file terlalu besar (maksimal 12 MB)");
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }

        Loaded test = load(context, tmp);
        if (test == null) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("File ini bukan gambar yang bisa dibaca (pakai png, webp, jpg, atau gif)");
        }

        // hapus kursor lama, simpan yang baru
        File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                if (!f.equals(tmp)) //noinspection ResultOfMethodCallIgnored
                    f.delete();
            }
        }
        File dest = new File(dir, "cursor_" + System.currentTimeMillis());
        if (!tmp.renameTo(dest)) throw new IOException("Gagal menyimpan file kursor");

        String label = test.animated ? name + " (animasi)" : name;
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(PREF_PATH, dest.getAbsolutePath())
                .putString(PREF_NAME, label)
                .apply();
        return label;
    }

    /** Decode file gambar. Jalankan di thread latar. @return null kalau file tidak bisa dibaca */
    @SuppressLint("NewApi")
    public static Loaded load(Context context, File file) {
        try {
            if (Build.VERSION.SDK_INT >= 28) return loadModern(file);
            return loadLegacy(context, file);
        } catch (Throwable t) {
            return null;
        }
    }

    @RequiresApi(28)
    private static Loaded loadModern(File file) throws IOException {
        final int[] size = new int[2];
        Drawable drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file), (decoder, info, source) -> {
            Size s = info.getSize();
            float k = Math.min(1f, (float) DECODE_HEIGHT_PX / Math.max(1, s.getHeight()));
            int w = Math.max(1, Math.round(s.getWidth() * k));
            int h = Math.max(1, Math.round(s.getHeight() * k));
            size[0] = w;
            size[1] = h;
            decoder.setTargetSize(w, h);
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        boolean animated = drawable instanceof AnimatedImageDrawable;
        if (animated) ((AnimatedImageDrawable) drawable).setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
        return new Loaded(drawable, animated, size[0], size[1]);
    }

    /** Android 8 ke bawah: gambar diam saja (GIF/WebP animasi tampil sebagai frame pertama). */
    private static Loaded loadLegacy(Context context, File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        int sample = 1;
        while (bounds.outHeight / (sample * 2) >= DECODE_HEIGHT_PX) sample *= 2;
        options.inSampleSize = sample;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (bitmap == null) return null;
        if (bitmap.getHeight() > DECODE_HEIGHT_PX) {
            int w = Math.max(1, Math.round(bitmap.getWidth() * (float) DECODE_HEIGHT_PX / bitmap.getHeight()));
            bitmap = Bitmap.createScaledBitmap(bitmap, w, DECODE_HEIGHT_PX, true);
        }
        return new Loaded(new BitmapDrawable(context.getResources(), bitmap), false, bitmap.getWidth(), bitmap.getHeight());
    }

    /** Mulai atau hentikan animasi (tidak melakukan apa-apa untuk gambar diam). */
    @SuppressLint("NewApi")
    public static void setAnimating(Drawable drawable, boolean run) {
        if (Build.VERSION.SDK_INT < 28 || !(drawable instanceof AnimatedImageDrawable)) return;
        AnimatedImageDrawable animated = (AnimatedImageDrawable) drawable;
        if (run) {
            if (!animated.isRunning()) animated.start();
        } else if (animated.isRunning()) {
            animated.stop();
        }
    }
}
