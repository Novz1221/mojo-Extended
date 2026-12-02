package git.artdeell.mojo.social;

import android.app.Activity;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.contentbrowser.ImageLoader;
import git.artdeell.mojo.social.music.MusicHistory;
import git.artdeell.mojo.social.music.MusicPlayer;
import git.artdeell.mojo.social.music.MusicTrack;
import git.artdeell.mojo.social.music.YouTubeMusicApi;
import git.artdeell.mojo.utils.M3Dialog;

import java.util.List;

/**
 * Menu Musik di dalam game: kartu pemutar (sampul, judul, pemilik, prev / play / next, ulang otomatis)
 * dan layar pencarian dengan riwayat serta ikon di setiap lagu.
 */
public final class MusicPanel {
    private static final int C_CARD = 0xFF262932, C_BTN = 0xFF3A3D47, C_ROW = 0xFF474747, C_PLAYING = 0xFF3C4A66;
    private static final int C_BLUE = 0xFFA8C7FA, C_BLUE_TEXT = 0xFF1B3A6B, C_TITLE = 0xFFC6C6C6, C_TEXT = 0xFFE6E6E6;
    private static final int C_SUB = 0xFFB0B0B0, C_ERROR = 0xFFFF8A80, C_COVER_TOP = 0xFF18E0E0, C_CHIP = 0xFF3C3C3C;

    private final Activity act;
    private final Typeface font;
    private final float density;
    private final MusicPlayer player;
    private final MusicHistory history;

    private final FrameLayout root;
    private final LinearLayout playerView;
    private final LinearLayout searchView;

    // pemutar
    private ImageView cover;
    private TextView coverHint, title, artist;
    private ImageView btnPlay, btnRepeat;
    private String shownThumb = "";

    // pencarian
    private TextView bar;
    private LinearLayout listBody;
    private ScrollView listScroll;
    private List<MusicTrack> results;
    private String query = "";
    private String status;
    private boolean statusError;
    private int searchGen;

    private final MusicPlayer.Listener listener = this::refresh;

    public interface Expander {
        void expand(boolean big);
    }

    private Runnable onClose;
    private Expander onExpand;

    /** Dipasang oleh SocialOverlay: tombol X menutup panel; layar pencarian meminta panel diperbesar. */
    public MusicPanel host(Runnable close, Expander expand) {
        this.onClose = close;
        this.onExpand = expand;
        return this;
    }

