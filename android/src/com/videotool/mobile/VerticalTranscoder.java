package com.videotool.mobile;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;

final class VerticalTranscoder {
    private VerticalTranscoder() {
    }

    interface Progress {
        void onProgress(double progress);
    }

    static void transcode(File input, File output, int outWidth, int outHeight, Progress progress) throws Exception {
        VideoInfo info = VideoInfo.read(input);
        java.util.ArrayList<Segment> ranges = new java.util.ArrayList<>();
        ranges.add(new Segment(0L, info.durationMs * 1000L));
        transcodeRanges(input, output, outWidth, outHeight, ranges, true, progress);
    }

    static void transcodeRanges(
            File input,
            File output,
            int outWidth,
            int outHeight,
            java.util.List<Segment> requestedRanges,
            boolean verticalCanvas,
            Progress progress
    ) throws Exception {
        outWidth = even(outWidth);
        outHeight = even(outHeight);
        if (outWidth <= 0 || outHeight <= 0 || (verticalCanvas && outWidth >= outHeight)) {
            throw new IllegalArgumentException("竖屏尺寸必须满足 width < height");
        }
        if (output.exists() && !output.delete()) {
            throw new IllegalStateException("无法覆盖输出文件: " + output);
        }
        output.getParentFile().mkdirs();

        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        EglInputSurface inputSurface = null;
        CodecOutputSurface outputSurface = null;
        Surface encoderSurface = null;

        try {
            extractor.setDataSource(input.getAbsolutePath());
            int videoTrack = selectTrack(extractor, "video/");
            if (videoTrack < 0) {
                throw new IllegalArgumentException("未找到视频轨");
            }
            int audioTrack = selectTrack(extractor, "audio/");
            MediaFormat inputFormat = extractor.getTrackFormat(videoTrack);
            String mime = inputFormat.getString(MediaFormat.KEY_MIME);
            int inWidth = inputFormat.containsKey(MediaFormat.KEY_WIDTH) ? inputFormat.getInteger(MediaFormat.KEY_WIDTH) : outWidth;
            int inHeight = inputFormat.containsKey(MediaFormat.KEY_HEIGHT) ? inputFormat.getInteger(MediaFormat.KEY_HEIGHT) : outHeight;
            VideoInfo info = VideoInfo.read(input);
            java.util.List<Segment> ranges = TimeUtil.normalize(requestedRanges, info.durationMs * 1000L);
            if (ranges.isEmpty()) {
                throw new IllegalArgumentException("没有有效时间段");
            }
            int frameRate = Math.max(15, Math.min(60, Math.round(info.fps)));
            long durationUs = totalDurationUs(ranges);

            MediaFormat outputFormat = MediaFormat.createVideoFormat("video/avc", outWidth, outHeight);
            outputFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            outputFormat.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2_500_000, outWidth * outHeight * 4));
            outputFormat.setInteger(MediaFormat.KEY_FRAME_RATE, frameRate);
            outputFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            encoder = MediaCodec.createEncoderByType("video/avc");
            encoder.configure(outputFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoderSurface = encoder.createInputSurface();
            inputSurface = new EglInputSurface(encoderSurface);
            inputSurface.makeCurrent();
            outputSurface = new CodecOutputSurface();
            encoder.start();

            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(inputFormat, outputSurface.surface(), null, 0);
            decoder.start();

            extractor.selectTrack(videoTrack);
            muxer = new MediaMuxer(output.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int muxerVideoTrack = -1;
            int muxerAudioTrack = -1;
            MediaFormat audioFormat = audioTrack >= 0 ? readTrackFormat(input, audioTrack) : null;
            boolean muxerStarted = false;

            MediaCodec.BufferInfo decoderInfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo encoderInfo = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean decoderDone = false;
            boolean encoderDone = false;
            int inputRangeIndex = 0;
            boolean rangeSeekPending = true;
            long renderedUs = 0L;
            long lastEncoderPtsUs = -1L;

            while (!encoderDone) {
                if (!inputDone) {
                    int inputBufferId = decoder.dequeueInputBuffer(10_000);
                    if (inputBufferId >= 0) {
                        ByteBuffer inputBuffer = decoder.getInputBuffer(inputBufferId);
                        boolean queued = false;
                        while (inputRangeIndex < ranges.size() && !queued) {
                            Segment range = ranges.get(inputRangeIndex);
                            if (rangeSeekPending) {
                                extractor.seekTo(range.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                                rangeSeekPending = false;
                            }
                            long sampleTimeUs = extractor.getSampleTime();
                            if (sampleTimeUs < 0L || sampleTimeUs > range.endUs) {
                                inputRangeIndex++;
                                rangeSeekPending = true;
                                continue;
                            }
                            int chunkSize = extractor.readSampleData(inputBuffer, 0);
                            if (chunkSize < 0) {
                                inputRangeIndex++;
                                rangeSeekPending = true;
                                continue;
                            }
                            decoder.queueInputBuffer(inputBufferId, 0, chunkSize, sampleTimeUs, 0);
                            extractor.advance();
                            queued = true;
                        }
                        if (!queued) {
                            decoder.queueInputBuffer(inputBufferId, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        }
                    }
                }

                boolean encoderOutputAvailable = true;
                while (encoderOutputAvailable) {
                    int encoderStatus = encoder.dequeueOutputBuffer(encoderInfo, 0);
                    if (encoderStatus == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        encoderOutputAvailable = false;
                    } else if (encoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (muxerStarted) {
                            throw new RuntimeException("编码格式重复变化");
                        }
                        muxerVideoTrack = muxer.addTrack(encoder.getOutputFormat());
                        if (audioFormat != null) {
                            muxerAudioTrack = muxer.addTrack(audioFormat);
                        }
                        muxer.start();
                        muxerStarted = true;
                    } else if (encoderStatus >= 0) {
                        ByteBuffer encodedData = encoder.getOutputBuffer(encoderStatus);
                        if (encodedData == null) {
                            throw new RuntimeException("编码输出为空");
                        }
                        if ((encoderInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            encoderInfo.size = 0;
                        }
                        if (encoderInfo.size != 0) {
                            if (!muxerStarted) {
                                throw new RuntimeException("Muxer 尚未启动");
                            }
                            encodedData.position(encoderInfo.offset);
                            encodedData.limit(encoderInfo.offset + encoderInfo.size);
                            muxer.writeSampleData(muxerVideoTrack, encodedData, encoderInfo);
                            if (progress != null) {
                                progress.onProgress(Math.min(0.98, encoderInfo.presentationTimeUs / (double) durationUs));
                            }
                        }
                        boolean endOfStream = (encoderInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        encoder.releaseOutputBuffer(encoderStatus, false);
                        if (endOfStream) {
                            encoderDone = true;
                            break;
                        }
                    }
                }

                if (!decoderDone) {
                    int decoderStatus = decoder.dequeueOutputBuffer(decoderInfo, 10_000);
                    if (decoderStatus == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        continue;
                    } else if (decoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        continue;
                    } else if (decoderStatus >= 0) {
                        boolean doRender = decoderInfo.size != 0;
                        decoder.releaseOutputBuffer(decoderStatus, doRender);
                        if (doRender) {
                            long outputPtsUs = outputPtsFor(ranges, decoderInfo.presentationTimeUs);
                            if (outputPtsUs >= 0L) {
                                if (outputPtsUs <= lastEncoderPtsUs) {
                                    outputPtsUs = lastEncoderPtsUs + Math.max(1L, 1_000_000L / frameRate);
                                }
                                lastEncoderPtsUs = outputPtsUs;
                                renderedUs = outputPtsUs;
                                outputSurface.awaitNewImage();
                                inputSurface.makeCurrent();
                                outputSurface.drawImage(outWidth, outHeight, inWidth, inHeight);
                                inputSurface.setPresentationTime(outputPtsUs * 1000L);
                                inputSurface.swapBuffers();
                            } else {
                                outputSurface.awaitNewImage();
                            }
                        }
                        if ((decoderInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true;
                            encoder.signalEndOfInputStream();
                        }
                    }
                }
            }

            if (audioTrack >= 0 && muxerStarted && muxerAudioTrack >= 0) {
                copyAudio(input, audioTrack, muxer, muxerAudioTrack, ranges);
            }
            if (progress != null) {
                progress.onProgress(1.0);
            }
        } finally {
            extractor.release();
            if (decoder != null) {
                try {
                    decoder.stop();
                } catch (Exception ignored) {
                }
                decoder.release();
            }
            if (encoder != null) {
                try {
                    encoder.stop();
                } catch (Exception ignored) {
                }
                encoder.release();
            }
            if (outputSurface != null) {
                outputSurface.release();
            }
            if (inputSurface != null) {
                inputSurface.release();
            }
            if (muxer != null) {
                try {
                    muxer.stop();
                } catch (Exception ignored) {
                }
                muxer.release();
            }
        }
    }

    private static int selectTrack(MediaExtractor extractor, String mimePrefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }
        return -1;
    }

    private static MediaFormat readTrackFormat(File file, int track) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            return extractor.getTrackFormat(track);
        } finally {
            extractor.release();
        }
    }

    private static void copyAudio(File input, int audioTrack, MediaMuxer muxer, int muxerTrack, java.util.List<Segment> ranges) throws Exception {
        MediaExtractor audioExtractor = new MediaExtractor();
        try {
            audioExtractor.setDataSource(input.getAbsolutePath());
            audioExtractor.selectTrack(audioTrack);
            MediaFormat format = audioExtractor.getTrackFormat(audioTrack);
            int maxSize = format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)
                    ? Math.max(64 * 1024, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    : 1024 * 1024;
            ByteBuffer buffer = ByteBuffer.allocateDirect(maxSize);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long timelineUs = 0L;
            for (Segment range : ranges) {
                audioExtractor.seekTo(range.startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                long firstSampleUs = -1L;
                while (true) {
                    int track = audioExtractor.getSampleTrackIndex();
                    if (track < 0) {
                        break;
                    }
                    if (track != audioTrack) {
                        audioExtractor.advance();
                        continue;
                    }
                    long sampleUs = audioExtractor.getSampleTime();
                    if (sampleUs < 0L || sampleUs > range.endUs) {
                        break;
                    }
                    if (sampleUs < range.startUs - 5_000L) {
                        audioExtractor.advance();
                        continue;
                    }
                    int size = audioExtractor.readSampleData(buffer, 0);
                    if (size < 0) {
                        break;
                    }
                    if (firstSampleUs < 0L) {
                        firstSampleUs = sampleUs;
                    }
                    info.set(0, size, timelineUs + Math.max(0L, sampleUs - firstSampleUs), audioExtractor.getSampleFlags());
                    muxer.writeSampleData(muxerTrack, buffer, info);
                    audioExtractor.advance();
                }
                timelineUs += range.durationUs();
            }
        } finally {
            audioExtractor.release();
        }
    }

    private static long totalDurationUs(java.util.List<Segment> ranges) {
        long total = 0L;
        for (Segment range : ranges) {
            total += range.durationUs();
        }
        return Math.max(1L, total);
    }

    private static long outputPtsFor(java.util.List<Segment> ranges, long sourcePtsUs) {
        long timelineUs = 0L;
        for (Segment range : ranges) {
            if (sourcePtsUs >= range.startUs && sourcePtsUs <= range.endUs) {
                return timelineUs + Math.max(0L, sourcePtsUs - range.startUs);
            }
            timelineUs += range.durationUs();
        }
        return -1L;
    }

    private static int even(int value) {
        return value % 2 == 0 ? value : value - 1;
    }
}
