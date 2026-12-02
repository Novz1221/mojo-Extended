package git.artdeell.mojo.game.renderer.impl;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;

import git.artdeell.mojo.R;
import git.artdeell.mojo.game.renderer.RenderSpec;
import git.artdeell.mojo.game.renderer.extra.GLESProvider;
import git.artdeell.mojo.prefs.LauncherPreferences;
import git.artdeell.mojo.utils.JREUtils;
import git.artdeell.mojo.utils.plugins.LibraryPlugin;
import git.artdeell.mojoexec.MojoExec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renderer provided by an external APK that declares it in its manifest meta-data (Zalith/Pojav style plugin).
 * Expected meta-data (FCL/Zalith v1 format, as used by the Krypton Wrapper and MobileGL plugins):
 * renderer="Name:libgl.so:libegl.so", pojavEnv="KEY=VALUE:KEY=VALUE".
 * Plugins that set LIBGL_ES / POJAV_RENDERER=opengles* are treated as desktop GL on top of GLES
 * (same path as GL4ES/LTW), the rest are treated as Mesa-style EGL drivers.
 * The tag has the form "plugin:package:libgl.so".
 */
public class PluginRenderSpec implements RenderSpec {
    public static final String TAG_PREFIX = "plugin:";
    private static final String META_RENDERER = "renderer";
    private static final String META_ENV = "pojavEnv";

    /** Libraries that already have a built-in RenderSpec, so they must not show up a second time as plugins. */
    private static final java.util.Set<String> BUILT_IN_LIBRARIES = new java.util.HashSet<>(java.util.Arrays.asList(
            "libmobileglues.so", "libgl4es_114.so", "libltw.so", "libEGL_mesa.so", "libEGL_legacy.so"));

    private final String pkg;
    private final String lib;
    private String label;
    private LibraryPlugin provider;
    private boolean glesWrapper = true;
    private boolean nsBypass = false;
    private int glesVersion = 3;

    public PluginRenderSpec(String pkg, String lib, String label) {
        this.pkg = pkg;
        this.lib = lib;
        this.label = label;
    }

    /** Build a spec from a tag produced by {@link #tag()}, or null if the tag is malformed. */
    public static PluginRenderSpec fromTag(String tag) {
        if (tag == null || !tag.startsWith(TAG_PREFIX)) return null;
        String[] parts = tag.substring(TAG_PREFIX.length()).split(":", 2);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null;
        return new PluginRenderSpec(parts[0], parts[1], parts[1]);
    }

    /** Scan installed apps for renderer plugins. */
    public static List<PluginRenderSpec> discoverAll(Context context) {
        List<PluginRenderSpec> out = new ArrayList<>();
        try {
            PackageManager pm = context.getPackageManager();
            String self = context.getPackageName();
            for (ApplicationInfo ai : pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
                if (ai.packageName.equals(self) || ai.metaData == null) continue;
                String decl = ai.metaData.getString(META_RENDERER);
                if (decl == null) continue;
                String[] p = decl.split(":");
                if (p.length < 2 || p[1].isEmpty()) continue;
                if (BUILT_IN_LIBRARIES.contains(p[1])) continue;
                out.add(new PluginRenderSpec(ai.packageName, p[1], p[0] + " (" + pm.getApplicationLabel(ai) + ")"));
            }
        } catch (Exception e) {
            Log.e("PluginRenderSpec", "Plugin scan failed: " + e.getMessage());
        }
        return out;
    }

    private boolean discover(Context context) {
        if (provider == null) provider = LibraryPlugin.discoverPlugin(context, pkg);
        return provider != null;
    }

    /** Label shown in the renderer list. */
    public String label() {
        return label;
    }

    @Override
    public boolean compatibleDevice(Context context) {
        return JREUtils.getDetectedVersion() >= 2 && discover(context) && provider.checkLibraries(lib);
    }

    @Override
    public String name() {
        return label;
    }

    @Override
    public int displayName() {
        return R.string.mcl_setting_renderer_plugin;
    }

    @Override
    public String tag() {
        return TAG_PREFIX + pkg + ":" + lib;
    }

    @Override
    public String library() {
        return lib;
    }

    @Override
    public String librarySearchPath() {
        return provider == null ? null : provider.getLibraryPath();
    }

    @Override
    public void setupEnvironment(Context context, Map<String, String> envMap) {
        discover(context);
        Map<String, String> pluginEnv = new LinkedHashMap<>();
        try {
            Bundle meta = context.getPackageManager().getApplicationInfo(pkg, PackageManager.GET_META_DATA).metaData;
            String env = meta == null ? null : meta.getString(META_ENV);
            if (env != null) {
                for (String pair : env.split(":")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) pluginEnv.put(pair.substring(0, eq), pair.substring(eq + 1));
                }
            }
        } catch (Exception e) {
            Log.w("PluginRenderSpec", "Failed to read plugin env: " + e.getMessage());
        }
        pluginEnv.remove("POJAV_RENDERER");
        String pojavRenderer = pluginEnv.containsKey("MESA_LOADER_DRIVER_OVERRIDE") ? "mesa" : "opengles";
        glesWrapper = !pojavRenderer.equals("mesa");
        if (glesWrapper) {
            GLESProvider gles = GLESProvider.getGlesProvider(context, LauncherPreferences.PREF_USE_ANGLE);
            gles.setEnvironment(envMap);
            nsBypass = gles.requiresNamespace();
            try {
                glesVersion = Integer.parseInt(pluginEnv.getOrDefault("LIBGL_ES", "3"));
            } catch (NumberFormatException e) {
                glesVersion = 3;
            }
        } else {
            nsBypass = true;
        }
        envMap.putAll(pluginEnv);
        envMap.putIfAbsent("LIBGL_NOERROR", "1");
    }

    @Override
    public boolean setupRenderer() {
        if (provider == null) return false;
        String path = provider.resolveAbsolutePath(lib);
        return glesWrapper
                ? MojoExec.prepareEgl(path, nsBypass, true, glesVersion)
                : MojoExec.prepareEgl(path, true, false, 0);
    }
}
