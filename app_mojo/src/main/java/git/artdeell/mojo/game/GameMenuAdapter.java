package git.artdeell.mojo.game;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import git.artdeell.mojo.R;
import git.artdeell.mojo.prefs.LauncherPreferences;
import git.artdeell.mojo.utils.Superlite;

/** Material 3 styled in-game side menu. Perekam layar sekarang ada di bar sosial (tombol di bawah Chat). */
public class GameMenuAdapter extends BaseAdapter {
    public static final int POS_SHOW_FPS = 5, POS_LYRICS = 6;

    private final Context context;
    private final String[] actions;
    private final boolean lite;

    public GameMenuAdapter(Context context, String[] actions) {
        this.context = context;
        this.actions = actions;
        this.lite = Superlite.isOn(context);
    }

    @Override
    public int getCount() {
        // Superlite: tanpa item Lirik
        return actions.length + (lite ? 1 : 2);
    }

    @Override
    public Object getItem(int position) {
        return position;
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        TextView tv = (TextView) (convertView != null ? convertView
                : LayoutInflater.from(context).inflate(R.layout.item_drawer_m3, parent, false));
        if (lite) tv.setBackground(null); // menu polos tanpa kotak membulat
        else tv.setBackgroundResource(R.drawable.m3_drawer_item);
        tv.setTextColor(ContextCompat.getColor(context, R.color.m3_text));
        tv.setText(label(position));
        return tv;
    }

    private boolean lyricsOn() {
        try {
            return androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
                    .getBoolean(git.artdeell.mojo.social.LyricsOverlay.PREF_KEY, true);
        } catch (Throwable t) {
            return true;
        }
    }

    private String label(int position) {
        if (position < actions.length) return actions[position];
        switch (position) {
            case POS_SHOW_FPS:
                return "Tampilkan FPS: " + (LauncherPreferences.PREF_SHOW_FPS ? "On" : "Off");
            default:
                return "Lirik: " + (lyricsOn() ? "On" : "Off");
        }
    }
}
