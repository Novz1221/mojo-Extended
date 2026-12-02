package git.artdeell.mojo.utils;

import git.artdeell.mojo.JVersionList;
import git.artdeell.mojo.Tools;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Menentukan versi Minecraft asli dari id versi (mis. fabric-loader-0.16.9-1.21.4 menjadi 1.21.4). */
public final class GameVersions {
    private static final Pattern VERSION_TOKEN = Pattern.compile("\\d+\\.\\d+(?:\\.\\d+)?");
    private static final Pattern RELEASE = Pattern.compile("^1\\.(\\d+)");
    private static final Pattern SNAPSHOT = Pattern.compile("^(\\d{2})w(\\d{2})");
    private static final Pattern OLD_LABEL = Pattern.compile("^(?:[abc]\\d|rd-|inf-)");

    private GameVersions() {}

    /** @return versi Minecraft, atau null kalau tidak bisa ditentukan */
    public static String detect(String versionId) {
        if (versionId == null) return null;
        try {
            // versi loader (fabric/forge) menyimpan versi Minecraft aslinya di "inheritsFrom"
            JVersionList.Version info = Tools.getVersionInfo(versionId, true);
            if (info != null) {
                String candidate = Tools.isValidString(info.inheritsFrom) ? info.inheritsFrom : info.id;
                if (Tools.isValidString(candidate) && !candidate.toLowerCase(Locale.ROOT).contains("loader")) return candidate;
            }
        } catch (Throwable ignored) { }
        Matcher matcher = VERSION_TOKEN.matcher(versionId);
        while (matcher.find()) {
            String token = matcher.group();
            if (!token.startsWith("0.")) return token; // "0.x.y" biasanya versi loader, bukan Minecraft
        }
        return null;
    }

    /**
     * Apakah ini Minecraft 1.16 ke bawah (masih memakai fixed-function pipeline)?
     *
     * @return TRUE = 1.16 ke bawah, FALSE = 1.17 ke atas, null = tidak diketahui
     */
    public static Boolean isLegacy(String gameVersion) {
        if (gameVersion == null) return null;
        Matcher release = RELEASE.matcher(gameVersion);
        if (release.find()) return Integer.parseInt(release.group(1)) <= 16;
        Matcher snapshot = SNAPSHOT.matcher(gameVersion);
        if (snapshot.find()) {
            int year = Integer.parseInt(snapshot.group(1));
            int week = Integer.parseInt(snapshot.group(2));
            // snapshot 1.17 dimulai di 20w45a; yang lebih awal masih 1.16 atau sebelumnya
            return year < 20 || (year == 20 && week < 45);
        }
        if (OLD_LABEL.matcher(gameVersion).find()) return true; // alpha, beta, classic, infdev
        return null;
    }
}
