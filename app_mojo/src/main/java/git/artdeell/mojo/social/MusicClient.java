package git.artdeell.mojo.social;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Server musik yang sama dengan Muzza: YouTube Music (innertube).
 * Muzza memakai library innertubex (Kotlin); di sini versi Java ringan yang memanggil endpoint yang sama:
 * /search untuk mencari lagu dan /player untuk mengambil URL audio.
 * Semua method memblokir, panggil dari thread background.
 */
public final class MusicClient {
    public static final class Song {
        public String id, title, artist, thumb;
        public long durationMs;
    }

    private static final String BASE = "https://music.youtube.com/youtubei/v1/";
    private static final String KEY = "AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX30";
    // filter pencarian "Songs"
    private static final String SONGS_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D";
    public static final String STREAM_UA = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";

    private MusicClient() { }

    private static String post(String endpoint, JSONObject body, String ua, String origin) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + endpoint + "?prettyPrint=false&key=" + KEY).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(12000);
        c.setReadTimeout(15000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("User-Agent", ua);
        c.setRequestProperty("Origin", origin);
        c.setRequestProperty("X-Goog-Api-Format-Version", "1");
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.toString().getBytes("UTF-8"));
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) throw new Exception("HTTP " + code);
        if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        if (code >= 400) throw new Exception("HTTP " + code);
        return bo.toString("UTF-8");
    }

    public static List<Song> search(String query) throws Exception {
        JSONObject client = new JSONObject()
                .put("clientName", "WEB_REMIX").put("clientVersion", "1.20250101.01.00")
                .put("hl", "en").put("gl", "US");
        JSONObject body = new JSONObject()
                .put("context", new JSONObject().put("client", client))
                .put("query", query).put("params", java.net.URLDecoder.decode(SONGS_PARAMS, "UTF-8"));
        String json = post("search", body,
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0", "https://music.youtube.com");
        List<Song> out = new ArrayList<>();
        collect(new JSONObject(json), out);
        return out;
    }

    private static void collect(Object node, List<Song> out) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject r = o.optJSONObject("musicResponsiveListItemRenderer");
            if (r != null) {
                Song s = parse(r);
                if (s != null) out.add(s);
                return;
            }
            JSONArray names = o.names();
            if (names == null) return;
            for (int i = 0; i < names.length(); i++) collect(o.opt(names.optString(i)), out);
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collect(a.opt(i), out);
        }
    }

    private static Song parse(JSONObject r) {
        try {
            String id = null;
            JSONObject pl = r.optJSONObject("playlistItemData");
            if (pl != null) id = pl.optString("videoId", null);
            if (id == null || id.isEmpty()) return null;
            JSONArray cols = r.optJSONArray("flexColumns");
            if (cols == null) return null;
            Song s = new Song();
            s.id = id;
            s.title = runsText(cols.optJSONObject(0));
            JSONArray runs = runs(cols.optJSONObject(1));
            StringBuilder artist = new StringBuilder();
            long dur = 0;
            if (runs != null) {
                // format: "Artis • Album • 3:45"; ambil artis dan durasi
                int sep = 0;
                for (int i = 0; i < runs.length(); i++) {
                    String t = runs.getJSONObject(i).optString("text");
                    if (" • ".equals(t) || "•".equals(t.trim())) { sep++; continue; }
                    if (sep == 0) artist.append(t);
                    else if (t.matches("\\d+(:\\d+)+")) dur = parseDur(t);
                }
            }
            s.artist = artist.length() == 0 ? "-" : artist.toString();
            s.durationMs = dur;
            JSONArray th = r.optJSONObject("thumbnail") == null ? null
                    : r.getJSONObject("thumbnail").optJSONObject("musicThumbnailRenderer") == null ? null
                    : r.getJSONObject("thumbnail").getJSONObject("musicThumbnailRenderer")
                    .optJSONObject("thumbnail").optJSONArray("thumbnails");
            if (th != null && th.length() > 0) s.thumb = th.getJSONObject(th.length() - 1).optString("url");
            return s.title == null || s.title.isEmpty() ? null : s;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONArray runs(JSONObject col) {
        if (col == null) return null;
        JSONObject f = col.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
        if (f == null) return null;
        JSONObject t = f.optJSONObject("text");
        return t == null ? null : t.optJSONArray("runs");
    }

    private static String runsText(JSONObject col) {
        JSONArray r = runs(col);
        if (r == null || r.length() == 0) return "";
        return r.optJSONObject(0).optString("text");
    }

    private static long parseDur(String t) {
        String[] p = t.split(":");
        long s = 0;
        for (String x : p) s = s * 60 + Long.parseLong(x);
        return s * 1000;
    }

    /** Mengambil URL audio langsung (klien ANDROID_VR, tidak perlu cipher). Mengembalikan null kalau gagal. */
    public static String streamUrl(String videoId) throws Exception {
        JSONObject client = new JSONObject()
                .put("clientName", "ANDROID_VR").put("clientVersion", "1.61.48")
                .put("deviceMake", "Oculus").put("deviceModel", "Quest 3")
                .put("androidSdkVersion", 32).put("osName", "Android").put("osVersion", "12L")
                .put("hl", "en").put("gl", "US");
        JSONObject body = new JSONObject()
                .put("context", new JSONObject().put("client", client))
                .put("videoId", videoId).put("contentCheckOk", true).put("racyCheckOk", true);
        String json = post("player", body, STREAM_UA, "https://www.youtube.com");
        JSONObject root = new JSONObject(json);
        JSONObject sd = root.optJSONObject("streamingData");
        if (sd == null) return null;
        JSONArray fm = sd.optJSONArray("adaptiveFormats");
        if (fm == null) return null;
        String best = null;
        int bestScore = -1;
        for (int i = 0; i < fm.length(); i++) {
            JSONObject f = fm.getJSONObject(i);
            String mime = f.optString("mimeType");
            String url = f.optString("url", "");
            if (!mime.startsWith("audio/") || url.isEmpty()) continue;
            // m4a paling aman diputar MediaPlayer; bitrate lebih tinggi lebih baik
            int score = (mime.contains("mp4") ? 100000000 : 0) + f.optInt("bitrate");
            if (score > bestScore) {
                bestScore = score;
                best = url;
            }
        }
        return best;
    }
}
