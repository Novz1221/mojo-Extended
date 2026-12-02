package git.artdeell.mojo.social;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import git.artdeell.mojo.R;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Menu Music di bar sosial in-game. Musik diambil dari server Muzza (YouTube Music) lewat {@link MusicClient}.
 * Pemutar (MediaPlayer) bersifat statis supaya musik terus berjalan saat panel ditutup.
 * Ada MediaSession supaya overlay lirik ikut mendeteksi lagu yang diputar.
 */
public final class MusicPanel {
    private static final int C_CARD = 0xFF23262E, C_BTN = 0xFF343841, C_ROW = 0xFF2B2E36, C_TITLE = 0xFFC6C6C6;
    private static final int C_TEXT = 0xFFE6E6E6, C_SUB = 0xFFB0B0B0, C_ACCENT = 0xFFE8B7A8, C_ON = 0xFF5B6B8F;
    private static final String PREFS = "music_prefs", KEY_HISTORY = "history";
    private static final int MAX_HISTORY = 15;

    // ---- mesin pemutar (statis) ----
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final List<MusicClient.Song> queue = new ArrayList<>();
    private static MediaPlayer mp;
    private static MediaSession session;
    private static Context appCtx;
    private static int index = -1;
    private static boolean repeat, preparing;
    private static long token;
    private static Runnable listener;
    private final Runnable myListener = this::refresh;
    private static final LruCache<String, Bitmap> thumbs = new LruCache<>(60);

    private final Activity act;
    private final Typeface font;
    private final float density;
    private final SharedPreferences_ prefsHolder = new SharedPreferences_();

    private final FrameLayout root;
    private LinearLayout playerView, searchView;
    private ImageView cover, playBtn, repeatBtn;
    private TextView titleTv, artistTv;
    private ProgressBar progress;
    private LinearLayout resultBox;
    private EditText input;
    private boolean searching, attachedTick;

    /** Pembungkus kecil supaya import SharedPreferences tidak bentrok nama. */
    private final class SharedPreferences_ {
        android.content.SharedPreferences p() {
            return act.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }
    }

