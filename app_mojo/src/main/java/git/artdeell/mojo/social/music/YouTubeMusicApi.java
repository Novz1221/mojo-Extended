package git.artdeell.mojo.social.music;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Klien kecil untuk YouTube Music: cari lagu dan ambil URL audio.
 *
 * Memakai API InnerTube yang tidak resmi (sama dengan yang dipakai Muzza). Google bisa mengubahnya
 * kapan saja; kalau pencarian atau pemutaran mendadak gagal, perbarui nilai di blok KONFIGURASI.
 * Pemutaran memakai klien Android VR / iOS yang memberi URL langsung tanpa token PO.
 */
public final class YouTubeMusicApi {
    // ============================== KONFIGURASI (perbarui di sini kalau YouTube berubah) ==============================
    private static final String SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false";
    // Muzza memanggil /player lewat host music.youtube.com (bukan youtubei.googleapis.com) dengan header klien
    private static final String PLAYER_URL = "https://music.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final String SW_JS_DATA_URL = "https://music.youtube.com/sw.js_data";
    private static final String ORIGIN_MUSIC = "https://music.youtube.com";
    /** Nilai header X-YouTube-Client-Name (clientId) tiap klien, seperti di Muzza. */
    private static final String ID_WEB_REMIX = "67", ID_VR = "28", ID_IOS = "5";
    /** Filter "Lagu" (sama dengan YouTube.SearchFilter.FILTER_SONG di Muzza). */
    private static final String FILTER_SONG = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D";
    private static final String WEB_REMIX_VERSION = "1.20250310.01.00";
    private static final String WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";

    /** Versi klien Android VR yang dicoba berurutan (YouTube kadang menolak versi lama). */
    private static final String[] VR_VERSIONS = {"1.65.10", "1.61.48", "1.60.19"};
    private static final String VR_UA_FMT = "com.google.android.apps.youtube.vr.oculus/%s"
            + " (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
    private static final String IOS_VERSION = "20.10.4";
    private static final String IOS_UA = "com.google.ios.youtube/" + IOS_VERSION
            + " (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
    // ==================================================================================================================

    private static final Pattern DURATION = Pattern.compile("^\\d{1,2}(:\\d{2}){1,2}$");
    private static final int TIMEOUT_MS = 12000;
    /** Ukuran potongan unduhan, sama dengan CHUNK_LENGTH di MusicService Muzza (512 KB). */
    private static final long CHUNK_BYTES = 512L * 1024;
    private static final Pattern VISITOR_PREFIX = Pattern.compile("^Cg[ts]");
    private static final String CPN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    private static final java.security.SecureRandom RNG = new java.security.SecureRandom();

    /** URL audio yang siap diputar beserta User-Agent yang wajib dikirim ke server. */
    public static final class Stream {
        public final String url;
        public final String userAgent;
        /** Ukuran file dalam byte, 0 kalau tidak diketahui. */
        public final long length;
        /** Header tambahan dari innertubex (kosong untuk jalur VR lama). */
        final java.util.Map<String, String> headers;
        /** Ukuran potongan unduhan; 0 = pakai bawaan. */
        final long chunk;

        Stream(String url, String userAgent, long length) {
            this(url, userAgent, length, null, 0);
        }

        Stream(String url, String userAgent, long length, java.util.Map<String, String> headers, long chunk) {
            this.url = url;
            this.userAgent = userAgent;
            this.length = length;
            this.headers = headers;
            this.chunk = chunk;
        }

        /** Salinan dengan parameter pot (PO token) di URL. */
        Stream withPot(String pot) {
            if (pot == null) return this;
            String enc;
            try {
                enc = java.net.URLEncoder.encode(pot, "UTF-8");
            } catch (java.io.UnsupportedEncodingException e) {
                enc = pot;
            }
            return new Stream(url + (url.contains("?") ? "&" : "?") + "pot=" + enc, userAgent, length, headers, chunk);
        }
    }

    private YouTubeMusicApi() {}

    /**
     * ID pengunjung dari YouTube (didapat dari respons pertama). Tanpa ini permintaan pemutaran dianggap
     * "dingin" dan sering ditolak dengan "Sign in to confirm you're not a bot".
     */
    private static volatile String visitorData;
    private static final Pattern VISITOR = Pattern.compile("\"visitorData\"\\s*:\\s*\"([^\"]+)\"");

