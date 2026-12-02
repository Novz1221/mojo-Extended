package git.artdeell.mojo.social.music;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import git.artdeell.mojo.MojoApplication;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Pemutar musik tunggal untuk satu proses game. Tetap berbunyi saat panel musik ditutup.
 * Semua callback dan perubahan status terjadi di main thread.
 */
public final class MusicPlayer {
    public interface Listener {
        void onChanged();
    }

    private static MusicPlayer instance;

    public static synchronized MusicPlayer get(Context context) {
        if (instance == null) instance = new MusicPlayer(context.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<MusicTrack> queue = new ArrayList<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private MediaPlayer mp;
    private int index = -1;
    private int generation;
    private boolean repeat, loading, playing;
    private String error;

    private MusicPlayer(Context app) {
        this.app = app;
    }

    public void addListener(Listener l) {
        listeners.addIfAbsent(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        for (Listener l : listeners) l.onChanged();
    }

    public MusicTrack current() {
        return index >= 0 && index < queue.size() ? queue.get(index) : null;
    }

    public boolean isPlaying() {
        return playing;
    }

    public boolean isLoading() {
        return loading;
    }

    public boolean isRepeat() {
        return repeat;
    }

    public String error() {
        return error;
    }

    /** Putar lagu ke-[start] dari daftar hasil pencarian; lagu berikutnya mengikuti daftar itu. */
    public void playQueue(List<MusicTrack> tracks, int start) {
        if (tracks == null || start < 0 || start >= tracks.size()) return;
        queue.clear();
        queue.addAll(tracks);
        playIndex(start);
    }

    public void next() {
        if (queue.isEmpty()) return;
        playIndex((index + 1) % queue.size());
    }

    public void prev() {
        if (queue.isEmpty()) return;
        playIndex((index - 1 + queue.size()) % queue.size());
    }

    public void toggle() {
        if (current() == null || loading) return;
        try {
            if (mp == null) {
                playIndex(index);
            } else if (playing) {
                mp.pause();
                playing = false;
            } else {
                mp.start();
                playing = true;
            }
        } catch (IllegalStateException e) {
            playIndex(index);
            return;
        }
        changed();
    }

    /** Ulang lagu yang sedang diputar terus-menerus. */
    public void setRepeat(boolean on) {
        repeat = on;
        try {
            if (mp != null) mp.setLooping(on);
        } catch (IllegalStateException ignored) { }
        changed();
    }

    public void release() {
        generation++;
        releasePlayer();
        queue.clear();
        index = -1;
        loading = false;
        playing = false;
        error = null;
        changed();
    }

    private void playIndex(int i) {
        final int my = ++generation;
        index = i;
        final MusicTrack track = queue.get(i);
        releasePlayer();
        loading = true;
        playing = false;
        error = null;
        changed();
        MojoApplication.sExecutorService.execute(() -> {
            try {
                YouTubeMusicApi.Stream s = YouTubeMusicApi.resolve(track.id);
                main.post(() -> {
                    if (my == generation) start(s, my);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (my != generation) return;
                    fail(e.getMessage() != null ? e.getMessage() : "Gagal mengambil lagu");
                });
            }
        });
    }

    private void start(YouTubeMusicApi.Stream s, int my) {
        try {
            MediaPlayer m = new MediaPlayer();
            mp = m;
            m.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", s.userAgent);
            m.setDataSource(app, Uri.parse(s.url), headers);
            m.setLooping(repeat);
            m.setOnPreparedListener(p -> {
                if (my != generation) {
                    p.release();
                    return;
                }
                loading = false;
                p.start();
                playing = true;
                changed();
            });
            m.setOnCompletionListener(p -> {
                if (my != generation) return;
                if (index + 1 < queue.size()) {
                    playIndex(index + 1);
                } else {
                    playing = false;
                    changed();
                }
            });
            m.setOnErrorListener((p, what, extra) -> {
                if (my == generation) fail("Gagal memutar lagu (" + what + ")");
                return true;
            });
            m.prepareAsync();
        } catch (Exception e) {
            fail("Gagal memutar lagu");
        }
    }

    private void fail(String message) {
        releasePlayer();
        loading = false;
        playing = false;
        error = message;
        changed();
    }

    private void releasePlayer() {
        MediaPlayer m = mp;
        mp = null;
        if (m == null) return;
        try {
            m.setOnPreparedListener(null);
            m.setOnCompletionListener(null);
            m.setOnErrorListener(null);
            m.release();
        } catch (Exception ignored) { }
    }
}
