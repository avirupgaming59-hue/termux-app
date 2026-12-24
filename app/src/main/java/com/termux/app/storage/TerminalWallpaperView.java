package com.termux.app.storage;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * Draws the terminal wallpaper across the complete terminal content area,
 * including the space behind the extra-keys toolbar.
 */
public final class TerminalWallpaperView extends View {

    private final Paint wallpaperPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF destination = new RectF();

    private Bitmap wallpaperBitmap;
    private int dimPercent;
    private boolean showWholeImage = true;

    public TerminalWallpaperView(Context context) {
        super(context);
        setWillNotDraw(false);
    }

    public TerminalWallpaperView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
    }

    public TerminalWallpaperView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWillNotDraw(false);
    }

    /**
     * Transfers ownership of the decoded frame to this view.
     * A previous frame is recycled when it is replaced.
     */
    public void setWallpaperBitmap(Bitmap bitmap, int dimPercent, boolean showWholeImage) {
        if (wallpaperBitmap != null && wallpaperBitmap != bitmap && !wallpaperBitmap.isRecycled()) {
            wallpaperBitmap.recycle();
        }
        wallpaperBitmap = bitmap;
        this.dimPercent = Math.max(0, Math.min(TerminalWallpaperController.MAX_DIM_PERCENT, dimPercent));
        this.showWholeImage = showWholeImage;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(Color.BLACK);

        Bitmap bitmap = wallpaperBitmap;
        if (bitmap == null || bitmap.isRecycled() || getWidth() <= 0 || getHeight() <= 0)
            return;

        // First cover the complete app content area. Any cropped lower portion is
        // therefore the same continuous image behind the transparent key toolbar.
        float coverScale = Math.max(getWidth() / (float) bitmap.getWidth(),
            getHeight() / (float) bitmap.getHeight());
        float coverWidth = bitmap.getWidth() * coverScale;
        float coverHeight = bitmap.getHeight() * coverScale;
        float coverLeft = (getWidth() - coverWidth) / 2f;
        float coverTop = (getHeight() - coverHeight) / 2f;
        wallpaperPaint.setAlpha(255);
        destination.set(coverLeft, coverTop, coverLeft + coverWidth, coverTop + coverHeight);
        canvas.drawBitmap(bitmap, null, destination, wallpaperPaint);

        if (showWholeImage) {
            // Keep the existing "show whole image" mode while retaining the cover
            // layer underneath any unused sides of a different aspect ratio.
            float fitScale = Math.min(getWidth() / (float) bitmap.getWidth(),
                getHeight() / (float) bitmap.getHeight());
            float fitWidth = bitmap.getWidth() * fitScale;
            float fitHeight = bitmap.getHeight() * fitScale;
            float fitLeft = (getWidth() - fitWidth) / 2f;
            float fitTop = (getHeight() - fitHeight) / 2f;
            destination.set(fitLeft, fitTop, fitLeft + fitWidth, fitTop + fitHeight);
            canvas.drawBitmap(bitmap, null, destination, wallpaperPaint);
        }

        if (dimPercent > 0) {
            dimPaint.setColor(Color.BLACK);
            dimPaint.setAlpha(Math.round(dimPercent * 255f / 100f));
            canvas.drawRect(0, 0, getWidth(), getHeight(), dimPaint);
        }
    }

    @Override
    public boolean isOpaque() {
        // The view always paints a black base before drawing the optional wallpaper.
        return true;
    }
}
