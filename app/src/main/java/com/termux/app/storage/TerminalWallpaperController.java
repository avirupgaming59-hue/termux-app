package com.termux.app.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.SystemClock;

import com.termux.shared.termux.TermuxConstants;
import com.termux.view.TerminalView;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Displays a still image or silently loops a short video behind the terminal text.
 * The decoder runs on one daemon thread and only one decoded frame is retained by TerminalView.
 */
public final class TerminalWallpaperController {
    private static final int FRAME_INTERVAL_MS = 250;
    private static final long FRAME_INTERVAL_US = FRAME_INTERVAL_MS * 1000L;
    private static final int MAX_IMAGE_DIMENSION = 960;
    private static final String WALLPAPER_PREFERENCES = "terminal_wallpaper_settings";
    private static final String KEY_DIM_PERCENT = "dim_percent";
    private static final String KEY_SHOW_WHOLE_IMAGE = "show_whole_image";
    private static final String KEY_WALLPAPER_ENABLED = "wallpaper_enabled";
    public static final int MAX_DIM_PERCENT = 80;
    public static final int DEFAULT_DIM_PERCENT = 0;
    public static final boolean DEFAULT_SHOW_WHOLE_IMAGE = true;

    public static int clampDimPercent(int value) {
        return Math.max(0, Math.min(MAX_DIM_PERCENT, value));
    }

    public static int getDimPercent(Context context) {
        return wallpaperPreferences(context).getInt(KEY_DIM_PERCENT, DEFAULT_DIM_PERCENT);
    }

    public static boolean shouldShowWholeImage(Context context) {
        return wallpaperPreferences(context).getBoolean(KEY_SHOW_WHOLE_IMAGE, DEFAULT_SHOW_WHOLE_IMAGE);
    }

    public static boolean isWallpaperEnabled(Context context) {
        return wallpaperPreferences(context).getBoolean(KEY_WALLPAPER_ENABLED, false);
    }

    public static void setWallpaperEnabled(Context context, boolean enabled) {
        wallpaperPreferences(context).edit().putBoolean(KEY_WALLPAPER_ENABLED, enabled).apply();
    }

    public static void saveSettings(Context context, int dimPercent, boolean showWholeImage) {
        wallpaperPreferences(context).edit()
            .putInt(KEY_DIM_PERCENT, clampDimPercent(dimPercent))
            .putBoolean(KEY_SHOW_WHOLE_IMAGE, showWholeImage)
            .apply();
    }

    public static void resetSettings(Context context) {
        wallpaperPreferences(context).edit()
            .remove(KEY_DIM_PERCENT)
            .remove(KEY_SHOW_WHOLE_IMAGE)
            .putBoolean(KEY_WALLPAPER_ENABLED, false)
            .apply();
    }

