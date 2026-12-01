package git.artdeell.mojo.social;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import git.artdeell.mojo.JVersionList;
import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.contentbrowser.ContentApi;
import git.artdeell.mojo.contentbrowser.ImageLoader;
import git.artdeell.mojo.contentbrowser.ModFiles;
import git.artdeell.mojo.instances.Instance;
import git.artdeell.mojo.instances.Instances;
import git.artdeell.mojo.utils.DownloadUtils;
import git.artdeell.mojo.utils.FileUtils;
import git.artdeell.mojo.utils.M3Dialog;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Menu Download di dalam game: cari mod, texturepack, atau shaderpack dari Modrinth dan pasang langsung
 * ke instance yang sedang dimainkan. Versi Minecraft dan loader otomatis sama dengan game yang berjalan.
 * Tampilannya versi kecil dari menu Download di launcher.
 */
public final class GameDownloadPanel {
    private static final int C_ROW = 0xFF474747, C_CHIP = 0xFF3C3C3C, C_BLUE = 0xFFA8C7FA, C_BLUE_TEXT = 0xFF1B3A6B;
    private static final int C_TITLE = 0xFFC6C6C6, C_TEXT = 0xFFE6E6E6, C_SUB = 0xFFB0B0B0, C_GREEN = 0xFF5DB85B;
    private static final int C_BADGE = 0xFF1BD96A;
    private static final Pattern VERSION_TOKEN = Pattern.compile("\\d+\\.\\d+(?:\\.\\d+)?");

    private final Activity act;
    private final Typeface font;
    private final float density;

    private final LinearLayout root;
    private final FrameLayout content;
    private final LinearLayout listBody;
    private final ScrollView listScroll;
    private TextView chipTexture, chipShader, statusLine;

    private String type = ContentApi.TYPE_MOD;
    private String query = "";
    private int page = 1, total;
    private boolean loading, installing, targetReady;
    private String gameVersion, loader;
    private File gameDir;
    private View detail;

    public GameDownloadPanel(Activity act, Typeface font) {
        this.act = act;
        this.font = font;
        this.density = act.getResources().getDisplayMetrics().density;

        root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);

        // judul + SEARCH
        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(label("DOWNLOAD", 24, C_TITLE, true));
        head.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView search = chip("SEARCH", 14);
        search.setOnClickListener(v -> askSearch());
        head.addView(search);
        root.addView(head, new LinearLayout.LayoutParams(-1, -2));

        // TEXTUREPACK / SHADERPACK (tekan lagi = kembali ke mod)
        LinearLayout chips = new LinearLayout(act);
        chipTexture = chip("TEXTUREPACK", 14);
        chipTexture.setOnClickListener(v -> selectType(ContentApi.TYPE_RESOURCEPACK.equals(type)
                ? ContentApi.TYPE_MOD : ContentApi.TYPE_RESOURCEPACK));
        chipShader = chip("SHADERPACK", 14);
        chipShader.setOnClickListener(v -> selectType(ContentApi.TYPE_SHADER.equals(type)
                ? ContentApi.TYPE_MOD : ContentApi.TYPE_SHADER));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.setMarginEnd(dp(8));
        chips.addView(chipTexture, cp);
        chips.addView(chipShader, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(-1, -2);
        chipsLp.topMargin = dp(8);
        root.addView(chips, chipsLp);

        statusLine = label("Mendeteksi versi game…", 11, C_SUB, false);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = dp(6);
        root.addView(statusLine, stLp);

        content = new FrameLayout(act);
        listScroll = new ScrollView(act);
        listScroll.setVerticalScrollBarEnabled(false);
        listBody = new LinearLayout(act);
        listBody.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listBody, new FrameLayout.LayoutParams(-1, -2));
        content.addView(listScroll, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        contentLp.topMargin = dp(8);
        root.addView(content, contentLp);

        restyleChips();
        resolveTarget();
    }

    public View view() {
        return root;
    }

    // ---------------------------------------------------------------- Versi game yang sedang dimainkan

    private void resolveTarget() {
        MojoApplication.sExecutorService.execute(() -> {
            String version = null, ld = null;
            File dir = null;
            try {
                Instance instance = Instances.loadSelectedInstance();
                if (instance != null) {
                    dir = instance.getGameDirectory();
                    version = detectGameVersion(instance.versionId);
                    ld = detectLoader(instance.versionId);
                }
            } catch (Throwable ignored) { }
            final String fv = version, fl = ld;
            final File fd = dir;
            act.runOnUiThread(() -> {
                gameVersion = fv;
                loader = fl;
                gameDir = fd;
                targetReady = true;
                updateStatus();
                runSearch(true);
            });
        });
    }

