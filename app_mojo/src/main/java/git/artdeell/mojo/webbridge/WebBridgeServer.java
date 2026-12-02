package git.artdeell.mojo.webbridge;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Loopback server used by the "MCEF (Android WebView bridge)" mod. The game JVM runs inside this
 * very process, so the mod connects to 127.0.0.1 with a random token, and asks us to host WebViews.
 * Frames are returned through memory-mapped files (see {@link WebHost}).
 */
public final class WebBridgeServer {
    private static final String TAG = "WebBridge";
    static final int MAGIC = 0x4D4A5742;

    private static WebBridgeServer instance;

    public static synchronized WebBridgeServer ensureStarted() {
        if (instance == null) {
            try {
                instance = new WebBridgeServer();
            } catch (IOException e) {
                Log.e(TAG, "Could not start the web bridge", e);
                return null;
            }
        }
        return instance;
    }

    public static synchronized void setActivity(Activity activity) {
        WebBridgeServer s = ensureStarted();
        if (s != null) s.attach(activity);
    }

    public static synchronized void clearActivity(Activity activity) {
        if (instance != null) instance.detach(activity);
    }

    public int getPort() { return server.getLocalPort(); }
    public String getToken() { return token; }

    private final ServerSocket server;
    private final String token;
    final Handler ui = new Handler(Looper.getMainLooper());
    private volatile Activity activity;
    private final Map<Integer, WebHost> hosts = new ConcurrentHashMap<>();
    private final List<Runnable> waitingForActivity = new ArrayList<>();
    private final Map<Integer, SchemeWait> schemeWaits = new ConcurrentHashMap<>();
    private int nextSchemeId = 1;

    private volatile DataOutputStream out;
    private final Object sendLock = new Object();