    private static SharedPreferences wallpaperPreferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(WALLPAPER_PREFERENCES, Context.MODE_PRIVATE);
    }

    private final TerminalView wallpaperView;
    private volatile boolean started;
    private volatile int generation;
    private volatile Thread decoderThread;
    /** At most one decoded frame may wait in the UI queue at any time. */
    private final AtomicInteger pendingFrameToken = new AtomicInteger();

    public TerminalWallpaperController(TerminalView wallpaperView) {
        if (wallpaperView == null) throw new IllegalArgumentException("TerminalView is required.");
        this.wallpaperView = wallpaperView;
    }

    public synchronized void onStart() {
        started = true;
        reload();
    }

    public synchronized void onStop() {
        started = false;
        stopDecoder();
        wallpaperView.setWallpaperBitmap(null,
            getDimPercent(wallpaperView.getContext()), shouldShowWholeImage(wallpaperView.getContext()));
    }

    public synchronized void reload() {
        stopDecoder();
        final int dimPercent = getDimPercent(wallpaperView.getContext());
        final boolean showWholeImage = shouldShowWholeImage(wallpaperView.getContext());
        wallpaperView.setWallpaperBitmap(null, dimPercent, showWholeImage);

        if (!isWallpaperEnabled(wallpaperView.getContext())) return;

        final int token = ++generation;
        final File config = new File(TermuxConstants.TERMUX_HOME_DIR, ".termux");
        final File video = new File(config, "background-video.mp4");
        final File image = new File(config, "background.jpeg");

        Thread worker = new Thread(() -> {
            if (video.isFile()) {
                if (!started) return;
                playVideo(video, token, dimPercent, showWholeImage);
                return;
            }
            if (!image.isFile()) return;

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(image.getAbsolutePath(), bounds);
            if (bounds.outWidth < 1 || bounds.outHeight < 1) return;

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 1;
            while (bounds.outWidth / options.inSampleSize > MAX_IMAGE_DIMENSION ||
                   bounds.outHeight / options.inSampleSize > MAX_IMAGE_DIMENSION) {
                options.inSampleSize *= 2;
            }
            Bitmap bitmap = BitmapFactory.decodeFile(image.getAbsolutePath(), options);
            if (bitmap == null) return;
            postFrame(bitmap, token, dimPercent, showWholeImage);
        }, "Termux-Wallpaper-Decoder");
        worker.setDaemon(true);
        decoderThread = worker;
        worker.start();
    }

    private void playVideo(File video, int token, int dimPercent, boolean showWholeImage) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(video.getAbsolutePath());
            String durationValue = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long durationMs = Long.parseLong(durationValue == null ? "0" : durationValue);
            if (durationMs < 100L || durationMs > 10000L) return;
            long durationUs = durationMs * 1000L;
            long positionUs = 0L;

            while (started && token == generation && !Thread.currentThread().isInterrupted()) {
                long startedAt = SystemClock.uptimeMillis();
                Bitmap frame;
                if (Build.VERSION.SDK_INT >= 27) {
                    frame = retriever.getScaledFrameAtTime(positionUs,
                        MediaMetadataRetriever.OPTION_CLOSEST, 640, 360);
                } else {
                    Bitmap raw = retriever.getFrameAtTime(positionUs,
                        MediaMetadataRetriever.OPTION_CLOSEST);
                    frame = scaleFrame(raw);
                }
                if (frame != null) postFrame(frame, token, dimPercent, showWholeImage);

                positionUs += FRAME_INTERVAL_US;
                if (positionUs >= durationUs) positionUs = 0L;

                long elapsed = SystemClock.uptimeMillis() - startedAt;
                long sleep = Math.max(0L, FRAME_INTERVAL_MS - elapsed);
                if (sleep > 0L) Thread.sleep(sleep);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
            // Invalid or unsupported video files are ignored rather than crashing the terminal.
        } finally {
            try { retriever.release(); } catch (Exception ignored) {}
        }
    }

    /**
     * Transfer bitmap ownership to the view without allowing a backlog of decoded frames.
     * Frames are dropped and recycled whenever the UI is busy or this generation is stale.
     */
    private void postFrame(Bitmap frame, int token, int dimPercent, boolean showWholeImage) {
        if (frame == null) return;
        if (!started || token != generation || !pendingFrameToken.compareAndSet(0, token)) {
            if (!frame.isRecycled()) frame.recycle();
            return;
        }

        boolean posted = wallpaperView.post(() -> {
            try {
                if (started && token == generation) {
                    wallpaperView.setWallpaperBitmap(frame, dimPercent, showWholeImage);
                } else if (!frame.isRecycled()) {
                    frame.recycle();
                }
            } finally {
                pendingFrameToken.compareAndSet(token, 0);
            }
        });
        if (!posted) {
            pendingFrameToken.compareAndSet(token, 0);
            if (!frame.isRecycled()) frame.recycle();
        }
    }

    private static Bitmap scaleFrame(Bitmap raw) {
        if (raw == null) return null;
        float scale = Math.min(1f, Math.min(640f / raw.getWidth(), 360f / raw.getHeight()));
        if (scale >= 1f) return raw;
        int width = Math.max(1, Math.round(raw.getWidth() * scale));
        int height = Math.max(1, Math.round(raw.getHeight() * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(raw, width, height, true);
        if (scaled != raw && !raw.isRecycled()) raw.recycle();
        return scaled;
    }

    private synchronized void stopDecoder() {
        generation++;
        pendingFrameToken.set(0);
        Thread old = decoderThread;
        decoderThread = null;
        if (old != null) old.interrupt();
    }
}
