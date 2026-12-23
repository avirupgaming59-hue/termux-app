package com.termux.app.storage;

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
    private static final int WALLPAPER_ALPHA = 150;

    private final TerminalView terminalView;
    private volatile boolean started;
    private volatile int generation;
    private volatile Thread decoderThread;
    /** At most one decoded frame may wait in the UI queue at any time. */
    private final AtomicInteger pendingFrameToken = new AtomicInteger();

    public TerminalWallpaperController(TerminalView terminalView) {
        if (terminalView == null) throw new IllegalArgumentException("TerminalView is required.");
        this.terminalView = terminalView;
    }

    public synchronized void onStart() {
        started = true;
        reload();
    }

    public synchronized void onStop() {
        started = false;
        stopDecoder();
        terminalView.setWallpaperBitmap(null, WALLPAPER_ALPHA);
    }

    public synchronized void reload() {
        stopDecoder();
        terminalView.setWallpaperBitmap(null, WALLPAPER_ALPHA);

        final int token = ++generation;
        final File config = new File(TermuxConstants.TERMUX_HOME_DIR, ".termux");
        final File video = new File(config, "background-video.mp4");
        final File image = new File(config, "background.jpeg");

        Thread worker = new Thread(() -> {
            if (video.isFile()) {
                if (!started) return;
                playVideo(video, token);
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
            postFrame(bitmap, token);
        }, "Termux-Wallpaper-Decoder");
        worker.setDaemon(true);
        decoderThread = worker;
        worker.start();
    }

    private void playVideo(File video, int token) {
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
                if (frame != null) postFrame(frame, token);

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
    private void postFrame(Bitmap frame, int token) {
        if (frame == null) return;
        if (!started || token != generation || !pendingFrameToken.compareAndSet(0, token)) {
            if (!frame.isRecycled()) frame.recycle();
            return;
        }

        boolean posted = terminalView.post(() -> {
            try {
                if (started && token == generation) {
                    terminalView.setWallpaperBitmap(frame, WALLPAPER_ALPHA);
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
