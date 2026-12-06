package git.artdeell.mojo.input;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.Tools;

/**
 * Jembatan ke ItemAgent (java agent di dalam game Minecraft 26.3). Komunikasi lewat berkas di
 * {DIR_DATA}/item_agent: inventory.json (dari agent), cmd.txt (ke agent), ack.txt (jawaban agent).
 */
public final class ItemAgentLink {
    private static final long ALIVE_MS = 3000;
    private static final long ACK_TIMEOUT_MS = 700;
    private static final AtomicLong sCounter = new AtomicLong();

    private ItemAgentLink() { }

    public static final class Slot {
        public final int index;
        public final String id, name;
        public final int count;

        Slot(int index, String id, String name, int count) {
            this.index = index;
            this.id = id;
            this.name = name;
            this.count = count;
        }

        public boolean isHotbar() {
            return index < 9;
        }
    }

    public interface Result {
        /** result: ok | none | noplayer | swapfail | err:... | timeout. Dipanggil di thread UI. */
        void onResult(String result, int slot, String id);
    }

    public static File dir() {
        return new File(Tools.DIR_DATA, "item_agent");
    }

    @Nullable
    private static JSONObject snapshot() {
        try {
            File f = new File(dir(), "inventory.json");
            if (!f.isFile()) return null;
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /** Agent hidup kalau inventory.json diperbarui dalam 3 detik terakhir. */
    public static boolean isActive() {
        JSONObject s = snapshot();
        return s != null && System.currentTimeMillis() - s.optLong("t", 0) < ALIVE_MS;
    }

    /** @return true kalau agent hidup dan pemain sedang berada di dunia. */
    public static boolean hasPlayer() {
        JSONObject s = snapshot();
        return s != null && s.optBoolean("player", false)
                && System.currentTimeMillis() - s.optLong("t", 0) < ALIVE_MS;
    }

    public static List<Slot> readSlots() {
        List<Slot> out = new ArrayList<>();
        JSONObject s = snapshot();
        if (s == null) return out;
        JSONArray a = s.optJSONArray("slots");
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            out.add(new Slot(o.optInt("i"), o.optString("id"), o.optString("name"), o.optInt("n", 1)));
        }
        return out;
    }

    /** Minta agent memilih item yang cocok dengan [pattern] (id persis, atau "*teks"). Asinkron. */
    public static void select(String pattern, boolean allowInventory, Result cb) {
        final String clean = pattern.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
        final long seq = System.currentTimeMillis() * 100 + (sCounter.incrementAndGet() % 100);
        MojoApplication.sExecutorService.execute(() -> {
            String result = "timeout";
            int slot = -1;
            String id = "";
            try {
                File dir = dir();
                File tmp = new File(dir, "cmd.tmp");
                try (FileOutputStream os = new FileOutputStream(tmp)) {
                    os.write((seq + "\tselect\t" + (allowInventory ? "1" : "0") + "\t" + clean).getBytes(StandardCharsets.UTF_8));
                }
                if (!tmp.renameTo(new File(dir, "cmd.txt"))) throw new java.io.IOException("rename");
                File ack = new File(dir, "ack.txt");
                long end = System.currentTimeMillis() + ACK_TIMEOUT_MS;
                while (System.currentTimeMillis() < end) {
                    if (ack.isFile()) {
                        String line = new String(Files.readAllBytes(ack.toPath()), StandardCharsets.UTF_8).trim();
                        String[] p = line.split("\t", 4);
                        if (p.length >= 3 && p[0].equals(String.valueOf(seq))) {
                            result = p[1];
                            slot = parseInt(p[2]);
                            id = p.length > 3 ? p[3] : "";
                            break;
                        }
                    }
                    Thread.sleep(4);
                }
            } catch (Exception e) {
                result = "err:" + e.getClass().getSimpleName();
            }
            final String r = result, i = id;
            final int s = slot;
            Tools.runOnUiThread(() -> cb.onResult(r, s, i));
        });
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
