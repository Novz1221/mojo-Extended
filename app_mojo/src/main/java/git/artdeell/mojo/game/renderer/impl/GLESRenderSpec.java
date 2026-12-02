package git.artdeell.mojo.game.renderer.impl;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import git.artdeell.mojo.Tools;
import git.artdeell.mojo.game.renderer.RenderSpec;
import git.artdeell.mojo.instances.Instance;
import git.artdeell.mojo.instances.Instances;
import git.artdeell.mojo.utils.GameVersions;
import git.artdeell.mojo.game.renderer.def.Renderers;
import git.artdeell.mojo.game.renderer.extra.GLESProvider;
import git.artdeell.mojo.prefs.LauncherPreferences;
import git.artdeell.mojo.utils.JREUtils;
import git.artdeell.mojo.utils.plugins.LibraryPlugin;

import java.io.File;
import java.util.Map;

import git.artdeell.mojo.R;
import git.artdeell.mojoexec.MojoExec;

/**
 * Base GLES RenderSpec. Represents a desktop OpenGL wrapper running on-top of {@link GLESProvider}
 */
public abstract class GLESRenderSpec implements RenderSpec {
    protected boolean nsBypass = false;
    protected abstract int glesVersion();
    public void setupEnvironment(Context context, Map<String, String> envMap) {
        GLESProvider provider = GLESProvider.getGlesProvider(context, LauncherPreferences.PREF_USE_ANGLE);
        Log.i("GLESRenderSpec", "Using GLESProvider: " + provider.type());
        provider.setEnvironment(envMap);
        this.nsBypass = provider.requiresNamespace();
        if (LauncherPreferences.PREF_DUMP_SHADERS)
            envMap.put("LIBGL_VGPU_DUMP", "1");
        envMap.put("force_glsl_extensions_warn", "true");
        envMap.put("allow_higher_compat_version", "true");
        envMap.put("allow_glsl_extension_directive_midshader", "true");
        // Prevent OptiFine (and other error-reporting stuff in Minecraft) from balooning the log
        envMap.put("LIBGL_NOERROR", "1");
    }
    public boolean setupRenderer() {
        return MojoExec.prepareEgl(library(), nsBypass, true, glesVersion());
    }

    public static class LTWRenderSpec extends GLESRenderSpec {
        public boolean compatibleDevice(Context context) {
            return JREUtils.getDetectedVersion() >= 3 && new File(Tools.NATIVE_LIB_DIR, this.library()).exists();
        }
        public String name() {
            return "OpenLTW";
        }
        public int displayName() {
            return R.string.mcl_setting_renderer_ltw;
        }
        public String tag() {
            return Renderers.LTW_RENDERER;
        }
        public String library() {
            return "libltw.so";
        }
        protected int glesVersion() {
            return 3;
        }
    }

    /**
     * MobileGlues RenderSpec. The library is not bundled, it is loaded from the installed MobileGlues app
     */
    public static class MobileGluesRenderSpec extends GLESRenderSpec {
        private LibraryPlugin provider;
        private boolean discover(Context context) {
            if (provider == null) provider = LibraryPlugin.discoverAny(context, library(), LibraryPlugin.ID_MOBILEGLUES_PLUGIN);
            return provider != null;
        }
        public boolean compatibleDevice(Context context) {
            return JREUtils.getDetectedVersion() >= 3 && discover(context) && provider.checkLibraries(library());
        }
        public String name() {
            return "MobileGlues";
        }
        public int displayName() {
            return R.string.mcl_setting_renderer_mobileglues;
        }
        public String tag() {
            return Renderers.MOBILEGLUES_RENDERER;
        }
        public String library() {
            return "libmobileglues.so";
        }
        protected int glesVersion() {
            return 3;
        }
        @Override
        public String librarySearchPath() {
            return provider == null ? null : provider.getLibraryPath();
        }
        /** Library SFPEW (SimpleFPEWrapper) yang dibundel di dalam aplikasi. */
        private static final String SFPEW_LIBRARY = "libSimpleFPEWrapper.so";

        private boolean useSfpew;

        /** Sakelar "SFPEW compatibility layer" di pengaturan Renderer, dan library-nya harus ada di APK. */
        private static boolean sfpewAvailable() {
            return new File(Tools.NATIVE_LIB_DIR, SFPEW_LIBRARY).isFile();
        }

        @Override
        public void setupEnvironment(Context context, Map<String, String> envMap) {
            discover(context);
            super.setupEnvironment(context, envMap);
            envMap.put("MG_DIR_PATH", resolveConfigDir().getAbsolutePath());

            boolean wanted = LauncherPreferences.DEFAULT_PREF != null
                    && LauncherPreferences.DEFAULT_PREF.getBoolean("mgSfpew", false);
            // SFPEW (emulasi fixed-function) untuk Minecraft 1.16 ke bawah. Versi 1.17+ tidak membutuhkannya.
            Boolean legacy = null;
            try {
                Instance instance = Instances.loadSelectedInstance();
                if (instance != null) legacy = GameVersions.isLegacy(GameVersions.detect(instance.versionId));
            } catch (Throwable ignored) { }
            boolean versionOk = !Boolean.FALSE.equals(legacy); // versi tidak diketahui: ikuti pilihan pengguna
            useSfpew = wanted && versionOk && provider != null && sfpewAvailable();
            if (wanted && !versionOk) Log.i("GLESRenderSpec", "SFPEW dilewati: game ini 1.17 ke atas, MobileGlues biasa sudah cukup");
            else if (wanted && !useSfpew) Log.w("GLESRenderSpec", "SFPEW diminta tapi library-nya tidak tersedia, memakai MobileGlues biasa");
            if (useSfpew) {
                // SFPEW dimuat sebagai library GL utama dan membungkus MobileGlues yang ditunjuk lewat SFPEW_EGL
                envMap.put("SFPEW_EGL", provider.resolveAbsolutePath(library()));
                Log.i("GLESRenderSpec", "SFPEW aktif di atas MobileGlues");
            }
        }
        @Override
        public boolean setupRenderer() {
            if (provider == null) return false;
            if (useSfpew) {
                return MojoExec.prepareEgl(new File(Tools.NATIVE_LIB_DIR, SFPEW_LIBRARY).getAbsolutePath(), nsBypass, true, glesVersion());
            }
            return MojoExec.prepareEgl(provider.resolveAbsolutePath(library()), nsBypass, true, glesVersion());
        }
        /**
         * Use the config directory of the MobileGlues app when the launcher can read it, so settings changed there apply in the game
         */
        private File resolveConfigDir() {
            File shared = new File(Environment.getExternalStorageDirectory(), "MG");
            if (shared.isDirectory() && shared.canRead()) return shared;
            File own = new File(Tools.DIR_GAME_HOME, "mobileglues");
            if (!own.exists() && !own.mkdirs()) Log.w("GLESRenderSpec", "Failed to create " + own);
            return own;
        }
    }

    public static class GL4ESRenderSpec extends GLESRenderSpec {
        public boolean compatibleDevice(Context context) {
            return true;
        }
        public String name() {
            return "GL4ES";
        }
        public int displayName() {
            return R.string.mcl_setting_renderer_gles2_4;
        }
        public String tag() {
            return Renderers.GL4ES_RENDERER;
        }
        public String library() {
            return "libgl4es_114.so";
        }
        protected int glesVersion() {
            return 2;
        }
    }
}
