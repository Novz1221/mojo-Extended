package git.artdeell.mojo.social.music;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pembuat PO token (bukti "ini aplikasi sungguhan") untuk YouTube. Dipindahkan dari Muzza / NewPipe:
 * sebuah WebView tersembunyi menjalankan BotGuard milik Google (po_token.html), lalu mencetak token
 * untuk sebuah identitas (visitorData atau ID video).
 *
 * Dipanggil dari thread latar belakang; fungsi mint() memblokir sampai token jadi atau waktu habis.
 */
public final class PoTokenProvider {
    private static final String API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw";
    private static final String REQUEST_KEY = "O43z0dpjhgX20SCx4KAo";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3";
    private static final String BRIDGE = "PoTokenWebView";
    private static final long INIT_TIMEOUT_MS = 45_000L;
    private static final long MINT_TIMEOUT_MS = 15_000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static Session session;

    private PoTokenProvider() {}

    /** Cetak token untuk [identifier]. Melempar IOException kalau WebView/BotGuard gagal. */
    public static String mint(Context ctx, String identifier) throws IOException {
        synchronized (LOCK) {
            if (session == null || session.dead || session.expired()) {
                if (session != null) session.close();
                session = null;
                Session s = new Session(ctx.getApplicationContext());
                s.init();
                session = s;
            }
            try {
                return session.mint(identifier);
            } catch (IOException e) {
                session.dead = true; // buat ulang WebView pada percobaan berikutnya
                throw e;
            }
        }
    }

    // ------------------------------------------------------------------ sesi WebView

    public static final class Session {
        private static final class Result {
            final CountDownLatch latch = new CountDownLatch(1);
            volatile String value, error;
        }

        private final Context ctx;
        private WebView web;
        volatile boolean dead, closed;
        private volatile long expiresAt = Long.MAX_VALUE;
        private volatile String initError;
        private final CountDownLatch initLatch = new CountDownLatch(1);
        private final Map<String, Result> pending = new ConcurrentHashMap<>();
        private final AtomicLong counter = new AtomicLong();
        private final ExecutorService io = Executors.newSingleThreadExecutor();

        Session(Context ctx) {
            this.ctx = ctx;
        }

        boolean expired() {
            return System.currentTimeMillis() > expiresAt;
        }

        void init() throws IOException {
            MAIN.post(() -> {
                try {
                    createWebView();
                } catch (Throwable t) {
                    fail("WebView: " + t);
                }
            });
            boolean ok;
            try {
                ok = initLatch.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                close();
                throw new IOException("PO token dibatalkan");
            }
            if (!ok) {
                close();
                throw new IOException("waktu habis menyiapkan token");
            }
            if (initError != null) {
                close();
                throw new IOException(firstLine(initError));
            }
        }

