package com.kdt.mcgui;


import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import git.artdeell.mojo.R;

import git.artdeell.mojo.progresskeeper.ProgressKeeper;
import git.artdeell.mojo.progresskeeper.ProgressListener;
import git.artdeell.mojo.progresskeeper.TaskCountListener;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;


/**
 * Indikator progres berbentuk pill di pojok kiri bawah: trek abu-abu, isi biru yang memanjang,
 * dan kotak kecil (thumb) di ujungnya. Muncul sendiri kalau ada tugas yang berjalan.
 * Kalau ada beberapa tugas, yang ditampilkan adalah rata-ratanya. Tekan lama untuk melihat teks tiap tugas.
 *
 * This class relies on ExtraCore for its behavior.
 */
public class ProgressLayout extends View implements TaskCountListener {
    public static final String UNPACK_RUNTIME = "unpack_runtime";
    public static final String DOWNLOAD_GAME = "download_minecraft";
    public static final String DOWNLOAD_VERSION_LIST = "download_verlist";
    public static final String AUTHENTICATE = "authenticate";
    public static final String INSTALL_MODPACK = "install_modpack";
    public static final String EXTRACT_COMPONENTS = "extract_components";
    public static final String EXTRACT_SINGLE_FILES = "extract_single_files";
    public static final String INSTANCE_INSTALL = "instance_install";
    public static final String DATA_MIGRATION = "data_migration";
    public static final String DRIVER_INSTALL = "driver_install";
    public static final String EXPORT_MODPACK = "export_modpack";

    private static final int COLOR_TRACK = 0xFF444444;
    private static final int COLOR_FILL = 0xFF5E82B8;
    private static final float ROW_DP = 20f, PILL_DP = 22f;

    public ProgressLayout(@NonNull Context context) {
        super(context);
        init();
    }
    public ProgressLayout(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }
    public ProgressLayout(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }
    public ProgressLayout(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        init();
    }

    private final ArrayList<LayoutProgressListener> mMap = new ArrayList<>();
    /** Tugas yang sedang berjalan (kunci progres -> keadaan), hanya diubah di thread UI. */
    private final Map<String, Task> mTasks = new LinkedHashMap<>();
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mRect = new RectF();
    private float mDensity = 1f;
    /** Progres yang digambar (0..1), bergerak halus menuju target. */
    private float mShown, mTarget;
    private boolean mAnimating;
    /** true = menempel di kanan atas (layar selain menu utama), false = kiri bawah (menu utama). */
    private boolean mTopDock;
    private final TextPaint mTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    /** Teks tugas yang sedang tampil di atas pill (sudah dipotong sesuai lebar). */
    private String mLabel = "";
    private String mLastKey;

    private static final class Task {
        int progress;
        String text = "";
    }

    public void observe(String progressKey){
        mMap.add(new LayoutProgressListener(progressKey));
    }

    public void cleanUpObservers() {
        for(LayoutProgressListener progressListener : mMap) {
            ProgressKeeper.removeListener(progressListener.progressKey, progressListener);
        }
    }

    public boolean hasProcesses(){
        return ProgressKeeper.getTaskCount() > 0;
    }


