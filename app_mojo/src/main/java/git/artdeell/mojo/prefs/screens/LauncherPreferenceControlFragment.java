package git.artdeell.mojo.prefs.screens;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;

import androidx.preference.PreferenceCategory;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.game.CustomCursor;
import git.artdeell.mojo.prefs.CustomSeekBarPreference;
import git.artdeell.mojo.prefs.LauncherPreferences;

public class LauncherPreferenceControlFragment extends LauncherPreferenceFragment {
    private boolean mGyroAvailable = false;

    /** Pemilih file untuk kursor kustom (gambar atau animasi). */
    private final ActivityResultLauncher<String[]> mCursorPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::importCursor);

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        // Get values
        int longPressTrigger = LauncherPreferences.PREF_LONGPRESS_TRIGGER;
        int prefButtonSize = (int) LauncherPreferences.PREF_BUTTONSIZE;
        int mouseScale = (int) (LauncherPreferences.PREF_MOUSESCALE * 100);
        int gyroSampleRate = LauncherPreferences.PREF_GYRO_SAMPLE_RATE;
        float mouseSpeed = LauncherPreferences.PREF_MOUSESPEED;
        float gyroSpeed = LauncherPreferences.PREF_GYRO_SENSITIVITY;
        float joystickDeadzone = LauncherPreferences.PREF_DEADZONE_SCALE;


        //Triggers a write for some reason which resets the value
        addPreferencesFromResource(R.xml.pref_control);

        CustomSeekBarPreference seek2 = requirePreference("timeLongPressTrigger",
                CustomSeekBarPreference.class);
        seek2.setValue(longPressTrigger);
        seek2.setSuffix(" ms");

        CustomSeekBarPreference seek3 = requirePreference("buttonscale",
                CustomSeekBarPreference.class);
        seek3.setValue(prefButtonSize);
        seek3.setSuffix(" %");

        CustomSeekBarPreference seek4 = requirePreference("mousescale",
                CustomSeekBarPreference.class);
        seek4.setValue(mouseScale);
        seek4.setSuffix(" %");

        CustomSeekBarPreference seek6 = requirePreference("mousespeed",
                CustomSeekBarPreference.class);
        seek6.setValue((int)(mouseSpeed *100f));
        seek6.setSuffix(" %");

        CustomSeekBarPreference deadzoneSeek = requirePreference("gamepad_deadzone_scale",
                CustomSeekBarPreference.class);
        deadzoneSeek.setValue((int) (joystickDeadzone * 100f));
        deadzoneSeek.setSuffix(" %");

        CustomSeekBarPreference buttonTransparency = requirePreference("buttonTransparency",
                CustomSeekBarPreference.class);
        buttonTransparency.setValue(LauncherPreferences.PREF_BUTTON_TRANSPARENCY);
        buttonTransparency.setSuffix(" %");


        Context context = getContext();
        if(context != null) {
            mGyroAvailable = Tools.deviceSupportsGyro(context);
        }
        PreferenceCategory gyroCategory =  requirePreference("gyroCategory",
                PreferenceCategory.class);
        gyroCategory.setVisible(mGyroAvailable);

        CustomSeekBarPreference gyroSensitivitySeek = requirePreference("gyroSensitivity",
                CustomSeekBarPreference.class);
        gyroSensitivitySeek.setValue((int) (gyroSpeed*100f));
        gyroSensitivitySeek.setSuffix(" %");

        CustomSeekBarPreference gyroSampleRateSeek = requirePreference("gyroSampleRate",
                CustomSeekBarPreference.class);
        gyroSampleRateSeek.setValue(gyroSampleRate);
        gyroSampleRateSeek.setSuffix(" ms");
        setupCustomCursor();
        computeVisibility();
    }

    // ---------------------------------------------------------------- Kursor kustom

    private void setupCustomCursor() {
        Preference cursor = requirePreference("customCursor");
        updateCursorSummary(cursor);
        cursor.setOnPreferenceClickListener(p -> {
            Context context = getContext();
            if (context == null) return true;
            if (CustomCursor.currentFile(context) == null) {
                mCursorPicker.launch(new String[]{"image/*"});
                return true;
            }
            new AlertDialog.Builder(context)
                    .setTitle(R.string.preference_custom_cursor_title)
                    .setItems(new CharSequence[]{
                            getString(R.string.cursor_pick_image),
                            getString(R.string.cursor_reset_default)
                    }, (dialog, which) -> {
                        if (which == 0) {
                            mCursorPicker.launch(new String[]{"image/*"});
                        } else {
                            CustomCursor.clear(context);
                            updateCursorSummary(cursor);
                            Toast.makeText(context, R.string.cursor_reset_done, Toast.LENGTH_SHORT).show();
                        }
                    })
                    .show();
            return true;
        });
    }

    private void updateCursorSummary(Preference cursor) {
        Context context = getContext();
        String name = context == null ? null : CustomCursor.currentName(context);
        cursor.setSummary(name == null
                ? getString(R.string.preference_custom_cursor_summary)
                : getString(R.string.preference_custom_cursor_current, name));
    }

    private void importCursor(Uri uri) {
        final Context context = getContext();
        if (uri == null || context == null) return;
        final Context app = context.getApplicationContext();
        MojoApplication.sExecutorService.execute(() -> {
            String message;
            boolean ok = false;
            try {
                message = app.getString(R.string.cursor_saved, CustomCursor.importFrom(app, uri));
                ok = true;
            } catch (Throwable t) {
                message = app.getString(R.string.cursor_import_failed, t.getMessage() == null ? t.toString() : t.getMessage());
            }
            final String text = message;
            final boolean success = ok;
            Tools.runOnUiThread(() -> {
                Toast.makeText(app, text, Toast.LENGTH_LONG).show();
                if (success && isAdded()) updateCursorSummary(requirePreference("customCursor"));
            });
        });
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String s) {
        super.onSharedPreferenceChanged(p, s);
        computeVisibility();
    }

    private void computeVisibility(){
        requirePreference("timeLongPressTrigger").setVisible(!LauncherPreferences.PREF_DISABLE_GESTURES);
        requirePreference("gyroSensitivity").setVisible(LauncherPreferences.PREF_ENABLE_GYRO);
        requirePreference("gyroSampleRate").setVisible(LauncherPreferences.PREF_ENABLE_GYRO);
        requirePreference("gyroInvertX").setVisible(LauncherPreferences.PREF_ENABLE_GYRO);
        requirePreference("gyroInvertY").setVisible(LauncherPreferences.PREF_ENABLE_GYRO);
        requirePreference("gyroSmoothing").setVisible(LauncherPreferences.PREF_ENABLE_GYRO);
    }

}
