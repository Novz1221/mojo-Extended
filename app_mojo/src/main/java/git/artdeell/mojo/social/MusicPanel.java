package git.artdeell.mojo.social;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.contentbrowser.ImageLoader;
import git.artdeell.mojo.social.music.MusicHistory;
import git.artdeell.mojo.social.music.MusicPlayer;
import git.artdeell.mojo.social.music.MusicPlaylist;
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
    private final MusicPlaylist playlist;

    private final FrameLayout root;
    private final LinearLayout playerView;
    private final LinearLayout searchView;
    private final LinearLayout playlistView;

    // pemutar
    private ImageView cover;
    private TextView coverHint, title, artist;
    private ImageView btnPlay, btnRepeat;
    private String shownThumb = "";
    private SeekBar seek;
    private TextView timeNow, timeTotal;
    private boolean seeking;

    // lirik (LRCLIB), tanpa akses notifikasi: dibaca langsung dari posisi pemutar
    private LyricsClient lyricsClient;
    private List<LyricsClient.Line> lyrics;
    private String lyricsFor = "";
    private LinearLayout lyricBox;
    private TextView lyricNow, lyricNext;
    private int lyricIdx = -2;
    private final android.os.Handler tickHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateLyricLine();
            tickHandler.postDelayed(this, 250);
        }
    };

    // animasi
    private View current;                 // layar yang sedang tampil (pemutar / cari / playlist)
    private boolean animSearch, animPlaylist;
    private ValueAnimator volAnim, seekAnim;
    private boolean volShown;
    private float volFrac;
    private String shownTrackId;
    private boolean lastPlaying;

    // volume + playlist
    private LinearLayout volumeRow;
    private SeekBar volSeek;
    private TextView volText;
    private LinearLayout plBody;
    private ScrollView plScroll;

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
        this.playlist = new MusicPlaylist(act);

        root = new FrameLayout(act);
        playerView = buildPlayer();
        searchView = buildSearch();
        searchView.setVisibility(View.GONE);
        playlistView = buildPlaylist();
        playlistView.setVisibility(View.GONE);
        root.addView(playerView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(searchView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(playlistView, new FrameLayout.LayoutParams(-1, -1));
        current = playerView;

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                player.addListener(listener);
                if (lyricsClient == null) lyricsClient = new LyricsClient(act);
                tickHandler.removeCallbacks(tick);
                tickHandler.post(tick);
                refresh();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                player.removeListener(listener);
                tickHandler.removeCallbacks(tick);
                if (lyricsClient != null) {
                    lyricsClient.shutdown();
                    lyricsClient = null;
                }
                lyricsFor = "";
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
        // urutan di kanan: playlist, volume, cari
        ImageView list = circle(R.drawable.ic_music_playlist, 36, C_BTN, 0xFFFFFFFF, v -> showPlaylist());
        head.addView(list, btnLp(36, 0));
        ImageView vol = circle(R.drawable.ic_music_volume, 36, C_BTN, 0xFFFFFFFF, v -> toggleVolume());
        head.addView(vol, btnLp(36, 6));
        ImageView search = circle(R.drawable.ic_m3_search, 36, C_BTN, 0xFFFFFFFF, v -> showSearch());
        head.addView(search, btnLp(36, 6));
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));

        // pengatur volume musik: muncul di bawah judul saat tombol suara diketuk
        volumeRow = buildVolumeRow();
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.topMargin = dp(8);
        col.addView(volumeRow, vlp);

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
        lyricBox = new LinearLayout(act);
        lyricBox.setOrientation(LinearLayout.VERTICAL);
        lyricBox.setGravity(Gravity.CENTER_HORIZONTAL);
        lyricBox.setPadding(dp(12), 0, dp(12), dp(4));
        lyricBox.setVisibility(View.GONE);
        lyricNow = label("", 16, 0xFFFFFFFF, false);
        lyricNow.setGravity(Gravity.CENTER);
        lyricNow.setMaxLines(2);
        lyricNow.setEllipsize(TextUtils.TruncateAt.END);
        lyricNow.setShadowLayer(dp(3), 0, 0, 0xFF000000);
        lyricNext = label("", 12, 0xB0FFFFFF, false);
        lyricNext.setGravity(Gravity.CENTER);
        lyricNext.setMaxLines(1);
        lyricNext.setEllipsize(TextUtils.TruncateAt.END);
        lyricNext.setShadowLayer(dp(3), 0, 0, 0xFF000000);
        lyricBox.addView(lyricNow, new LinearLayout.LayoutParams(-1, -2));
        lyricBox.addView(lyricNext, new LinearLayout.LayoutParams(-1, -2));
        coverFrame.addView(lyricBox, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        card.addView(coverFrame, new LinearLayout.LayoutParams(-1, 0, 1f));

        title = label("", 18, C_TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.leftMargin = dp(14);
        tl.rightMargin = dp(14);
        card.addView(title, tl);
        artist = label("", 13, C_SUB, true);
        artist.setMaxLines(3);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.leftMargin = dp(14);
        al.rightMargin = dp(14);
        card.addView(artist, al);

        // penggeser waktu: menit:detik — slider — durasi
        LinearLayout seekRow = new LinearLayout(act);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekRow.setPadding(dp(10), 0, dp(10), 0);
        timeNow = label("0:00", 11, C_SUB, false);
        timeTotal = label("0:00", 11, C_SUB, false);
        seek = new SeekBar(act);
        seek.setMax(1000);
        seek.setPadding(dp(8), 0, dp(8), 0);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(C_BLUE));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(C_BLUE);
        thumb.setSize(dp(14), dp(14));
        seek.setThumb(thumb);
        seek.setSplitTrack(false);
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(C_ROW));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) timeNow.setText(fmt((long) (progress / 1000.0 * totalMs())));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                seeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                seeking = false;
                long total = totalMs();
                if (total > 0) player.seekTo((int) (sb.getProgress() / 1000.0 * total));
            }
        });
        seekRow.addView(timeNow, new LinearLayout.LayoutParams(-2, -2));
        seekRow.addView(seek, new LinearLayout.LayoutParams(0, dp(24), 1f));
        seekRow.addView(timeTotal, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = dp(2);
        card.addView(seekRow, sl);

        // [ulang]  prev / play-pause / next  — tombol ulang di kiri bawah, tidak menimpa tombol lain
        LinearLayout controls = new LinearLayout(act);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        btnRepeat = circle(R.drawable.ic_music_repeat, 28, C_BTN, 0xFFFFFFFF, v -> player.setRepeat(!player.isRepeat()));
        controls.addView(btnRepeat, new LinearLayout.LayoutParams(dp(28), dp(28)));
        controls.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        ImageView prev = circle(R.drawable.ic_music_prev, 32, C_BTN, 0xFFFFFFFF, v -> player.prev());
        btnPlay = circle(R.drawable.ic_music_play, 44, C_BTN, 0xFFFFFFFF, v -> onPlayPause());
        ImageView next = circle(R.drawable.ic_music_next, 32, C_BTN, 0xFFFFFFFF, v -> player.next());
        controls.addView(prev, new LinearLayout.LayoutParams(dp(32), dp(32)));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(dp(44), dp(44));
        pl.leftMargin = dp(6);
        pl.rightMargin = dp(6);
        controls.addView(btnPlay, pl);
        controls.addView(next, new LinearLayout.LayoutParams(dp(32), dp(32)));
        controls.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        controls.addView(new View(act), new LinearLayout.LayoutParams(dp(28), 1)); // penyeimbang agar tombol tengah benar-benar di tengah
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.leftMargin = dp(10);
        cl.rightMargin = dp(10);
        cl.topMargin = dp(2);
        cl.bottomMargin = dp(8);
        card.addView(controls, cl);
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
            artist.setTextSize(10);
            artist.setMaxLines(8);
            artist.setText(player.error());
        } else {
            artist.setTextSize(13);
            artist.setMaxLines(3);
            artist.setTextColor(C_SUB);
            if (player.isLoading()) artist.setText(player.stage().isEmpty() ? "Memuat…" : player.stage());
            else artist.setText(t != null ? t.artist : "Ketuk tombol cari untuk memilih lagu");
        }
        syncLyrics(t);
        String thumb = t != null ? YouTubeMusicApi.resize(t.thumb, 544) : "";
        if (!thumb.equals(shownThumb)) {
            shownThumb = thumb;
            if (thumb.isEmpty()) cover.setImageDrawable(null);
            else ImageLoader.load(cover, thumb, 544);
        }
        coverHint.setVisibility(thumb.isEmpty() ? View.VISIBLE : View.GONE);
        String tid = t != null ? t.id : "";
        if (shownTrackId == null) {
            shownTrackId = tid;
        } else if (!tid.equals(shownTrackId)) {
            shownTrackId = tid;
            animateTrackChange();
        }
        boolean nowPlaying = player.isPlaying();
        if (nowPlaying != lastPlaying) {
            lastPlaying = nowPlaying;
            pop(btnPlay);
        }
        btnPlay.setImageResource(nowPlaying ? R.drawable.ic_music_pause : R.drawable.ic_music_play);
        btnPlay.setAlpha(player.isLoading() ? 0.5f : 1f);
        boolean rep = player.isRepeat();
        btnRepeat.setBackground(circleBg(rep ? C_BLUE : C_BTN));
        btnRepeat.setColorFilter(rep ? C_BLUE_TEXT : 0xFFFFFFFF);
        if (searchView.getVisibility() == View.VISIBLE) renderSearch();
        if (playlistView.getVisibility() == View.VISIBLE) renderPlaylist();
    }

    // ------------------------------------------------------------------ volume

    private LinearLayout.LayoutParams btnLp(int sizeDp, int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        lp.leftMargin = dp(leftMarginDp);
        return lp;
    }

    private LinearLayout buildVolumeRow() {
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(4), dp(12), dp(4));
        row.setBackground(bg(C_CARD, 12));
        row.setVisibility(View.GONE);
        ImageView ic = new ImageView(act);
        ic.setImageResource(R.drawable.ic_music_volume);
        ic.setColorFilter(C_SUB);
        row.addView(ic, new LinearLayout.LayoutParams(dp(20), dp(20)));
        volSeek = new SeekBar(act);
        volSeek.setMax(100);
        volSeek.setPadding(dp(10), 0, dp(10), 0);
        volSeek.setProgressTintList(android.content.res.ColorStateList.valueOf(C_BLUE));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(C_BLUE);
        thumb.setSize(dp(14), dp(14));
        volSeek.setThumb(thumb);
        volSeek.setSplitTrack(false);
        volSeek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(C_ROW));
        volText = label("100%", 11, C_SUB, false);
        volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                volText.setText(progress + "%");
                if (fromUser) player.setVolume(progress / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) { }

            @Override
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(28), 1f);
        sp.leftMargin = dp(6);
        row.addView(volSeek, sp);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(36), -2);
        row.addView(volText, tp);
        return row;
    }

    private void toggleVolume() {
        volShown = !volShown;
        if (volShown) {
            int pct = Math.round(player.getVolume() * 100);
            volSeek.setProgress(pct);
            volText.setText(pct + "%");
        }
        if (volAnim != null) volAnim.cancel();
        final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) volumeRow.getLayoutParams();
        View parent = (View) volumeRow.getParent();
        volumeRow.setVisibility(View.VISIBLE);
        volumeRow.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1, parent.getWidth()), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int full = volumeRow.getMeasuredHeight();
        final int topMargin = dp(8);
        volAnim = ValueAnimator.ofFloat(volFrac, volShown ? 1f : 0f);
        volAnim.setDuration(volShown ? 300 : 220);
        volAnim.setInterpolator(volShown ? new DecelerateInterpolator(2.2f) : new AccelerateInterpolator(1.3f));
        volAnim.addUpdateListener(a -> {
            volFrac = (float) a.getAnimatedValue();
            lp.height = (int) (full * volFrac);
            lp.topMargin = (int) (topMargin * volFrac);
            volumeRow.setAlpha(volFrac);
            volumeRow.setLayoutParams(lp);
        });
        volAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (cancelled) return;
                if (volShown) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    volumeRow.setLayoutParams(lp);
                } else {
                    volumeRow.setVisibility(View.GONE);
                }
            }
        });
        volAnim.start();
    }

    // ------------------------------------------------------------------ animasi

    /** Pindah layar dengan geser + pudar (maju = masuk dari kanan, mundur = masuk dari kiri). */
    private void switchTo(View to, boolean forward) {
        final View from = current;
        if (from == to || to == null) return;
        from.animate().cancel();
        to.animate().cancel();
        float d = dp(30) * (forward ? 1 : -1);
        to.setVisibility(View.VISIBLE);
        to.setAlpha(0f);
        to.setTranslationX(d);
        to.animate().alpha(1f).translationX(0f).setDuration(320)
                .setInterpolator(new DecelerateInterpolator(2.4f)).start();
        from.animate().alpha(0f).translationX(-d * 0.6f).setDuration(210)
                .setInterpolator(new AccelerateInterpolator(1.4f))
                .withEndAction(() -> {
                    if (current != from) from.setVisibility(View.GONE);
                    from.setAlpha(1f);
                    from.setTranslationX(0f);
                }).start();
        current = to;
    }

    /** Baris-baris daftar masuk bergantian (naik sedikit sambil memudar). */
    private void staggerIn(ViewGroup g) {
        int n = Math.min(g.getChildCount(), 12);
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            c.setAlpha(0f);
            c.setTranslationY(dp(16));
            c.animate().alpha(1f).translationY(0f).setStartDelay(40L + i * 32L).setDuration(320)
                    .setInterpolator(new DecelerateInterpolator(2.2f)).start();
        }
    }

    /** Efek tekan: mengecil saat disentuh, kembali melenting saat dilepas. */
    private void pressFx(View v, float pressed) {
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().cancel();
                    view.animate().scaleX(pressed).scaleY(pressed).setDuration(90)
                            .setInterpolator(new DecelerateInterpolator()).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).setDuration(280)
                            .setInterpolator(new OvershootInterpolator(2.6f)).start();
                    break;
                default:
                    break;
            }
            return false; // klik tetap berjalan
        });
    }

    private void pop(View v) {
        v.animate().cancel();
        v.setScaleX(0.78f);
        v.setScaleY(0.78f);
        v.animate().scaleX(1f).scaleY(1f).setDuration(300)
                .setInterpolator(new OvershootInterpolator(2.4f)).start();
    }

    /** Ganti lagu: judul/artis naik sambil memudar masuk, sampul mengendap dari sedikit membesar. */
    private void animateTrackChange() {
        View[] texts = {title, artist};
        for (int i = 0; i < texts.length; i++) {
            View v = texts[i];
            v.animate().cancel();
            v.setAlpha(0f);
            v.setTranslationY(dp(10));
            v.animate().alpha(1f).translationY(0f).setStartDelay(i * 60L).setDuration(340)
                    .setInterpolator(new DecelerateInterpolator(2.2f)).start();
        }
        cover.animate().cancel();
        cover.setAlpha(0.3f);
        cover.setScaleX(1.08f);
        cover.setScaleY(1.08f);
        cover.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(560)
                .setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    /** Geser waktu bergerak halus antar pembaruan. */
    private void setSeekSmooth(int target, boolean smooth) {
        if (seekAnim != null) seekAnim.cancel();
        int cur = seek.getProgress();
        if (!smooth || Math.abs(target - cur) > 60 || target == cur) {
            seek.setProgress(target);
            return;
        }
        seekAnim = ValueAnimator.ofInt(cur, target);
        seekAnim.setDuration(260);
        seekAnim.setInterpolator(new LinearInterpolator());
        seekAnim.addUpdateListener(a -> seek.setProgress((int) a.getAnimatedValue()));
        seekAnim.start();
    }

    // ------------------------------------------------------------------ playlist

    private LinearLayout buildPlaylist() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = circle(R.drawable.ic_m3_back, 40, C_BTN, 0xFFFFFFFF, v -> hidePlaylist());
        head.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView ttl = label("PLAYLIST", 18, C_TITLE, true);
        ttl.setPadding(dp(12), 0, 0, 0);
        head.addView(ttl);
        head.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView addNow = chip("+ LAGU INI", 11);
        addNow.setOnClickListener(v -> {
            MusicTrack t = player.current();
            if (t == null) {
                android.widget.Toast.makeText(act, "Belum ada lagu yang diputar", android.widget.Toast.LENGTH_SHORT).show();
            } else if (playlist.add(t)) {
                android.widget.Toast.makeText(act, "Ditambahkan ke playlist", android.widget.Toast.LENGTH_SHORT).show();
            } else {
                android.widget.Toast.makeText(act, "Sudah ada di playlist", android.widget.Toast.LENGTH_SHORT).show();
            }
            renderPlaylist();
        });
        head.addView(addNow);
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));

        plScroll = new ScrollView(act);
        plScroll.setVerticalScrollBarEnabled(false);
        plBody = new LinearLayout(act);
        plBody.setOrientation(LinearLayout.VERTICAL);
        plScroll.addView(plBody, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, 0, 1f);
        ll.topMargin = dp(10);
        col.addView(plScroll, ll);
        return col;
    }

    private void showPlaylist() {
        animPlaylist = true;
        renderPlaylist();
        switchTo(playlistView, true);
        if (onExpand != null) onExpand.expand(true);
    }

    private void hidePlaylist() {
        switchTo(playerView, false);
        if (onExpand != null) onExpand.expand(false);
    }

    private void renderPlaylist() {
        plBody.removeAllViews();
        boolean anim = animPlaylist;
        animPlaylist = false;
        List<MusicTrack> items = playlist.list();
        if (items.isEmpty()) {
            plBody.addView(note("Playlist masih kosong. Tambahkan lagu lewat tombol + di hasil pencarian, "
                    + "atau ketuk \"+ LAGU INI\" untuk lagu yang sedang diputar.", C_SUB));
            if (anim) staggerIn(plBody);
            return;
        }
        MusicTrack now = player.current();
        for (int i = 0; i < items.size(); i++) plBody.addView(songRow(items, i, now, true));
        if (anim) staggerIn(plBody);
    }

    // ------------------------------------------------------------------ lirik

    private static long parseDuration(String d) {
        try {
            long ms = 0;
            for (String part : d.trim().split(":")) ms = ms * 60 + Long.parseLong(part.trim());
            return ms * 1000;
        } catch (Exception e) {
            return 0;
        }
    }

    private void syncLyrics(MusicTrack t) {
        final String id = t != null ? t.id : "";
        if (id.equals(lyricsFor)) return;
        lyricsFor = id;
        lyrics = null;
        lyricIdx = -2;
        lyricBox.setVisibility(View.GONE);
        if (t == null || lyricsClient == null) return;
        long dur = parseDuration(t.duration);
        if (dur <= 0) dur = player.durationMs();
        lyricsClient.fetch(t.title, t.artist, "", dur, (key, lines) -> {
            if (!id.equals(lyricsFor)) return; // lagu sudah berganti
            lyrics = lines;
            lyricIdx = -2;
            updateLyricLine();
        });
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms) / 1000;
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    private long totalMs() {
        long d = player.durationMs();
        if (d <= 0) {
            MusicTrack t = player.current();
            if (t != null) d = parseDuration(t.duration);
        }
        return d;
    }

    private void updateSeek() {
        if (seek == null || seeking) return;
        long total = totalMs();
        int pos = player.positionMs();
        boolean ok = total > 0 && pos >= 0 && !player.isLoading();
        seek.setEnabled(ok);
        setSeekSmooth(ok ? (int) Math.min(1000, pos * 1000L / total) : 0, ok && player.isPlaying());
        timeNow.setText(fmt(ok ? pos : 0));
        timeTotal.setText(fmt(total));
    }

    private void updateLyricLine() {
        updateSeek();
        List<LyricsClient.Line> ls = lyrics;
        if (ls == null || ls.isEmpty()) {
            if (lyricBox.getVisibility() != View.GONE) lyricBox.setVisibility(View.GONE);
            return;
        }
        int pos = player.positionMs();
        int idx = -1;
        if (pos >= 0) {
            for (int i = 0; i < ls.size(); i++) {
                if (ls.get(i).t <= pos + 150) idx = i;
                else break;
            }
        }
        if (idx == lyricIdx && lyricBox.getVisibility() == View.VISIBLE) return;
        lyricIdx = idx;
        String now = idx >= 0 ? ls.get(idx).text : "";
        String nxt = idx + 1 < ls.size() ? ls.get(idx + 1).text : "";
        lyricNow.setText(now.isEmpty() ? "♪" : now);
        lyricNext.setText(nxt);
        lyricBox.setVisibility(View.VISIBLE);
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
        animSearch = true;
        renderSearch();
        switchTo(searchView, true);
        if (onExpand != null) onExpand.expand(true);
    }

    private void hideSearch() {
        switchTo(playerView, false);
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
                animSearch = true; // hasil baru masuk dengan animasi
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
        boolean anim = animSearch;
        animSearch = false;
        if (status != null) {
            listBody.addView(note(status, statusError ? C_ERROR : C_SUB));
            if (anim) staggerIn(listBody);
            return;
        }
        if (results != null && !results.isEmpty()) {
            MusicTrack now = player.current();
            for (int i = 0; i < results.size(); i++) listBody.addView(songRow(results, i, now, false));
            listScroll.scrollTo(0, 0);
            if (anim) staggerIn(listBody);
            return;
        }
        renderHistory();
        if (anim) staggerIn(listBody);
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
    private View songRow(List<MusicTrack> list, int i, MusicTrack now, boolean inPlaylist) {
        MusicTrack t = list.get(i);
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(12), dp(8));
        boolean playing = now != null && now.id.equals(t.id);
        row.setBackground(bg(playing ? C_PLAYING : C_ROW, 12));
        row.setClickable(true);
        pressFx(row, 0.975f);
        row.setOnClickListener(v -> {
            player.playQueue(list, i);
            if (inPlaylist) hidePlaylist(); else hideSearch();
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

        // tombol di kanan: di hasil pencarian = tambah ke playlist, di playlist = hapus dari playlist
        ImageView action = new ImageView(act);
        boolean added = !inPlaylist && playlist.contains(t.id);
        action.setImageResource(inPlaylist ? R.drawable.ic_m3_close : (added ? R.drawable.ic_m3_check : R.drawable.ic_m3_plus));
        action.setColorFilter(added ? C_BLUE : C_SUB);
        action.setPadding(dp(6), dp(6), dp(6), dp(6));
        action.setClickable(true);
        action.setOnClickListener(v -> {
            if (inPlaylist) {
                playlist.remove(t.id);
                renderPlaylist();
            } else {
                if (playlist.contains(t.id)) playlist.remove(t.id); else playlist.add(t);
                renderSearch();
            }
        });
        row.addView(action, new LinearLayout.LayoutParams(dp(36), dp(36)));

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
        pressFx(b, 0.86f);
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
        pressFx(t, 0.92f);
        return t;
    }

    private TextView note(String text, int color) {
        TextView t = label(text, 13, color, false);
        t.setPadding(dp(4), dp(12), dp(4), dp(12));
        return t;
    }
}
