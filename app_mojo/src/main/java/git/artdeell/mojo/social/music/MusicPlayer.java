package git.artdeell.mojo.social.music;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import git.artdeell.mojo.MojoApplication;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Pemutar musik tunggal untuk satu proses game. Tetap berbunyi saat panel musik ditutup.
 * Lagu diunduh dulu ke cache lalu diputar dari file lokal. Semua perubahan status terjadi di main thread.
 */
public final class MusicPlayer {
    public interface Listener {
        void onChanged();
    }

    private static final long PREPARE_TIMEOUT_MS = 15000;
    private static final int CACHE_FILES = 15;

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
    private boolean repeat, loading, playing, retried;
    // MediaPlayer baru boleh ditanya posisi/durasi/seek setelah prepared; kalau tidak, ia mengirim onError(-38, 0)
    private volatile boolean prepared;
    private int lastPos;
    private String error, stage = "";
    // volume musik 0..1 (terpisah dari volume game), disimpan di perangkat
    private float volume;

    private MusicPlayer(Context app) {
        this.app = app;
        this.volume = Math.max(0f, Math.min(1f,
                app.getSharedPreferences("music_player", Context.MODE_PRIVATE).getFloat("volume", 1f)));
    }

    public float getVolume() {
        return volume;
    }

    public void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        app.getSharedPreferences("music_player", Context.MODE_PRIVATE).edit().putFloat("volume", volume).apply();
        try {
            if (mp != null) mp.setVolume(volume, volume);
        } catch (IllegalStateException ignored) { }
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

    /** Posisi putar saat ini dalam ms, atau -1 kalau belum ada audio. */
    public int positionMs() {
        try {
            if (mp == null || !prepared) return -1;
            int p = mp.getCurrentPosition();
            lastPos = p;
            return p;
        } catch (IllegalStateException e) {
            return -1;
        }
    }

    /** Geser posisi putar (ms). */
    public void seekTo(int ms) {
        try {
            if (mp != null && prepared && !loading) {
                mp.seekTo(Math.max(0, ms));
                lastPos = Math.max(0, ms);
            }
        } catch (IllegalStateException ignored) { }
        changed();
    }

    /** Durasi audio dalam ms, atau 0 kalau belum diketahui. */
    public int durationMs() {
        try {
            return mp != null && prepared ? Math.max(0, mp.getDuration()) : 0;
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    public String error() {
        return error;
    }

    /** Tahap yang sedang berjalan saat memuat, misalnya "Mengunduh lagu…". */
    public String stage() {
        return stage;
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
            } else if (!prepared) {
                return;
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

    private void setStage(int my, String text) {
        main.post(() -> {
            if (my != generation) return;
            stage = text;
            changed();
        });
    }

    private void playIndex(int i) {
        final int my = ++generation;
        index = i;
        final MusicTrack track = queue.get(i);
        releasePlayer();
        retried = false;
        lastPos = 0;
        loading = true;
        playing = false;
        error = null;
        stage = "Mengambil tautan lagu…";
        changed();
        MojoApplication.sExecutorService.execute(() -> {
            try {
                File dir = new File(app.getCacheDir(), "music");
                File file = new File(dir, track.id.replaceAll("[^A-Za-z0-9_-]", "_") + ".m4a");
                if (!file.isFile() || file.length() == 0) {
                    YouTubeMusicApi.fetchAudio(app, track.id, file, text -> setStage(my, text));
                    prune(dir);
                }
                if (my != generation) return;
                main.post(() -> {
                    if (my == generation) start(file, my, 0);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (my != generation) return;
                    fail(e.getMessage() != null ? e.getMessage() : "Gagal mengambil lagu");
                });
            }
        });
    }

    private void start(File file, int my, int seekMs) {
        try {
            stage = "Menyiapkan audio…";
            changed();
            prepared = false;
            MediaPlayer m = new MediaPlayer();
            mp = m;
            m.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            m.setDataSource(file.getAbsolutePath());
            m.setLooping(repeat);
            m.setOnPreparedListener(p -> {
                if (my != generation) {
                    p.release();
                    return;
                }
                prepared = true;
                loading = false;
                if (seekMs > 0) {
                    try {
                        p.seekTo(seekMs);
                    } catch (IllegalStateException ignored) { }
                }
                p.setVolume(volume, volume);
                p.start();
                playing = true;
                changed();
                // catat posisi tiap detik supaya bisa dilanjutkan kalau terjadi error di tengah lagu
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (my != generation || mp != p) return;
                        positionMs();
                        main.postDelayed(this, 1000);
                    }
                }, 1000);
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
                if (my != generation) return true;
                // -38 = INVALID_OPERATION: hanya salah urutan panggilan (mis. tanya posisi saat belum siap), bukan file rusak
                if (what == -38) return true;
                // error di tengah lagu: coba lanjutkan sekali dari posisi terakhir sebelum menyerah
                int resumeAt = positionMs();
                if (resumeAt < 0) resumeAt = lastPos;
                if (!retried && !loading) {
                    retried = true;
                    releasePlayer();
                    loading = true;
                    playing = false;
                    stage = "Melanjutkan lagu…";
                    changed();
                    final int at = resumeAt;
                    main.post(() -> {
                        if (my == generation) start(file, my, at);
                    });
                    return true;
                }
                file.delete(); // berkas rusak/terpotong: unduh ulang saat diputar lagi
                fail("Gagal memutar lagu (kode " + what + ", " + extra + ")");
                return true;
            });
            m.prepareAsync();
            main.postDelayed(() -> {
                if (my == generation && loading) {
                    file.delete();
                    fail("Waktu habis saat menyiapkan audio");
                }
            }, PREPARE_TIMEOUT_MS);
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
        prepared = false;
        if (m == null) return;
        try {
            m.setOnPreparedListener(null);
            m.setOnCompletionListener(null);
            m.setOnErrorListener(null);
            m.release();
        } catch (Exception ignored) { }
    }

    /** Simpan hanya beberapa lagu terakhir di cache. */
    private static void prune(File dir) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(".m4a"));
        if (files == null || files.length <= CACHE_FILES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - CACHE_FILES; i++) files[i].delete();
    }
}