    public MusicPanel(Activity act, Typeface font) {
        this.act = act;
        this.font = font;
        this.density = act.getResources().getDisplayMetrics().density;
        appCtx = act.getApplicationContext();
        root = new FrameLayout(act);
        buildPlayer();
        buildSearch();
        root.addView(playerView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(searchView, new FrameLayout.LayoutParams(-1, -1));
        searchView.setVisibility(View.GONE);
        listener = myListener;
        refresh();
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                attachedTick = true;
                listener = myListener;
                H.post(tick);
                refresh();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                attachedTick = false;
                if (listener == myListener) listener = null;
            }
        });
    }

    public View view() {
        return root;
    }

    // ---- UI pemutar ----

    private void buildPlayer() {
        playerView = new LinearLayout(act);
        playerView.setOrientation(LinearLayout.VERTICAL);

        // tombol search di pojok kanan atas, di luar kartu
        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        ImageView search = iconBtn(R.drawable.ic_music_search, 0xFFFFFFFF, 0xFF1E2028, 36, v -> showSearch(true));
        head.addView(search, new LinearLayout.LayoutParams(dp(36), dp(36)));
        playerView.addView(head, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(C_CARD, 16));
        card.setPadding(dp(8), dp(8), dp(8), dp(8));

        FrameLayout coverBox = new FrameLayout(act);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF19E0DE, 0xFF1D8F94, C_CARD});
        g.setCornerRadius(dp(10));
        coverBox.setBackground(g);
        cover = new ImageView(act);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setImageResource(R.drawable.ic_music_note);
        cover.setPadding(dp(30), dp(14), dp(30), dp(14));
        cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        coverBox.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        card.addView(coverBox, new LinearLayout.LayoutParams(-1, dp(110)));

        titleTv = text("NAMA MUSIK", 20, C_TEXT);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setPadding(dp(6), dp(6), dp(6), 0);
        card.addView(titleTv);
        artistTv = text("PEMILIK MUSIK", 14, C_SUB);
        artistTv.setSingleLine(true);
        artistTv.setEllipsize(TextUtils.TruncateAt.END);
        artistTv.setPadding(dp(6), 0, dp(6), 0);
        card.addView(artistTv);

        progress = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(3));
        pp.setMargins(dp(6), dp(8), dp(6), dp(4));
        card.addView(progress, pp);

        LinearLayout ctl = new LinearLayout(act);
        ctl.setGravity(Gravity.CENTER);
        ImageView prev = iconBtn(R.drawable.ic_music_prev, 0xFFD9B8AE, C_BTN, 40, v -> step(-1));
        playBtn = iconBtn(R.drawable.ic_music_play, 0xFFD9B8AE, C_BTN, 56, v -> togglePlay());
        ImageView next = iconBtn(R.drawable.ic_music_next, 0xFFD9B8AE, C_BTN, 40, v -> step(1));
        makeRound(prev);
        makeRound(playBtn);
        makeRound(next);
        ctl.addView(prev, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(56), dp(56));
        plp.setMargins(dp(10), 0, dp(10), 0);
        ctl.addView(playBtn, plp);
        ctl.addView(next, new LinearLayout.LayoutParams(dp(40), dp(40)));
        card.addView(ctl, new LinearLayout.LayoutParams(-1, -2));

        // tombol ulang otomatis, pojok kiri bawah pemutar
        repeatBtn = iconBtn(R.drawable.ic_music_repeat, 0xFFD9B8AE, C_BTN, 36, v -> {
            repeat = !repeat;
            if (mp != null) {
                try { mp.setLooping(repeat); } catch (Throwable ignored) { }
            }
            Toast.makeText(act, repeat ? "Ulang otomatis: nyala" : "Ulang otomatis: mati", Toast.LENGTH_SHORT).show();
            refresh();
        });
        makeRound(repeatBtn);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(36), dp(36));
        rlp.topMargin = dp(4);
        card.addView(repeatBtn, rlp);

        playerView.addView(card, new LinearLayout.LayoutParams(-1, -2));
    }

    // ---- UI pencarian + history ----

    private void buildSearch() {
        searchView = new LinearLayout(act);
        searchView.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(act);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("<", 22, C_TITLE);
        back.setGravity(Gravity.CENTER);
        back.setBackground(bg(C_ROW, 10));
        back.setOnClickListener(v -> showSearch(false));
        bar.addView(back, new LinearLayout.LayoutParams(dp(36), dp(36)));

        input = new EditText(act);
        input.setHint("Cari lagu");
        input.setHintTextColor(0xFF8A8A8A);
        input.setTextColor(C_TEXT);
        input.setTextSize(15);
        if (font != null) input.setTypeface(font);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setBackground(bg(C_ROW, 10));
        input.setPadding(dp(12), 0, dp(12), 0);
        input.setOnEditorActionListener((v, id, e) -> {
            doSearch(input.getText().toString());
            return true;
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        ilp.setMargins(dp(6), 0, dp(40), 0);
        bar.addView(input, ilp);
        searchView.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        ScrollView sc = new ScrollView(act);
        sc.setVerticalScrollBarEnabled(false);
        resultBox = new LinearLayout(act);
        resultBox.setOrientation(LinearLayout.VERTICAL);
        sc.addView(resultBox, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, 0, 1f);
        slp.topMargin = dp(8);
        searchView.addView(sc, slp);
    }

    private void showSearch(boolean on) {
        searching = on;
        playerView.setVisibility(on ? View.GONE : View.VISIBLE);
        searchView.setVisibility(on ? View.VISIBLE : View.GONE);
        InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (on) {
            showHistory();
            input.requestFocus();
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        } else if (imm != null) {
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
    }

    private List<String> history() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefsHolder.p().getString(KEY_HISTORY, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) { }
        return out;
    }

    private void saveHistory(List<String> l) {
        prefsHolder.p().edit().putString(KEY_HISTORY, new JSONArray(l).toString()).apply();
    }

    private void addHistory(String q) {
        List<String> l = history();
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).equalsIgnoreCase(q)) l.remove(i);
        l.add(0, q);
        while (l.size() > MAX_HISTORY) l.remove(l.size() - 1);
        saveHistory(l);
    }

    private void showHistory() {
        resultBox.removeAllViews();
        final List<String> l = history();
        if (l.isEmpty()) {
            TextView t = text("Belum ada riwayat pencarian", 14, C_SUB);
            t.setPadding(dp(6), dp(10), 0, 0);
            resultBox.addView(t);
            return;
        }
        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("RIWAYAT", 16, C_TITLE);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView clear = text("HAPUS SEMUA", 12, C_ACCENT);
        clear.setOnClickListener(v -> {
            saveHistory(new ArrayList<>());
            showHistory();
        });
        head.addView(clear);
        resultBox.addView(head, new LinearLayout.LayoutParams(-1, -2));
        for (final String q : l) {
            LinearLayout r = new LinearLayout(act);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setBackground(bg(C_ROW, 10));
            r.setPadding(dp(8), dp(6), dp(4), dp(6));
            ImageView ic = new ImageView(act);
            ic.setImageResource(R.drawable.ic_music_history);
            ic.setColorFilter(C_SUB);
            r.addView(ic, new LinearLayout.LayoutParams(dp(20), dp(20)));
            TextView t = text(q, 15, C_TEXT);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
            tl.setMarginStart(dp(10));
            r.addView(t, tl);
            TextView del = text("X", 15, C_SUB);
            del.setGravity(Gravity.CENTER);
            del.setOnClickListener(v -> {
                List<String> cur = history();
                cur.remove(q);
                saveHistory(cur);
                showHistory();
            });
            r.addView(del, new LinearLayout.LayoutParams(dp(32), dp(28)));
            r.setOnClickListener(v -> {
                input.setText(q);
                doSearch(q);
            });
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            rl.topMargin = dp(6);
            resultBox.addView(r, rl);
        }
    }

    private void doSearch(final String raw) {
        final String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) {
            showHistory();
            return;
        }
        addHistory(q);
        InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        resultBox.removeAllViews();
        TextView t = text("Mencari...", 14, C_SUB);
        t.setPadding(dp(6), dp(10), 0, 0);
        resultBox.addView(t);
        new Thread(() -> {
            List<MusicClient.Song> res = null;
            String err = null;
            try {
                res = MusicClient.search(q);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final List<MusicClient.Song> fr = res;
            final String fe = err;
            H.post(() -> showResults(fr, fe));
        }, "music-search").start();
    }

    private void showResults(List<MusicClient.Song> res, String err) {
        resultBox.removeAllViews();
        if (res == null || res.isEmpty()) {
            TextView t = text(res == null ? "Gagal mencari: " + (err == null ? "tidak ada koneksi" : err) : "Lagu tidak ditemukan", 14, C_SUB);
            t.setPadding(dp(6), dp(10), 0, 0);
            resultBox.addView(t);
            return;
        }
        final List<MusicClient.Song> list = res;
        for (int i = 0; i < list.size(); i++) {
            final int pos = i;
            MusicClient.Song s = list.get(i);
            LinearLayout r = new LinearLayout(act);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setBackground(bg(C_ROW, 10));
            r.setPadding(dp(6), dp(6), dp(8), dp(6));
            // ikon lagu (thumbnail)
            ImageView th = new ImageView(act);
            th.setScaleType(ImageView.ScaleType.CENTER_CROP);
            th.setBackground(bg(0xFF1E2028, 8));
            th.setImageResource(R.drawable.ic_music_note);
            th.setPadding(dp(8), dp(8), dp(8), dp(8));
            r.addView(th, new LinearLayout.LayoutParams(dp(44), dp(44)));
            loadThumb(s.thumb, th);
            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tt = text(s.title, 15, C_TEXT);
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            TextView ta = text(s.artist, 12, C_SUB);
            ta.setSingleLine(true);
            ta.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tt);
            col.addView(ta);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
            cl.setMarginStart(dp(10));
            r.addView(col, cl);
            r.setOnClickListener(v -> {
                queue.clear();
                queue.addAll(list);
                playIndex(pos);
                showSearch(false);
            });
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            rl.topMargin = dp(6);
            resultBox.addView(r, rl);
        }
    }

    private void loadThumb(final String url, final ImageView target) {
        if (url == null || url.isEmpty()) return;
        Bitmap c = thumbs.get(url);
        if (c != null) {
            applyThumb(target, c);
            return;
        }
        target.setTag(url);
        new Thread(() -> {
            try {
                HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
                con.setConnectTimeout(8000);
                con.setReadTimeout(8000);
                InputStream in = con.getInputStream();
                Bitmap b = BitmapFactory.decodeStream(in);
                in.close();
                if (b != null) {
                    thumbs.put(url, b);
                    H.post(() -> {
                        if (url.equals(target.getTag())) applyThumb(target, b);
                    });
                }
            } catch (Exception ignored) { }
        }, "music-thumb").start();
    }

    private void applyThumb(ImageView v, Bitmap b) {
        v.setPadding(0, 0, 0, 0);
        v.setImageBitmap(b);
    }

    // ---- refresh tampilan ----

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!attachedTick) return;
            try {
                if (mp != null && !preparing && progress != null) {
                    int d = mp.getDuration();
                    if (d > 0) progress.setProgress((int) (mp.getCurrentPosition() * 1000L / d));
                }
            } catch (Throwable ignored) { }
            H.postDelayed(this, 500);
        }
    };

    private void refresh() {
        if (titleTv == null) return;
        MusicClient.Song s = index >= 0 && index < queue.size() ? queue.get(index) : null;
        if (s == null) {
            titleTv.setText("NAMA MUSIK");
            artistTv.setText("PEMILIK MUSIK");
            cover.setImageResource(R.drawable.ic_music_note);
            cover.setPadding(dp(30), dp(14), dp(30), dp(14));
            cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        } else {
            titleTv.setText(s.title);
            artistTv.setText(s.artist);
            Bitmap b = s.thumb == null ? null : thumbs.get(s.thumb);
            if (b != null) {
                cover.setPadding(0, 0, 0, 0);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setImageBitmap(b);
            } else {
                cover.setImageResource(R.drawable.ic_music_note);
                cover.setPadding(dp(30), dp(14), dp(30), dp(14));
                cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
                if (s.thumb != null) {
                    cover.setTag(s.thumb);
                    final String u = s.thumb;
                    new Thread(() -> {
                        try {
                            HttpURLConnection con = (HttpURLConnection) new URL(u).openConnection();
                            con.setConnectTimeout(8000);
                            con.setReadTimeout(8000);
                            InputStream in = con.getInputStream();
                            Bitmap bm = BitmapFactory.decodeStream(in);
                            in.close();
                            if (bm != null) {
                                thumbs.put(u, bm);
                                H.post(() -> refresh());
                            }
                        } catch (Exception ignored) { }
                    }, "music-cover").start();
                }
            }
        }
        boolean playing = mp != null && !preparing && safePlaying();
        playBtn.setImageResource(playing ? R.drawable.ic_music_pause : R.drawable.ic_music_play);
        repeatBtn.setImageResource(R.drawable.ic_music_repeat);
        repeatBtn.setBackground(round(repeat ? C_ON : C_BTN));
        if (s == null) progress.setProgress(0);
    }

    private static boolean safePlaying() {
        try {
            return mp != null && mp.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- kontrol pemutar (statis) ----

    private static void notifyUi() {
        Runnable l = listener;
        if (l != null) l.run();
    }

    private static void togglePlay() {
        if (mp == null) {
            if (index < 0 && !queue.isEmpty()) playIndex(0);
            else if (index >= 0) playIndex(index);
            return;
        }
        try {
            if (mp.isPlaying()) mp.pause();
            else mp.start();
        } catch (Throwable ignored) { }
        updateSession();
        notifyUi();
    }

    private static void step(int d) {
        if (queue.isEmpty()) return;
        int n = index + d;
        if (n < 0) n = queue.size() - 1;
        if (n >= queue.size()) n = 0;
        playIndex(n);
    }

    private static void playIndex(int i) {
        if (i < 0 || i >= queue.size()) return;
        index = i;
        preparing = true;
        final long my = ++token;
        final MusicClient.Song s = queue.get(i);
        releasePlayer();
        notifyUi();
        new Thread(() -> {
            String url = null;
            String err = null;
            try {
                url = MusicClient.streamUrl(s.id);
                if (url == null) err = "lagu tidak bisa diputar";
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fu = url, fe = err;
            H.post(() -> {
                if (my != token) return;
                if (fu == null) {
                    preparing = false;
                    toast("Gagal memutar: " + fe);
                    notifyUi();
                    return;
                }
                startPlayer(fu, my);
            });
        }, "music-stream").start();
    }

    private static void startPlayer(String url, final long my) {
        try {
            MediaPlayer p = new MediaPlayer();
            mp = p;
            p.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            Map<String, String> hdr = new HashMap<>();
            hdr.put("User-Agent", MusicClient.STREAM_UA);
            p.setDataSource(appCtx, Uri.parse(url), hdr);
            p.setLooping(repeat);
            p.setOnPreparedListener(m -> {
                if (my != token) return;
                preparing = false;
                m.start();
                ensureSession();
                updateSession();
                notifyUi();
            });
            p.setOnCompletionListener(m -> {
                if (my != token) return;
                if (!repeat) step(1);
            });
            p.setOnErrorListener((m, what, extra) -> {
                if (my == token) {
                    preparing = false;
                    toast("Gagal memutar lagu (" + what + ")");
                    notifyUi();
                }
                return true;
            });
            p.prepareAsync();
        } catch (Throwable t) {
            preparing = false;
            toast("Gagal memutar: " + t.getMessage());
            notifyUi();
        }
    }

    private static void releasePlayer() {
        if (mp != null) {
            try { mp.release(); } catch (Throwable ignored) { }
            mp = null;
        }
    }

    private static void ensureSession() {
        if (session != null || appCtx == null) return;
        try {
            session = new MediaSession(appCtx, "MojoMusic");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { togglePlay(); }
                @Override public void onPause() { togglePlay(); }
                @Override public void onSkipToNext() { step(1); }
                @Override public void onSkipToPrevious() { step(-1); }
            });
            session.setActive(true);
        } catch (Throwable ignored) {
            session = null;
        }
    }

    private static void updateSession() {
        if (session == null) return;
        try {
            MusicClient.Song s = index >= 0 && index < queue.size() ? queue.get(index) : null;
            if (s != null) {
                MediaMetadata.Builder b = new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, s.title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, s.artist);
                int d = mp != null && !preparing ? mp.getDuration() : 0;
                if (d > 0) b.putLong(MediaMetadata.METADATA_KEY_DURATION, d);
                else if (s.durationMs > 0) b.putLong(MediaMetadata.METADATA_KEY_DURATION, s.durationMs);
                Bitmap bm = s.thumb == null ? null : thumbs.get(s.thumb);
                if (bm != null) b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bm);
                session.setMetadata(b.build());
            }
            boolean playing = safePlaying();
            long pos = 0;
            try { if (mp != null && !preparing) pos = mp.getCurrentPosition(); } catch (Throwable ignored) { }
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, playing ? 1f : 0f)
                    .build());
        } catch (Throwable ignored) { }
    }

    private static void toast(String s) {
        if (appCtx != null) Toast.makeText(appCtx, s, Toast.LENGTH_SHORT).show();
    }

    // ---- helper tampilan ----

    private int dp(float v) {
        return (int) (v * density + 0.5f);
    }

    private GradientDrawable bg(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    private void makeRound(ImageView v) {
        v.setBackground(round(C_BTN));
    }

    private ImageView iconBtn(int res, int tint, int fill, int sizeDp, View.OnClickListener l) {
        ImageView b = new ImageView(act);
        b.setImageResource(res);
        b.setColorFilter(tint);
        int p = dp(sizeDp * 0.25f);
        b.setPadding(p, p, p, p);
        if (fill != 0) b.setBackground(bg(fill, 10));
        b.setClickable(true);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (font != null) t.setTypeface(font);
        return t;
    }
}
