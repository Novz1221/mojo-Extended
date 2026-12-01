package git.artdeell.mojo.webbridge;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

/**
 * One WebView per browser requested by the mod. The view is attached (behind the game surface) so
 * that Chromium keeps running, and is rasterised into a memory-mapped file that the mod reads.
 */
final class WebHost {
    private static final String TAG = "WebHost";
    /** Custom schemes served by the mod, mapped to fake https hosts (WebView can't resolve custom schemes well). */
    private static final String[][] SCHEMES = {
            {"webdisplays://", "https://mj-webdisplays.invalid/"},
            {"mod://", "https://mj-mod.invalid/"},
            {"wd://", "https://mj-wd.invalid/"},
    };

    private static final int HEADER = 16;                       // seq(int) w(int) h(int) + padding, pixels follow
    private static final int MAX_DIM = 4096;
    private static final long MAX_PIXELS = 4096L * 2304L;
    private volatile long frameIntervalMs = 33;                 // ~30 fps, set from the mod's config
    private int qualityPct = 100;                               // capture scale in percent (the page layout never changes)
    private int maxW, maxH;                                     // optional hard caps (0 = none)

    private final WebBridgeServer server;
    private final Activity activity;
    private final int id;
    private final FrameLayout container;
    private final WebView web;

    private int w, h;                     // WebView (layout) size
    private int capW = 1, capH = 1;        // captured frame size = WebView size x quality scale
    private int reqW = 1, reqH = 1;
    private Bitmap bitmap;
    private Canvas canvas;
    // Hardware path: WebView drawn through Surface.lockHardwareCanvas() so GPU-composited video (YouTube) is captured.
    private ImageReader reader;
    private Surface readerSurface;
    private boolean hwPending;
    private long hwPostTime;
    private int hwTimeouts;
    private boolean hwFailed;
    private File frameFile;
    private final int baseColor;       // page base: white, or transparent when the browser was created as transparent
    private volatile int slots = 1;  // 1 = old single buffer, 2 = alternate between two slots (no torn frames)
    private long lastCaptureMs;
    private MappedByteBuffer map;
    private int fileCounter;
    private long seq;

    private boolean destroyed;
    private boolean focused;
    private boolean leftDown;
    private long downTime;
    private int inputLog;

    @SuppressLint("SetJavaScriptEnabled")
    WebHost(WebBridgeServer server, Activity activity, int id, boolean transparent, int width, int height) {
        this.server = server;
        this.activity = activity;
        this.id = id;

        web = new WebView(activity);
        WebSettings st = web.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setMediaPlaybackRequiresUserGesture(false);
        this.baseColor = transparent ? Color.TRANSPARENT : Color.WHITE;
        web.setBackgroundColor(baseColor);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.onResume();
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        web.addJavascriptInterface(new JsBridge(), "__mjBridge");

        container = new FrameLayout(activity);
        container.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Attached behind the game surface (index 0) and shifted off-screen so Chromium keeps rendering.
        ViewGroup root = activity.findViewById(android.R.id.content);
        root.addView(container, 0, new FrameLayout.LayoutParams(1, 1));

        resize(width, height);
        server.ui.post(() -> Choreographer.getInstance().postFrameCallback(vsyncCallback));
    }

    private static String toWebUrl(String url) {
        if (url == null) return null;
        for (String[] m : SCHEMES) {
            if (url.regionMatches(true, 0, m[0], 0, m[0].length())) return m[1] + url.substring(m[0].length());
        }
        return upgradeHttp(url);
    }

