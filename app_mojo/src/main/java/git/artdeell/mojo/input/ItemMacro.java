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
import android.widget.EditText;
import android.widget.ImageView;
import java.util.ArrayList;
import java.util.List;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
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
        File t = patternFile(c, id);
        if (t.exists()) //noinspection ResultOfMethodCallIgnored
            t.delete();
    }

    // ------------------------------------------------------------------ mode agent (Minecraft 26.3)

    private static File patternFile(Context c, String id) {
        return new File(new File(c.getFilesDir(), "item_macro"), id + ".txt");
    }

    private static String loadPattern(Context c, String id) {
        File f = patternFile(c, id);
        if (!f.isFile()) return null;
        try {
            String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim();
            return s.isEmpty() ? null : s;
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean savePattern(Context c, String id, String pattern) {
        File f = patternFile(c, id);
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return false;
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(pattern.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Jeda sebelum aksi lain di mapping dijalankan: agent butuh sedikit waktu untuk memilih slot. */
    public static long followDelayMs() {
        return ItemAgentLink.isActive() ? 60 : 10;
    }

    private static void triggerAgent(GameView view, String id) {
        Context ctx = view.getContext();
        String pattern = loadPattern(ctx, id);
        if (pattern == null) {
            learnFromAgent(view, id);
            return;
        }
        ItemAgentLink.select(pattern, true, (res, slot, itemId) -> {
            if ("ok".equals(res)) return;
            if ("none".equals(res)) askRelearnAgent(view, id, pattern);
            else toast(ctx, "Gagal memilih item (" + res + ")");
        });
    }

    private static void cycleAgent(GameView view, String[] ids, int start, CycleCallback cb) {
        int n = ids.length;
        int first = ((start % n) + n) % n;
        cycleStep(view, ids, first, 0, cb);
    }

    private static void cycleStep(GameView view, String[] ids, int first, int j, CycleCallback cb) {
        Context ctx = view.getContext();
        int n = ids.length;
        int k = (first + j) % n;
        String pattern = loadPattern(ctx, ids[k]);
        if (pattern == null) {
            toast(ctx, "Item " + (k + 1) + " dari " + n + " belum dipilih");
            learnFromAgent(view, ids[k]);
            return;
        }
        ItemAgentLink.select(pattern, true, (res, slot, itemId) -> {
            if ("ok".equals(res)) {
                if (cb != null) cb.onSelected(k);
            } else if (j + 1 < n) {
                cycleStep(view, ids, first, j + 1, cb);
            } else {
                askRelearnAgent(view, ids[first], loadPattern(ctx, ids[first]));
            }
        });
    }

    private static void askRelearnAgent(GameView view, String id, String pattern) {
        Activity act = activity(view.getContext());
        if (act == null || act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("Item tidak ditemukan")
                .setMessage("\"" + pattern + "\" tidak ada di hotbar maupun tas. Pilih item lain untuk tombol ini?")
                .setPositiveButton("Pilih ulang", (d, w) -> learnFromAgent(view, id))
                .setNegativeButton("Batal", null)
                .show();
    }

    /** Dialog daftar item yang sedang dibawa pemain (nama asli dari game); pilihannya disimpan untuk tombol ini. */
    private static void learnFromAgent(GameView view, String id) {
        Activity act = activity(view.getContext());
        if (act == null || act.isFinishing()) return;
        if (!ItemAgentLink.hasPlayer()) {
            toast(act, "Masuk ke dunia dulu supaya item bisa dibaca");
            return;
        }
        List<ItemAgentLink.Slot> all = ItemAgentLink.readSlots();
        List<ItemAgentLink.Slot> unique = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (ItemAgentLink.Slot s : all) {
            if (seen.contains(s.id)) continue;
            seen.add(s.id);
            unique.add(s);
        }
        CharSequence[] rows = new CharSequence[unique.size()];
        for (int i = 0; i < rows.length; i++) {
            ItemAgentLink.Slot s = unique.get(i);
            rows[i] = s.name + "  x" + s.count + (s.isHotbar() ? "  (hotbar " + (s.index + 1) + ")" : "  (tas)")
                    + "\n" + s.id;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setTitle("Pilih item untuk tombol ini")
                .setNeutralButton("Ketik nama", (d, w) -> typeName(act, id))
                .setNegativeButton("Batal", null);
        if (rows.length == 0) {
            b.setMessage("Tidak ada item di inventory. Kamu bisa mengetik nama item secara manual.");
        } else {
            b.setItems(rows, (d, which) -> {
                String picked = unique.get(which).id;
                if (savePattern(act, id, picked)) toast(act, "Item disimpan: " + picked);
                else toast(act, "Gagal menyimpan item");
            });
        }
        b.show();
    }

    private static void typeName(Activity act, String id) {
        EditText input = new EditText(act);
        input.setHint("minecraft:diamond_sword  atau  *sword");
        input.setSingleLine(true);
        new AlertDialog.Builder(act)
                .setTitle("Nama item")
                .setMessage("Id persis (minecraft:diamond_sword), atau awali dengan * untuk semua item yang namanya mengandung teks itu (mis. *sword).")
                .setView(input)
                .setPositiveButton("Simpan", (d, w) -> {
                    String t = input.getText().toString().trim();
                    if (t.isEmpty()) return;
                    if (savePattern(act, id, t)) toast(act, "Item disimpan: " + t);
                })
                .setNegativeButton("Batal", null)
                .show();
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

    /**
     * Foto layar game dalam resolusi GUI Minecraft (lebar/tinggi jendela dibagi GUI scale): satu piksel hasil
     * = satu piksel GUI, jadi kecil dan sangat cepat. Semua koordinat hotbar di bawah memakai skala 1.
     */
    private static void capture(GameView view, FrameCallback cb) {
        View v = view.getRenderView();
        int scale = guiScale();
        int w = (windowW(view) + scale - 1) / scale, h = (windowH(view) + scale - 1) / scale;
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

    /** Potongan area hotbar yang dibaca sekali (getPixels) supaya tidak memanggil getPixel ribuan kali. */
    private static final class Region {
        final int x, y, w, h;
        final int[] px;

        Region(Bitmap frame) {
            int fw = frame.getWidth(), fh = frame.getHeight();
            int left = Math.max(0, itemX(fw, 1, 0, -1) - 2);
            int right = Math.min(fw, itemX(fw, 1, SLOTS - 1, 1) + ICON + 2);
            int top = Math.max(0, itemY(fh, 1, -1) - 2);
            int bottom = Math.min(fh, itemY(fh, 1, 1) + ICON + 2);
            x = left;
            y = top;
            w = Math.max(0, right - left);
            h = Math.max(0, bottom - top);
            px = new int[Math.max(1, w * h)];
            if (w > 0 && h > 0) frame.getPixels(px, 0, w, x, y, w, h);
        }

        /** @return warna di (gx, gy) koordinat frame, atau 0 kalau di luar area. */
        int at(int gx, int gy) {
            int lx = gx - x, ly = gy - y;
            if (lx < 0 || ly < 0 || lx >= w || ly >= h) return 0;
            return px[ly * w + lx];
        }

        boolean has(int gx, int gy) {
            int lx = gx - x, ly = gy - y;
            return lx >= 0 && ly >= 0 && lx < w && ly < h;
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
    private static int[] sampleIcon(Bitmap frame, int slot) {
        int w = frame.getWidth(), h = frame.getHeight();
        Region r = new Region(frame);
        int[] out = new int[ICON * ICON];
        int x0 = itemX(w, 1, slot, 0), y0 = itemY(h, 1, 0);
        for (int ty = 0; ty < ICON; ty++) {
            for (int tx = 0; tx < ICON; tx++) {
                if (ty >= 13 || (ty >= 9 && tx >= 5)) continue;
                if (!r.has(x0 + tx, y0 + ty)) continue;
                int c = r.at(x0 + tx, y0 + ty);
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

    /** @return skor kecocokan 0..1 untuk slot [slot] (mencoba geseran 1 piksel GUI). */
    private static float score(Region r, int fw, int fh, int[] tpl, int slot) {
        float best = 0f;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int x0 = itemX(fw, 1, slot, dx), y0 = itemY(fh, 1, dy);
                int total = 0, ok = 0;
                for (int ty = 0; ty < ICON; ty++) {
                    for (int tx = 0; tx < ICON; tx++) {
                        int t = tpl[ty * ICON + tx];
                        if ((t >>> 24) == 0) continue;
                        total++;
                        if (!r.has(x0 + tx, y0 + ty)) continue;
                        int c = r.at(x0 + tx, y0 + ty);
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

    /** Slot terakhir yang cocok per id; dicek lebih dulu supaya pencarian biasanya cukup satu slot. */
    private static final Map<String, Integer> sLastSlot = new HashMap<>();

    private static int findSlot(Bitmap frame, String id, int[] tpl) {
        int fw = frame.getWidth(), fh = frame.getHeight();
        Region r = new Region(frame);
        Integer last;
        synchronized (sLastSlot) {
            last = sLastSlot.get(id);
        }
        if (last != null && score(r, fw, fh, tpl, last) >= MIN_SCORE + 0.15f) return last;
        int bestSlot = -1;
        float bestScore = 0f;
        for (int i = 0; i < SLOTS; i++) {
            float sc = score(r, fw, fh, tpl, i);
            if (sc > bestScore) {
                bestScore = sc;
                bestSlot = i;
            }
        }
        if (bestScore >= MIN_SCORE) {
            synchronized (sLastSlot) {
                sLastSlot.put(id, bestSlot);
            }
            return bestSlot;
        }
        return -1;
    }

    // ------------------------------------------------------------------ pemakaian

    /** Dipanggil saat aksi mapping "ITEM" dijalankan; [id] = id dasar tombol + nomor slot mapping. */
    public static void trigger(GameView view, String id) {
        if (view == null || id == null || id.isEmpty()) return;
        if (ItemAgentLink.isActive()) {
            triggerAgent(view, id);
            return;
        }
        Context ctx = view.getContext();
        int[] tpl = loadTemplate(ctx, id);
        capture(view, frame -> {
            if (frame == null) {
                toast(ctx, "Gagal memotret layar game");
                return;
            }
            if (tpl == null) {
                learn(view, id, frame);
                return;
            }
            int slot = findSlot(frame, id, tpl);
            frame.recycle();
            if (slot >= 0) {
                pressSlot(view, slot);
            } else {
                askRelearn(view, id);
            }
        });
    }

    public interface CycleCallback {
        void onSelected(int index);
    }

    /**
     * Tombol dengan 2+ aksi ITEM: tiap ditekan memilih item berikutnya yang ada di hotbar (bergantian).
     * [start] = urutan yang dicoba pertama; item yang tidak ada di hotbar dilewati. Item yang belum dipelajari
     * ditanyakan lebih dulu lewat dialog ketuk-item.
     */
    public static void triggerCycle(GameView view, String[] ids, int start, CycleCallback cb) {
        if (view == null || ids == null || ids.length == 0) return;
        if (ItemAgentLink.isActive()) {
            cycleAgent(view, ids, start, cb);
            return;
        }
        Context ctx = view.getContext();
        capture(view, frame -> {
            if (frame == null) {
                toast(ctx, "Gagal memotret layar game");
                return;
            }
            int n = ids.length;
            int first = ((start % n) + n) % n;
            for (int j = 0; j < n; j++) {
                int k = (first + j) % n;
                int[] tpl = loadTemplate(ctx, ids[k]);
                if (tpl == null) {
                    toast(ctx, "Item " + (k + 1) + " dari " + n + " belum diajari");
                    learn(view, ids[k], frame);
                    return;
                }
                int slot = findSlot(frame, ids[k], tpl);
                if (slot >= 0) {
                    frame.recycle();
                    pressSlot(view, slot);
                    if (cb != null) cb.onSelected(k);
                    return;
                }
            }
            frame.recycle();
            askRelearn(view, ids[first]);
        });
    }

    private static void pressSlot(GameView view, int slot) {
        int code = KeyEvent.KEYCODE_1 + slot;
        view.processKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        view.postDelayed(() -> view.processKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code)), 25);
    }

    private static void askRelearn(GameView view, String id) {
        Activity act = activity(view.getContext());
        if (act == null || act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("Item tidak ditemukan di hotbar")
                .setMessage("Pastikan item ada di hotbar dan HUD terlihat. Ajari ulang item untuk tombol ini?")
                .setPositiveButton("Ajari ulang", (d, w) -> capture(view, frame -> {
                    if (frame != null) learn(view, id, frame);
                }))
                .setNegativeButton("Batal", null)
                .show();
    }

    private static void learn(GameView view, String id, Bitmap frame) {
        Activity act = activity(view.getContext());
        if (act == null || act.isFinishing()) return;
        int w = frame.getWidth(), h = frame.getHeight();

        // potong strip hotbar (182 x 22 piksel GUI) untuk ditampilkan
        int stripX = itemX(w, 1, 0, 0) - 3;
        int stripY = itemY(h, 1, 0) - 3;
        int stripW = 182, stripH = 22;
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
        android.graphics.drawable.BitmapDrawable bd = new android.graphics.drawable.BitmapDrawable(act.getResources(), strip);
        bd.setFilterBitmap(false); // piksel tetap tajam saat diperbesar
        iv.setImageDrawable(bd);
        iv.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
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
            float guiX = fx * stripWidthPx;
            int slot = (int) Math.floor((guiX - 1f) / 20f);
            if (slot < 0 || slot >= SLOTS) return true;
            int[] icon = sampleIcon(frame, slot);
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