    private void init(){
        mDensity = getResources().getDisplayMetrics().density;
        mTextPaint.setColor(0xFFE2E2E9);
        mTextPaint.setTextSize(12f * getResources().getDisplayMetrics().scaledDensity);
        mTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setOnLongClickListener(v -> {
            StringBuilder sb = new StringBuilder();
            for (Task t : mTasks.values()) {
                if (t.text.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(t.text);
            }
            if (sb.length() > 0) Toast.makeText(getContext(), sb.toString(), Toast.LENGTH_LONG).show();
            return true;
        });
    }

    /**
     * Pindahkan posisi pill. Di menu utama ada ruang kosong di kiri bawah; di layar lain (daftar mod,
     * pengaturan, dst.) pill di kanan atas, di area judul yang kosong, supaya tidak menimpa isi layar.
     */
    public void setDock(boolean top) {
        if (mTopDock == top) return;
        mTopDock = top;
        if (!(getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
        if (top) {
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.topMargin = Math.round(6 * mDensity);
            lp.bottomMargin = 0;
            lp.setMarginStart(Math.round(12 * mDensity));
            lp.setMarginEnd(Math.round(14 * mDensity));
        } else {
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            lp.topMargin = 0;
            lp.bottomMargin = Math.round(12 * mDensity);
            lp.setMarginStart(Math.round(36 * mDensity));
            lp.setMarginEnd(Math.round(12 * mDensity));
        }
        setLayoutParams(lp);
    }

    // ---------------------------------------------------------------- Ukuran & gambar

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = MeasureSpec.getSize(widthMeasureSpec);
        int width = size;
        if (getParent() instanceof ViewGroup) {
            int parentWidth = ((ViewGroup) getParent()).getWidth();
            boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            if (parentWidth > 0) {
                if (mTopDock) {
                    // kanan atas: tidak lebih dari ~42% layar supaya tidak menutupi judul di kiri
                    width = Math.min(size, (int) (parentWidth * (landscape ? 0.42f : 0.6f)));
                } else if (landscape) {
                    // kiri bawah: berhenti sebelum kartu akun di kanan (kira-kira 69% lebar layar)
                    int left = 0;
                    ViewGroup.LayoutParams lp = getLayoutParams();
                    if (lp instanceof ViewGroup.MarginLayoutParams) left = ((ViewGroup.MarginLayoutParams) lp).leftMargin;
                    width = Math.min(size, Math.max(0, (int) (parentWidth * 0.69f) - left));
                }
            }
        }
        // baris teks di atas + pill di bawah
        setMeasuredDimension(width, Math.round((ROW_DP + PILL_DP) * mDensity));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateLabel();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float w = getWidth();
        float pillH = PILL_DP * mDensity;
        float rowH = getHeight() - pillH;
        float insetText = pillH * 0.46f;

        // teks tugas di atas pill: kiri = apa yang sedang dikerjakan, kanan = persen
        if (!mLabel.isEmpty()) {
            float y = rowH / 2f - (mTextPaint.descent() + mTextPaint.ascent()) / 2f - 1f * mDensity;
            mTextPaint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(mLabel, insetText, y, mTextPaint);
            if (mShown > 0.005f) {
                mTextPaint.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(Math.round(mShown * 100f) + "%", w - insetText, y, mTextPaint);
            }
        }

        canvas.save();
        canvas.translate(0f, rowH);
        float h = pillH;
        // trek
        mPaint.setColor(COLOR_TRACK);
        mRect.set(0, 0, w, h);
        canvas.drawRoundRect(mRect, h / 2f, h / 2f, mPaint);

        float insetY = h * 0.25f;
        float insetX = h * 0.46f;
        float innerH = h - insetY * 2f;
        float left = insetX, right = w - insetX;
        float radius = innerH * 0.42f;
        float thumbW = innerH * 0.96f;
        float gap = innerH * 0.18f;
        float avail = Math.max(0f, (right - left) - thumbW - gap);
        float fillW = avail * Math.max(0f, Math.min(1f, mShown));

        mPaint.setColor(COLOR_FILL);
        if (fillW > 1f) {
            mRect.set(left, insetY, left + fillW, insetY + innerH);
            canvas.drawRoundRect(mRect, radius, radius, mPaint);
        }
        float thumbX = left + fillW + (fillW > 1f ? gap : 0f);
        mRect.set(thumbX, insetY, thumbX + thumbW, insetY + innerH);
        canvas.drawRoundRect(mRect, radius, radius, mPaint);
        canvas.restore();
    }

    // ---------------------------------------------------------------- Keadaan

    /** Hitung ulang progres gabungan (rata-rata semua tugas) dan gerakkan pill menujunya. */
    private void recompute() {
        int count = 0;
        float sum = 0;
        StringBuilder description = new StringBuilder();
        for (Task t : mTasks.values()) {
            sum += Math.max(0, Math.min(100, t.progress));
            count++;
            if (!t.text.isEmpty()) {
                if (description.length() > 0) description.append(", ");
                description.append(t.text);
            }
        }
        mTarget = count == 0 ? 0f : sum / count / 100f;
        setContentDescription(description.toString());
        updateLabel();
        if (!mAnimating) {
            mAnimating = true;
            postOnAnimation(mStep);
        }
    }

    /** Teks yang tampil: tugas yang terakhir diperbarui, ditambah jumlah tugas lain kalau ada. */
    private void updateLabel() {
        String text = "";
        Task last = mLastKey == null ? null : mTasks.get(mLastKey);
        if (last != null && !last.text.isEmpty()) {
            text = last.text;
        } else {
            for (Task t : mTasks.values()) {
                if (!t.text.isEmpty()) text = t.text;
            }
        }
        int others = mTasks.size() - 1;
        String suffix = others > 0 ? "  (+" + others + ")" : "";
        // sisakan ruang untuk persen di kanan
        float avail = getWidth() - PILL_DP * mDensity * 0.92f - mTextPaint.measureText("100%") - 8f * mDensity;
        if (avail > 0) {
            float suffixW = mTextPaint.measureText(suffix);
            text = TextUtils.ellipsize(text, mTextPaint, Math.max(0f, avail - suffixW), TextUtils.TruncateAt.END).toString() + suffix;
        } else {
            text = text + suffix;
        }
        if (!text.equals(mLabel)) {
            mLabel = text;
            invalidate();
        }
    }

    private final Runnable mStep = new Runnable() {
        @Override
        public void run() {
            float diff = mTarget - mShown;
            if (Math.abs(diff) < 0.002f) {
                mShown = mTarget;
                mAnimating = false;
                invalidate();
                return;
            }
            mShown += diff * 0.18f;
            invalidate();
            postOnAnimation(this);
        }
    };

    /** Update the progress bar content */
    public static void setProgress(String progressKey, int progress){
        ProgressKeeper.submitProgress(progressKey, progress, -1, (Object)null);
    }

    /** Update the text and progress content */
    public static void setProgress(String progressKey, int progress, @StringRes int resource, Object... message){
        ProgressKeeper.submitProgress(progressKey, progress, resource, message);
    }

    /** Update the text and progress content */
    public static void setProgress(String progressKey, int progress, String message){
        setProgress(progressKey,progress, -1, message);
    }

    /** Update the text and progress content */
    public static void clearProgress(String progressKey){
        setProgress(progressKey, -1, -1);
    }

    public static boolean ensureNoOngoingTasks(Context context) {
        if(ProgressKeeper.hasOngoingTasks()) {
            Toast.makeText(context, R.string.tasks_ongoing, Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    public static boolean ensureNoOngoingTasks(Context context, String key) {
        if(ProgressKeeper.hasProgressKey(key)) {
            Toast.makeText(context, R.string.tasks_ongoing, Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    @Override
    public boolean onUpdateTaskCount(int tc) {
        post(()->{
            if(tc > 0) {
                if (getVisibility() != VISIBLE) {
                    if (git.artdeell.mojo.utils.Superlite.isOn(getContext())) {
                        setAlpha(1f);
                        setVisibility(VISIBLE);
                    } else {
                        setAlpha(0f);
                        setVisibility(VISIBLE);
                        animate().alpha(1f).setDuration(180).start();
                    }
                }
            } else {
                mTasks.clear();
                mLastKey = null;
                mLabel = "";
                mShown = 0f;
                mTarget = 0f;
                setVisibility(GONE);
            }
        });
        return false;
    }

    class LayoutProgressListener implements ProgressListener {
        final String progressKey;
        public LayoutProgressListener(String progressKey) {
            this.progressKey = progressKey;
            ProgressKeeper.addListener(progressKey, this);
        }
        @Override
        public void onProgressStarted() {
            post(()-> {
                if (!mTasks.containsKey(progressKey)) mTasks.put(progressKey, new Task());
                recompute();
            });
        }

        @Override
        public void onProgressUpdated(int progress, int resid, Object... va) {
            post(()-> {
                Task task = mTasks.get(progressKey);
                if (task == null) {
                    task = new Task();
                    mTasks.put(progressKey, task);
                }
                task.progress = progress;
                mLastKey = progressKey;
                if(resid != -1) task.text = getContext().getString(resid, va);
                else if(va.length > 0 && va[0] != null) task.text = (String)va[0];
                else task.text = "";
                recompute();
            });
        }

        @Override
        public void onProgressEnded() {
            post(()-> {
                mTasks.remove(progressKey);
                recompute();
            });
        }
    }
}
