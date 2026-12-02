package git.artdeell.mojo.prefs.screens;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;

import com.kdt.mcgui.ProgressLayout;

import git.artdeell.mojo.R;

import git.artdeell.mojo.LauncherActivity;
import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.tasks.DataMigrator;
import git.artdeell.mojo.utils.LoadingScreenStyle;

import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.IOException;

public class LauncherPreferenceMiscellaneousFragment extends LauncherPreferenceFragment {

    private final ActivityResultLauncher<Uri> mMigrateLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), (uri) -> {
                if(uri != null) {
                    new AlertDialog.Builder(getLauncherActivity())
                            .setTitle(R.string.migration_progress_warning_title)
                            .setMessage(R.string.migration_progress_warning_summary)
                            .setPositiveButton(android.R.string.ok, (d, w) -> new DataMigrator(getLauncherActivity(), uri).migrateData())
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                }
            }
    );

    private final ActivityResultLauncher<String> mLoadingImageLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(), (uri) -> {
                if(uri == null) return;
                Context appContext = requireContext().getApplicationContext();
                MojoApplication.sExecutorService.submit(() -> {
                    boolean saved = LoadingScreenStyle.saveImage(appContext, uri);
                    Tools.runOnUiThread(() -> {
                        Toast.makeText(appContext,
                                saved ? R.string.pref_loading_image_saved : R.string.pref_loading_image_failed,
                                Toast.LENGTH_SHORT).show();
                        if(saved && isAdded()) {
                            requirePreference(LoadingScreenStyle.KEY_BG_MODE, ListPreference.class)
                                    .setValue(LoadingScreenStyle.MODE_IMAGE);
                            updateLoadingVisibility();
                        }
                    });
                });
            }
    );

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        mVisibilityUpdater = this::updateVisibility;
        addPreferencesFromResource(R.xml.pref_misc);
        Preference importPreference = requirePreference("runDataMigration");
        importPreference.setOnPreferenceClickListener(preference -> {
            if(!ProgressLayout.ensureNoOngoingTasks(getContext())) return true;
            mMigrateLauncher.launch(null);
            return true;
        });
        setupCacheClearPreference();
        setupMicrophoneRequestPreference();
        setupLyricsAccessPreference();
        setupLoadingScreenPreferences();
        updateVisibility();
    }

    private void updateVisibility(){
        requirePreference("microphoneAccessRequest").setVisible(!getLauncherActivity().checkForPermissionRationale(33, Manifest.permission.RECORD_AUDIO));
        requirePreference("clearMetadataCache").setVisible(new File(Tools.DIR_CACHE, "string_cache").exists());
        updateLoadingVisibility();
    }

    private void updateLoadingVisibility() {
        updateLoadingVisibility(requirePreference(LoadingScreenStyle.KEY_BG_MODE, ListPreference.class).getValue());
    }

    private void updateLoadingVisibility(String mode) {
        boolean image = LoadingScreenStyle.MODE_IMAGE.equals(mode);
        requirePreference(LoadingScreenStyle.KEY_BG_COLOR).setVisible(LoadingScreenStyle.MODE_COLOR.equals(mode));
        requirePreference("loadingBgImagePick").setVisible(image);
        requirePreference("loadingBgImageClear").setVisible(image && LoadingScreenStyle.hasImage(requireContext()));
    }

    private void setupLoadingScreenPreferences() {
        requirePreference(LoadingScreenStyle.KEY_BG_MODE).setOnPreferenceChangeListener((preference, value) -> {
            updateLoadingVisibility((String) value);
            return true;
        });
        requirePreference(LoadingScreenStyle.KEY_BG_COLOR, EditTextPreference.class)
                .setOnPreferenceChangeListener((preference, value) -> {
                    if(LoadingScreenStyle.isValidColor((String) value)) return true;
                    Toast.makeText(requireContext(), R.string.pref_loading_color_invalid, Toast.LENGTH_LONG).show();
                    return false;
                });
        requirePreference("loadingBgImagePick").setOnPreferenceClickListener(preference -> {
            mLoadingImageLauncher.launch("image/*");
            return true;
        });
        requirePreference("loadingBgImageClear").setOnPreferenceClickListener(preference -> {
            LoadingScreenStyle.clearImage(requireContext());
            requirePreference(LoadingScreenStyle.KEY_BG_MODE, ListPreference.class)
                    .setValue(LoadingScreenStyle.MODE_DEFAULT);
            Toast.makeText(requireContext(), R.string.pref_loading_image_cleared, Toast.LENGTH_SHORT).show();
            updateLoadingVisibility();
            return true;
        });
    }

    @Override
    public void onResume() {
        super.onResume();
    }

    private void setupLyricsAccessPreference() {
        requirePreference("lyricsAccess").setOnPreferenceClickListener(preference -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(requireContext(), "Tidak bisa membuka pengaturan akses notifikasi", Toast.LENGTH_LONG).show();
            }
            return true;
        });
    }

    private void setupMicrophoneRequestPreference() {
        Preference mRequestMicrophonePermissionPreference = requirePreference("microphoneAccessRequest");
        Activity activity = getActivity();
        if(activity instanceof LauncherActivity) {
            mRequestMicrophonePermissionPreference.setOnPreferenceClickListener(preference -> {
                ((LauncherActivity) activity).askForPermission(23, Manifest.permission.RECORD_AUDIO);
                return true;
            });
        } else {
            mRequestMicrophonePermissionPreference.setVisible(false);
        }
    }
    private void setupCacheClearPreference() {
        Preference clearPreference = requirePreference("clearMetadataCache");
        clearPreference.setOnPreferenceClickListener(preference -> {
            if(!ProgressLayout.ensureNoOngoingTasks(getContext())) return true;
            MojoApplication.sExecutorService.submit(() -> {
                try {
                    FileUtils.deleteDirectory(new File(Tools.DIR_CACHE, "string_cache"));
                } catch (IOException e) {
                    Tools.showErrorRemote(getLauncherActivity(), R.string.preference_metadata_clear_fail, e);
                    return;
                }
                Tools.runOnUiThread(() -> {
                    Toast.makeText(getLauncherActivity(), R.string.preference_metadata_clear_complete, Toast.LENGTH_LONG).show();
                    updateVisibility();
                });
            });
            return true;
        });
    }
}
