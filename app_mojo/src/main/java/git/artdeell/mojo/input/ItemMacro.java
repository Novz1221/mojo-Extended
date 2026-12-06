package git.artdeell.mojo.input;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.widget.ImageView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.Map;

import git.artdeell.mojo.CallbackBridge;
import git.artdeell.mojo.game.GameView;
import git.artdeell.mojo.utils.MCOptionUtils;

/**
 * Macro "pilih item": mengenali item di hotbar lewat gambar layar game, lalu menekan tombol angka slotnya.
 *
 * Launcher tidak bisa membaca isi inventory Minecraft, jadi item dikenali dari tampilannya:
 *  1. Pertama kali tombol ditekan (atau saat item tidak ditemukan), pengguna mengetuk item yang dimaksud
 *     pada gambar hotbar. Ikon 16x16 itu disimpan sebagai contoh.
 *  2. Setiap kali tombol ditekan, hotbar difoto, ke-9 slot dibandingkan dengan contoh, lalu tombol angka
 *     (1-9) slot yang cocok ditekan.
 * Hanya bekerja untuk item di hotbar, saat HUD terlihat, dan dengan tombol hotbar bawaan (1-9).
 */
public final class ItemMacro {
    private static final int ICON = 16;
    private static final int SLOTS = 9;
    /** Selisih warna maksimum per kanal agar satu piksel dianggap sama. */
    private static final int TOLERANCE = 30;
    /** Minimal persentase piksel yang cocok agar slot dianggap berisi item itu. */
    private static final float MIN_SCORE = 0.70f;
    private static final int MIN_MASK_PIXELS = 20;

    private static final Map<String, int[]> sCache = new HashMap<>();

    private ItemMacro() { }

    private interface FrameCallback {
        void onFrame(Bitmap frame);
    }

    // ------------------------------------------------------------------ penyimpanan contoh

    private static File file(Context c, String id) {
        return new File(new File(c.getFilesDir(), "item_macro"), id + ".png");
    }

    public static void delete(Context c, String id) {
        if (id == null) return;
        synchronized (sCache) {
            sCache.remove(id);
        }
        File f = file(c, id);
        if (f.exists()) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    private static int[] loadTemplate(Context c, String id) {
        synchronized (sCache) {
            int[] cached = sCache.get(id);
            if (cached != null) return cached;
        }
        File f = file(c, id);
        if (!f.isFile()) return null;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (b == null || b.getWidth() != ICON || b.getHeight() != ICON) return null;
        int[] px = new int[ICON * ICON];
        b.getPixels(px, 0, ICON, 0, 0, ICON, ICON);
        b.recycle();
        synchronized (sCache) {
            sCache.put(id, px);
        }
        return px;
    }

    private static boolean saveTemplate(Context c, String id, int[] px) {
        File f = file(c, id);
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return false;
        Bitmap b = Bitmap.createBitmap(px, ICON, ICON, Bitmap.Config.ARGB_8888);
        try (FileOutputStream os = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, os);
        } catch (Exception e) {
            return false;
        } finally {
            b.recycle();
        }
        synchronized (sCache) {
            sCache.put(id, px);
        }
        return true;
    }

    // ------------------------------------------------------------------ geometri hotbar

    private static int windowW(GameView view) {
        return CallbackBridge.windowWidth > 0 ? CallbackBridge.windowWidth : view.getWidth();
    }

    private static int windowH(GameView view) {
        return CallbackBridge.windowHeight > 0 ? CallbackBridge.windowHeight : view.getHeight();
    }

    private static int guiScale() {
        try {
            return Math.max(1, MCOptionUtils.getMcScale());
        } catch (Exception e) {
            return 1;
        }
    }

    /** Kiri atas ikon item slot [i], dalam piksel layar game (dx/dy = geser dalam satuan GUI). */
    private static int itemX(int w, int scale, int i, int dx) {
        int scaledW = (w + scale - 1) / scale;
        return (scaledW / 2 - 88 + 20 * i + dx) * scale;
    }

    private static int itemY(int h, int scale, int dy) {
        int scaledH = (h + scale - 1) / scale;
        return (scaledH - 19 + dy) * scale;
    }

