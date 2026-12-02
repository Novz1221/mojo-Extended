package git.artdeell.mojo.social.music;

/** Satu lagu hasil pencarian. */
public final class MusicTrack {
    public final String id;
    public final String title;
    public final String artist;
    /** URL gambar sampul, boleh kosong. */
    public final String thumb;
    /** Teks durasi seperti "3:45", boleh kosong. */
    public final String duration;

    public MusicTrack(String id, String title, String artist, String thumb, String duration) {
        this.id = id;
        this.title = title;
        this.artist = artist;
        this.thumb = thumb;
        this.duration = duration;
    }
}