    private WebBridgeServer() throws IOException {
        server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        byte[] raw = new byte[16];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) sb.append(String.format("%02x", b));
        token = sb.toString();
        Thread t = new Thread(this::acceptLoop, "WebBridge-Accept");
        t.setDaemon(true);
        t.start();
    }

    // ---------------- activity handling ----------------

    private void writeInfoFile(Activity a) {
        // The game JVM uses java.io.tmpdir == Context.getCacheDir(), so the mod finds this file by itself.
        try (java.io.FileWriter w = new java.io.FileWriter(new java.io.File(a.getCacheDir(), "mojo_webbridge.txt"))) {
            w.write(getPort() + "\n" + token + "\n");
        } catch (IOException e) {
            Log.w(TAG, "Could not write bridge info file", e);
        }
    }

    private void attach(Activity a) {
        writeInfoFile(a);
        List<Runnable> run;
        synchronized (waitingForActivity) {
            activity = a;
            run = new ArrayList<>(waitingForActivity);
            waitingForActivity.clear();
        }
        for (Runnable r : run) ui.post(r);
    }

    private void detach(Activity a) {
        if (activity != a) return;
        activity = null;
        ui.post(() -> {
            for (WebHost h : hosts.values()) h.destroy();
            hosts.clear();
        });
    }

    private void whenActivity(Runnable r) {
        synchronized (waitingForActivity) {
            if (activity != null) ui.post(r);
            else waitingForActivity.add(r);
        }
    }

    Activity getActivity() { return activity; }

    // ---------------- networking ----------------

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                serve(s);
            } catch (IOException e) {
                Log.w(TAG, "accept failed: " + e);
            }
        }
    }

    private void serve(Socket s) {
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));
            DataOutputStream o = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 65536));
            s.setSoTimeout(5000);
            if (in.readInt() != MAGIC || !token.equals(readStr(in))) {
                s.close();
                return;
            }
            s.setSoTimeout(0);
            o.writeInt(MAGIC);
            o.flush();
            out = o;
            Log.i(TAG, "Game connected");
            while (true) {
                int len = in.readInt();
                byte[] data = new byte[len];
                in.readFully(data);
                handle(new DataInputStream(new ByteArrayInputStream(data)));
            }
        } catch (IOException e) {
            Log.i(TAG, "Game disconnected: " + e);
        } finally {
            out = null;
            try { s.close(); } catch (IOException ignored) {}
            ui.post(() -> {
                for (WebHost h : hosts.values()) h.destroy();
                hosts.clear();
            });
        }
    }

    interface Writer { void write(DataOutputStream o) throws IOException; }

    /** All socket writes happen on this single thread (NetworkOnMainThreadException otherwise), order is preserved. */
    private final java.util.concurrent.ExecutorService sender =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "WebBridge-Send");
                t.setDaemon(true);
                return t;
            });

    void send(char type, Writer w) {
        final DataOutputStream o = out;
        if (o == null) return;
        final byte[] data;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(64);
            DataOutputStream d = new DataOutputStream(bos);
            d.writeByte(type);
            w.write(d);
            data = bos.toByteArray();
        } catch (IOException e) {
            Log.w(TAG, "send failed: " + e);
            return;
        }
        sender.execute(() -> {
            try {
                synchronized (sendLock) {
                    o.writeInt(data.length);
                    o.write(data);
                    o.flush();
                }
            } catch (IOException e) {
                Log.w(TAG, "send failed: " + e);
            }
        });
    }

    static void writeStr(DataOutputStream o, String s) throws IOException {
        byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        o.writeInt(b.length);
        o.write(b);
    }

    static String readStr(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 64 * 1024 * 1024) throw new IOException("bad string length " + n);
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    // ---------------- commands from the mod ----------------

    private void handle(DataInputStream in) throws IOException {
        char type = (char) in.readUnsignedByte();
        if (type == 'R') {
            int reqId = in.readInt();
            int status = in.readInt();
            String mime = readStr(in);
            int n = in.readInt();
            byte[] body = new byte[n];
            in.readFully(body);
            SchemeWait w = schemeWaits.get(reqId);
            if (w != null) { w.status = status; w.mime = mime; w.body = body; w.latch.countDown(); }
            return;
        }
        final int id = in.readInt();
        switch (type) {
            case 'C': {
                final String url = readStr(in);
                final boolean transparent = in.readBoolean();
                final int w = in.readInt();
                final int h = in.readInt();
                whenActivity(() -> {
                    Activity a = activity;
                    if (a == null) return;
                    WebHost host = new WebHost(this, a, id, transparent, w, h);
                    hosts.put(id, host);
                    host.load(url);
                });
                break;
            }
            case 'U': { final String url = readStr(in); host(id, h -> h.load(url)); break; }
            case 'J': { final String code = readStr(in); host(id, h -> h.executeJs(code)); break; }
            case 'S': { final int w = in.readInt(); final int hh = in.readInt(); host(id, h -> h.resize(w, hh)); break; }
            case 'F': { final boolean f = in.readBoolean(); host(id, h -> h.setFocus(f)); break; }
            case 'N': { final int action = in.readInt(); host(id, h -> h.navigate(action)); break; }
            case 'P': { // quality settings from the mod's config: fps, resolution percent, max width, max height
                final int fps = in.readInt(), pct = in.readInt(), maxW = in.readInt(), maxH = in.readInt();
                host(id, h -> h.setQuality(fps, pct, maxW, maxH));
                break;
            }
            case 'B': { final boolean on = in.readBoolean(); host(id, h -> h.setDoubleBuffer(on)); break; }
            case 'D': { final int pct = in.readInt(); host(id, h -> h.setDpiPercent(pct)); break; }
            case 'Z': { final double z = in.readDouble(); host(id, h -> h.setZoom(z)); break; }
            case 'X': {
                host(id, h -> { hosts.remove(id); h.destroy(); });
                break;
            }
            case 'M': {
                final int kind = in.readInt(), x = in.readInt(), y = in.readInt(), button = in.readInt();
                final int clicks = in.readInt(), mods = in.readInt();
                host(id, h -> h.mouse(kind, x, y, button, clicks, mods));
                break;
            }
            case 'W': {
                final int x = in.readInt(), y = in.readInt();
                final double d = in.readDouble();
                final int mods = in.readInt();
                host(id, h -> h.wheel(x, y, d, mods));
                break;
            }
            case 'K': {
                final int kind = in.readInt(), keyCode = in.readInt();
                final long scan = in.readLong();
                final char ch = in.readChar();
                final int mods = in.readInt();
                host(id, h -> h.key(kind, keyCode, ch, mods));
                break;
            }
            case 'Q': {
                final long qid = in.readLong();
                final boolean ok = in.readBoolean();
                final int code = in.readInt();
                final String msg = readStr(in);
                host(id, h -> h.queryReply(qid, ok, code, msg));
                break;
            }
            default:
                Log.w(TAG, "Unknown message " + type);
        }
    }

    private interface HostAction { void run(WebHost h); }

    private void host(int id, HostAction action) {
        ui.post(() -> {
            WebHost h = hosts.get(id);
            if (h != null) action.run(h);
        });
    }

    // ---------------- custom scheme requests (webdisplays://) ----------------

    static final class SchemeWait {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile int status = 404;
        volatile String mime = "text/plain";
        volatile byte[] body = new byte[0];
    }

    /** Blocks (on a WebView IO thread) until the mod answers the request. */
    SchemeWait requestScheme(int browserId, String url) {
        int reqId;
        synchronized (this) { reqId = nextSchemeId++; }
        SchemeWait w = new SchemeWait();
        schemeWaits.put(reqId, w);
        final int rid = reqId;
        send('s', o -> { o.writeInt(rid); o.writeInt(browserId); writeStr(o, url); });
        try { w.latch.await(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        schemeWaits.remove(reqId);
        return w;
    }
}