    private static String detectLoader(String versionId) {
        if (versionId == null) return null;
        String lower = versionId.toLowerCase(Locale.ROOT);
        if (lower.contains("neoforge")) return "neoforge";
        if (lower.contains("fabric")) return "fabric";
        if (lower.contains("quilt")) return "quilt";
        if (lower.contains("forge")) return "forge";
        return null;
    }

    private static String detectGameVersion(String versionId) {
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

    private void updateStatus() {
        String kind = ContentApi.TYPE_RESOURCEPACK.equals(type) ? "TEXTUREPACK"
                : ContentApi.TYPE_SHADER.equals(type) ? "SHADERPACK" : "MOD";
        StringBuilder sb = new StringBuilder(kind);
        sb.append("  •  ").append(gameVersion == null ? "versi tidak terdeteksi" : gameVersion);
        if (ContentApi.TYPE_MOD.equals(type) && loader != null) sb.append("  •  ").append(loader.toUpperCase(Locale.ROOT));
        if (!query.isEmpty()) sb.append("  •  \"").append(query).append("\"");
        statusLine.setText(sb.toString());
    }

    // ---------------------------------------------------------------- Kategori dan pencarian

    private void selectType(String newType) {
        if (installing) return;
        type = newType;
        query = "";
        closeDetail();
        restyleChips();
        updateStatus();
        if (targetReady) runSearch(true);
    }

    private void restyleChips() {
        style(chipTexture, ContentApi.TYPE_RESOURCEPACK.equals(type));
        style(chipShader, ContentApi.TYPE_SHADER.equals(type));
    }

    private void style(TextView t, boolean on) {
        t.setBackground(bg(on ? C_BLUE : C_CHIP, 14));
        t.setTextColor(on ? C_BLUE_TEXT : C_TITLE);
    }

    private void askSearch() {
        String what = ContentApi.TYPE_RESOURCEPACK.equals(type) ? "texturepack"
                : ContentApi.TYPE_SHADER.equals(type) ? "shaderpack" : "mod";
        M3Dialog.input(act, "Cari " + what, "Nama (kosongkan untuk yang terpopuler)", query, "Cari", text -> {
            query = text == null ? "" : text.trim();
            closeDetail();
            updateStatus();
            if (targetReady) runSearch(true);
            return true;
        });
    }

    private boolean alive() {
        return root.isAttachedToWindow();
    }

    private void runSearch(boolean reset) {
        if (loading) return;
        loading = true;
        final String forType = type, forQuery = query;
        final int forPage = reset ? 1 : page + 1;
        final String forVersion = gameVersion;
        if (reset) {
            listBody.removeAllViews();
            listBody.addView(note("Memuat…"));
        }
        MojoApplication.sExecutorService.execute(() -> {
            // tanpa kata kunci: tampilkan yang paling banyak diunduh
            final ContentApi.Page result = ContentApi.search("", ContentApi.PLATFORM_MODRINTH, forType, forQuery,
                    forVersion, forQuery.isEmpty() ? 1 : 0, forPage);
            act.runOnUiThread(() -> {
                loading = false;
                if (!alive() || !forType.equals(type) || !forQuery.equals(query)) return;
                if (reset) listBody.removeAllViews();
                removeMoreButton();
                if (result == null) {
                    listBody.addView(note("Gagal memuat. Periksa koneksi internet."));
                    return;
                }
                page = forPage;
                total = result.total;
                if (result.items.isEmpty() && reset) {
                    listBody.addView(note("Tidak ada hasil untuk versi ini."));
                }
                for (ContentApi.Item item : result.items) listBody.addView(card(item));
                if (page * ContentApi.PAGE_SIZE < total) listBody.addView(moreButton());
            });
        });
    }

    private TextView moreButton() {
        TextView more = chip("LOAD MORE", 14);
        more.setTag("more");
        more.setOnClickListener(v -> runSearch(false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(8);
        more.setLayoutParams(lp);
        return more;
    }

    private void removeMoreButton() {
        for (int i = listBody.getChildCount() - 1; i >= 0; i--) {
            if ("more".equals(listBody.getChildAt(i).getTag())) listBody.removeViewAt(i);
        }
    }

    // ---------------------------------------------------------------- Kartu hasil (versi kecil dari daftar di launcher)

    private View card(final ContentApi.Item item) {
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(bg(C_ROW, 12));
        row.setPadding(dp(8), dp(8), dp(10), dp(8));
        row.setClickable(true);
        row.setOnClickListener(v -> openDetail(item));

        row.addView(icon(item.iconUrl, 52), new LinearLayout.LayoutParams(dp(52), dp(52)));

        LinearLayout info = new LinearLayout(act);
        info.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleRow = new LinearLayout(act);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label(item.title, 16, C_TEXT, false);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView badge = label("Modrinth", 10, 0xFF06310F, false);
        badge.setBackground(bg(C_BADGE, 8));
        badge.setPadding(dp(7), dp(1), dp(7), dp(1));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
        bl.setMarginStart(dp(6));
        titleRow.addView(badge, bl);
        info.addView(titleRow);

        StringBuilder meta = new StringBuilder();
        if (item.author != null && !item.author.isEmpty()) meta.append(item.author).append("   ");
        meta.append("↓ ").append(ContentApi.compact(item.downloads)).append("   ★ ").append(ContentApi.compact(item.follows));
        TextView metaView = label(meta.toString(), 11, C_SUB, false);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(metaView);

        TextView desc = label(item.description == null ? "" : item.description, 12, 0xFFD0D0D0, false);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(desc);

        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(0, -2, 1f);
        il.setMarginStart(dp(10));
        row.addView(info, il);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    private ImageView icon(String url, int sizeDp) {
        ImageView icon = new ImageView(act);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        icon.setBackground(bg(C_GREEN, 8));
        icon.setClipToOutline(true);
        icon.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        ImageLoader.load(icon, url, dp(sizeDp));
        return icon;
    }

    // ---------------------------------------------------------------- Detail: daftar versi untuk game ini

    private void closeDetail() {
        if (detail != null) {
            content.removeView(detail);
            detail = null;
        }
        listScroll.setVisibility(View.VISIBLE);
    }

    private void openDetail(final ContentApi.Item item) {
        closeDetail();
        listScroll.setVisibility(View.GONE);

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(act);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = chip("< BACK", 14);
        back.setOnClickListener(v -> closeDetail());
        top.addView(back);
        TextView name = label(item.title, 18, C_TEXT, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, -2, 1f);
        nl.setMarginStart(dp(10));
        top.addView(name, nl);
        box.addView(top, new LinearLayout.LayoutParams(-1, -2));

        TextView desc = label(item.description == null ? "" : item.description, 12, 0xFFD0D0D0, false);
        desc.setMaxLines(3);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, -2);
        dl.topMargin = dp(6);
        box.addView(desc, dl);

        String versionText = "VERSI UNTUK " + (gameVersion == null ? "SEMUA VERSI" : gameVersion)
                + (ContentApi.TYPE_MOD.equals(item.type) && loader != null ? "  •  " + loader.toUpperCase(Locale.ROOT) : "");
        TextView heading = label(versionText, 13, C_TITLE, true);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = dp(8);
        box.addView(heading, hl);

        ScrollView sv = new ScrollView(act);
        sv.setVerticalScrollBarEnabled(false);
        final LinearLayout versions = new LinearLayout(act);
        versions.setOrientation(LinearLayout.VERTICAL);
        versions.addView(note("Memuat versi…"));
        sv.addView(versions, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams svl = new LinearLayout.LayoutParams(-1, 0, 1f);
        svl.topMargin = dp(6);
        box.addView(sv, svl);

        detail = box;
        content.addView(box, new FrameLayout.LayoutParams(-1, -1));

        final String forVersion = gameVersion;
        final String forLoader = ContentApi.TYPE_MOD.equals(item.type) ? loader : null;
        MojoApplication.sExecutorService.execute(() -> {
            List<ContentApi.FileVersion> files = ContentApi.versions("", item, forVersion, forLoader);
            if (files != null) {
                files = new ArrayList<>(files);
                Collections.sort(files, (a, b) -> Long.compare(b.published, a.published)); // terbaru dulu
            }
            final List<ContentApi.FileVersion> result = files;
            act.runOnUiThread(() -> {
                if (!alive() || detail != box) return;
                versions.removeAllViews();
                if (result == null) {
                    versions.addView(note("Gagal memuat versi. Periksa koneksi internet."));
                } else if (result.isEmpty()) {
                    versions.addView(note("Tidak ada versi untuk " + (forVersion == null ? "game ini" : forVersion) + "."));
                } else {
                    int shown = 0;
                    for (ContentApi.FileVersion file : result) {
                        versions.addView(versionRow(item, file));
                        if (++shown >= 40) break;
                    }
                }
            });
        });
    }

    private View versionRow(final ContentApi.Item item, final ContentApi.FileVersion file) {
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(bg(C_ROW, 12));
        row.setPadding(dp(10), dp(8), dp(8), dp(8));

        LinearLayout info = new LinearLayout(act);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView name = label(file.name == null ? file.fileName : file.name, 14, C_TEXT, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);
        String type = file.releaseType == ContentApi.RELEASE_ALPHA ? "Alpha"
                : file.releaseType == ContentApi.RELEASE_BETA ? "Beta" : "Stable";
        String when = file.published > 0
                ? DateUtils.getRelativeTimeSpanString(file.published, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
                : "";
        TextView meta = label("↓ " + ContentApi.compact(file.downloads) + "   " + when + "   " + type, 11, C_SUB, false);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(meta);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView download = chip("DOWNLOAD", 13);
        download.setBackground(bg(C_BLUE, 14));
        download.setTextColor(C_BLUE_TEXT);
        download.setOnClickListener(v -> startDownload(item, file, download));
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2);
        dl.setMarginStart(dp(8));
        row.addView(download, dl);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    // ---------------------------------------------------------------- Pemasangan

    private static String folderFor(String type) {
        if (ContentApi.TYPE_RESOURCEPACK.equals(type)) return "resourcepacks";
        if (ContentApi.TYPE_SHADER.equals(type)) return "shaderpacks";
        return "mods";
    }

    private void toast(final String text) {
        act.runOnUiThread(() -> Toast.makeText(act, text, Toast.LENGTH_LONG).show());
    }

    private void startDownload(final ContentApi.Item item, final ContentApi.FileVersion file, final TextView button) {
        if (installing) {
            toast("Tunggu unduhan sebelumnya selesai");
            return;
        }
        if (gameDir == null) {
            toast("Instance game tidak ditemukan");
            return;
        }
        installing = true;
        button.setText("0%");
        final File dir = new File(gameDir, folderFor(item.type));
        final String forVersion = gameVersion;
        final String forLoader = loader;
        MojoApplication.sExecutorService.execute(() -> {
            int deps = 0;
            try {
                downloadOne(item, file, dir, button);
                if (ContentApi.TYPE_MOD.equals(item.type) && !file.dependencies.isEmpty()) {
                    setButton(button, "DEPENDENSI…");
                    List<ContentApi.ResolvedDependency> list;
                    try {
                        list = ContentApi.resolveDependencies("", item, file, forVersion, forLoader);
                    } catch (RuntimeException e) {
                        list = Collections.emptyList();
                    }
                    for (ContentApi.ResolvedDependency dep : list) {
                        String name = dep.file.fileName == null || dep.file.fileName.isEmpty()
                                ? dep.item.id + ".jar" : FileUtils.escapeFileName(dep.file.fileName);
                        if (ModFiles.alreadyInstalled(dir, name)) continue;
                        try {
                            downloadOne(dep.item, dep.file, dir, null);
                            deps++;
                        } catch (IOException ignored) {
                            // satu dependensi gagal: yang lain tetap dilanjutkan
                        }
                    }
                }
                setButton(button, "TERPASANG");
                String message = item.title + " terpasang";
                if (deps > 0) message += " (+" + deps + " dependensi)";
                if (ContentApi.TYPE_MOD.equals(item.type)) message += ". Mulai ulang game untuk memakainya.";
                else message += ". Aktifkan lewat Options > Resource Packs / Shaders, lalu muat ulang.";
                toast(message);
            } catch (IOException e) {
                setButton(button, "ULANGI");
                toast("Gagal mengunduh: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            } finally {
                installing = false;
            }
        });
    }

    private void setButton(final TextView button, final String text) {
        act.runOnUiThread(() -> button.setText(text));
    }

    private void downloadOne(ContentApi.Item item, ContentApi.FileVersion file, File dir, final TextView button) throws IOException {
        String fileName = file.fileName == null || file.fileName.isEmpty() ? item.id + ".jar" : file.fileName;
        File target = new File(dir, FileUtils.escapeFileName(fileName));
        final int[] last = {-1};
        DownloadUtils.downloadFileMonitored(file.url, target, null, (current, max) -> {
            if (button == null || max <= 0) return;
            int percent = (int) Math.min(100, (current * 100L) / max);
            if (percent != last[0]) {
                last[0] = percent;
                setButton(button, percent + "%");
            }
        });
    }

    // ---------------------------------------------------------------- Tampilan

    private int dp(float v) {
        return (int) (v * density + 0.5f);
    }

    private GradientDrawable bg(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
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
        t.setPadding(dp(14), dp(7), dp(14), dp(7));
        t.setBackground(bg(C_CHIP, 14));
        t.setClickable(true);
        return t;
    }

    private TextView note(String text) {
        TextView t = label(text, 13, C_SUB, false);
        t.setPadding(dp(4), dp(10), dp(4), dp(10));
        return t;
    }
}
