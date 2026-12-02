package git.artdeell.mojo.utils;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

import git.artdeell.mojo.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Tampilan layar loading yang bisa diatur dari Pengaturan: splash saat launcher dibuka dan
 * layar "menunggu jendela game" di dalam game. Hemat RAM: gambar latar dikecilkan saat disimpan
 * dan dilepas begitu layar loading hilang.
 */
public final class LoadingScreenStyle {
    public static final String KEY_SPLASH = "loadingSplashEnabled";
    public static final String KEY_BG_MODE = "loadingBgMode";
    public static final String KEY_BG_COLOR = "loadingBgColor";
    public static final String KEY_TITLE = "loadingTitle";
    public static final String KEY_SHOW_WARNING = "loadingShowWarning";

    public static final String MODE_DEFAULT = "default";
    public static final String MODE_COLOR = "color";
    public static final String MODE_IMAGE = "image";

    private static final String IMAGE_FILE = "loading_bg.jpg";
    private static final String TAG_IMAGE = "loading_bg_image";
    private static final int MAX_IMAGE_SIDE = 1280;
    private static final long SPLASH_HOLD_MS = 900;
    private static final long SPLASH_FADE_MS = 300;

    private static boolean sSplashShown = false;

    private LoadingScreenStyle() {}

    private static SharedPreferences prefs(Context c) {
        return PreferenceManager.getDefaultSharedPreferences(c);
    }

    public static File imageFile(Context c) {
        return new File(c.getFilesDir(), IMAGE_FILE);
    }

    public static boolean hasImage(Context c) {
        return imageFile(c).isFile();
    }

    public static boolean clearImage(Context c) {
        File f = imageFile(c);
        return !f.exists() || f.delete();
    }

    /** Terima "#RRGGBB", "RRGGBB" atau "#AARRGGBB". */
    public static String normalizeColor(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (!s.isEmpty() && s.charAt(0) != '#') s = "#" + s;
        return s;
    }

    public static boolean isValidColor(String raw) {
        try {
            Color.parseColor(normalizeColor(raw));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static Integer parseColor(SharedPreferences p) {
        try {
            return Color.parseColor(normalizeColor(p.getString(KEY_BG_COLOR, "#1E1E2E")));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Mode yang benar-benar dipakai: kalau gambar/warna tidak valid, kembali ke bawaan. */
    private static String effectiveMode(Context c, SharedPreferences p) {
        String m = p.getString(KEY_BG_MODE, MODE_DEFAULT);
        if (MODE_IMAGE.equals(m) && hasImage(c)) return MODE_IMAGE;
        if (MODE_COLOR.equals(m) && parseColor(p) != null) return MODE_COLOR;
        return MODE_DEFAULT;
    }

    private static ImageView createImageView(Context c) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bmp;
        try {
            bmp = BitmapFactory.decodeFile(imageFile(c).getAbsolutePath(), o);
        } catch (OutOfMemoryError e) {
            return null;
        }
        if (bmp == null) return null;
        ImageView iv = new ImageView(c);
        iv.setTag(TAG_IMAGE);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setImageDrawable(new BitmapDrawable(c.getResources(), bmp));
        // gelapkan sedikit supaya teks putih tetap terbaca
        iv.setColorFilter(new PorterDuffColorFilter(0xFFAAAAAA, PorterDuff.Mode.MULTIPLY));
        return iv;
    }

    // ------------------------------------------------------------------ layar loading di game

    /** Terapkan pengaturan ke layout main_loading_screen milik GameActivity. */
    public static void applyGameLoading(View root) {
        if (!(root instanceof FrameLayout)) return;
        FrameLayout frame = (FrameLayout) root;
        Context c = frame.getContext();
        SharedPreferences p = prefs(c);

        String mode = effectiveMode(c, p);
        if (MODE_COLOR.equals(mode)) {
            frame.setBackgroundColor(parseColor(p));
        } else if (MODE_IMAGE.equals(mode)) {
            ImageView iv = createImageView(c);
            if (iv != null) {
                frame.setBackgroundColor(Color.BLACK);
                frame.addView(iv, 0, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }

        String title = p.getString(KEY_TITLE, "").trim();
        if (!title.isEmpty()) {
            TextView tv = frame.findViewById(R.id.main_loading_screen_text);
            if (tv != null) tv.setText(title);
        }
        if (!p.getBoolean(KEY_SHOW_WARNING, true)) {
            View w = frame.findViewById(R.id.main_loading_screen_warning);
            if (w != null) w.setVisibility(View.GONE);
        }
    }

    /** Lepas bitmap latar begitu layar loading selesai. */
    public static void release(View root) {
        if (!(root instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) root;
        for (int i = 0; i < g.getChildCount(); i++) {
            View child = g.getChildAt(i);
            if (child instanceof ImageView && TAG_IMAGE.equals(child.getTag())) {
                ((ImageView) child).setImageDrawable(null);
            }
        }
    }

    // ------------------------------------------------------------------ splash launcher

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    /** Splash singkat saat launcher dibuka (sekali per proses). */
    public static void showSplash(Activity activity) {
        if (sSplashShown) return;
        sSplashShown = true;
        SharedPreferences p = prefs(activity);
        if (!p.getBoolean(KEY_SPLASH, true)) return;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;

        final FrameLayout overlay = new FrameLayout(activity);
        overlay.setClickable(true); // blokir sentuhan selama splash tampil
        overlay.setElevation(1000f); // di atas view lain yang punya elevation

        int bg = ContextCompat.getColor(activity, R.color.m3_bg);
        ImageView img = null;
        String mode = effectiveMode(activity, p);
        if (MODE_COLOR.equals(mode)) {
            bg = parseColor(p);
        } else if (MODE_IMAGE.equals(mode)) {
            bg = Color.BLACK;
            img = createImageView(activity);
        }
        overlay.setBackgroundColor(bg);
        if (img != null) {
            overlay.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);

        TextView title = new TextView(activity);
        String custom = p.getString(KEY_TITLE, "").trim();
        title.setText(custom.isEmpty() ? activity.getString(R.string.app_short_name) : custom);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        title.setShadowLayer(6f, 0f, 2f, 0xAA000000);
        box.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ProgressBar progress = new ProgressBar(activity);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(activity, 32), dp(activity, 32));
        plp.topMargin = dp(activity, 16);
        box.addView(progress, plp);

        overlay.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        content.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final ImageView imgRef = img;
        overlay.postDelayed(() -> overlay.animate()
                .alpha(0f)
                .setDuration(SPLASH_FADE_MS)
                .withEndAction(() -> {
                    if (imgRef != null) imgRef.setImageDrawable(null);
                    content.removeView(overlay);
                })
                .start(), SPLASH_HOLD_MS);
    }

    // ------------------------------------------------------------------ simpan gambar pilihan

    /** Baca gambar dari Uri, kecilkan (sisi terpanjang <= 1280px), simpan sebagai JPEG. */
    public static boolean saveImage(Context c, Uri uri) {
        File out = imageFile(c);
        File tmp = new File(c.getFilesDir(), IMAGE_FILE + ".tmp");
        Bitmap bmp = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                if (in == null) return false;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false;

            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_IMAGE_SIDE) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                if (in == null) return false;
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) return false;

            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos)) return false;
            }
            if (out.exists() && !out.delete()) return false;
            return tmp.renameTo(out);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return false;
        } finally {
            if (bmp != null) bmp.recycle();
            if (tmp.exists()) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }
    }
}
