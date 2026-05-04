package com.videotool.mobile;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

final class VideoEditor {
    private VideoEditor() {
    }

    static void extract(File input, File output, long startMs, long endMs) throws Exception {
        if (endMs <= startMs) {
            throw new IllegalArgumentException("结束时间必须大于开始时间");
        }
        ArrayList<Segment> ranges = new ArrayList<>();
        ranges.add(new Segment(startMs * 1000L, endMs * 1000L));
        copyRanges(input, output, ranges);
    }

    static void delete(File input, File output, List<Segment> removed) throws Exception {
        VideoInfo info = VideoInfo.read(input);
        List<Segment> keeps = TimeUtil.invert(removed, info.durationMs * 1000L);
        if (keeps.isEmpty()) {
            throw new IllegalArgumentException("删除区间覆盖整段视频，无法生成空视频");
        }
        copyRanges(input, output, keeps);
    }

    private static void copyRanges(File input, File output, List<Segment> requestedRanges) throws Exception {
        VideoInfo info = VideoInfo.read(input);
        List<Segment> ranges = TimeUtil.normalize(requestedRanges, info.durationMs * 1000L);
        if (ranges.isEmpty()) {
            throw new IllegalArgumentException("没有有效时间段");
        }
        VerticalTranscoder.transcodeRanges(input, output, even(info.width), even(info.height), ranges, false, null);
    }

    private static int even(int value) {
        if (value <= 0) {
            return 2;
        }
        return value % 2 == 0 ? value : value - 1;
    }

    private static void writeTrackRanges(
            File input,
            int srcTrack,
            int dstTrack,
            List<Segment> ranges,
            MediaMuxer muxer,
            ByteBuffer buffer,
            android.media.MediaCodec.BufferInfo infoBuffer
    ) throws Exception {
        long timelineUs = 0L;
        for (Segment range : ranges) {
            MediaExtractor extractor = new MediaExtractor();
            try {
                extractor.setDataSource(input.getAbsolutePath());
                extractor.selectTrack(srcTrack);
                extractor.seekTo(range.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                long firstSampleUs = -1L;
                while (true) {
                    int track = extractor.getSampleTrackIndex();
                    if (track < 0) {
                        break;
                    }
                    if (track != srcTrack) {
                        extractor.advance();
                        continue;
                    }
                    long sampleUs = extractor.getSampleTime();
                    if (sampleUs < 0L || sampleUs > range.endUs) {
                        break;
                    }
                    if (sampleUs < range.startUs - 5_000L) {
                        extractor.advance();
                        continue;
                    }
                    int size = extractor.readSampleData(buffer, 0);
                    if (size < 0) {
                        break;
                    }
                    if (firstSampleUs < 0L) {
                        firstSampleUs = sampleUs;
                    }
                    infoBuffer.set(
                            0,
                            size,
                            timelineUs + Math.max(0L, sampleUs - firstSampleUs),
                            extractor.getSampleFlags()
                    );
                    muxer.writeSampleData(dstTrack, buffer, infoBuffer);
                    extractor.advance();
                }
            } finally {
                extractor.release();
            }
            timelineUs += range.durationUs();
        }
    }
    static boolean hasVideo(File file) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            String width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            return width != null && width.length() > 0;
        } catch (Exception ignored) {
            return false;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }
}
