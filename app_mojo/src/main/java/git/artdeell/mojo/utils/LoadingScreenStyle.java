package git.artdeell.mojo.utils;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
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

import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;
import androidx.preference.PreferenceManager;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.instances.Instance;
import git.artdeell.mojo.instances.Instances;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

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
    public static final String KEY_HIDE_SPINNER = "loadingHideSpinner";

    /** Video loading untuk splash launcher dan untuk layar loading game (masing-masing terpisah). */
    public static final int VIDEO_SPLASH = 0;
    public static final int VIDEO_GAME = 1;
    private static final String[] VIDEO_FILES = {"loading_video_splash.mp4", "loading_video_game.mp4"};
    private static final String TAG_VIDEO = "loading_bg_video";
    private static final long MAX_VIDEO_BYTES = 150L * 1024 * 1024;
    private static final long SPLASH_VIDEO_MAX_MS = 12000;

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

    // ------------------------------------------------------------------ video loading

    public static File videoFile(Context c, int which) {
        return new File(c.getFilesDir(), VIDEO_FILES[which]);
    }

    public static boolean hasVideo(Context c, int which) {
        File f = videoFile(c, which);
        return f.isFile() && f.length() > 0;
    }

    public static boolean clearVideo(Context c, int which) {
        File f = videoFile(c, which);
        return !f.exists() || f.delete();
    }

    /** Salin video pilihan apa adanya (tanpa encode ulang) ke penyimpanan app. Maksimal 150 MB. */
    public static boolean saveVideo(Context c, Uri uri, int which) {
        return copyVideo(c, uri, videoFile(c, which));
    }

    /** Nama file video loading game khusus instance, disimpan di dalam folder instance. */
    public static final String INSTANCE_VIDEO_NAME = "loading_video.mp4";

    public static File instanceVideoFile(Instance instance) {
        if (instance == null || instance.getRootDirectory() == null) return null;
        return new File(instance.getRootDirectory(), INSTANCE_VIDEO_NAME);
    }

    public static boolean hasInstanceVideo(Instance instance) {
        File f = instanceVideoFile(instance);
        return f != null && f.isFile() && f.length() > 0;
    }

    public static boolean saveInstanceVideo(Context c, Uri uri, Instance instance) {
        File out = instanceVideoFile(instance);
        return out != null && copyVideo(c, uri, out);
    }

    public static boolean clearInstanceVideo(Instance instance) {
        File f = instanceVideoFile(instance);
        return f == null || !f.exists() || f.delete();
    }

    /** Video loading game yang dipakai sekarang: milik instance yang dipilih, kalau tidak ada pakai yang global. */
    private static File resolveGameVideo(Context c) {
        try {
            Instance selected = Instances.loadSelectedInstance();
            if (hasInstanceVideo(selected)) return instanceVideoFile(selected);
        } catch (RuntimeException ignored) { }
        return hasVideo(c, VIDEO_GAME) ? videoFile(c, VIDEO_GAME) : null;
    }

    static boolean copyVideo(Context c, Uri uri, File out) {
        File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) return false;
            long total = 0;
            try (OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_VIDEO_BYTES) return false;
                    os.write(buf, 0, n);
                }
            }
            if (total <= 0) return false;
            if (out.exists() && !out.delete()) return false;
            return tmp.renameTo(out);
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            if (tmp.exists()) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }
    }

    /**
     * Lapisan video layar penuh (center-crop, tanpa suara, tanpa gelap-gelapan). Memakai TextureView
     * supaya urutan tumpukannya benar di atas tampilan game.
     */
    static final class VideoLayer extends TextureView implements TextureView.SurfaceTextureListener {
        private final File file;
        private final boolean loop;
        private final Runnable onEnd;
        private MediaPlayer mp;
        private Surface surface;
        private int vw, vh;
        private boolean stopped;
        private boolean prepared;
        private SizeListener sizeListener;

        interface SizeListener {
            void onVideoSize(int w, int h);
        }

        /** Kalau diisi, pemotongan (crop) diurus lewat ukuran view oleh pemilik, bukan matriks. */
        void setSizeListener(SizeListener l) {
            sizeListener = l;
        }

        VideoLayer(Context c, File file, boolean loop, Runnable onEnd) {
            super(c);
            this.file = file;
            this.loop = loop;
            this.onEnd = onEnd;
            setTag(TAG_VIDEO);
            setSurfaceTextureListener(this);
        }

        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
            // surface bisa dibuat ulang setelah app di latar belakang; mulai lagi dari awal
            stopped = false;
            prepared = false;
            try {
                surface = new Surface(st);
                MediaPlayer m = new MediaPlayer();
                mp = m;
                m.setSurface(surface);
                m.setDataSource(file.getAbsolutePath());
                m.setLooping(loop);
                m.setVolume(0f, 0f);
                m.setOnVideoSizeChangedListener((p, vw2, vh2) -> {
                    vw = vw2;
                    vh = vh2;
                    if (sizeListener != null) sizeListener.onVideoSize(vw2, vh2);
                    else applyCrop();
                });
                m.setOnPreparedListener(p -> {
                    prepared = true;
                    if (!stopped) p.start();
                });
                m.setOnCompletionListener(p -> {
                    if (!stopped && onEnd != null) onEnd.run();
                });
                m.setOnErrorListener((p, what, extra) -> {
                    if (what == -38) return true; // salah urutan panggilan, bukan video rusak
                    fail();
                    return true;
                });
                m.prepareAsync();
            } catch (Exception e) {
                fail();
            }
        }

        private void fail() {
            stopPlayer();
            setVisibility(View.GONE);
            if (onEnd != null) onEnd.run();
        }

        private void applyCrop() {
            int w = getWidth(), h = getHeight();
            if (vw <= 0 || vh <= 0 || w <= 0 || h <= 0) return;
            float va = (float) vw / vh, ra = (float) w / h;
            float sx = 1f, sy = 1f;
            if (va > ra) sx = va / ra; else sy = ra / va;
            Matrix m = new Matrix();
            m.setScale(sx, sy, w / 2f, h / 2f);
            setTransform(m);
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
            applyCrop();
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            stopPlayer();
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture st) { }

        void pausePlayer() {
            MediaPlayer m = mp;
            if (m == null || !prepared) return;
            try {
                if (m.isPlaying()) m.pause();
            } catch (IllegalStateException ignored) { }
        }

        void resumePlayer() {
            MediaPlayer m = mp;
            if (m == null || !prepared || stopped) return;
            try {
                if (!m.isPlaying()) m.start();
            } catch (IllegalStateException ignored) { }
        }

        void stopPlayer() {
            stopped = true;
            prepared = false;
            MediaPlayer m = mp;
            mp = null;
            if (m != null) {
                try {
                    m.setOnPreparedListener(null);
                    m.setOnCompletionListener(null);
                    m.setOnErrorListener(null);
                    m.release();
                } catch (Exception ignored) { }
            }
            if (surface != null) {
                surface.release();
                surface = null;
            }
        }
    }

    private static void stopVideos(View root) {
        if (root instanceof VideoLayer) {
            ((VideoLayer) root).stopPlayer();
        } else if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) stopVideos(g.getChildAt(i));
        }
    }

    // ------------------------------------------------------------------ layar loading di game

    /** Terapkan pengaturan ke layout main_loading_screen milik GameActivity. */
    public static void applyGameLoading(View root) {
        if (!(root instanceof FrameLayout)) return;
        FrameLayout frame = (FrameLayout) root;
        Context c = frame.getContext();
        SharedPreferences p = prefs(c);

        File gameVideo = resolveGameVideo(c);
        boolean video = gameVideo != null;
        String mode = effectiveMode(c, p);
        if (video) {
            // video penuh: tanpa lapisan hitam transparan dan tanpa putaran loading
            frame.setBackgroundColor(Color.BLACK);
            frame.addView(new VideoLayer(c, gameVideo, true, null), 0,
                    new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (MODE_COLOR.equals(mode)) {
            frame.setBackgroundColor(parseColor(p));
        } else if (MODE_IMAGE.equals(mode)) {
            ImageView iv = createImageView(c);
            if (iv != null) {
                frame.setBackgroundColor(Color.BLACK);
                frame.addView(iv, 0, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }
        if (video || p.getBoolean(KEY_HIDE_SPINNER, false)) {
            View sp = frame.findViewById(R.id.main_loading_screen_progress);
            if (sp != null) sp.setVisibility(View.GONE);
        }
        if (video) {
            View t = frame.findViewById(R.id.main_loading_screen_text);
            if (t != null) t.setVisibility(View.GONE);
            View w = frame.findViewById(R.id.main_loading_screen_warning);
            if (w != null) w.setVisibility(View.GONE);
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
        stopVideos(root);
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

        final boolean video = hasVideo(activity, VIDEO_SPLASH);
        int bg = ContextCompat.getColor(activity, R.color.m3_bg);
        ImageView img = null;
        String mode = effectiveMode(activity, p);
        if (video) {
            bg = Color.BLACK;
        } else if (MODE_COLOR.equals(mode)) {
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

        final ImageView imgRef = img;
        final AtomicBoolean dismissed = new AtomicBoolean(false);
        final Runnable dismiss = () -> {
            if (!dismissed.compareAndSet(false, true)) return;
            overlay.animate()
                    .alpha(0f)
                    .setDuration(SPLASH_FADE_MS)
                    .withEndAction(() -> {
                        stopVideos(overlay);
                        if (imgRef != null) imgRef.setImageDrawable(null);
                        content.removeView(overlay);
                    })
                    .start();
        };

        if (video) {
            // video penuh, diputar sekali; selesai / disentuh / lewat 12 detik = splash hilang
            overlay.addView(new VideoLayer(activity, videoFile(activity, VIDEO_SPLASH), false, dismiss),
                    new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay.setOnClickListener(v -> dismiss.run());
            content.addView(overlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay.postDelayed(dismiss, SPLASH_VIDEO_MAX_MS);
            return;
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

        if (!p.getBoolean(KEY_HIDE_SPINNER, false)) {
            ProgressBar progress = new ProgressBar(activity);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(activity, 32), dp(activity, 32));
            plp.topMargin = dp(activity, 16);
            box.addView(progress, plp);
        }

        overlay.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        content.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay.postDelayed(dismiss, SPLASH_HOLD_MS);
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

    // ------------------------------------------------------------------ menu Pengaturan (dibuat lewat kode)

    /**
     * Seluruh menu "Layar loading" di Settings - Misc. Dibuat lewat kode supaya semua urusan layar
     * loading ada di file ini saja (tanpa XML dan string terpisah). Cara pakai di fragment:
     * buat sebagai field (supaya pemilih file terdaftar), lalu panggil attach() di onCreatePreferences
     * dan refresh() setiap kali tampilan menu diperbarui.
     */
    public static final class PrefsController {
        private final Fragment fragment;
        private final ActivityResultLauncher<String> imageLauncher;
        private final ActivityResultLauncher<String> splashVideoLauncher;
        private final ActivityResultLauncher<String> gameVideoLauncher;
        private ListPreference modePref;
        private Preference colorPref, imagePick, imageClear, splashClear, gameClear;

        public PrefsController(Fragment fragment) {
            this.fragment = fragment;
            imageLauncher = fragment.registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri == null || !fragment.isAdded()) return;
                Context app = fragment.requireContext().getApplicationContext();
                MojoApplication.sExecutorService.submit(() -> {
                    boolean saved = saveImage(app, uri);
                    Tools.runOnUiThread(() -> {
                        Toast.makeText(app, saved ? "Gambar latar disimpan." : "Gagal membaca gambar itu.",
                                Toast.LENGTH_SHORT).show();
                        if (saved && fragment.isAdded() && modePref != null) modePref.setValue(MODE_IMAGE);
                        refresh();
                    });
                });
            });
            splashVideoLauncher = videoLauncher(VIDEO_SPLASH);
            gameVideoLauncher = videoLauncher(VIDEO_GAME);
        }

        private ActivityResultLauncher<String> videoLauncher(int which) {
            return fragment.registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri == null || !fragment.isAdded()) return;
                Context app = fragment.requireContext().getApplicationContext();
                MojoApplication.sExecutorService.submit(() -> {
                    boolean saved = saveVideo(app, uri, which);
                    Tools.runOnUiThread(() -> {
                        Toast.makeText(app, saved ? "Video disimpan." : "Gagal menyimpan video (maksimal 150 MB).",
                                Toast.LENGTH_SHORT).show();
                        refresh();
                    });
                });
            });
        }

        private static Preference pref(Context c, String key, String title, String summary) {
            Preference p = new Preference(c);
            p.setKey(key);
            p.setTitle(title);
            if (summary != null) p.setSummary(summary);
            return p;
        }

        private static SwitchPreferenceCompat toggle(Context c, String key, boolean def, String title, String summary) {
            SwitchPreferenceCompat p = new SwitchPreferenceCompat(c);
            p.setKey(key);
            p.setDefaultValue(def);
            p.setTitle(title);
            p.setSummary(summary);
            return p;
        }

        /** Tambahkan kategori "Layar loading" di akhir layar pengaturan. */
        public void attach(PreferenceScreen screen) {
            Context c = screen.getContext();
            PreferenceCategory cat = new PreferenceCategory(c);
            cat.setTitle("Layar loading");
            screen.addPreference(cat);

            cat.addPreference(toggle(c, KEY_SPLASH, true, "Splash saat app dibuka",
                    "Tampilkan layar pembuka singkat setiap kali launcher dibuka."));

            modePref = new ListPreference(c);
            modePref.setKey(KEY_BG_MODE);
            modePref.setDefaultValue(MODE_DEFAULT);
            modePref.setTitle("Latar layar loading");
            modePref.setDialogTitle("Latar layar loading");
            modePref.setEntries(new CharSequence[]{"Bawaan", "Warna", "Gambar sendiri"});
            modePref.setEntryValues(new CharSequence[]{MODE_DEFAULT, MODE_COLOR, MODE_IMAGE});
            modePref.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
            modePref.setOnPreferenceChangeListener((preference, value) -> {
                updateVisibility((String) value);
                return true;
            });
            cat.addPreference(modePref);

            EditTextPreference color = new EditTextPreference(c);
            color.setKey(KEY_BG_COLOR);
            color.setDefaultValue("#1E1E2E");
            color.setTitle("Warna latar");
            color.setDialogTitle("Kode warna, contoh #1E1E2E");
            color.setSummaryProvider(EditTextPreference.SimpleSummaryProvider.getInstance());
            color.setOnPreferenceChangeListener((preference, value) -> {
                if (isValidColor((String) value)) return true;
                Toast.makeText(preference.getContext(), "Kode warna tidak valid. Contoh: #1E1E2E",
                        Toast.LENGTH_LONG).show();
                return false;
            });
            colorPref = color;
            cat.addPreference(colorPref);

            imagePick = pref(c, "loadingBgImagePick", "Pilih gambar latar",
                    "Dipakai di splash dan layar loading game. Gambar otomatis dikecilkan supaya hemat RAM.");
            imagePick.setOnPreferenceClickListener(p -> {
                imageLauncher.launch("image/*");
                return true;
            });
            cat.addPreference(imagePick);

            imageClear = pref(c, "loadingBgImageClear", "Hapus gambar latar", null);
            imageClear.setOnPreferenceClickListener(p -> {
                clearImage(p.getContext());
                modePref.setValue(MODE_DEFAULT);
                Toast.makeText(p.getContext(), "Gambar latar dihapus.", Toast.LENGTH_SHORT).show();
                refresh();
                return true;
            });
            cat.addPreference(imageClear);

            Preference splashPick = pref(c, "loadingVideoSplashPick", "Video loading launcher",
                    "Diputar satu kali layar penuh saat launcher dibuka (tanpa suara). Sentuh layar untuk melewati.");
            splashPick.setOnPreferenceClickListener(p -> {
                splashVideoLauncher.launch("video/*");
                return true;
            });
            cat.addPreference(splashPick);

            splashClear = pref(c, "loadingVideoSplashClear", "Hapus video loading launcher", null);
            splashClear.setOnPreferenceClickListener(p -> {
                clearVideo(p.getContext(), VIDEO_SPLASH);
                Toast.makeText(p.getContext(), "Video dihapus.", Toast.LENGTH_SHORT).show();
                refresh();
                return true;
            });
            cat.addPreference(splashClear);

            Preference gamePick = pref(c, "loadingVideoGamePick", "Video loading game",
                    "Video bawaan untuk semua instance, diulang layar penuh sampai game muncul (tanpa suara). Tiap instance bisa punya video sendiri di Edit instance.");
            gamePick.setOnPreferenceClickListener(p -> {
                gameVideoLauncher.launch("video/*");
                return true;
            });
            cat.addPreference(gamePick);

            gameClear = pref(c, "loadingVideoGameClear", "Hapus video loading game", null);
            gameClear.setOnPreferenceClickListener(p -> {
                clearVideo(p.getContext(), VIDEO_GAME);
                Toast.makeText(p.getContext(), "Video dihapus.", Toast.LENGTH_SHORT).show();
                refresh();
                return true;
            });
            cat.addPreference(gameClear);

            cat.addPreference(toggle(c, KEY_HIDE_SPINNER, false, "Sembunyikan putaran loading",
                    "Untuk splash dan layar loading game yang tidak memakai video."));

            EditTextPreference title = new EditTextPreference(c);
            title.setKey(KEY_TITLE);
            title.setDefaultValue("");
            title.setTitle("Teks judul");
            title.setSummary("Kosongkan untuk memakai teks bawaan.");
            cat.addPreference(title);

            cat.addPreference(toggle(c, KEY_SHOW_WARNING, true, "Tampilkan teks peringatan",
                    "Teks kecil di layar loading game: kalau macet di sini, game mungkin crash."));

            refresh();
        }

        /** Perbarui item yang muncul/hilang (tombol hapus, warna, pilih gambar). */
        public void refresh() {
            if (modePref == null) return;
            updateVisibility(modePref.getValue());
        }

        private void updateVisibility(String mode) {
            Context c = fragment.getContext();
            if (c == null || colorPref == null) return;
            boolean image = MODE_IMAGE.equals(mode);
            colorPref.setVisible(MODE_COLOR.equals(mode));
            imagePick.setVisible(image);
            imageClear.setVisible(image && hasImage(c));
            splashClear.setVisible(hasVideo(c, VIDEO_SPLASH));
            gameClear.setVisible(hasVideo(c, VIDEO_GAME));
        }
    }
}
