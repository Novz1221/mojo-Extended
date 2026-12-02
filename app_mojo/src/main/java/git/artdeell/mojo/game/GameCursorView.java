package git.artdeell.mojo.game;

import android.content.Context;
import java.io.File;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import git.artdeell.mojo.game.platform.Platform;
import git.artdeell.mojo.game.platform.cursor.PlatformCursor;
import git.artdeell.mojo.game.platform.cursor.PlatformCursorImplementor;

import git.artdeell.mojo.R;

/**
 * A view that draws the platform cursor on the screen
 */
public class GameCursorView extends View implements PlatformCursorImplementor {
    private final Paint customCursorPaint = new Paint();
    private final Drawable cursorDrawable;
    private boolean noDraw = false;
    private float mouseScale = 1f;
    /** Kursor kustom (gambar atau animasi) dari pengaturan Controls; null = pakai kursor bawaan. */
    private Drawable customDrawable;

    public GameCursorView(Context context, AttributeSet attrs, int defStyleAttr) {
        this(context, attrs, defStyleAttr, 0);
    }

    public GameCursorView(Context context) {
        this(context, null);
    }

    public GameCursorView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public GameCursorView(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        cursorDrawable = ContextCompat.getDrawable(context, R.drawable.ic_mouse_pointer);
        assert cursorDrawable != null;
        cursorDrawable.setBounds(0, 0, 36, 54);
        loadCustomCursor(context.getApplicationContext());
    }

    private void loadCustomCursor(Context app) {
        if (git.artdeell.mojo.utils.Superlite.isOn(app)) return; // Superlite: kursor bawaan saja
        final File file = CustomCursor.currentFile(app);
        if (file == null) return;
        // decode di thread latar supaya game tidak tertahan
        new Thread(() -> {
            final CustomCursor.Loaded loaded = CustomCursor.load(app, file);
            if (loaded == null) return;
            post(() -> {
                // tinggi dasar sama dengan kursor bawaan (54), lebar mengikuti bentuk gambar
                int h = 54;
                int w = Math.max(1, Math.min(216, Math.round(h * (float) loaded.width / loaded.height)));
                loaded.drawable.setBounds(0, 0, w, h);
                loaded.drawable.setCallback(this);
                customDrawable = loaded.drawable;
                updateAnimation();
                invalidate();
            });
        }, "custom-cursor-load").start();
    }

    private void updateAnimation() {
        if (customDrawable != null) {
            CustomCursor.setAnimating(customDrawable, !noDraw && isAttachedToWindow());
        }
    }

    @Override
    protected boolean verifyDrawable(@NonNull Drawable who) {
        return who == customDrawable || super.verifyDrawable(who);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (customDrawable != null) CustomCursor.setAnimating(customDrawable, false);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (noDraw) return;
        // Scale coordinates back to the full unresized screen size
        int dx = (int) (Platform.cursorX * ((GameView)getParent()).cursorRatioX);
        int dy = (int) (Platform.cursorY * ((GameView)getParent()).cursorRatioY);
        canvas.translate(dx, dy);
        PlatformCursor cursor = Platform.getCursor();
        canvas.scale(mouseScale, mouseScale);
        if (cursor == null) {
            (customDrawable != null ? customDrawable : cursorDrawable).draw(canvas);
        } else {
            canvas.drawBitmap(cursor.bitmap, -cursor.hotX, -cursor.hotY, customCursorPaint);
        }
    }

    @Override
    public void onCursorPosition() {
        if (!noDraw) post(this::invalidate);
    }

    @Override
    public void onCursorChanged() {
        post(this::invalidate);
    }

    @Override
    public void onGrabState(boolean isGrabbing) {
        noDraw = isGrabbing;
        updateAnimation();
        invalidate();
    }

    public void setCursorScale(float scale) {
        this.mouseScale = scale;
    }
}
