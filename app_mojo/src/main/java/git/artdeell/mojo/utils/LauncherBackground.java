package git.artdeell.mojo.utils;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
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
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.fragments.MainMenuFragment;

/**
 * Video latar untuk menu launcher + panel kaca buram ("frosted glass") seperti OS modern.
 *
 * - Video dipasang di belakang seluruh layar launcher dan tetap TAJAM. Latar polos (m3_bg) di semua layar
 *   dibuat transparan, dengan lapisan gelap tipis agar teks terbaca.
 * - Blur hanya bisa dinyalakan saat video dipasang. Saat nyala, setiap panel/kartu menampilkan versi BURAM
 *   dari bagian video tepat di belakangnya (video di sekitarnya tetap jelas), plus tint transparan, kilau
 *   tipis, dan tepi terang. Bagian buram diperbarui ~15x per detik dari foto kecil video, jadi tetap
 *   bergerak mengikuti video dan ikut bergeser saat daftar di-scroll.
 */
public final class LauncherBackground {
    public static final String KEY_BLUR = "launcherBlur";
    public static final String KEY_BLUR_RADIUS = "launcherBlurRadius";
    public static final String KEY_DIM = "launcherDim";
    public static final String KEY_GAME_BLUR = "gameBlur";

    private static final String FILE = "launcher_bg.mp4";
    private static final String TAG_LAYER = "mojo_launcher_bg_video";
    private static final String TAG_DIM = "mojo_launcher_bg_dim";
    private static final int TINT_ALPHA_DARK = 0x99;   // panel gelap: ~60% supaya teks terbaca
    private static final int TINT_ALPHA_LIGHT = 0xD8;  // panel terang (tombol utama): hampir padat
    private static final int PAGE_TINT_ALPHA = 0x8C;

    private static Backdrop sBackdrop;
    private static Backdrop sGameBackdrop;

