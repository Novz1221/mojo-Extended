package git.artdeell.mojo.social.music;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/** Riwayat pencarian lagu, terbaru di atas, disimpan di perangkat. */
public final class MusicHistory {
    private static final String PREFS = "music_player", KEY = "history";
    private static final int MAX = 15;

    private final SharedPreferences prefs;

    public MusicHistory(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public List<String> list() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs.getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) { }
        return out;
    }

    public void add(String query) {
        if (query == null || query.trim().isEmpty()) return;
        String q = query.trim();
        List<String> l = list();
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).equalsIgnoreCase(q)) l.remove(i);
        l.add(0, q);
        while (l.size() > MAX) l.remove(l.size() - 1);
        save(l);
    }

    public void remove(String query) {
        List<String> l = list();
        l.remove(query);
        save(l);
    }

    public void clear() {
        save(new ArrayList<>());
    }

    private void save(List<String> l) {
        prefs.edit().putString(KEY, new JSONArray(l).toString()).apply();
    }
}