    public MusicPanel(Activity act, Typeface font) {
        this.act = act;
        this.font = font;
        this.density = act.getResources().getDisplayMetrics().density;
        this.player = MusicPlayer.get(act);
        this.history = new MusicHistory(act);

        root = new FrameLayout(act);
        playerView = buildPlayer();
        searchView = buildSearch();
        searchView.setVisibility(View.GONE);
        root.addView(playerView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(searchView, new FrameLayout.LayoutParams(-1, -1));

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                player.addListener(listener);
                refresh();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                player.removeListener(listener);
            }
        });
        refresh();
    }

    public View view() {
        return root;
    }

    // ------------------------------------------------------------------ kartu pemutar

    private LinearLayout buildPlayer() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);

        // judul + tombol cari di pojok kanan atas
        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView close = circle(R.drawable.ic_m3_close, 36, 0xFFE8003B, 0xFFFFFFFF, v -> {
            if (onClose != null) onClose.run();
        });
        head.addView(close, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView ttl = label("MUSIK", 20, C_TITLE, true);
        ttl.setPadding(dp(10), 0, 0, 0);
        head.addView(ttl);
        head.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        ImageView search = circle(R.drawable.ic_m3_search, 36, C_BTN, 0xFFFFFFFF, v -> showSearch());
        head.addView(search, new LinearLayout.LayoutParams(dp(36), dp(36)));
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));

        // kartu
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(C_CARD, 16));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        cardLp.topMargin = dp(8);
        col.addView(card, cardLp);

        // sampul dengan gradasi cyan ke warna kartu
        FrameLayout coverFrame = new FrameLayout(act);
        GradientDrawable grad = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{C_COVER_TOP, C_CARD});
        coverFrame.setBackground(grad);
        final int radius = dp(16);
        coverFrame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                // bagian bawah dibuat keluar dari tampilan supaya hanya sudut atas yang membulat
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight() + radius, radius);
            }
        });
        coverFrame.setClipToOutline(true);
        cover = new ImageView(act);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverFrame.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        View fade = new View(act);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, C_CARD}));
        coverFrame.addView(fade, new FrameLayout.LayoutParams(-1, -1));
        coverHint = label("", 16, 0xFFFFFFFF, false);
        coverHint.setGravity(Gravity.CENTER);
        coverFrame.addView(coverHint, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        card.addView(coverFrame, new LinearLayout.LayoutParams(-1, 0, 1f));

        title = label("", 22, C_TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.leftMargin = dp(14);
        tl.rightMargin = dp(14);
        card.addView(title, tl);
        artist = label("", 15, C_SUB, true);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.leftMargin = dp(14);
        al.rightMargin = dp(14);
        card.addView(artist, al);

        // prev / play-pause / next
        LinearLayout controls = new LinearLayout(act);
        controls.setGravity(Gravity.CENTER);
        ImageView prev = circle(R.drawable.ic_music_prev, 46, C_BTN, 0xFFFFFFFF, v -> player.prev());
        btnPlay = circle(R.drawable.ic_music_play, 62, C_BTN, 0xFFFFFFFF, v -> onPlayPause());
        ImageView next = circle(R.drawable.ic_music_next, 46, C_BTN, 0xFFFFFFFF, v -> player.next());
        controls.addView(prev, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(dp(62), dp(62));
        pl.leftMargin = dp(14);
        pl.rightMargin = dp(14);
        controls.addView(btnPlay, pl);
        controls.addView(next, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = dp(10);
        card.addView(controls, cl);

        // tombol ulang otomatis di pojok kiri bawah
        LinearLayout bottom = new LinearLayout(act);
        bottom.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnRepeat = circle(R.drawable.ic_music_repeat, 40, C_BTN, 0xFFFFFFFF, v -> player.setRepeat(!player.isRepeat()));
        bottom.addView(btnRepeat, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = dp(6);
        bl.leftMargin = dp(10);
        bl.bottomMargin = dp(10);
        card.addView(bottom, bl);
        return col;
    }

    private void onPlayPause() {
        if (player.current() == null) {
            showSearch();
            return;
        }
        player.toggle();
    }

    /** Sinkronkan tampilan dengan status pemutar. */
    private void refresh() {
        MusicTrack t = player.current();
        title.setText(t != null ? t.title : "BELUM ADA LAGU");
        if (player.error() != null) {
            artist.setTextColor(C_ERROR);
            artist.setText(player.error());
        } else {
            artist.setTextColor(C_SUB);
            if (player.isLoading()) artist.setText(player.stage().isEmpty() ? "Memuat…" : player.stage());
            else artist.setText(t != null ? t.artist : "Ketuk tombol cari untuk memilih lagu");
        }
        String thumb = t != null ? YouTubeMusicApi.resize(t.thumb, 544) : "";
        if (!thumb.equals(shownThumb)) {
            shownThumb = thumb;
            if (thumb.isEmpty()) cover.setImageDrawable(null);
            else ImageLoader.load(cover, thumb, 544);
        }
        coverHint.setVisibility(thumb.isEmpty() ? View.VISIBLE : View.GONE);
        btnPlay.setImageResource(player.isPlaying() ? R.drawable.ic_music_pause : R.drawable.ic_music_play);
        btnPlay.setAlpha(player.isLoading() ? 0.5f : 1f);
        boolean rep = player.isRepeat();
        btnRepeat.setBackground(circleBg(rep ? C_BLUE : C_BTN));
        btnRepeat.setColorFilter(rep ? C_BLUE_TEXT : 0xFFFFFFFF);
        if (searchView.getVisibility() == View.VISIBLE) renderSearch();
    }

    // ------------------------------------------------------------------ pencarian

    private LinearLayout buildSearch() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = circle(R.drawable.ic_m3_back, 40, C_BTN, 0xFFFFFFFF, v -> hideSearch());
        head.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        bar = label("", 15, C_TEXT, false);
        bar.setSingleLine(true);
        bar.setEllipsize(TextUtils.TruncateAt.END);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), 0, dp(14), 0);
        bar.setBackground(bg(C_ROW, 20));
        bar.setClickable(true);
        bar.setOnClickListener(v -> askQuery());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        bp.leftMargin = dp(8);
        bp.rightMargin = dp(8);
        head.addView(bar, bp);
        ImageView hist = circle(R.drawable.ic_music_history, 40, C_BTN, 0xFFFFFFFF, v -> {
            searchGen++;
            results = null;
            status = null;
            renderSearch();
        });
        head.addView(hist, new LinearLayout.LayoutParams(dp(40), dp(40)));
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));

        listScroll = new ScrollView(act);
        listScroll.setVerticalScrollBarEnabled(false);
        listBody = new LinearLayout(act);
        listBody.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listBody, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, 0, 1f);
        ll.topMargin = dp(10);
        col.addView(listScroll, ll);
        return col;
    }

    private void showSearch() {
        playerView.setVisibility(View.GONE);
        searchView.setVisibility(View.VISIBLE);
        if (onExpand != null) onExpand.expand(true);
        renderSearch();
    }

    private void hideSearch() {
        searchView.setVisibility(View.GONE);
        playerView.setVisibility(View.VISIBLE);
        if (onExpand != null) onExpand.expand(false);
    }

    private void askQuery() {
        M3Dialog.input(act, "Cari lagu", "Judul atau nama artis", query, "Cari", text -> {
            runSearch(text);
            return true;
        });
    }

    private void runSearch(String raw) {
        final String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) return;
        query = q;
        history.add(q);
        final int gen = ++searchGen;
        results = null;
        status = "Mencari…";
        statusError = false;
        renderSearch();
        MojoApplication.sExecutorService.execute(() -> {
            List<MusicTrack> found = null;
            String err = null;
            try {
                found = YouTubeMusicApi.search(q);
            } catch (Exception e) {
                err = "Pencarian gagal: " + (e.getMessage() != null ? e.getMessage() : "periksa koneksi");
            }
            final List<MusicTrack> fr = found;
            final String fe = err;
            root.post(() -> {
                if (gen != searchGen || !root.isAttachedToWindow()) return;
                results = fr;
                status = fe != null ? fe : (fr == null || fr.isEmpty() ? "Tidak ada hasil untuk \"" + q + "\"" : null);
                statusError = fe != null;
                renderSearch();
            });
        });
    }

    private void renderSearch() {
        bar.setText(query.isEmpty() ? "Ketuk untuk mencari lagu…" : query);
        bar.setTextColor(query.isEmpty() ? C_SUB : C_TEXT);
        listBody.removeAllViews();
        if (status != null) {
            listBody.addView(note(status, statusError ? C_ERROR : C_SUB));
            return;
        }
        if (results != null && !results.isEmpty()) {
            MusicTrack now = player.current();
            for (int i = 0; i < results.size(); i++) listBody.addView(songRow(results, i, now));
            listScroll.scrollTo(0, 0);
            return;
        }
        renderHistory();
    }

    private void renderHistory() {
        List<String> items = history.list();
        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(label("RIWAYAT PENCARIAN", 13, C_SUB, true));
        head.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        if (!items.isEmpty()) {
            TextView clear = chip("HAPUS", 11);
            clear.setOnClickListener(v -> {
                history.clear();
                renderSearch();
            });
            head.addView(clear);
        }
        listBody.addView(head, new LinearLayout.LayoutParams(-1, -2));
        if (items.isEmpty()) {
            listBody.addView(note("Belum ada riwayat pencarian", C_SUB));
            return;
        }
        for (String item : items) {
            LinearLayout row = new LinearLayout(act);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(8), dp(10));
            row.setBackground(bg(C_ROW, 12));
            row.setClickable(true);
            row.setOnClickListener(v -> runSearch(item));
            ImageView ic = new ImageView(act);
            ic.setImageResource(R.drawable.ic_music_history);
            ic.setColorFilter(C_SUB);
            row.addView(ic, new LinearLayout.LayoutParams(dp(20), dp(20)));
            TextView text = label(item, 15, C_TEXT, false);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
            tp.leftMargin = dp(10);
            row.addView(text, tp);
            ImageView x = new ImageView(act);
            x.setImageResource(R.drawable.ic_m3_close);
            x.setColorFilter(C_SUB);
            x.setPadding(dp(6), dp(6), dp(6), dp(6));
            x.setClickable(true);
            x.setOnClickListener(v -> {
                history.remove(item);
                renderSearch();
            });
            row.addView(x, new LinearLayout.LayoutParams(dp(32), dp(32)));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.topMargin = dp(6);
            listBody.addView(row, rp);
        }
    }

    /** Satu baris lagu: ikon not musik (diganti sampul kalau ada), judul, artis dan durasi. */
    private View songRow(List<MusicTrack> list, int i, MusicTrack now) {
        MusicTrack t = list.get(i);
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(12), dp(8));
        boolean playing = now != null && now.id.equals(t.id);
        row.setBackground(bg(playing ? C_PLAYING : C_ROW, 12));
        row.setClickable(true);
        row.setOnClickListener(v -> {
            player.playQueue(list, i);
            hideSearch();
        });

        FrameLayout icon = new FrameLayout(act);
        icon.setBackground(bg(0xFF2B2E36, 10));
        icon.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        icon.setClipToOutline(true);
        ImageView note = new ImageView(act);
        note.setImageResource(R.drawable.ic_song_note);
        note.setPadding(dp(8), dp(8), dp(8), dp(8));
        icon.addView(note, new FrameLayout.LayoutParams(-1, -1));
        ImageView thumb = new ImageView(act);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        icon.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
        ImageLoader.load(thumb, t.thumb, 120);
        row.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout text = new LinearLayout(act);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView name = label(t.title, 14, C_TEXT, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(name);
        String sub = t.artist + (t.duration.isEmpty() ? "" : (t.artist.isEmpty() ? "" : "  •  ") + t.duration);
        TextView by = label(sub, 11, C_SUB, false);
        by.setSingleLine(true);
        by.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(by);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        tp.leftMargin = dp(10);
        row.addView(text, tp);

        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = dp(6);
        row.setLayoutParams(rp);
        return row;
    }

    // ------------------------------------------------------------------ helper tampilan

    private int dp(float v) {
        return (int) (v * density + 0.5f);
    }

    private GradientDrawable bg(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable circleBg(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private ImageView circle(int icon, int sizeDp, int bgColor, int tint, View.OnClickListener click) {
        ImageView b = new ImageView(act);
        b.setImageResource(icon);
        b.setColorFilter(tint);
        int pad = dp(sizeDp * 0.27f);
        b.setPadding(pad, pad, pad, pad);
        b.setBackground(circleBg(bgColor));
        b.setClickable(true);
        b.setOnClickListener(click);
        return b;
    }

    private TextView label(String text, float sp, int color, boolean pixel) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (pixel && font != null) t.setTypeface(font);
        return t;
    }

    private TextView chip(String text, float sp) {
        TextView t = label(text, sp, C_TITLE, true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setBackground(bg(C_CHIP, 14));
        t.setClickable(true);
        return t;
    }

    private TextView note(String text, int color) {
        TextView t = label(text, 13, color, false);
        t.setPadding(dp(4), dp(12), dp(4), dp(12));
        return t;
    }
}