    // ------------------------------------------------------------------ foto layar game

    private static void capture(GameView view, FrameCallback cb) {
        View v = view.getRenderView();
        int w = windowW(view), h = windowH(view);
        if (v == null || w <= 0 || h <= 0) {
            cb.onFrame(null);
            return;
        }
        if (v instanceof TextureView) {
            cb.onFrame(((TextureView) v).getBitmap(w, h));
        } else if (v instanceof SurfaceView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            PixelCopy.request((SurfaceView) v, out,
                    result -> cb.onFrame(result == PixelCopy.SUCCESS ? out : null),
                    new Handler(Looper.getMainLooper()));
        } else {
            cb.onFrame(null);
        }
    }

    // ------------------------------------------------------------------ pembelajaran + pencocokan

    private static boolean isBackground(int rgb) {
        int r = Color.red(rgb), g = Color.green(rgb), b = Color.blue(rgb);
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        int lum = (r * 3 + g * 6 + b) / 10;
        // latar hotbar gelap dan abu-abu; item biasanya lebih terang atau lebih berwarna
        return lum < 60 && (max - min) < 70;
    }

    /** Ambil ikon 16x16 dari slot [slot]; piksel latar, angka jumlah, dan bar durabilitas dikosongkan. */
    private static int[] sampleIcon(Bitmap frame, int scale, int slot) {
        int w = frame.getWidth(), h = frame.getHeight();
        int[] out = new int[ICON * ICON];
        int x0 = itemX(w, scale, slot, 0), y0 = itemY(h, scale, 0);
        for (int ty = 0; ty < ICON; ty++) {
            for (int tx = 0; tx < ICON; tx++) {
                if (ty >= 13 || (ty >= 9 && tx >= 5)) continue;
                int px = x0 + tx * scale + scale / 2, py = y0 + ty * scale + scale / 2;
                if (px < 0 || py < 0 || px >= w || py >= h) continue;
                int c = frame.getPixel(px, py);
                if (isBackground(c)) continue;
                out[ty * ICON + tx] = 0xFF000000 | (c & 0xFFFFFF);
            }
        }
        return out;
    }

    private static int countMask(int[] icon) {
        int n = 0;
        for (int p : icon) if ((p >>> 24) != 0) n++;
        return n;
    }

