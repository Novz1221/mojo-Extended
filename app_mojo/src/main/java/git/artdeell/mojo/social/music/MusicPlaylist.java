package git.artdeell.mojo.social.music;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Playlist lagu buatan pengguna, disimpan di perangkat (urutan sesuai waktu ditambahkan). */
public final class MusicPlaylist {
    private static final String PREFS = "music_player", KEY = "playlist";
    private static final int MAX = 200;

    private final SharedPreferences prefs;

    public MusicPlaylist(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public List<MusicTrack> list() {
        List<MusicTrack> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs.getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new MusicTrack(o.getString("id"), o.optString("title"), o.optString("artist"),
                        o.optString("thumb"), o.optString("duration")));
            }
        } catch (Exception ignored) { }
        return out;
    }

    public boolean contains(String id) {
        for (MusicTrack t : list()) if (t.id.equals(id)) return true;
        return false;
    }

    /** @return true kalau lagu ditambahkan, false kalau sudah ada atau playlist penuh. */
    public boolean add(MusicTrack t) {
        if (t == null || t.id == null || t.id.isEmpty()) return false;
        List<MusicTrack> l = list();
        if (l.size() >= MAX) return false;
        for (MusicTrack x : l) if (x.id.equals(t.id)) return false;
        l.add(t);
        save(l);
        return true;
    }

    public void remove(String id) {
        List<MusicTrack> l = list();
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).id.equals(id)) l.remove(i);
        save(l);
    }

    private void save(List<MusicTrack> l) {
        JSONArray a = new JSONArray();
        try {
            for (MusicTrack t : l) {
                JSONObject o = new JSONObject();
                o.put("id", t.id);
                o.put("title", t.title);
                o.put("artist", t.artist);
                o.put("thumb", t.thumb);
                o.put("duration", t.duration);
                a.put(o);
            }
        } catch (Exception ignored) { }
        prefs.edit().putString(KEY, a.toString()).apply();
    }
}
