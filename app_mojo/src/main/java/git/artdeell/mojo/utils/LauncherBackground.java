package git.artdeell.mojo.utils;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceScreen;
import androidx.preference.SeekBarPreference;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.Map;
import java.util.WeakHashMap;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;

/**
 * Video latar untuk menu launcher + efek kaca buram (blur) seperti OS modern. Semuanya ada di file ini:
 * lapisan video, blur, panel kaca transparan, dan menu pengaturannya.
 *
 * - Video dipasang di belakang seluruh layar launcher. Latar polos (m3_bg) di semua layar dibuat transparan
 *   supaya videonya kelihatan penuh, dengan lapisan gelap tipis agar teks tetap terbaca.
 * - Blur hanya bisa dinyalakan saat video dipasang (dan perlu Android 12+). Saat nyala: video dibuat buram,
 *   dan panel/kartu jadi kaca transparan dengan tepi terang tipis.
 */
public final class LauncherBackground {
    public static final String KEY_BLUR = "launcherBlur";
    public static final String KEY_BLUR_RADIUS = "launcherBlurRadius";
    public static final String KEY_DIM = "launcherDim";

    private static final String FILE = "launcher_bg.mp4";
    private static final String TAG_LAYER = "mojo_launcher_bg_video";
    private static final String TAG_DIM = "mojo_launcher_bg_dim";
    private static final int GLASS_ALPHA = 0x73;

    private LauncherBackground() { }

    // ------------------------------------------------------------------ data

    private static SharedPreferences prefs(Context c) {
        return PreferenceManager.getDefaultSharedPreferences(c);
    }

