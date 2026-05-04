package com.videotool.mobile;

import android.media.MediaMetadataRetriever;

import java.io.File;
import java.util.Locale;

final class VideoInfo {
    final long durationMs;
    final int width;
    final int height;
    final float fps;
    final int rotation;

    VideoInfo(long durationMs, int width, int height, float fps, int rotation) {
        this.durationMs = durationMs;
        this.width = width;
        this.height = height;
        this.fps = fps <= 0f ? 30f : fps;
        this.rotation = rotation;
    }

    static VideoInfo read(File file) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            long duration = parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 0L);
            int width = (int) parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), 0L);
            int height = (int) parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT), 0L);
            int rotation = (int) parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION), 0L);
            float fps = parseFloat(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE), 30f);
            return new VideoInfo(duration, width, height, fps, rotation);
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    String describe() {
        return String.format(Locale.US, "%dx%d  %s  %.2ffps", width, height, TimeUtil.formatMs(durationMs), fps);
    }

    private static long parseLong(String text, long fallback) {
        if (text == null || text.length() == 0) {
            return fallback;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static float parseFloat(String text, float fallback) {
        if (text == null || text.length() == 0) {
            return fallback;
        }
        try {
            return Float.parseFloat(text);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