        private void createWebView() throws IOException {
            try {
                if (Build.VERSION.SDK_INT >= 28) WebView.setDataDirectorySuffix("potoken");
            } catch (Throwable ignored) { }
            web = new WebView(ctx);
            WebSettings st = web.getSettings();
            st.setJavaScriptEnabled(true);
            st.setUserAgentString(UA);
            st.setBlockNetworkLoads(true); // WebView tidak butuh internet, jaringan lewat Java
            web.addJavascriptInterface(this, BRIDGE);
            web.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(ConsoleMessage m) {
                    String msg = m.message();
                    if (msg != null && msg.contains("Uncaught")) fail(msg);
                    return super.onConsoleMessage(m);
                }
            });
            String html;
            try (InputStream in = ctx.getAssets().open("po_token.html");
                 BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
                html = sb.toString();
            }
            int at = html.indexOf("</script>");
            if (at < 0) throw new IOException("po_token.html rusak");
            String data = html.substring(0, at) + "\n" + BRIDGE + ".downloadAndRunBotguard()" + html.substring(at);
            web.loadDataWithBaseURL("https://www.youtube.com", data, "text/html", "utf-8", null);
        }

        // ---- dipanggil dari JavaScript (thread JavaBridge) ----

        @JavascriptInterface
        public void downloadAndRunBotguard() {
            io.execute(() -> {
                try {
                    String body = httpPost("https://www.youtube.com/api/jnn/v1/Create", "[ \"" + REQUEST_KEY + "\" ]");
                    String challenge = parseChallengeData(body);
                    eval("try { data = " + challenge + "; runBotGuard(data).then(function (result) { "
                            + "this.webPoSignalOutput = result.webPoSignalOutput; "
                            + BRIDGE + ".onRunBotguardResult(result.botguardResponse) }, function (error) { "
                            + BRIDGE + ".onJsInitializationError(error + \"\\n\" + error.stack) }) } catch (error) { "
                            + BRIDGE + ".onJsInitializationError(error + \"\\n\" + error.stack) }");
                } catch (Throwable t) {
                    fail("Create: " + t.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void onRunBotguardResult(final String botguardResponse) {
            io.execute(() -> {
                try {
                    String body = httpPost("https://www.youtube.com/api/jnn/v1/GenerateIT",
                            "[ \"" + REQUEST_KEY + "\", \"" + botguardResponse + "\" ]");
                    JSONArray arr = new JSONArray(body);
                    byte[] integrity = ytBase64(arr.getString(0));
                    long seconds = arr.getLong(1);
                    expiresAt = System.currentTimeMillis() + seconds * 1000L - 10 * 60 * 1000L;
                    eval("try { this.integrityToken = " + u8Literal(integrity) + "; "
                            + "createPoTokenMinter(webPoSignalOutput, integrityToken).then(function() { "
                            + BRIDGE + ".onMinterCreated() }).catch(function(error) { "
                            + BRIDGE + ".onJsInitializationError(error + \"\\n\" + (error.stack || '')) }) "
                            + "} catch (error) { " + BRIDGE + ".onJsInitializationError(error + \"\\n\" + error.stack) }");
                } catch (Throwable t) {
                    fail("GenerateIT: " + t.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void onMinterCreated() {
            initLatch.countDown();
        }

        @JavascriptInterface
        public void onJsInitializationError(String error) {
            fail(error);
        }

        @JavascriptInterface
        public void onObtainPoTokenResult(String requestKey, String u8csv) {
            Result r = pending.remove(requestKey);
            if (r == null) return;
            try {
                String[] parts = u8csv.split(",");
                byte[] bytes = new byte[parts.length];
                for (int i = 0; i < parts.length; i++) bytes[i] = (byte) (Integer.parseInt(parts[i].trim()) & 0xFF);
                r.value = Base64.encodeToString(bytes, Base64.NO_WRAP).replace('+', '-').replace('/', '_');
            } catch (Throwable t) {
                r.error = "token tidak terbaca";
            }
            r.latch.countDown();
        }

        @JavascriptInterface
        public void onObtainPoTokenError(String requestKey, String error) {
            Result r = pending.remove(requestKey);
            if (r == null) return;
            r.error = error;
            r.latch.countDown();
        }

        // ---- cetak token ----

        String mint(String identifier) throws IOException {
            if (dead || closed) throw new IOException("WebView token sudah mati");
            String key = "k" + counter.incrementAndGet();
            Result r = new Result();
            pending.put(key, r);
            eval("(function() { var requestKey = \"" + key + "\"; try { var u8Identifier = "
                    + u8Literal(identifier.getBytes(StandardCharsets.UTF_8))
                    + "; obtainPoToken(u8Identifier).then(function(poTokenU8) { "
                    + BRIDGE + ".onObtainPoTokenResult(requestKey, poTokenU8.join(\",\")) }).catch(function(error) { "
                    + BRIDGE + ".onObtainPoTokenError(requestKey, error + \"\\n\" + (error.stack || '')) }) "
                    + "} catch (error) { " + BRIDGE + ".onObtainPoTokenError(requestKey, error + \"\\n\" + error.stack) } })()");
            try {
                if (!r.latch.await(MINT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    pending.remove(key);
                    throw new IOException("waktu habis mencetak token");
                }
            } catch (InterruptedException e) {
                throw new IOException("PO token dibatalkan");
            }
            if (r.error != null) throw new IOException(firstLine(r.error));
            return r.value;
        }

        private void eval(final String script) {
            MAIN.post(() -> {
                try {
                    if (web != null && !closed) web.evaluateJavascript(script, null);
                } catch (Throwable t) {
                    fail("evaluateJavascript: " + t);
                }
            });
        }

        private void fail(String message) {
            dead = true;
            if (initLatch.getCount() > 0) {
                initError = message == null ? "gagal" : message;
                initLatch.countDown();
            }
            for (Map.Entry<String, Result> e : pending.entrySet()) {
                e.getValue().error = message;
                e.getValue().latch.countDown();
            }
            pending.clear();
        }

        void close() {
            if (closed) return;
            closed = true;
            io.shutdownNow();
            MAIN.post(() -> {
                try {
                    if (web != null) {
                        web.loadUrl("about:blank");
                        web.destroy();
                        web = null;
                    }
                } catch (Throwable ignored) { }
            });
        }
    }

    // ------------------------------------------------------------------ pembantu

    private static String firstLine(String s) {
        if (s == null) return "gagal";
        int i = s.indexOf('\n');
        s = i > 0 ? s.substring(0, i) : s;
        return s.length() > 90 ? s.substring(0, 90) : s;
    }

    private static String httpPost(String address, String data) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Content-Type", "application/json+protobuf");
            c.setRequestProperty("x-goog-api-key", API_KEY);
            c.setRequestProperty("x-user-agent", "grpc-web-javascript/0.1");
            try (OutputStream out = c.getOutputStream()) {
                out.write(data.getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                if (text.isEmpty()) throw new IOException("respons kosong");
                return text;
            }
        } finally {
            c.disconnect();
        }
    }

    /** Ubah respons Create menjadi objek tantangan yang bisa ditempel langsung ke JavaScript. */
    private static String parseChallengeData(String raw) throws Exception {
        JSONArray scrambled = new JSONArray(raw);
        JSONArray cd;
        if (scrambled.length() > 1 && scrambled.get(1) instanceof String) {
            byte[] b = ytBase64(scrambled.getString(1));
            for (int i = 0; i < b.length; i++) b[i] = (byte) (b[i] + 97);
            cd = new JSONArray(new String(b, StandardCharsets.UTF_8));
        } else {
            cd = scrambled.getJSONArray(0);
        }
        Object script = firstString(cd.opt(1));
        Object url = firstString(cd.opt(2));
        JSONObject interp = new JSONObject()
                .put("privateDoNotAccessOrElseSafeScriptWrappedValue", script == null ? JSONObject.NULL : script)
                .put("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", url == null ? JSONObject.NULL : url);
        return new JSONObject()
                .put("messageId", cd.getString(0))
                .put("interpreterJavascript", interp)
                .put("interpreterHash", cd.getString(3))
                .put("program", cd.getString(4))
                .put("globalName", cd.getString(5))
                .put("clientExperimentsStateBlob", cd.getString(7))
                .toString();
    }

    private static String firstString(Object o) {
        if (!(o instanceof JSONArray)) return null;
        JSONArray a = (JSONArray) o;
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            if (v instanceof String) return (String) v;
        }
        return null;
    }

    /** Base64 versi YouTube ('-' '_' '.' sebagai '+' '/' '='). */
    private static byte[] ytBase64(String s) {
        return Base64.decode(s.replace('-', '+').replace('_', '/').replace('.', '='), Base64.DEFAULT);
    }

    private static String u8Literal(byte[] bytes) {
        StringBuilder sb = new StringBuilder("new Uint8Array([");
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(bytes[i] & 0xFF);
        }
        return sb.append("])").toString();
    }
}
