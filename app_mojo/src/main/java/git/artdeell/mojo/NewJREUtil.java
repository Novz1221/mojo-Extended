package git.artdeell.mojo;

import static git.artdeell.mojo.Architecture.archAsString;

import android.content.res.AssetManager;
import android.util.Log;

import com.kdt.mcgui.ProgressLayout;

import git.artdeell.mojo.instances.Instance;
import git.artdeell.mojo.instances.Instances;
import git.artdeell.mojo.multirt.MultiRTUtils;
import git.artdeell.mojo.multirt.Runtime;
import git.artdeell.mojo.progresskeeper.DownloaderProgressWrapper;
import git.artdeell.mojo.utils.DownloadUtils;
import git.artdeell.mojo.utils.MathUtils;
import git.artdeell.mojo.utils.SignatureCheckUtil;
import git.artdeell.mojo.utils.jre.RuntimeSelectionException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class NewJREUtil {
    private static final String DOWNLOAD_URL = "https://mojolauncher.github.io/jre-download/";
    
    // Java 8 tidak ada di server jre-download, jadi diunduh langsung dari GitHub release (zip berisi
    // version, universal.tar.xz, dan bin-<arsitektur>.tar.xz: sama seperti yang dibundel varian full).
    private static final String JRE8_ZIP_URL =
            "https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/download/rolling/jre8-pojav.zip";
    private static final String JRE8_NAME = "Internal";

    // Java 25 diunduh dari release GitHub ini (bukan dari mojolauncher.github.io/jre-download).
    // Isi zip: version, universal.tar.xz, bin-<arsitektur>.tar.xz (saat ini hanya bin-arm64).
    private static final String JRE25_ZIP_URL =
            "https://github.com/Novz1221/jre25-nopolly/releases/download/jre/jre25.zip";

    private static ZipEntry findZipEntry(ZipFile zip, String name) {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            if (!e.isDirectory() && (e.getName().equals(name) || e.getName().endsWith("/" + name))) return e;
        }
        return null;
    }

    private static void installJre8FromRelease() throws RuntimeSelectionException {
        installJreFromRelease(JRE8_ZIP_URL, JRE8_NAME, 8);
    }

    private static void installJreFromRelease(String zipUrl, String runtimeName, int majorVersion) throws RuntimeSelectionException {
        File zipCache = null;
        try {
            zipCache = File.createTempFile("jre" + majorVersion + "-install-", ".zip", Tools.DIR_CACHE);
            DownloadUtils.downloadFileMonitored(zipUrl, zipCache, new byte[8192],
                    new DownloaderProgressWrapper(R.string.downloading_java_runtime_uni, ProgressLayout.UNPACK_RUNTIME));
            try (ZipFile zip = new ZipFile(zipCache)) {
                ZipEntry universal = findZipEntry(zip, "universal.tar.xz");
                ZipEntry platform = findZipEntry(zip, "bin-" + archAsString(Tools.DEVICE_ARCHITECTURE) + ".tar.xz");
                ZipEntry versionEntry = findZipEntry(zip, "version");
                if (universal == null || platform == null) throw new IOException("Isi zip JRE " + majorVersion + " tidak lengkap (butuh universal.tar.xz dan bin-" + archAsString(Tools.DEVICE_ARCHITECTURE) + ".tar.xz)");
                String version = versionEntry != null ? Tools.read(zip.getInputStream(versionEntry)).trim() : "jre" + majorVersion;
                try (InputStream universalIn = zip.getInputStream(universal);
                     InputStream platformIn = zip.getInputStream(platform)) {
                    MultiRTUtils.installRuntimeNamedBinpack(universalIn, platformIn, runtimeName, version);
                }
                MultiRTUtils.postPrepare(runtimeName);
                MultiRTUtils.forceReread(runtimeName);
            }
        } catch (IOException e) {
            RuntimeSelectionException ex = new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INSTALLATION_FAILED, majorVersion);
            ex.initCause(e);
            throw ex;
        } finally {
            ProgressLayout.clearProgress(ProgressLayout.UNPACK_RUNTIME);
            if (zipCache != null && zipCache.isFile()) //noinspection ResultOfMethodCallIgnored
                zipCache.delete();
        }
    }

    private static String getRemoteRuntimeVersion(InternalRuntime internalRuntime) throws IOException{
        return DownloadUtils.downloadString(DOWNLOAD_URL+internalRuntime.path+"/version");
    }

    private static boolean checkLastUpdateTime(InternalRuntime internalRuntime) {
        long lastUpdateTime = MultiRTUtils.readLastUpdateTime(internalRuntime.name);
        long currentTime = System.currentTimeMillis() / 1000L;
        return lastUpdateTime != -1 && currentTime - lastUpdateTime < 259200;
    }

    private static void writeLastUpdateTime(InternalRuntime internalRuntime) {
        MultiRTUtils.writeLastUpdateTime(internalRuntime.name, System.currentTimeMillis() / 1000L);
    }

    private static void checkInternalRuntime(AssetManager assetManager, InternalRuntime internalRuntime) throws RuntimeSelectionException {
        String remote_runtime_version;
        String installed_runtime_version = MultiRTUtils.readInternalRuntimeVersion(internalRuntime.name);
        // Java 25 dipasang dari release GitHub (zip). Kalau sudah terpasang, tidak perlu cek/unduh lagi.
        // Untuk memperbarui, hapus runtime "Internal-25" dari pengaturan runtime lalu jalankan game lagi.
        if (internalRuntime == InternalRuntime.JRE_25) {
            if (installed_runtime_version == null) {
                installJreFromRelease(JRE25_ZIP_URL, internalRuntime.name, 25);
            }
            return;
        }
        if(installed_runtime_version != null && checkLastUpdateTime(internalRuntime)) return;
        try {
            remote_runtime_version = getRemoteRuntimeVersion(internalRuntime);
        }catch (IOException exc) {
            Log.i("NewJreUtil", "Failed to get remote runtime version", exc);
            // We failed to get the version of the runtime available on the web server.
            // Let's just hope that we have an internal version installed in that case.
            if(installed_runtime_version == null)
                throw new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INTERNAL_RUNTIME_MISSING, internalRuntime.majorVersion);
            return;
        }
        // this implicitly checks for null, so it will unpack the runtime even if we don't have one installed
        if(!remote_runtime_version.equals(installed_runtime_version)) unpackInternalRuntime(assetManager, internalRuntime, remote_runtime_version);
        writeLastUpdateTime(internalRuntime);
    }

    private static class RuntimeDownloaderVerifier {
        
        private final Map<String, byte[]> mSignatures;
        private final String mRuntimePath;
        private final byte[] mDownloadBuffer = new byte[8192];
        private final SignatureCheckUtil mSignatureCheckUtil;

        public RuntimeDownloaderVerifier(Map<String, byte[]> signatures, InternalRuntime internalRuntime, SignatureCheckUtil mSignatureCheckUtil) {
            this.mSignatures = signatures;
            this.mRuntimePath = DOWNLOAD_URL + internalRuntime.path + "/";
            this.mSignatureCheckUtil = mSignatureCheckUtil;
        }

        public boolean downloadAndVerify(String component, File output, int progressString) throws IOException {
            DownloadUtils.downloadFileMonitored(
                    mRuntimePath + component, output, mDownloadBuffer,
                    new DownloaderProgressWrapper(progressString, ProgressLayout.UNPACK_RUNTIME)
            );
            byte[] signature = mSignatures.get(component);
            try (FileInputStream fileInputStream = new FileInputStream(output)){
                return mSignatureCheckUtil.verify(fileInputStream, signature);
            }
        }
    }

    private static void throwInstallFail(InternalRuntime internalRuntime, Throwable cause) throws RuntimeSelectionException {
        RuntimeSelectionException e = new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INSTALLATION_FAILED, internalRuntime.majorVersion);
        e.initCause(cause);
        throw e;
    }

    private static void throwInstallFail(InternalRuntime internalRuntime) throws RuntimeSelectionException {
        throw new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_INSTALLATION_FAILED, internalRuntime.majorVersion);
    }

    private static void unpackInternalRuntime(AssetManager assetManager, InternalRuntime internalRuntime, String versionSignatures) throws RuntimeSelectionException {
        Map<String, byte[]> signatures = SignatureCheckUtil.decodeSignatureBundle(versionSignatures);
        String platformBinFile = "bin-"+archAsString(Tools.DEVICE_ARCHITECTURE)+".tar.xz";
        if(!signatures.containsKey("universal.tar.xz") || !signatures.containsKey(platformBinFile)) {
            throwInstallFail(internalRuntime);
        }

        File universalCache = null, platformCache = null;
        try {
            SignatureCheckUtil signatureCheckUtil = SignatureCheckUtil.create(assetManager);
            universalCache = File.createTempFile("jre-install-", "-universal", Tools.DIR_CACHE);
            platformCache = File.createTempFile("jre-install-", "-platform", Tools.DIR_CACHE);
            RuntimeDownloaderVerifier runtimeDownloaderVerifier = new RuntimeDownloaderVerifier(signatures, internalRuntime, signatureCheckUtil);
            if (!runtimeDownloaderVerifier.downloadAndVerify("universal.tar.xz", universalCache, R.string.downloading_java_runtime_uni) ||
                    !runtimeDownloaderVerifier.downloadAndVerify(platformBinFile, platformCache, R.string.downloading_java_runtime_platform)) {
                throwInstallFail(internalRuntime);
            }

            try (FileInputStream universal = new FileInputStream(universalCache); FileInputStream platform = new FileInputStream(platformCache)) {
                MultiRTUtils.installRuntimeNamedBinpack(universal, platform, internalRuntime.name, versionSignatures);
                MultiRTUtils.postPrepare(internalRuntime.name);
                MultiRTUtils.forceReread(internalRuntime.name);
            }
        } catch (IOException e) {
            throwInstallFail(internalRuntime, e);
        } finally {
            ProgressLayout.clearProgress(ProgressLayout.UNPACK_RUNTIME);
            // Those files being deleted are on a "i wish" basis
            if(universalCache != null && universalCache.isFile()) //noinspection ResultOfMethodCallIgnored
                universalCache.delete();
            if(platformCache != null && platformCache.isFile()) //noinspection ResultOfMethodCallIgnored
                platformCache.delete();
        }
    }

    private static InternalRuntime getInternalRuntime(Runtime runtime) {
        for(InternalRuntime internalRuntime : InternalRuntime.values()) {
            if(internalRuntime.name.equals(runtime.name)) return internalRuntime;
        }
        return null;
    }

    private static MathUtils.RankedValue<Runtime> getNearestInstalledRuntime(int targetVersion) {
        List<Runtime> runtimes = MultiRTUtils.getRuntimes();
        return MathUtils.findNearestPositive(targetVersion, runtimes, (runtime)->runtime.javaVersion);
    }

    private static MathUtils.RankedValue<InternalRuntime> getNearestInternalRuntime(int targetVersion) {
        List<InternalRuntime> runtimeList = Arrays.asList(InternalRuntime.values());
        return MathUtils.findNearestPositive(targetVersion, runtimeList, (runtime)->runtime.majorVersion);
    }


    public static void installNewJreIfNeeded(AssetManager assetManager, JVersionList.Version versionInfo) throws IOException, RuntimeSelectionException {
        //Now we have the reliable information to check if our runtime settings are good enough
        if (versionInfo.javaVersion == null) return;

        // Java 8 (jre-legacy, <= 1.16.5, runtime "Internal" bawaan APK varian full) dan Java 17 (1.17 - 1.20.4) dipaksa memakai runtime yang persis sama,
        // supaya mod/loader lama tidak crash di Java yang lebih tinggi. 1.20.5+ (Java 21+) tidak terpengaruh.
        boolean legacy = "jre-legacy".equalsIgnoreCase(versionInfo.javaVersion.component);
        int majorVersion = versionInfo.javaVersion.majorVersion;
        int forcedVersion = (legacy || majorVersion <= 8) ? 8 : (majorVersion <= 17 ? 17 : 0);
        int gameRequiredVersion = forcedVersion != 0 ? forcedVersion : majorVersion;

        Instance instance = Instances.loadSelectedInstance();
        String profileRuntime = Tools.getSelectedRuntime(instance);
        Runtime runtime = MultiRTUtils.read(profileRuntime);
        // Trust the runtime picked for this instance. The global default (the first runtime ever installed) is trusted only
        // when it matches the game exactly, otherwise a newer default would block downloading the runtime the game needs
        boolean explicitChoice = instance != null && instance.selectedRuntime != null
                && MultiRTUtils.forceReread(instance.selectedRuntime).versionString != null;
        // Pilihan runtime yang dibuat pengguna sendiri untuk instance ini dihormati selama versinya cukup untuk game
        // (mis. Java 17 untuk 1.16.5). Pemaksaan Java 8 / 17 hanya berlaku kalau pengguna belum memilih runtime sendiri.
        boolean userChoiceOk = explicitChoice && runtime.javaVersion >= majorVersion;

        // Game butuh Java 8 tapi belum ada runtime 8 sama sekali: unduh dari GitHub release
        if (forcedVersion == 8 && !userChoiceOk && MultiRTUtils.getExactJreName(8) == null) {
            installJre8FromRelease();
        }

        boolean runtimeOk = userChoiceOk || (forcedVersion != 0
                ? runtime.javaVersion == forcedVersion
                : (runtime.javaVersion >= gameRequiredVersion && (explicitChoice || runtime.javaVersion == gameRequiredVersion)));
        if (runtimeOk) {
            // Check whether the selection is an internal runtime
            InternalRuntime internalRuntime = getInternalRuntime(runtime);
            // If it is, check if updates are available from the APK file
            if(internalRuntime != null) {
                // Not calling showRuntimeFail on failure here because we did, technically, find the compatible runtime
                checkInternalRuntime(assetManager, internalRuntime);
            }
            return;
        }

        // If the runtime version selected by the user is not appropriate for this version (which means the game won't run at all)
        // automatically pick from either an already installed runtime, or a runtime packed with the launcher
        MathUtils.RankedValue<?> nearestInstalledRuntime = getNearestInstalledRuntime(gameRequiredVersion);
        MathUtils.RankedValue<?> nearestInternalRuntime = getNearestInternalRuntime(gameRequiredVersion);

        MathUtils.RankedValue<?> selectedRankedRuntime = MathUtils.objectMin(
                nearestInternalRuntime, nearestInstalledRuntime, (value)->value.rank
        );

        // No possible selections
        if(selectedRankedRuntime == null) {
            throw new RuntimeSelectionException(RuntimeSelectionException.RUNTIME_STATE_SELECTION_FAILED, gameRequiredVersion);
        }

        Object selected = selectedRankedRuntime.value;
        String appropriateRuntime;
        InternalRuntime internalRuntime;

        // Perform checks on the picked runtime
        if(selected instanceof Runtime) {
            // If it's an already installed runtime, save its name and check if
            // it's actually an internal one (just in case)
            Runtime selectedRuntime = (Runtime) selected;
            appropriateRuntime = selectedRuntime.name;
            internalRuntime = getInternalRuntime(selectedRuntime);
        } else if (selected instanceof InternalRuntime) {
            // If it's an internal runtime, set it's name as the appropriate one.
            internalRuntime = (InternalRuntime) selected;
            appropriateRuntime = internalRuntime.name;
        } else {
            throw new RuntimeException("Unexpected type of selected: "+selected.getClass().getName());
        }

        // If it turns out the selected runtime is actually an internal one, attempt automatic installation or update
        if(internalRuntime != null) {
            checkInternalRuntime(assetManager, internalRuntime);
        }

        if (instance != null) instance.selectedRuntime = appropriateRuntime;
        if (instance != null) instance.write();
    }

    private enum InternalRuntime {
        JRE_17(17, "Internal-17", "components/jre-new"),
        JRE_21(21, "Internal-21", "components/jre-21"),
        JRE_25(25, "Internal-25", "components/jre-25");
        public final int majorVersion;
        public final String name;
        public final String path;
        InternalRuntime(int majorVersion, String name, String path) {
            this.majorVersion = majorVersion;
            this.name = name;
            this.path = path;
        }
    }

}