package com.videotool.mobile;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class SimilarityFinder {
    private SimilarityFinder() {
    }

    static final class Match {
        final long startMs;
        final long endMs;
        final double score;
        final double distance;

        Match(long startMs, long endMs, double score, double distance) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.score = score;
            this.distance = distance;
        }

        Segment toSegment() {
            return new Segment(startMs * 1000L, endMs * 1000L);
        }

        String describe() {
            return String.format(Locale.US, "%s - %s  score %.3f", TimeUtil.formatMs(startMs), TimeUtil.formatMs(endMs), score);
        }
    }

    static List<Match> findClip(File source, File clip, double sampleFps, double threshold, int maxMatches) {
        VideoInfo clipInfo = VideoInfo.read(clip);
        long[] sourceHashes = extractHashes(source, sampleFps, 0L, VideoInfo.read(source).durationMs);
        long[] clipHashes = extractHashes(clip, sampleFps, 0L, clipInfo.durationMs);
        return match(sourceHashes, clipHashes, sampleFps, threshold, maxMatches, clipInfo.durationMs);
    }

    static List<Match> findRange(File source, long startMs, long endMs, double sampleFps, double threshold, int maxMatches) {
        if (endMs <= startMs) {
            throw new IllegalArgumentException("结束时间必须大于开始时间");
        }
        VideoInfo sourceInfo = VideoInfo.read(source);
        long[] sourceHashes = extractHashes(source, sampleFps, 0L, sourceInfo.durationMs);
        int first = Math.max(0, (int) Math.round(startMs / 1000.0 * sampleFps));
        int last = Math.max(first + 1, (int) Math.round(endMs / 1000.0 * sampleFps));
        last = Math.min(last, sourceHashes.length);
        long[] template = new long[Math.max(0, last - first)];
        System.arraycopy(sourceHashes, first, template, 0, template.length);
        return match(sourceHashes, template, sampleFps, threshold, maxMatches, endMs - startMs);
    }

    private static long[] extractHashes(File file, double sampleFps, long startMs, long endMs) {
        sampleFps = Math.max(0.5, sampleFps);
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        ArrayList<Long> hashes = new ArrayList<>();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            long stepMs = Math.max(1L, Math.round(1000.0 / sampleFps));
            for (long t = startMs; t <= endMs; t += stepMs) {
                Bitmap bitmap = retriever.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 32, 32);
                if (bitmap != null) {
                    hashes.add(hash(bitmap));
                    bitmap.recycle();
                }
            }
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
        long[] out = new long[hashes.size()];
        for (int i = 0; i < hashes.size(); i++) {
            out[i] = hashes.get(i);
        }
        return out;
    }

    private static long hash(Bitmap bitmap) {
        Bitmap working = bitmap;
        boolean recycleWorking = false;
        if (bitmap.getWidth() != 32 || bitmap.getHeight() != 32) {
            working = Bitmap.createScaledBitmap(bitmap, 32, 32, true);
            recycleWorking = true;
        }
        int[] pixels = new int[32 * 32];
        try {
            working.getPixels(pixels, 0, 32, 0, 0, 32, 32);
            double[] blocks = new double[64];
            for (int by = 0; by < 8; by++) {
                for (int bx = 0; bx < 8; bx++) {
                    double sum = 0.0;
                    for (int y = 0; y < 4; y++) {
                        for (int x = 0; x < 4; x++) {
                            int color = pixels[(by * 4 + y) * 32 + bx * 4 + x];
                            int r = (color >> 16) & 0xff;
                            int g = (color >> 8) & 0xff;
                            int b = color & 0xff;
                            sum += 0.299 * r + 0.587 * g + 0.114 * b;
                        }
                    }
                    blocks[by * 8 + bx] = sum / 16.0;
                }
            }
            double avg = 0.0;
            for (double value : blocks) {
                avg += value;
            }
            avg /= blocks.length;
            long value = 0L;
            for (double block : blocks) {
                value = (value << 1) | (block >= avg ? 1L : 0L);
            }
            return value;
        } finally {
            if (recycleWorking) {
                working.recycle();
            }
        }
    }

    private static List<Match> match(
            long[] source,
            long[] template,
            double sampleFps,
            double threshold,
            int maxMatches,
            long templateDurationMs
    ) {
        ArrayList<Match> candidates = new ArrayList<>();
        if (source.length == 0 || template.length == 0 || template.length > source.length) {
            return candidates;
        }
        for (int i = 0; i <= source.length - template.length; i++) {
            double distance = 0.0;
            for (int j = 0; j < template.length; j++) {
                distance += Long.bitCount(source[i + j] ^ template[j]);
            }
            distance /= template.length;
            double score = 1.0 - distance / 64.0;
            if (score >= threshold) {
                long startMs = Math.round(i / sampleFps * 1000.0);
                candidates.add(new Match(startMs, startMs + templateDurationMs, score, distance));
            }
        }
        Collections.sort(candidates, new Comparator<Match>() {
            @Override
            public int compare(Match a, Match b) {
                return Double.compare(b.score, a.score);
            }
        });
        ArrayList<Match> selected = new ArrayList<>();
        for (Match candidate : candidates) {
            if (!overlaps(candidate, selected)) {
                selected.add(candidate);
                if (selected.size() >= maxMatches) {
                    break;
                }
            }
        }
        Collections.sort(selected, new Comparator<Match>() {
            @Override
            public int compare(Match a, Match b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return selected;
    }

    private static boolean overlaps(Match candidate, List<Match> selected) {
        for (Match item : selected) {
            long intersection = Math.max(0L, Math.min(candidate.endMs, item.endMs) - Math.max(candidate.startMs, item.startMs));
            long union = Math.max(candidate.endMs, item.endMs) - Math.min(candidate.startMs, item.startMs);
            if (union > 0L && (double) intersection / (double) union > 0.2) {
                return true;
            }
        }
        return false;
    }
}