    public static File videoFile(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    public static boolean hasVideo(Context c) {
        File f = videoFile(c);
        return f.isFile() && f.length() > 0;
    }

    public static boolean blurSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    /** Blur aktif hanya kalau dinyalakan, ada video, dan Android 12+. */
    public static boolean isBlurOn(Context c) {
        return prefs(c).getBoolean(KEY_BLUR, false) && hasVideo(c) && blurSupported();
    }

    // ------------------------------------------------------------------ pemasangan di LauncherActivity

    /** Panggil di onCreate setelah setContentView. Tidak melakukan apa-apa kalau video belum dipasang. */
    public static void install(FragmentActivity act) {
        if (!hasVideo(act)) return;
        ViewGroup content = act.findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;
        View first = content.getChildAt(0);
        if (!(first instanceof FrameLayout)) return;
        FrameLayout root = (FrameLayout) first;
        if (root.findViewWithTag(TAG_LAYER) != null) return;

        final boolean glass = isBlurOn(act);
        final int baseColor = ContextCompat.getColor(act, R.color.m3_bg);

        root.setBackgroundColor(Color.BLACK);
        LoadingScreenStyle.VideoLayer layer = new LoadingScreenStyle.VideoLayer(act, videoFile(act), true, null);
        layer.setTag(TAG_LAYER);
        root.addView(layer, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View dim = new View(act);
        dim.setTag(TAG_DIM);
        root.addView(dim, 1, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        refreshLive(act);

        // UI yang sudah ada + layar-layar yang dibuat belakangan
        for (int i = 2; i < root.getChildCount(); i++) process(root.getChildAt(i), glass, baseColor);
        act.getSupportFragmentManager().registerFragmentLifecycleCallbacks(
                new FragmentManager.FragmentLifecycleCallbacks() {
                    @Override
                    public void onFragmentViewCreated(@NonNull FragmentManager fm, @NonNull Fragment f,
                                                      @NonNull View v, android.os.Bundle savedInstanceState) {
                        process(v, glass, baseColor);
                    }
                }, true);
    }

    /** Perbarui kekuatan blur dan kegelapan tanpa membuat ulang layar (dipakai slider). */
    public static void refreshLive(Activity act) {
        ViewGroup content = act.findViewById(android.R.id.content);
        if (content == null) return;
        SharedPreferences p = prefs(act);
        View layer = content.findViewWithTag(TAG_LAYER);
        View dim = content.findViewWithTag(TAG_DIM);
        if (dim != null) {
            int pct = Math.max(0, Math.min(80, p.getInt(KEY_DIM, 35)));
            dim.setBackgroundColor(Color.argb(pct * 255 / 100, 0, 0, 0));
        }
        if (layer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isBlurOn(act)) {
                float r = Math.max(1, p.getInt(KEY_BLUR_RADIUS, 25)) * act.getResources().getDisplayMetrics().density;
                layer.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
            } else {
                layer.setRenderEffect(null);
            }
        }
    }

    private static LoadingScreenStyle.VideoLayer layerOf(Activity act) {
        ViewGroup content = act.findViewById(android.R.id.content);
        View v = content == null ? null : content.findViewWithTag(TAG_LAYER);
        return v instanceof LoadingScreenStyle.VideoLayer ? (LoadingScreenStyle.VideoLayer) v : null;
    }

    public static void pause(Activity act) {
        LoadingScreenStyle.VideoLayer l = layerOf(act);
        if (l != null) l.pausePlayer();
    }

    public static void resume(Activity act) {
        LoadingScreenStyle.VideoLayer l = layerOf(act);
        if (l != null) l.resumePlayer();
    }

    public static void release(Activity act) {
        LoadingScreenStyle.VideoLayer l = layerOf(act);
        if (l != null) l.stopPlayer();
    }

    // ------------------------------------------------------------------ kaca

    private static final Map<RecyclerView, Boolean> sWatched = new WeakHashMap<>();

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    /** Ubah latar polos jadi transparan; di mode kaca, kartu juga jadi kaca (transparan + tepi terang). */
    private static void process(View v, boolean glass, int baseColor) {
        try {
            applyBackground(v, glass, baseColor);
        } catch (RuntimeException ignored) { }
        if (v instanceof RecyclerView) {
            RecyclerView rv = (RecyclerView) v;
            synchronized (sWatched) {
                if (sWatched.put(rv, true) == null) {
                    rv.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
                        @Override
                        public void onChildViewAttachedToWindow(@NonNull View view) {
                            process(view, glass, baseColor);
                        }

                        @Override
                        public void onChildViewDetachedFromWindow(@NonNull View view) { }
                    });
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) process(g.getChildAt(i), glass, baseColor);
        }
    }

    private static final class Glass extends LayerDrawable {
        Glass(Drawable[] layers) {
            super(layers);
        }
    }

    private static void applyBackground(View v, boolean glass, int baseColor) {
        Drawable bg = v.getBackground();
        if (bg instanceof ColorDrawable) {
            int c = ((ColorDrawable) bg).getColor();
            if (Color.alpha(c) != 255) return;
            if (c == baseColor) v.setBackgroundColor(Color.TRANSPARENT); // latar dasar: biarkan video terlihat
            else if (glass) v.setBackgroundColor(withAlpha(c, GLASS_ALPHA));
            return;
        }
        if (!glass || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        if (!(bg instanceof GradientDrawable) || bg instanceof Glass) return;
        GradientDrawable gd = (GradientDrawable) bg.mutate();
        ColorStateList cs = gd.getColor();
        if (cs == null || Color.alpha(cs.getDefaultColor()) != 255) return;
        gd.setColor(withAlpha(cs.getDefaultColor(), GLASS_ALPHA));
        final float[] radii = gd.getCornerRadii();
        final float radius = gd.getCornerRadius();
        final GradientDrawable base = gd;
        // lapisan kilau + tepi terang ditambahkan setelah ukuran view diketahui (bentuk lingkaran dilewati)
        Runnable addHighlight = () -> {
            int w = v.getWidth(), h = v.getHeight();
            if (w <= 0 || h <= 0 || v.getBackground() != base) return;
            boolean roundButton = Math.abs(w - h) <= 2 && radius <= 0f && radii == null;
            if (roundButton) return;
            GradientDrawable hl = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x2EFFFFFF, 0x08FFFFFF});
            if (radii != null) hl.setCornerRadii(radii);
            else hl.setCornerRadius(radius);
            hl.setStroke(Math.max(1, Math.round(v.getResources().getDisplayMetrics().density)), 0x38FFFFFF);
            v.setBackground(new Glass(new Drawable[]{base, hl}));
        };
        if (v.getWidth() > 0) {
            addHighlight.run();
        } else {
            v.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if (view.getWidth() <= 0) return;
                    view.removeOnLayoutChangeListener(this);
                    addHighlight.run();
                }
            });
        }
    }

    // ------------------------------------------------------------------ menu Pengaturan

    /**
     * Kategori "Latar launcher" di Settings - Misc. Buat sebagai field fragment (supaya pemilih file
     * terdaftar), panggil attach() di onCreatePreferences dan refresh() saat tampilan diperbarui.
     */
    public static final class PrefsController {
        private final Fragment fragment;
        private final ActivityResultLauncher<String> videoLauncher;
        private Preference clearPref;
        private SwitchPreferenceCompat blurPref;
        private SeekBarPreference radiusPref;

        public PrefsController(Fragment fragment) {
            this.fragment = fragment;
            videoLauncher = fragment.registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri == null || !fragment.isAdded()) return;
                Context app = fragment.requireContext().getApplicationContext();
                MojoApplication.sExecutorService.submit(() -> {
                    boolean saved = LoadingScreenStyle.copyVideo(app, uri, videoFile(app));
                    Tools.runOnUiThread(() -> {
                        Toast.makeText(app, saved ? "Video latar disimpan." : "Gagal menyimpan video (maksimal 150 MB).",
                                Toast.LENGTH_SHORT).show();
                        if (saved && fragment.isAdded()) fragment.requireActivity().recreate();
                    });
                });
            });
        }

        public void attach(PreferenceScreen screen) {
            Context c = screen.getContext();
            PreferenceCategory cat = new PreferenceCategory(c);
            cat.setTitle("Latar launcher");
            screen.addPreference(cat);

            Preference pick = new Preference(c);
            pick.setKey("launcherBgPick");
            pick.setTitle("Video latar launcher");
            pick.setSummary("Diputar berulang di belakang semua menu launcher (tanpa suara).");
            pick.setOnPreferenceClickListener(p -> {
                videoLauncher.launch("video/*");
                return true;
            });
            cat.addPreference(pick);

            clearPref = new Preference(c);
            clearPref.setKey("launcherBgClear");
            clearPref.setTitle("Hapus video latar launcher");
            clearPref.setOnPreferenceClickListener(p -> {
                File f = videoFile(p.getContext());
                if (f.exists()) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                Toast.makeText(p.getContext(), "Video dihapus.", Toast.LENGTH_SHORT).show();
                fragment.requireActivity().recreate();
                return true;
            });
            cat.addPreference(clearPref);

            blurPref = new SwitchPreferenceCompat(c);
            blurPref.setKey(KEY_BLUR);
            blurPref.setDefaultValue(false);
            blurPref.setTitle("Blur (kaca buram)");
            blurPref.setOnPreferenceChangeListener((p, v) -> {
                // panel kaca dipasang saat layar dibuat, jadi layar dibuat ulang setelah nilai tersimpan
                fragment.requireView().post(() -> {
                    if (fragment.isAdded()) fragment.requireActivity().recreate();
                });
                return true;
            });
            cat.addPreference(blurPref);

            radiusPref = new SeekBarPreference(c);
            radiusPref.setKey(KEY_BLUR_RADIUS);
            radiusPref.setDefaultValue(25);
            radiusPref.setMin(5);
            radiusPref.setMax(50);
            radiusPref.setShowSeekBarValue(true);
            radiusPref.setTitle("Kekuatan blur");
            radiusPref.setOnPreferenceChangeListener((p, v) -> {
                p.getSharedPreferences().edit().putInt(KEY_BLUR_RADIUS, (Integer) v).apply();
                refreshLive(fragment.requireActivity());
                return true;
            });
            cat.addPreference(radiusPref);

            SeekBarPreference dimPref = new SeekBarPreference(c);
            dimPref.setKey(KEY_DIM);
            dimPref.setDefaultValue(35);
            dimPref.setMin(0);
            dimPref.setMax(80);
            dimPref.setShowSeekBarValue(true);
            dimPref.setTitle("Kegelapan video");
            dimPref.setSummary("Lapisan gelap tipis supaya teks mudah dibaca.");
            dimPref.setOnPreferenceChangeListener((p, v) -> {
                p.getSharedPreferences().edit().putInt(KEY_DIM, (Integer) v).apply();
                refreshLive(fragment.requireActivity());
                return true;
            });
            cat.addPreference(dimPref);

            refresh();
        }

        public void refresh() {
            Context c = fragment.getContext();
            if (c == null || clearPref == null) return;
            boolean has = hasVideo(c);
            clearPref.setVisible(has);
            boolean supported = blurSupported();
            blurPref.setEnabled(has && supported);
            radiusPref.setEnabled(has && supported && prefs(c).getBoolean(KEY_BLUR, false));
            blurPref.setSummary(!has ? "Hanya bisa diaktifkan setelah video latar launcher dipasang."
                    : (!supported ? "Perlu Android 12 atau lebih baru."
                    : "Video jadi buram dan panel menjadi kaca transparan."));
        }
    }
}