    private static void ensureVisitorData() {
        if (visitorData != null) return;
        // Cara Muzza (YouTube.visitorData): ambil dari music.youtube.com/sw.js_data
        try {
            String raw = get(SW_JS_DATA_URL);
            String json = raw.substring(raw.startsWith(")]}'") ? 4 : 0).trim();
            String found = findVisitor(new JSONArray(json));
            if (found != null) {
                visitorData = found;
                return;
            }
        } catch (IOException | JSONException | RuntimeException ignored) { }
        try {
            search("a"); // cadangan: respons pencarian memuat visitorData
        } catch (IOException ignored) { }
    }

    /** Cari string yang berawalan Cgt / Cgs di dalam sw.js_data (struktur bersarang). */
    private static String findVisitor(Object node) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String r = findVisitor(a.opt(i));
                if (r != null) return r;
            }
        } else if (node instanceof String) {
            String str = (String) node;
            if (VISITOR_PREFIX.matcher(str).find() && str.length() > 10) return str;
        }
        return null;
    }

    /** ID acak untuk parameter cpn di URL audio; innertubex di Muzza juga menambahkannya. */
    private static String newCpn() {
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < 16; i++) sb.append(CPN_ALPHABET.charAt(RNG.nextInt(CPN_ALPHABET.length())));
        return sb.toString();
    }

    // ------------------------------------------------------------------ pencarian

    public static List<MusicTrack> search(String query) throws IOException {
        try {
            JSONObject client = new JSONObject()
                    .put("clientName", "WEB_REMIX")
                    .put("clientVersion", WEB_REMIX_VERSION)
                    .put("hl", "en")
                    .put("gl", "US");
            JSONObject body = new JSONObject()
                    .put("context", new JSONObject().put("client", client))
                    .put("query", query)
                    .put("params", FILTER_SONG);
            String json = post(SEARCH_URL, body.toString(), WEB_UA, ORIGIN_MUSIC, ID_WEB_REMIX, WEB_REMIX_VERSION);
            List<JSONObject> items = new ArrayList<>();
            collect(new JSONObject(json), "musicResponsiveListItemRenderer", items);
            List<MusicTrack> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (JSONObject item : items) {
                MusicTrack t = parseItem(item);
                if (t != null && seen.add(t.id)) out.add(t);
            }
            return out;
        } catch (JSONException e) {
            throw new IOException("Respons pencarian tidak dikenali", e);
        }
    }

    /** Cari semua objek dengan key tertentu di mana pun posisinya, supaya tahan perubahan susunan JSON. */
    private static void collect(Object node, String key, List<JSONObject> out) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = o.opt(k);
                if (k.equals(key) && v instanceof JSONObject) out.add((JSONObject) v);
                else collect(v, key, out);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collect(a.opt(i), key, out);
        }
    }

    private static MusicTrack parseItem(JSONObject item) {
        String id = item.optJSONObject("playlistItemData") != null
                ? item.optJSONObject("playlistItemData").optString("videoId", "") : "";
        if (id.isEmpty()) {
            List<JSONObject> watch = new ArrayList<>();
            collect(item, "watchEndpoint", watch);
            for (JSONObject w : watch) {
                String v = w.optString("videoId", "");
                if (!v.isEmpty()) {
                    id = v;
                    break;
                }
            }
        }
        if (id.isEmpty()) return null;

        JSONArray columns = item.optJSONArray("flexColumns");
        if (columns == null || columns.length() == 0) return null;
        String title = joinRuns(runs(columns.optJSONObject(0)), false);
        if (title.isEmpty()) return null;

        String artist = "", duration = "";
        if (columns.length() > 1) {
            JSONArray runs = runs(columns.optJSONObject(1));
            List<String> artists = new ArrayList<>();
            List<String> plain = new ArrayList<>();
            for (int i = 0; runs != null && i < runs.length(); i++) {
                JSONObject run = runs.optJSONObject(i);
                if (run == null) continue;
                String text = run.optString("text", "").trim();
                if (text.isEmpty() || text.equals("•")) continue;
                if (DURATION.matcher(text).matches()) {
                    duration = text;
                    continue;
                }
                plain.add(text);
                String page = pageType(run);
                if (page.contains("ARTIST")) artists.add(text);
            }
            if (!artists.isEmpty()) artist = join(artists);
            else if (plain.size() > 1) artist = plain.get(1);
            else if (!plain.isEmpty()) artist = plain.get(0);
        }
        return new MusicTrack(id, title, artist, thumbnail(item), duration);
    }

    private static JSONArray runs(JSONObject column) {
        if (column == null) return null;
        JSONObject r = column.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
        if (r == null) return null;
        JSONObject text = r.optJSONObject("text");
        return text == null ? null : text.optJSONArray("runs");
    }

    private static String joinRuns(JSONArray runs, boolean all) {
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run == null) continue;
            sb.append(run.optString("text", ""));
            if (!all) break;
        }
        return sb.toString().trim();
    }

    private static String pageType(JSONObject run) {
        JSONObject nav = run.optJSONObject("navigationEndpoint");
        JSONObject browse = nav == null ? null : nav.optJSONObject("browseEndpoint");
        JSONObject cfg = browse == null ? null : browse.optJSONObject("browseEndpointContextSupportedConfigs");
        JSONObject music = cfg == null ? null : cfg.optJSONObject("browseEndpointContextMusicConfig");
        return music == null ? "" : music.optString("pageType", "");
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(p);
        }
        return sb.toString();
    }

    private static String thumbnail(JSONObject item) {
        JSONObject t = item.optJSONObject("thumbnail");
        JSONObject r = t == null ? null : t.optJSONObject("musicThumbnailRenderer");
        JSONObject inner = r == null ? null : r.optJSONObject("thumbnail");
        JSONArray list = inner == null ? null : inner.optJSONArray("thumbnails");
        if (list == null || list.length() == 0) return "";
        JSONObject last = list.optJSONObject(list.length() - 1);
        return last == null ? "" : last.optString("url", "");
    }

    /** Ubah ukuran thumbnail googleusercontent (=w60-h60-...) ke ukuran yang diminta. */
    public static String resize(String url, int px) {
        if (url == null || url.isEmpty()) return "";
        return url.replaceAll("=w\\d+-h\\d+", "=w" + px + "-h" + px);
    }

    // ------------------------------------------------------------------ pemutaran

    /** Jumlah klien yang dicoba: VR (tiap versi) lalu iOS. */
    private static final int CLIENT_COUNT = VR_VERSIONS.length + 1;

    private static String clientLabel(int variant) {
        return variant < VR_VERSIONS.length ? "VR " + VR_VERSIONS[variant] : "iOS";
    }

    /** Ambil URL audio dari klien pertama yang berhasil. */
    public static Stream resolve(String videoId) throws IOException {
        IOException last = null;
        for (int v = 0; v < CLIENT_COUNT; v++) {
            try {
                Stream s = resolveWith(videoId, v, null);
                if (s != null) return s;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("Lagu ini tidak bisa diputar");
    }

    private static String cachedPotVisitor, cachedPot;

    /**
     * Ambil lalu unduh audio ke [target]. Mencetak PO token lewat WebView (BotGuard), lalu tiap klien
     * dicoba dengan token terikat ID video, token terikat visitorData, dan terakhir tanpa token.
     * Pesan error akhir memuat alasan tiap percobaan.
     */
    public static void fetchAudio(android.content.Context ctx, String videoId, java.io.File target,
                                  StageCallback stage) throws IOException {
        StringBuilder reasons = new StringBuilder();
        // Tahap 1: mesin Muzza (innertubex). Kalau unduhan ditolak (403 dsb), klien itu dilewati lalu
        // konfigurasi cipher dimuat ulang dan klien berikutnya dicoba, seperti InnerTubeXPlayer di Muzza.
        for (int attempt = 0; attempt < 3; attempt++) {
            InnerTubeBridge.Resolved r = null;
            try {
                if (stage != null) stage.onStage("Mengambil tautan lagu (Muzza)…");
                r = InnerTubeBridge.resolve(ctx, videoId);
                if (stage != null) stage.onStage("Mengunduh lagu (" + r.client + ")…");
                String ua = r.headers.get("User-Agent");
                if (ua == null) ua = r.headers.get("user-agent");
                Stream ms = new Stream(r.url, ua != null ? ua : WEB_UA, r.length, r.headers, r.useChunks ? r.chunkBytes : 0);
                download(ms, target);
                return;
            } catch (Throwable e) {
                String m = e.getMessage();
                reasons.append("Muzza").append(attempt + 1).append(": ")
                        .append(m != null ? m : e.getClass().getSimpleName()).append(". ");
                if (r == null) break; // tidak ada stream sama sekali, mengulang tidak membantu
                InnerTubeBridge.markClientFailed(videoId, r.client);
                InnerTubeBridge.refreshAfterRejection(ctx);
            }
        }
        String visitorPot = null, videoPot = null;
        try {
            ensureVisitorData();
            if (visitorData != null) {
                if (stage != null) stage.onStage("Menyiapkan token PO (bisa 5-15 detik)…");
                synchronized (YouTubeMusicApi.class) {
                    if (!visitorData.equals(cachedPotVisitor)) {
                        cachedPot = PoTokenProvider.mint(ctx, visitorData);
                        cachedPotVisitor = visitorData;
                    }
                    visitorPot = cachedPot;
                }
                videoPot = PoTokenProvider.mint(ctx, videoId);
            } else {
                reasons.append("PO token: visitorData tidak ada. ");
            }
        } catch (IOException e) {
            reasons.append("PO token: ").append(e.getMessage()).append(". ");
        }
        for (int v = 0; v < CLIENT_COUNT; v++) {
            String label = clientLabel(v);
            try {
                if (stage != null) stage.onStage("Mengambil tautan lagu (" + label + ")…");
                Stream s = resolveWith(videoId, v, visitorPot);
                if (s == null) {
                    reasons.append(label).append(": tidak ada format audio. ");
                    continue;
                }
                String[] pots = {null, videoPot, visitorPot};
                String[] names = {"tanpa pot", "pot video", "pot visitor"};
                for (int i = 0; i < pots.length; i++) {
                    if (pots[i] == null && i > 0) continue;
                    if (stage != null) stage.onStage("Mengunduh lagu (" + label + ", " + names[i] + ")…");
                    try {
                        download(s.withPot(pots[i]), target);
                        return;
                    } catch (IOException e) {
                        reasons.append(label).append('/').append(names[i]).append(": ").append(e.getMessage()).append(". ");
                    }
                }
            } catch (IOException e) {
                reasons.append(label).append(": ").append(e.getMessage()).append(". ");
            }
        }
        throw new IOException(reasons.toString().trim());
    }

    public interface StageCallback {
        void onStage(String text);
    }

    private static Stream resolveWith(String videoId, int variant, String sessionPot) throws IOException {
        try {
            boolean vr = variant < VR_VERSIONS.length;
            ensureVisitorData();
            JSONObject client = new JSONObject().put("hl", "en").put("gl", "US");
            if (visitorData != null) client.put("visitorData", visitorData);
            String ua, clientId, clientVersion;
            if (vr) {
                String ver = VR_VERSIONS[variant];
                client.put("clientName", "ANDROID_VR").put("clientVersion", ver)
                        .put("deviceMake", "Oculus").put("deviceModel", "Quest 3")
                        .put("osName", "Android").put("osVersion", "12L").put("androidSdkVersion", 32);
                ua = String.format(VR_UA_FMT, ver);
                clientId = ID_VR;
                clientVersion = ver;
            } else {
                client.put("clientName", "IOS").put("clientVersion", IOS_VERSION)
                        .put("deviceMake", "Apple").put("deviceModel", "iPhone16,2")
                        .put("osName", "iPhone").put("osVersion", "18.3.2.22D82");
                ua = IOS_UA;
                clientId = ID_IOS;
                clientVersion = IOS_VERSION;
            }
            JSONObject body = new JSONObject()
                    .put("context", new JSONObject().put("client", client))
                    .put("videoId", videoId)
                    .put("contentCheckOk", true)
                    .put("racyCheckOk", true);
            if (sessionPot != null) {
                body.put("serviceIntegrityDimensions", new JSONObject().put("poToken", sessionPot));
            }
            JSONObject res = new JSONObject(post(PLAYER_URL, body.toString(), ua, null, clientId, clientVersion));
            JSONObject status = res.optJSONObject("playabilityStatus");
            if (status != null && !"OK".equals(status.optString("status"))) {
                String reason = status.optString("reason", status.optString("status"));
                throw new IOException("Tidak bisa diputar: " + reason);
            }
            JSONObject data = res.optJSONObject("streamingData");
            JSONArray formats = data == null ? null : data.optJSONArray("adaptiveFormats");
            if (formats == null) return null;
            String best = null;
            long bestLength = 0;
            int bestRate = -1;
            for (int i = 0; i < formats.length(); i++) {
                JSONObject f = formats.optJSONObject(i);
                if (f == null) continue;
                String mime = f.optString("mimeType", "");
                String url = f.optString("url", "");
                // m4a (AAC) paling aman untuk MediaPlayer bawaan Android
                if (url.isEmpty() || !mime.startsWith("audio/mp4")) continue;
                int rate = f.optInt("bitrate", 0);
                if (rate > bestRate) {
                    bestRate = rate;
                    best = url;
                    bestLength = f.optLong("contentLength", 0);
                }
            }
            if (best == null) return null;
            best += (best.contains("?") ? "&" : "?") + "cpn=" + newCpn();
            return new Stream(best, ua, bestLength);
        } catch (JSONException e) {
            throw new IOException("Respons pemutaran tidak dikenali", e);
        }
    }

    /**
     * Unduh audio ke [target]. Mengikuti Muzza: potongan 512 KB dengan header Range yang dibatasi
     * (seperti ExoPlayer di MusicService), tanpa gzip. Kalau server menolak, tiap potongan dicoba
     * dengan tiga cara (hanya header, rentang di URL + header, hanya URL). Satu permintaan penuh
     * dengan range=0-<ukuran> hanya dipakai sebagai upaya terakhir.
     */
    public static void download(Stream s, java.io.File target) throws IOException {
        java.io.File dir = target.getParentFile();
        if (dir != null) dir.mkdirs();
        java.io.File part = new java.io.File(target.getPath() + ".part");
        final long chunk = s.chunk > 0 ? s.chunk : CHUNK_BYTES;
        long pos = 0;
        long total = s.length;
        final String who = s.headers != null ? "Muzza" : s.userAgent.contains("vr") ? "VR" : "iOS";
        String lastProblem = "";
        try (OutputStream out = new java.io.FileOutputStream(part)) {
            byte[] buf = new byte[16384];
            int fails = 0; // percobaan beruntun tanpa kemajuan
            while (total <= 0 || pos < total) {
                long end = pos + chunk - 1;
                if (total > 0 && end >= total) end = total - 1;
                int mode = fails % 3; // 0 = header saja (cara Muzza), 1 = URL + header, 2 = URL saja
                String url = s.url;
                if (mode != 0) url += (url.contains("?") ? "&" : "?") + "range=" + pos + "-" + end;
                HttpURLConnection c = open(url, s);
                long got = 0;
                try {
                    if (mode != 2) c.setRequestProperty("Range", "bytes=" + pos + "-" + end);
                    int code = c.getResponseCode();
                    if (code == 416 && pos == 0) {
                        c.disconnect();
                        pos = downloadWhole(s, out, buf);
                        break;
                    }
                    if (code == 416 && total <= 0) break; // tanpa ukuran: 416 = sudah sampai akhir
                    if (code / 100 != 2) {
                        lastProblem = who + ": HTTP " + code + " di " + pos / 1024 + " KB (mode " + mode + ")";
                    } else if (mode == 0 && code == 200 && pos > 0) {
                        lastProblem = "server mengabaikan rentang di " + pos / 1024 + " KB"; // jangan tempel dari awal lagi
                    } else {
                        try (InputStream in = c.getInputStream()) {
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                out.write(buf, 0, n);
                                got += n;
                            }
                        } catch (IOException e) {
                            lastProblem = "koneksi putus di " + (pos + got) / 1024 + " KB";
                        }
                    }
                } catch (IOException e) {
                    lastProblem = "koneksi gagal di " + pos / 1024 + " KB";
                } finally {
                    c.disconnect();
                }
                if (got > 0) {
                    pos += got;
                    fails = 0;
                    if (total <= 0 && got < chunk) break;
                } else {
                    if (total <= 0) break;
                    if (++fails >= 6) break; // dua putaran penuh tiga cara tanpa hasil
                }
            }
        } catch (IOException e) {
            part.delete();
            throw e;
        }
        boolean complete = pos > 0 && (s.length <= 0 || pos >= s.length);
        if (!complete) {
            // upaya terakhir: satu permintaan penuh lewat parameter range=0-<ukuran>
            String wholeProblem;
            try {
                long got = downloadRangeParam(s, part);
                if (got > 0 && (total <= 0 || got >= total)) {
                    if (!part.renameTo(target)) throw new IOException("Gagal menyimpan audio");
                    return;
                }
                wholeProblem = "satu permintaan hanya dapat " + got / 1024 + " KB";
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().startsWith("Gagal menyimpan")) throw e;
                wholeProblem = "satu permintaan: " + e.getMessage();
            }
            part.delete();
            if (pos == 0) throw new IOException("kosong; " + lastProblem + "; " + wholeProblem);
            throw new IOException("terpotong " + pos / 1024 + "/" + s.length / 1024 + " KB; "
                    + lastProblem + "; " + wholeProblem);
        }
        if (!part.renameTo(target)) throw new IOException("Gagal menyimpan audio");
    }

    /** Buka koneksi unduh audio: User-Agent klien dan tanpa gzip (ExoPlayer di Muzza juga memakai identity). */
    private static HttpURLConnection open(String url, String userAgent) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setRequestProperty("User-Agent", userAgent);
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }

    private static HttpURLConnection open(String url, Stream s) throws IOException {
        HttpURLConnection c = open(url, s.userAgent);
        if (s.headers != null) {
            for (java.util.Map.Entry<String, String> h : s.headers.entrySet()) {
                String k = h.getKey();
                if (k == null || h.getValue() == null) continue;
                if (k.equalsIgnoreCase("Range") || k.equalsIgnoreCase("Accept-Encoding")) continue;
                c.setRequestProperty(k, h.getValue());
            }
        }
        return c;
    }

    /** Unduh seluruh file dengan satu permintaan: URL + &range=0-<ukuran>, tanpa header Range. */
    private static long downloadRangeParam(Stream s, java.io.File part) throws IOException {
        long end = s.length > 0 ? s.length : 10_000_000L;
        String url = s.url + (s.url.contains("?") ? "&" : "?") + "range=0-" + end;
        HttpURLConnection c = open(url, s);
        long got = 0;
        try {
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream();
                 OutputStream out = new java.io.FileOutputStream(part)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                }
            } catch (IOException e) {
                throw new IOException("putus di " + got / 1024 + " KB");
            }
            return got;
        } finally {
            c.disconnect();
        }
    }

    private static long downloadWhole(Stream s, OutputStream out, byte[] buf) throws IOException {
        HttpURLConnection c = open(s.url, s);
        try {
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new IOException("Server audio menjawab HTTP " + code + " (tanpa rentang)");
            long got = 0;
            try (InputStream in = c.getInputStream()) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                }
            }
            return got;
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------------ HTTP

    /** GET biasa (dipakai untuk sw.js_data). */
    private static String get(String address) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        try {
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", WEB_UA);
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IOException("Server menjawab HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    /**
     * POST ke InnerTube dengan header yang sama seperti InnerTube.ytClient() di Muzza:
     * X-YouTube-Client-Name/Version, X-Origin dan Referer music.youtube.com.
     */
    private static String post(String address, String body, String userAgent, String origin,
                               String clientId, String clientVersion) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", userAgent);
            conn.setRequestProperty("X-Goog-Api-Format-Version", "1");
            conn.setRequestProperty("X-YouTube-Client-Name", clientId);
            conn.setRequestProperty("X-YouTube-Client-Version", clientVersion);
            conn.setRequestProperty("X-Origin", ORIGIN_MUSIC);
            conn.setRequestProperty("Referer", ORIGIN_MUSIC + "/");
            String vd = visitorData;
            if (vd != null) conn.setRequestProperty("X-Goog-Visitor-Id", vd);
            if (origin != null) conn.setRequestProperty("Origin", origin);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IOException("Server menjawab HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                if (visitorData == null) {
                    java.util.regex.Matcher m = VISITOR.matcher(text);
                    if (m.find()) visitorData = m.group(1);
                }
                return text;
            }
        } finally {
            conn.disconnect();
        }
    }
}