    /** @return skor kecocokan 0..1 untuk slot [slot] (mencoba geseran 1 satuan GUI). */
    private static float score(Bitmap frame, int[] tpl, int scale, int slot) {
        int w = frame.getWidth(), h = frame.getHeight();
        float best = 0f;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int x0 = itemX(w, scale, slot, dx), y0 = itemY(h, scale, dy);
                int total = 0, ok = 0;
                for (int ty = 0; ty < ICON; ty++) {
                    for (int tx = 0; tx < ICON; tx++) {
                        int t = tpl[ty * ICON + tx];
                        if ((t >>> 24) == 0) continue;
                        total++;
                        int px = x0 + tx * scale + scale / 2, py = y0 + ty * scale + scale / 2;
                        if (px < 0 || py < 0 || px >= w || py >= h) continue;
                        int c = frame.getPixel(px, py);
                        if (Math.abs(Color.red(c) - Color.red(t)) <= TOLERANCE
                                && Math.abs(Color.green(c) - Color.green(t)) <= TOLERANCE
                                && Math.abs(Color.blue(c) - Color.blue(t)) <= TOLERANCE) ok++;
                    }
                }
                if (total > 0) best = Math.max(best, (float) ok / total);
            }
        }
        return best;
    }

    private static int findSlot(Bitmap frame, int[] tpl, int scale) {
        int bestSlot = -1;
        float bestScore = 0f;
        for (int i = 0; i < SLOTS; i++) {
            float s = score(frame, tpl, scale, i);
            if (s > bestScore) {
                bestScore = s;
                bestSlot = i;
            }
        }
        return bestScore >= MIN_SCORE ? bestSlot : -1;
    }

    // ------------------------------------------------------------------ pemakaian

    /** Dipanggil saat aksi mapping "ITEM" dijalankan; [id] = id dasar tombol + nomor slot mapping. */
    public static void trigger(GameView view, String id) {
        if (view == null || id == null || id.isEmpty()) return;
        Context ctx = view.getContext();
        int[] tpl = loadTemplate(ctx, id);
        capture(view, frame -> {
            if (frame == null) {
                toast(ctx, "Gagal memotret layar game");
                return;
            }
            int scale = guiScale();
            if (tpl == null) {
                learn(view, id, frame, scale);
                return;
            }
            int slot = findSlot(frame, tpl, scale);
            frame.recycle();
            if (slot >= 0) {
                pressSlot(view, slot);
            } else {
                askRelearn(view, id);
            }
        });
    }

    private static void pressSlot(GameView view, int slot) {
        int code = KeyEvent.KEYCODE_1 + slot;
        view.processKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        view.postDelayed(() -> view.processKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code)), 40);
    }

    private static void askRelearn(GameView view, String id) {
        Activity act = activity(view.getContext());
        if (act == null || act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("Item tidak ditemukan di hotbar")
                .setMessage("Pastikan item ada di hotbar dan HUD terlihat. Ajari ulang item untuk tombol ini?")
                .setPositiveButton("Ajari ulang", (d, w) -> capture(view, frame -> {
                    if (frame != null) learn(view, id, frame, guiScale());
                }))
                .setNegativeButton("Batal", null)
                .show();
    }

    private static void learn(GameView view, String id, Bitmap frame, int scale) {
        Activity act = activity(view.getContext());
        if (act == null || act.isFinishing()) return;
        int w = frame.getWidth(), h = frame.getHeight();

        // potong strip hotbar (182 x 22 satuan GUI) untuk ditampilkan
        int stripX = itemX(w, scale, 0, 0) - 3 * scale;
        int stripY = itemY(h, scale, 0) - 3 * scale;
        int stripW = 182 * scale, stripH = 22 * scale;
        stripX = Math.max(0, Math.min(stripX, w - 1));
        stripY = Math.max(0, Math.min(stripY, h - 1));
        stripW = Math.min(stripW, w - stripX);
        stripH = Math.min(stripH, h - stripY);
        if (stripW <= 0 || stripH <= 0) {
            toast(act, "Hotbar tidak terlihat");
            return;
        }
        Bitmap strip = Bitmap.createBitmap(frame, stripX, stripY, stripW, stripH);

        ImageView iv = new ImageView(act);
        iv.setImageBitmap(strip);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(16, 16, 16, 16);

        AlertDialog dialog = new AlertDialog.Builder(act)
                .setTitle("Ketuk item yang ingin dikenali")
                .setView(iv)
                .setNegativeButton("Batal", null)
                .create();
        final int stripWidthPx = stripW;
        iv.setOnTouchListener((v, ev) -> {
            if (ev.getAction() != android.view.MotionEvent.ACTION_UP) return true;
            ImageView img = (ImageView) v;
            int vw = img.getWidth() - img.getPaddingLeft() - img.getPaddingRight();
            if (vw <= 0) return true;
            float fx = (ev.getX() - img.getPaddingLeft()) / vw;          // 0..1 di dalam strip
            // strip dimulai di tepi kiri hotbar (182 satuan GUI); tiap slot selebar 20 satuan dan dimulai dari x=1
            float guiX = fx * (stripWidthPx / (float) scale);
            int slot = (int) Math.floor((guiX - 1f) / 20f);
            if (slot < 0 || slot >= SLOTS) return true;
            int[] icon = sampleIcon(frame, scale, slot);
            if (countMask(icon) < MIN_MASK_PIXELS) {
                toast(act, "Slot itu kosong atau itemnya terlalu gelap untuk dikenali");
                return true;
            }
            if (saveTemplate(act, id, icon)) {
                toast(act, "Item disimpan (slot " + (slot + 1) + "). Tekan tombol lagi untuk memakainya.");
                dialog.dismiss();
            } else {
                toast(act, "Gagal menyimpan item");
            }
            return true;
        });
        dialog.setOnDismissListener(d -> frame.recycle());
        dialog.show();
    }

    private static Activity activity(Context c) {
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private static void toast(Context c, String msg) {
        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
    }
}
