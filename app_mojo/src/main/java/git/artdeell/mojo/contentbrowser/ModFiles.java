package git.artdeell.mojo.contentbrowser;

import java.io.File;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bantuan untuk memeriksa apakah sebuah mod sudah ada di folder mods (dipakai launcher dan panel Download di game). */
public final class ModFiles {
    private static final Pattern MOD_BASE_NAME = Pattern.compile("^(.+?)[-_+]v?\\d");

    private ModFiles() {}

    /** Nama dasar mod tanpa nomor versi, mis. "fabric-api-0.119.jar" menjadi "fabric-api". */
    public static String baseName(String fileName) {
        Matcher m = MOD_BASE_NAME.matcher(fileName);
        if (m.find()) return m.group(1).toLowerCase(Locale.ROOT);
        int dot = fileName.lastIndexOf('.');
        return (dot > 0 ? fileName.substring(0, dot) : fileName).toLowerCase(Locale.ROOT);
    }

    /** Sudah ada file yang sama, atau mod yang sama dengan versi lain, di folder mods? */
    public static boolean alreadyInstalled(File dir, String fileName) {
        if (new File(dir, fileName).exists()) return true;
        File[] existing = dir.listFiles();
        if (existing == null) return false;
        String base = baseName(fileName);
        for (File f : existing) {
            String name = f.getName();
            if (name.endsWith(".jar") && baseName(name).equals(base)) return true;
        }
        return false;
    }
}