    /** The host app blocks cleartext HTTP (ERR_CLEARTEXT_NOT_PERMITTED), so use HTTPS except for local addresses. */
    private static String upgradeHttp(String url) {
        if (url == null || !url.regionMatches(true, 0, "http://", 0, 7)) return url;
        String rest = url.substring(7);
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#' || c == ':') { end = i; break; }
        }
        String host = rest.substring(0, end).toLowerCase();
        boolean local = host.equals("localhost") || host.startsWith("127.") || host.startsWith("10.")
                || host.startsWith("192.168.") || host.endsWith(".local")
                || (host.startsWith("172.") && host.length() > 6 && host.charAt(6) == '.'
                    && host.substring(4, 6).matches("1[6-9]|2[0-9]|3[01]"));
        return local ? url : "https://" + rest;
    }

    private static String fromWebUrl(String url) {
        if (url == null) return null;
        for (String[] m : SCHEMES) {
            if (url.startsWith(m[1])) return m[0] + url.substring(m[1].length());
        }
        return url;
    }

    private static boolean isSchemeUrl(String url) {
        for (String[] m : SCHEMES) if (url.startsWith(m[1])) return true;
        return false;
    }

    // ------------------------------------------------------------ commands

    void load(String url) { if (!destroyed) web.loadUrl(toWebUrl(url)); }

    void executeJs(String code) { if (!destroyed) web.evaluateJavascript(code, null); }

    void navigate(int action) {
        if (destroyed) return;
        switch (action) {
            case 0: if (web.canGoBack()) web.goBack(); break;
            case 1: if (web.canGoForward()) web.goForward(); break;
            case 2: web.reload(); break;
            case 3: web.stopLoading(); break;
            case 4: web.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE); web.reload(); web.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT); break;
        }
    }

    void setZoom(double level) {
        // CEF zoom level is logarithmic (1.2^level); WebView only supports text zoom here.
        int percent = (int) Math.round(100 * Math.pow(1.2, level));
        web.getSettings().setTextZoom(Math.max(25, Math.min(500, percent)));
    }

    private int dpiPercent = 100;

    /** Page zoom (the "DPI" setting): 100 = normal, 150 = everything 1.5x bigger. Re-applied after each page load. */
    void setDpiPercent(int percent) {
        dpiPercent = Math.max(10, Math.min(800, percent));
        applyDpi();
    }

    private void applyDpi() {
        if (destroyed) return;
        web.evaluateJavascript("document.documentElement.style.zoom='" + (dpiPercent / 100.0) + "';", null);
    }

    void setFocus(boolean f) {
        focused = f;
        if (f) { web.requestFocus(); } else { web.clearFocus(); }
    }

    /** Capture quality: fps, scale in percent, optional pixel caps. The page layout (WebView size) is NOT touched. */
    void setQuality(int fps, int percent, int maxWidth, int maxHeight) {
        frameIntervalMs = Math.max(1, 1000 / Math.max(1, Math.min(60, fps)));
        int pct = Math.max(10, Math.min(100, percent));
        int mw = Math.max(0, maxWidth), mh = Math.max(0, maxHeight);
        boolean changed = pct != qualityPct || mw != maxW || mh != maxH;
        qualityPct = pct;
        maxW = mw;
        maxH = mh;
        if (changed) applyCapture();
    }

    void resize(int width, int height) {
        reqW = Math.max(1, width);
        reqH = Math.max(1, height);
        int nw = Math.min(reqW, MAX_DIM), nh = Math.min(reqH, MAX_DIM);
        while ((long) nw * nh > MAX_PIXELS) { nw = nw * 9 / 10; nh = nh * 9 / 10; }
        nw = Math.max(1, nw);
        nh = Math.max(1, nh);
        if (nw != w || nh != h) {
            w = nw;
            h = nh;
            ViewGroup.LayoutParams lp = container.getLayoutParams();
            if (lp != null) {
                lp.width = w;
                lp.height = h;
                container.setLayoutParams(lp);
                container.setTranslationX(-(w - 1));
            }
            layoutNow();
        }
        applyCapture();
    }

    /** Size of the captured frames: WebView size x scale, within the optional caps. Re-allocates buffers on change. */
    private void applyCapture() {
        double f = qualityPct / 100.0;
        double tw = w * f, th = h * f;
        if (maxW > 0 && tw > maxW) { double r = maxW / tw; tw *= r; th *= r; }
        if (maxH > 0 && th > maxH) { double r = maxH / th; tw *= r; th *= r; }
        int nw = Math.max(1, Math.min(w, Math.max(16, (int) Math.round(tw))));
        int nh = Math.max(1, Math.min(h, Math.max(16, (int) Math.round(th))));
        if (nw == capW && nh == capH && frameFile != null) return;
        capW = nw;
        capH = nh;
        if (bitmap != null) bitmap.recycle();
        bitmap = Bitmap.createBitmap(capW, capH, Bitmap.Config.ARGB_8888);
        canvas = new Canvas(bitmap);
        try {
            allocateFrameFile();
        } catch (IOException e) {
            Log.e(TAG, "frame file failed", e);
        }
        setupReader();
    }

    private void closeReader() {
        hwPending = false;
        if (reader != null) {
            try { reader.setOnImageAvailableListener(null, null); reader.close(); } catch (Throwable ignored) { }
            reader = null;
            readerSurface = null;
        }
    }

    private void setupReader() {
        closeReader();
        if (hwFailed || Build.VERSION.SDK_INT < 23) return;
        try {
            ImageReader r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3);
            r.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override public void onImageAvailable(ImageReader rr) { onImage(rr); }
            }, server.ui);
            reader = r;
            readerSurface = r.getSurface();
        } catch (Throwable t) {
            Log.w(TAG, "hardware capture unavailable, using software: " + t);
            hwFailed = true;
            reader = null;
            readerSurface = null;
        }
    }

    private void layoutNow() {
        container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        container.layout(0, 0, w, h);
    }

    private void allocateFrameFile() throws IOException {
        File dir = new File(activity.getCacheDir(), "webbridge");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File old = frameFile;
        frameFile = new File(dir, "frame_" + id + "_" + (fileCounter++) + ".rgba");
        try (RandomAccessFile raf = new RandomAccessFile(frameFile, "rw")) {
            raf.setLength(HEADER + 2L * capW * capH * 4); // two frame slots; slot 0 only unless the mod asked for double buffering
            map = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, raf.length());
            map.order(ByteOrder.LITTLE_ENDIAN);
        }
        if (old != null) { //noinspection ResultOfMethodCallIgnored
            old.delete();
        }
    }

    void destroy() {
        if (destroyed) return;
        destroyed = true;
        try {
            ViewGroup parent = (ViewGroup) container.getParent();
            if (parent != null) parent.removeView(container);
            web.stopLoading();
            web.destroy();
        } catch (Throwable t) {
            Log.w(TAG, "destroy: " + t);
        }
        closeReader();
        if (bitmap != null) bitmap.recycle();
        map = null;
        if (frameFile != null) { //noinspection ResultOfMethodCallIgnored
            frameFile.delete();
        }
    }

    // ------------------------------------------------------------ frames

    private final Choreographer.FrameCallback vsyncCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) { onVsync(frameTimeNanos / 1000000L); }
    };

    /**
     * Captures on the display's vsync, every Nth one, so the spacing between frames is steady
     * (a free-running timer drifts against the screen refresh and makes motion judder).
     */
    private void onVsync(long nowMs) {
        if (destroyed) return;
        if (lastCaptureMs == 0 || nowMs - lastCaptureMs >= frameIntervalMs - 4) {
            lastCaptureMs = nowMs;
            try {
                renderFrame();
            } catch (Throwable t) {
                Log.w(TAG, "frame: " + t);
            }
        }
        Choreographer.getInstance().postFrameCallback(vsyncCallback);
    }

    /** Slot the NEXT published frame goes to: the mod reads slot (seq & 1) when slots == 2. */
    private int writeSlot() {
        return slots == 2 ? (int) ((seq + 1) & 1) : 0;
    }

    void setDoubleBuffer(boolean on) {
        slots = on ? 2 : 1;
    }

    private void renderFrame() {
        if (map == null) return;
        if (reader != null && !hwFailed) { renderHardware(); return; }
        if (bitmap == null) return;
        layoutNow();
        bitmap.eraseColor(baseColor);
        canvas.save();
        canvas.scale(capW / (float) w, capH / (float) h); // sample the full-size page at the capture scale
        // The framework draws a View with its own scroll offset pre-applied; Chromium relies on that, so do the same.
        canvas.translate(-web.getScrollX(), -web.getScrollY());
        web.draw(canvas);
        canvas.restore();
        ByteBuffer m = map;
        ((java.nio.Buffer) m).position(HEADER + writeSlot() * capW * capH * 4); // cast: avoids ByteBuffer.position covariant override missing on older Android
        bitmap.copyPixelsToBuffer(m);
        publish();
    }

    /** Asks the GPU to draw the WebView into the ImageReader; the result is picked up in onImage(). */
    private void renderHardware() {
        long now = SystemClock.uptimeMillis();
        if (hwPending) {
            if (now - hwPostTime < 1500) return;
            hwPending = false;
            if (++hwTimeouts >= 8) { // no image ever arrives: give up and use the software path
                Log.w(TAG, "hardware capture produced no frames, falling back to software");
                hwFailed = true;
                closeReader();
                return;
            }
        }
        layoutNow();
        Surface surface = readerSurface;
        if (surface == null) return;
        Canvas c = null;
        try {
            c = surface.lockHardwareCanvas();
            c.drawColor(baseColor, PorterDuff.Mode.SRC);
            c.save();
            c.scale(capW / (float) w, capH / (float) h); // sample the full-size page at the capture scale
            c.translate(-web.getScrollX(), -web.getScrollY()); // same pre-applied scroll offset as the framework
            web.draw(c);
            c.restore();
        } catch (Throwable t) {
            Log.w(TAG, "hardware draw failed, using software: " + t);
            hwFailed = true;
            if (c != null) { try { surface.unlockCanvasAndPost(c); } catch (Throwable ignored) { } }
            closeReader();
            return;
        }
        surface.unlockCanvasAndPost(c);
        hwPending = true;
        hwPostTime = now;
    }

    private void onImage(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            hwPending = false;
            hwTimeouts = 0;
            ByteBuffer dst = map;
            if (dst == null || img.getWidth() != capW || img.getHeight() != capH) return;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer src = plane.getBuffer();
            int rowStride = plane.getRowStride();
            int rowBytes = capW * 4;
            if (plane.getPixelStride() != 4) return;
            final int base = HEADER + writeSlot() * rowBytes * capH;
            for (int y = 0; y < capH; y++) {
                ByteBuffer row = src.duplicate();
                ((java.nio.Buffer) row).position(y * rowStride);
                ((java.nio.Buffer) row).limit(y * rowStride + rowBytes);
                ((java.nio.Buffer) dst).position(base + y * rowBytes);
                dst.put(row);
            }
            publish();
        } catch (Throwable t) {
            Log.w(TAG, "image: " + t);
        } finally {
            if (img != null) img.close();
        }
    }

    /** Pixels are already in the mapped file: stamp the header and tell the mod a new frame is ready. */
    private void publish() {
        ByteBuffer m = map;
        if (m == null) return;
        seq++;
        m.putInt(4, capW);
        m.putInt(8, capH);
        m.putInt(12, slots);
        m.putInt(0, (int) seq);
        final long s = seq;
        final String path = frameFile.getAbsolutePath();
        final int fw = capW, fh = capH;
        server.send('f', o -> { o.writeInt(id); o.writeLong(s); o.writeInt(fw); o.writeInt(fh); WebBridgeServer.writeStr(o, path); });
    }

    // ------------------------------------------------------------ input

    private float sx(int x) { return x * (float) w / reqW; }
    private float sy(int y) { return y * (float) h / reqH; }

    private void dbg(String msg) {
        if (inputLog >= 40) return;
        inputLog++;
        Log.i(TAG, msg);
        if (inputLog <= 6) Toast.makeText(activity, "WebHost: " + msg, Toast.LENGTH_SHORT).show();
    }

    void mouse(int kind, int x, int y, int button, int clicks, int mods) {
        float fx = sx(x), fy = sy(y);
        long now = SystemClock.uptimeMillis();
        // MCEFBrowser uses event id 1 = press and 0 = release (move = 503), but the mod's AndroidBridge only maps the
        // AWT ids 501/502, so press AND release both arrive here as kind 0. They are told apart from a plain move by
        // clicks == 1; press vs release by the button bit (left = 16) in the modifiers (set on press, cleared on release).
        if (kind == 0 && clicks == 1) {
            int bit = button == 0 ? 16 : button == 1 ? 32 : 64;
            kind = (mods & bit) != 0 ? 1 : 2;
        }
        if (kind != 0 && kind != 3) dbg("mouse kind=" + kind + " x=" + x + " y=" + y + " btn=" + button + " mods=" + mods);
        if (kind == 1 && button == 0) {            // left press
            leftDown = true;
            downTime = now;
            dispatchTouch(MotionEvent.ACTION_DOWN, fx, fy, now);
        } else if (kind == 2 && button == 0) {     // left release
            if (leftDown) dispatchTouch(MotionEvent.ACTION_UP, fx, fy, now);
            leftDown = false;
        } else if (kind == 0 || kind == 3) {       // move / exit
            if (leftDown) dispatchTouch(MotionEvent.ACTION_MOVE, fx, fy, now);
            else dispatchHover(kind == 3 ? MotionEvent.ACTION_HOVER_EXIT : MotionEvent.ACTION_HOVER_MOVE, fx, fy, now);
        }
    }

    private void dispatchTouch(int action, float x, float y, long now) {
        MotionEvent e = MotionEvent.obtain(downTime, now, action, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        web.dispatchTouchEvent(e);
        e.recycle();
    }

    private void dispatchHover(int action, float x, float y, long now) {
        MotionEvent e = MotionEvent.obtain(now, now, action, x, y, 0);
        e.setSource(InputDevice.SOURCE_MOUSE);
        web.dispatchGenericMotionEvent(e);
        e.recycle();
    }

    void wheel(int x, int y, double delta, int mods) {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = { new MotionEvent.PointerProperties() };
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = { new MotionEvent.PointerCoords() };
        coords[0].x = sx(x);
        coords[0].y = sy(y);
        coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, (float) delta);
        MotionEvent e = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        boolean handled = web.dispatchGenericMotionEvent(e);
        e.recycle();
        dbg("wheel x=" + x + " y=" + y + " delta=" + delta + " handled=" + handled);
        if (!handled) {
            // Fallback: scroll the page with JS (positive delta = scroll up).
            int dy = (int) Math.round(-delta * 100);
            web.evaluateJavascript("window.scrollBy(0," + dy + ");", null);
        }
    }

    /** kind: 0 press, 1 release, 2 typed char. keyCode is a GLFW key code. */
    void key(int kind, int keyCode, char ch, int mods) {
        dbg("key kind=" + kind + " code=" + keyCode + " ch=" + (int) ch);
        if (kind == 2) {
            if (ch >= 32 && ch != 127) commitText(String.valueOf(ch));
            return;
        }
        int androidKey = glfwToAndroid(keyCode);
        if (androidKey == KeyEvent.KEYCODE_UNKNOWN) return; // printable keys arrive as typed chars
        long now = SystemClock.uptimeMillis();
        int meta = 0;
        if ((mods & 1) != 0) meta |= KeyEvent.META_SHIFT_ON;
        if ((mods & 2) != 0) meta |= KeyEvent.META_CTRL_ON;
        if ((mods & 4) != 0) meta |= KeyEvent.META_ALT_ON;
        KeyEvent e = new KeyEvent(now, now, kind == 0 ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, androidKey, 0, meta);
        web.dispatchKeyEvent(e);
    }

    private void commitText(String text) {
        EditorInfo info = new EditorInfo();
        info.inputType = InputType.TYPE_CLASS_TEXT;
        InputConnection ic = web.onCreateInputConnection(info);
        if (ic != null) ic.commitText(text, 1);
    }

    private static int glfwToAndroid(int k) {
        switch (k) {
            case 256: return KeyEvent.KEYCODE_ESCAPE;
            case 257: case 335: return KeyEvent.KEYCODE_ENTER;
            case 258: return KeyEvent.KEYCODE_TAB;
            case 259: return KeyEvent.KEYCODE_DEL;
            case 260: return KeyEvent.KEYCODE_INSERT;
            case 261: return KeyEvent.KEYCODE_FORWARD_DEL;
            case 262: return KeyEvent.KEYCODE_DPAD_RIGHT;
            case 263: return KeyEvent.KEYCODE_DPAD_LEFT;
            case 264: return KeyEvent.KEYCODE_DPAD_DOWN;
            case 265: return KeyEvent.KEYCODE_DPAD_UP;
            case 266: return KeyEvent.KEYCODE_PAGE_UP;
            case 267: return KeyEvent.KEYCODE_PAGE_DOWN;
            case 268: return KeyEvent.KEYCODE_MOVE_HOME;
            case 269: return KeyEvent.KEYCODE_MOVE_END;
            default: return KeyEvent.KEYCODE_UNKNOWN;
        }
    }

    // ------------------------------------------------------------ JS queries (cefQuery polyfill)

    private static final String POLYFILL =
            "(function(){if(window.cefQuery)return;var n=1,cb={};"
            + "window.__mjQueryDone=function(id,ok,code,msg){var c=cb[id];if(!c)return;"
            + "if(ok){if(c.onSuccess)c.onSuccess(msg);}else{if(c.onFailure)c.onFailure(code,msg);}"
            + "if(!c.persistent)delete cb[id];};"
            + "window.cefQuery=function(o){var id=n++;cb[id]={onSuccess:o.onSuccess,onFailure:o.onFailure,persistent:!!o.persistent};"
            + "__mjBridge.query(id,String(o.request),!!o.persistent);return id;};"
            + "window.cefQueryCancel=function(id){delete cb[id];__mjBridge.cancel(id);};})();";

    /** Fullscreen inside the page: the WebView has no fullscreen window, so the element simply fills the viewport. */
    private static final String FULLSCREEN_JS =
            "(function(){"
            + "if(window.__mjFs)return;window.__mjFs=1;"
            + "var fs=null,saved=[],prevOv='';"
            + "function imp(e,p,v){saved.push([e,p,e.style.getPropertyValue(p),e.style.getPropertyPriority(p)]);e.style.setProperty(p,v,'important');}"
            + "function fire(el){"
            + "try{(el&&el.isConnected?el:document).dispatchEvent(new Event('fullscreenchange',{bubbles:true}));}catch(e){}"
            + "try{(el&&el.isConnected?el:document).dispatchEvent(new Event('webkitfullscreenchange',{bubbles:true}));}catch(e){}"
            + "try{window.dispatchEvent(new Event('resize'));}catch(e){}"
            + "}"
            + "function enter(el){"
            + "if(fs===el)return;"
            + "if(fs)leave(true);"
            + "fs=el;"
            + "imp(el,'position','fixed');imp(el,'top','0');imp(el,'left','0');imp(el,'right','0');imp(el,'bottom','0');"
            + "imp(el,'width','100vw');imp(el,'height','100vh');imp(el,'max-width','none');imp(el,'max-height','none');"
            + "imp(el,'margin','0');imp(el,'z-index','2147483647');imp(el,'background','#000');imp(el,'transform','none');"
            + "for(var p=el.parentElement;p&&p!==document.documentElement;p=p.parentElement){"
            + "imp(p,'transform','none');imp(p,'contain','none');imp(p,'filter','none');imp(p,'perspective','none');"
            + "imp(p,'overflow','visible');imp(p,'clip-path','none');"
            + "}"
            + "prevOv=document.documentElement.style.overflow;"
            + "document.documentElement.style.setProperty('overflow','hidden','important');"
            + "fire(el);"
            + "}"
            + "function leave(silent){"
            + "if(!fs)return;"
            + "var el=fs;fs=null;"
            + "for(var i=saved.length-1;i>=0;i--){var x=saved[i];if(x[2]==='')x[0].style.removeProperty(x[1]);else x[0].style.setProperty(x[1],x[2],x[3]);}"
            + "saved=[];"
            + "document.documentElement.style.overflow=prevOv;"
            + "if(!silent)fire(el);"
            + "}"
            + "var P=Element.prototype;"
            + "P.requestFullscreen=P.webkitRequestFullscreen=P.webkitRequestFullScreen=function(){enter(this);return Promise.resolve();};"
            + "if(window.HTMLVideoElement){"
            + "HTMLVideoElement.prototype.webkitEnterFullscreen=HTMLVideoElement.prototype.webkitEnterFullScreen=function(){enter(this);};"
            + "HTMLVideoElement.prototype.webkitExitFullscreen=function(){leave();};"
            + "}"
            + "var D=document;"
            + "D.exitFullscreen=D.webkitExitFullscreen=D.webkitCancelFullScreen=function(){leave();return Promise.resolve();};"
            + "function def(n,g){try{Object.defineProperty(D,n,{get:g,configurable:true});}catch(e){}}"
            + "def('fullscreenElement',function(){return fs;});def('webkitFullscreenElement',function(){return fs;});"
            + "def('webkitCurrentFullScreenElement',function(){return fs;});"
            + "def('fullscreenEnabled',function(){return true;});def('webkitFullscreenEnabled',function(){return true;});"
            + "def('fullscreen',function(){return !!fs;});def('webkitIsFullScreen',function(){return !!fs;});"
            + "window.__mjToggleFs=function(){"
            + "if(fs){leave();return 'exit';}"
            + "var vs=document.querySelectorAll('video'),v=null,best=0;"
            + "for(var i=0;i<vs.length;i++){var r=vs[i].getBoundingClientRect(),a=r.width*r.height;if(a>best){best=a;v=vs[i];}}"
            + "if(!v)return 'no video';"
            + "var el=v,rv=v.getBoundingClientRect();"
            + "for(var p=v.parentElement;p&&p!==document.body&&p!==document.documentElement;p=p.parentElement){"
            + "var r2=p.getBoundingClientRect();"
            + "if(r2.width<=rv.width*1.08+4&&r2.height<=rv.height*1.2+4)el=p;else break;"
            + "}"
            + "enter(el);return 'enter';"
            + "};"
            + "})();";

    void queryReply(long qid, boolean ok, int code, String msg) {
        if (destroyed) return;
        String js = "window.__mjQueryDone&&window.__mjQueryDone(" + qid + "," + ok + "," + code + "," + jsString(msg) + ");";
        web.evaluateJavascript(js, null);
    }

    static String jsString(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\u2028': sb.append("\\u2028"); break;
                case '\u2029': sb.append("\\u2029"); break;
                default:
                    if (c < 32) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private final class JsBridge {
        @JavascriptInterface
        public void query(long qid, String request, boolean persistent) {
            server.send('q', o -> { o.writeInt(id); o.writeLong(qid); WebBridgeServer.writeStr(o, request); o.writeBoolean(persistent); });
        }

        @JavascriptInterface
        public void cancel(long qid) { /* the mod does not track cancellations */ }
    }

    // ------------------------------------------------------------ clients

    private void sendState() {
        final boolean loading = false;
        final boolean back = web.canGoBack(), fwd = web.canGoForward();
        server.send('l', o -> { o.writeInt(id); o.writeBoolean(loading); o.writeBoolean(back); o.writeBoolean(fwd); });
    }

    private final class Client extends WebViewClient {
        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            view.evaluateJavascript(POLYFILL, null);
            view.evaluateJavascript(FULLSCREEN_JS, null);
            final String u = fromWebUrl(url);
            server.send('a', o -> { o.writeInt(id); WebBridgeServer.writeStr(o, u); });
            server.send('b', o -> { o.writeInt(id); WebBridgeServer.writeStr(o, u); });
            final boolean back = view.canGoBack(), fwd = view.canGoForward();
            server.send('l', o -> { o.writeInt(id); o.writeBoolean(true); o.writeBoolean(back); o.writeBoolean(fwd); });
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            view.evaluateJavascript(POLYFILL, null);
            view.evaluateJavascript(FULLSCREEN_JS, null);
            applyDpi();
            final String u = fromWebUrl(url);
            server.send('e', o -> { o.writeInt(id); WebBridgeServer.writeStr(o, u); o.writeInt(200); });
            sendState();
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            final String u = fromWebUrl(url);
            server.send('a', o -> { o.writeInt(id); WebBridgeServer.writeStr(o, u); });
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String u = request.getUrl().toString();
            String up = upgradeHttp(u);
            if (!up.equals(u) && request.isForMainFrame()) {
                view.loadUrl(up);
                return true;
            }
            return false;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (!isSchemeUrl(url)) return null;
            WebBridgeServer.SchemeWait r = server.requestScheme(id, fromWebUrl(url));
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            String mime = r.mime == null ? "application/octet-stream" : r.mime;
            String charset = mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") ? "utf-8" : null;
            return new WebResourceResponse(mime, charset, r.status, r.status == 200 ? "OK" : "Error", headers, new ByteArrayInputStream(r.body));
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            // The page's own scripts may cache the fullscreen functions at load time, so override them as early as
            // the new document exists (the script guards against running twice).
            if (newProgress < 100) view.evaluateJavascript(FULLSCREEN_JS, null);
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            server.send('t', o -> { o.writeInt(id); WebBridgeServer.writeStr(o, title); });
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage m) {
            final int level = m.messageLevel().ordinal();
            server.send('o', o -> { o.writeInt(id); o.writeInt(level); WebBridgeServer.writeStr(o, m.message()); WebBridgeServer.writeStr(o, m.sourceId()); o.writeInt(m.lineNumber()); });
            return true;
        }
    }
}