    /** Pemberi view (dipanggil belakangan karena view bisa baru dibuat setelah install). */
    public interface ViewSource {
        View get();
    }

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
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N;
    }

    /** Blur aktif hanya kalau dinyalakan dan video terpasang. */
    public static boolean isBlurOn(Context c) {
        return prefs(c).getBoolean(KEY_BLUR, false) && hasVideo(c) && blurSupported();
    }

    // ------------------------------------------------------------------ pemasangan di LauncherActivity

    private static final class Env {
        final boolean glass;
        final int baseColor;
        final Backdrop backdrop;
        /** Layar selain menu utama: seluruh latarnya jadi kaca buram penuh (tidak ada celah video tajam). */
        final boolean fullBlur;

        Env(boolean glass, int baseColor, Backdrop backdrop, boolean fullBlur) {
            this.glass = glass;
            this.baseColor = baseColor;
            this.backdrop = backdrop;
            this.fullBlur = fullBlur;
        }
    }

    /** Panggil di onCreate setelah setContentView. Tidak melakukan apa-apa kalau video belum dipasang. */
    public static void install(FragmentActivity act) {
        if (!hasVideo(act)) return;
        ViewGroup content = act.findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;
        View first = content.getChildAt(0);
        if (!(first instanceof FrameLayout)) return;
        final FrameLayout root = (FrameLayout) first;
        if (root.findViewWithTag(TAG_LAYER) != null) return;

        final boolean glass = isBlurOn(act);
        final int baseColor = ContextCompat.getColor(act, R.color.m3_bg);

        root.setBackgroundColor(Color.BLACK);
        final LoadingScreenStyle.VideoLayer layer = new LoadingScreenStyle.VideoLayer(act, videoFile(act), true, null);
        layer.setTag(TAG_LAYER);
        root.addView(layer, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // pemotongan (center-crop) lewat ukuran view, supaya foto video untuk blur sejajar dengan layar
        final int[] vs = new int[2];
        layer.setSizeListener((vw, vh) -> {
            vs[0] = vw;
            vs[1] = vh;
            fit(root, layer, vw, vh);
        });
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (vs[0] > 0) fit(root, layer, vs[0], vs[1]);
        });

        View dim = new View(act);
        dim.setTag(TAG_DIM);
        root.addView(dim, 1, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Backdrop backdrop = null;
        if (glass) {
            backdrop = new Backdrop(() -> layer, 160, 66, false);
            sBackdrop = backdrop;
            backdrop.start();
        }
        refreshLive(act);

        final Backdrop fb = backdrop;
        final Env homeEnv = new Env(glass, baseColor, fb, false);
        final Env pageEnv = new Env(glass, baseColor, fb, true);
        // bar atas (kembali / beranda / judul) selalu kaca buram penuh di layar selain menu utama
        View bar = act.findViewById(R.id.activity_bar);
        if (bar != null) process(bar, pageEnv, false);
        for (int i = 2; i < root.getChildCount(); i++) process(root.getChildAt(i), homeEnv, false);
        act.getSupportFragmentManager().registerFragmentLifecycleCallbacks(
                new FragmentManager.FragmentLifecycleCallbacks() {
                    @Override
                    public void onFragmentViewCreated(@NonNull FragmentManager fm, @NonNull Fragment f,
                                                      @NonNull View v, android.os.Bundle savedInstanceState) {
                        // menu utama: video tajam di celah; layar lain: latar penuh dikaburkan
                        process(v, f instanceof MainMenuFragment ? homeEnv : pageEnv, false);
                    }
                }, true);
    }

    private static void fit(FrameLayout root, View layer, int vw, int vh) {
        int rw = root.getWidth(), rh = root.getHeight();
        if (rw <= 0 || rh <= 0 || vw <= 0 || vh <= 0) return;
        float s = Math.max((float) rw / vw, (float) rh / vh);
        int w = Math.round(vw * s), h = Math.round(vh * s);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) layer.getLayoutParams();
        if (lp.width == w && lp.height == h && lp.gravity == Gravity.CENTER) return;
        lp.width = w;
        lp.height = h;
        lp.gravity = Gravity.CENTER;
        layer.setLayoutParams(lp);
    }

    /** Perbarui kekuatan blur dan kegelapan tanpa membuat ulang layar (dipakai slider). */
    public static void refreshLive(Activity act) {
        ViewGroup content = act.findViewById(android.R.id.content);
        if (content == null) return;
        SharedPreferences p = prefs(act);
        View dim = content.findViewWithTag(TAG_DIM);
        int pct = Math.max(0, Math.min(80, p.getInt(KEY_DIM, 35)));
        int dimAlpha = pct * 255 / 100;
        if (dim != null) dim.setBackgroundColor(Color.argb(dimAlpha, 0, 0, 0));
        Backdrop b = sBackdrop;
        if (b != null) {
            b.dimAlpha = dimAlpha;
            b.radius = Math.max(1, Math.round(p.getInt(KEY_BLUR_RADIUS, 25) / 8f));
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
        if (sBackdrop != null) sBackdrop.stop();
    }

    public static void resume(Activity act) {
        LoadingScreenStyle.VideoLayer l = layerOf(act);
        if (l != null) l.resumePlayer();
        if (sBackdrop != null) sBackdrop.start();
    }

    public static void release(Activity act) {
        LoadingScreenStyle.VideoLayer l = layerOf(act);
        if (l != null) l.stopPlayer();
        if (sBackdrop != null) {
            sBackdrop.stop();
            sBackdrop = null;
        }
    }

    // ------------------------------------------------------------------ blur UI di dalam game

    public static boolean isGameBlurOn(Context c) {
        return prefs(c).getBoolean(KEY_GAME_BLUR, true) && blurSupported();
    }

    /**
     * Panggil di GameActivity setelah UI dibuat. [source] = view tempat game digambar (untuk foto buram),
     * [roots] = akar UI yang dijadikan kaca (bar sosial, panel, menu samping). Tombol kontrol game tidak disentuh.
     * Panel yang dibuat/dibangun ulang belakangan ikut diproses lewat pemindaian ringan setelah layout berubah.
     */
    public static void installGame(Activity act, ViewSource source, ViewSource... roots) {
        if (!isGameBlurOn(act)) return;
        final Backdrop bd = new Backdrop(source, 128, 100, true);
        bd.radius = Math.max(1, Math.round(prefs(act).getInt(KEY_BLUR_RADIUS, 25) / 8f));
        sGameBackdrop = bd;
        bd.start();
        final Env env = new Env(true, 0, bd, false);
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable pass = () -> {
            for (ViewSource r : roots) {
                View v = r.get();
                if (v != null) process(v, env, false);
            }
        };
        final boolean[] scheduled = {false};
        act.getWindow().getDecorView().getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (scheduled[0]) return;
            scheduled[0] = true;
            h.postDelayed(() -> {
                scheduled[0] = false;
                pass.run();
            }, 120);
        });
        h.post(pass);
    }

    public static void pauseGame() {
        if (sGameBackdrop != null) sGameBackdrop.stop();
    }

    public static void resumeGame() {
        if (sGameBackdrop != null) sGameBackdrop.start();
    }

    public static void releaseGame() {
        if (sGameBackdrop != null) {
            sGameBackdrop.stop();
            sGameBackdrop = null;
        }
    }

    // ------------------------------------------------------------------ foto buram video

    /**
     * Foto kecil dari sebuah view (video latar, atau layar game) yang dikaburkan dan diperbarui berkala.
     * Isinya seluruh area view sumber, jadi bagian untuk satu panel dihitung dari posisi panel terhadap
     * view sumber. Diambil 2x lebih besar lalu dirata-ratakan (anti-aliasing) sebelum diburamkan 3 putaran,
     * supaya hasilnya halus, tidak bergaris atau kotak-kotak.
     */
    private static final class Backdrop {
        final ViewSource provider;
        final int baseW;
        final int periodMs;
        final boolean gateVisible;
        final Handler handler = new Handler(Looper.getMainLooper());
        final List<WeakReference<View>> clients = new ArrayList<>();
        volatile View sourceView;
        volatile Bitmap bmp;
        volatile boolean ready;
        volatile int radius = 4;
        volatile int dimAlpha;
        private Bitmap cap;
        private int[] px, cpx, tmp;
        private boolean running, pending;
        private final Runnable tick = this::tick;

        Backdrop(ViewSource provider, int baseW, int periodMs, boolean gateVisible) {
            this.provider = provider;
            this.baseW = baseW;
            this.periodMs = periodMs;
            this.gateVisible = gateVisible;
        }

        View source() {
            View v = sourceView;
            if (v == null) {
                v = provider.get();
                sourceView = v;
            }
            return v;
        }

        void start() {
            if (running) return;
            running = true;
            handler.post(tick);
        }

        void stop() {
            running = false;
            handler.removeCallbacks(tick);
        }

        void register(View v) {
            clients.add(new WeakReference<>(v));
        }

        private boolean anyClientShown() {
            for (int i = clients.size() - 1; i >= 0; i--) {
                View v = clients.get(i).get();
                if (v == null) clients.remove(i);
                else if (v.isShown()) return true;
            }
            return false;
        }

        private void tick() {
            if (!running) return;
            long next = periodMs;
            try {
                View src = source();
                if (src != null && src.getWidth() > 0 && src.getHeight() > 0) {
                    if (gateVisible && !anyClientShown()) {
                        next = 250; // tidak ada panel yang terlihat: tidak perlu memotret layar
                    } else {
                        capture(src);
                    }
                }
            } catch (Throwable ignored) { }
            handler.postDelayed(tick, next);
        }

        private void capture(View src) {
            int bw = baseW, bh = Math.max(16, Math.round((float) bw * src.getHeight() / src.getWidth()));
            if (bmp == null || bmp.getWidth() != bw || bmp.getHeight() != bh) {
                bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                cap = Bitmap.createBitmap(bw * 2, bh * 2, Bitmap.Config.ARGB_8888);
                px = new int[bw * bh];
                cpx = new int[bw * bh * 4];
                tmp = new int[Math.max(bw, bh)];
                ready = false;
            }
            if (src instanceof TextureView) {
                if (!((TextureView) src).isAvailable()) return;
                ((TextureView) src).getBitmap(cap);
                finish(bw, bh);
            } else if (src instanceof SurfaceView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                if (pending) return;
                pending = true;
                final Bitmap target = cap;
                PixelCopy.request((SurfaceView) src, target, result -> {
                    pending = false;
                    if (result == PixelCopy.SUCCESS && target == cap && running) finish(bw, bh);
                }, handler);
            }
        }

        /** Rata-ratakan 2x2 → ukuran dasar, lalu buramkan dan umumkan ke panel. */
        private void finish(int bw, int bh) {
            int cw = bw * 2;
            cap.getPixels(cpx, 0, cw, 0, 0, cw, bh * 2);
            for (int y = 0; y < bh; y++) {
                for (int x = 0; x < bw; x++) {
                    int i0 = (y * 2) * cw + x * 2;
                    int a = cpx[i0], b = cpx[i0 + 1], c = cpx[i0 + cw], d = cpx[i0 + cw + 1];
                    int r = (((a >> 16) & 0xFF) + ((b >> 16) & 0xFF) + ((c >> 16) & 0xFF) + ((d >> 16) & 0xFF)) >> 2;
                    int g = (((a >> 8) & 0xFF) + ((b >> 8) & 0xFF) + ((c >> 8) & 0xFF) + ((d >> 8) & 0xFF)) >> 2;
                    int bl = ((a & 0xFF) + (b & 0xFF) + (c & 0xFF) + (d & 0xFF)) >> 2;
                    px[y * bw + x] = 0xFF000000 | (r << 16) | (g << 8) | bl;
                }
            }
            int r = Math.max(1, radius);
            for (int pass = 0; pass < 3; pass++) {
                for (int y = 0; y < bh; y++) box(px, y * bw, 1, bw, r, tmp);
                for (int x = 0; x < bw; x++) box(px, x, bw, bh, r, tmp);
            }
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh);
            ready = true;
            for (int i = clients.size() - 1; i >= 0; i--) {
                View v = clients.get(i).get();
                if (v == null) clients.remove(i);
                else if (v.isShown()) v.invalidate();
            }
        }

        private static void box(int[] px, int start, int step, int n, int r, int[] tmp) {
            long sr = 0, sg = 0, sb = 0;
            int win = 2 * r + 1;
            for (int i = -r; i <= r; i++) {
                int c = px[start + Math.max(0, Math.min(n - 1, i)) * step];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int i = 0; i < n; i++) {
                tmp[i] = 0xFF000000 | ((int) (sr / win) << 16) | ((int) (sg / win) << 8) | (int) (sb / win);
                int add = px[start + Math.min(n - 1, i + r + 1) * step];
                int rem = px[start + Math.max(0, i - r) * step];
                sr += ((add >> 16) & 0xFF) - ((rem >> 16) & 0xFF);
                sg += ((add >> 8) & 0xFF) - ((rem >> 8) & 0xFF);
                sb += (add & 0xFF) - (rem & 0xFF);
            }
            for (int i = 0; i < n; i++) px[start + i * step] = tmp[i];
        }
    }

    // ------------------------------------------------------------------ panel kaca

    /** Latar kaca: bagian buram video di belakang view + tint, kilau, dan tepi terang. */
    private static final class GlassDrawable extends Drawable {
        private final View view;
        private final Backdrop bd;
        private final int tint;
        private final float[] radii;
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private final Rect src = new Rect(), dst = new Rect();
        private final int[] la = new int[2], lb = new int[2];
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hl = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);

        GlassDrawable(View view, Backdrop bd, int tint, float[] radii) {
            this.view = view;
            this.bd = bd;
            this.tint = tint;
            this.radii = radii;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(Math.max(1f, view.getResources().getDisplayMetrics().density));
            stroke.setColor(0x38FFFFFF);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            rect.set(b);
            path.reset();
            path.addRoundRect(rect, radii, Path.Direction.CW);
            hl.setShader(new LinearGradient(0, b.top, 0, b.bottom, 0x2EFFFFFF, 0x08FFFFFF, Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(@NonNull Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            c.save();
            c.clipPath(path);
            Bitmap bmp = bd.bmp;
            View layer = bd.source();
            if (bd.ready && bmp != null && layer != null && layer.getWidth() > 0 && layer.getHeight() > 0) {
                view.getLocationOnScreen(la);
                layer.getLocationOnScreen(lb);
                float sx = (float) bmp.getWidth() / layer.getWidth();
                float sy = (float) bmp.getHeight() / layer.getHeight();
                float rx = la[0] - lb[0], ry = la[1] - lb[1];
                int l = Math.max(0, Math.round(rx * sx)), t = Math.max(0, Math.round(ry * sy));
                int r = Math.min(bmp.getWidth(), Math.round((rx + b.width()) * sx));
                int bt = Math.min(bmp.getHeight(), Math.round((ry + b.height()) * sy));
                if (r > l && bt > t) {
                    src.set(l, t, r, bt);
                    dst.set(b);
                    c.drawBitmap(bmp, src, dst, bmpPaint);
                }
            }
            if (bd.dimAlpha > 0) c.drawColor(Color.argb(bd.dimAlpha, 0, 0, 0));
            fill.setColor(tint);
            c.drawPath(path, fill);
            c.drawPath(path, hl);
            c.restore();
            c.drawPath(path, stroke);
        }

        @Override
        public void setAlpha(int alpha) { }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) { }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static boolean glassInside(@Nullable Drawable d) {
        if (d instanceof RippleDrawable) {
            RippleDrawable rd = (RippleDrawable) d;
            for (int i = 0; i < rd.getNumberOfLayers(); i++) if (rd.getDrawable(i) instanceof GlassDrawable) return true;
        }
        return false;
    }

    private static final Map<RecyclerView, Boolean> sWatched = new WeakHashMap<>();

    /** Panel gelap dibuat ~60% transparan; panel terang (mis. tombol utama) hampir padat agar teks gelap terbaca. */
    private static int tintAlphaFor(int color) {
        double lum = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0;
        return lum > 0.5 ? TINT_ALPHA_LIGHT : TINT_ALPHA_DARK;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    /** Latar polos jadi transparan; di mode kaca, kartu jadi panel kaca buram. */
    private static void process(View v, Env env, boolean insideBase) {
        boolean childInside = insideBase;
        try {
            childInside = applyBackground(v, env, insideBase) || insideBase;
        } catch (RuntimeException ignored) { }
        if (v instanceof RecyclerView) {
            RecyclerView rv = (RecyclerView) v;
            final boolean inside = childInside;
            synchronized (sWatched) {
                if (sWatched.put(rv, true) == null) {
                    rv.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
                        @Override
                        public void onChildViewAttachedToWindow(@NonNull View view) {
                            process(view, env, inside);
                        }

                        @Override
                        public void onChildViewDetachedFromWindow(@NonNull View view) { }
                    });
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) process(g.getChildAt(i), env, childInside);
        }
    }

    /** @return true kalau view ini menjadi latar kaca penuh (anak-anaknya tidak perlu latar dasar lagi). */
    private static boolean applyBackground(View v, Env env, boolean insideBase) {
        Drawable bg = v.getBackground();
        if (bg instanceof GlassDrawable || glassInside(bg)) return false;
        if (bg instanceof ColorDrawable) {
            int c = ((ColorDrawable) bg).getColor();
            if (Color.alpha(c) != 255) return false;
            if (c == env.baseColor) return baseBackground(v, env, c, insideBase);
            if (env.glass && env.backdrop != null) {
                int t = withAlpha(c, tintAlphaFor(c));
                v.setBackgroundColor(t);
                glassWhenLaidOut(v, env, t, new float[8], false, null);
            }
            return false;
        }
        if (!env.glass || env.backdrop == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;

        // kartu berefek ripple (RippleDrawable): isi di lapisan pertama, bentuk sentuhan di lapisan "mask"
        Drawable mask = null;
        GradientDrawable gd = null;
        boolean ripple = false;
        if (bg instanceof RippleDrawable) {
            RippleDrawable rd = (RippleDrawable) bg;
            for (int i = 0; i < rd.getNumberOfLayers(); i++) {
                Drawable d = rd.getDrawable(i);
                if (rd.getId(i) == android.R.id.mask) mask = d;
                else if (gd == null && d instanceof GradientDrawable) gd = (GradientDrawable) d;
            }
            if (gd == null) return false;
            ripple = true;
        } else if (bg instanceof GradientDrawable) {
            gd = (GradientDrawable) bg;
        } else {
            return false;
        }
        gd = (GradientDrawable) gd.mutate();
        ColorStateList cs = gd.getColor();
        if (cs == null || Color.alpha(cs.getDefaultColor()) != 255) return false;
        int tint = withAlpha(cs.getDefaultColor(), tintAlphaFor(cs.getDefaultColor()));
        gd.setColor(tint);
        float[] radii = gd.getCornerRadii();
        boolean uniformZero = false;
        if (radii == null) {
            float r = gd.getCornerRadius();
            radii = new float[8];
            java.util.Arrays.fill(radii, r);
            uniformZero = r <= 0f;
        }
        glassWhenLaidOut(v, env, tint, radii, uniformZero, ripple ? (mask != null ? mask : new ColorDrawable(Color.WHITE)) : null);
        return false;
    }

    /** Latar dasar layar (m3_bg): menu utama = transparan; layar lain = kaca buram penuh. */
    private static boolean baseBackground(View v, Env env, int c, boolean insideBase) {
        if (env.fullBlur && env.glass && env.backdrop != null && !insideBase) {
            int tint = withAlpha(c, PAGE_TINT_ALPHA);
            v.setBackgroundColor(tint);
            glassWhenLaidOut(v, env, tint, new float[8], false, null);
            return true;
        }
        v.setBackgroundColor(Color.TRANSPARENT);
        return false;
    }

    /** Ganti latar dengan GlassDrawable setelah ukuran view diketahui; tombol bulat/kecil dilewati. */
    private static void glassWhenLaidOut(View v, Env env, int tint, float[] radii, boolean maybeRound, @Nullable Drawable rippleMask) {
        final Runnable apply = () -> {
            int w = v.getWidth(), h = v.getHeight();
            float d = v.getResources().getDisplayMetrics().density;
            if (w < 40 * d || h < 40 * d) return;
            if (maybeRound && Math.abs(w - h) <= 2) return;
            if (v.getBackground() instanceof GlassDrawable || glassInside(v.getBackground())) return;
            GlassDrawable glass = new GlassDrawable(v, env.backdrop, tint, radii);
            if (rippleMask != null) {
                // pertahankan efek ripple sentuhan, hanya isinya yang diganti jadi kaca
                v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), glass, rippleMask));
            } else {
                v.setBackground(glass);
            }
            env.backdrop.register(v);
        };
        if (v.getWidth() > 0) {
            apply.run();
        } else {
            v.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if (view.getWidth() <= 0) return;
                    view.removeOnLayoutChangeListener(this);
                    apply.run();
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

            SwitchPreferenceCompat gamePref = new SwitchPreferenceCompat(c);
            gamePref.setKey(KEY_GAME_BLUR);
            gamePref.setDefaultValue(true);
            gamePref.setOnPreferenceChangeListener((p, v) -> {
                // blur dalam game dipasang saat game dibuka; slider kekuatan ikut aktif/nonaktif
                if (fragment.getView() != null) fragment.getView().post(this::refresh);
                return true;
            });
            gamePref.setTitle("Blur UI dalam game");
            gamePref.setEnabled(blurSupported());
            gamePref.setSummary(blurSupported()
                    ? "Bar sosial, panel musik/chat, dan menu samping di dalam game jadi kaca buram. Memotret layar game sekitar 10x per detik hanya saat panel terlihat; bisa memberatkan HP lemah."
                    : "Perlu Android 7 atau lebih baru.");
            cat.addPreference(gamePref);

            SeekBarPreference dimPref = new SeekBarPreference(c);
            dimPref.setKey(KEY_DIM);
            dimPref.setDefaultValue(35);
            dimPref.setMin(0);
            dimPref.setMax(80);
            dimPref.setShowSeekBarValue(true);
            dimPref.setTitle("Kegelapan video");
            dimPref.setSummary("Lapisan gelap tipis di atas video supaya teks mudah dibaca.");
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
            boolean launcherBlur = has && prefs(c).getBoolean(KEY_BLUR, false);
            boolean gameBlur = prefs(c).getBoolean(KEY_GAME_BLUR, true);
            radiusPref.setEnabled(supported && (launcherBlur || gameBlur)); // dipakai untuk blur launcher maupun game
            blurPref.setSummary(!has ? "Hanya bisa diaktifkan setelah video latar launcher dipasang."
                    : (!supported ? "Perlu Android 7 atau lebih baru."
                    : "Panel menjadi kaca buram: video tetap jelas, panel mengaburkan bagian video di belakangnya."));
        }
    }
}
