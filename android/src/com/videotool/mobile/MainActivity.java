package com.videotool.mobile;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Matrix;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_VIDEO = 20;
    private static final int REQ_CLIP = 21;
    private static final int REQ_BATCH = 22;
    private static final int REQ_EXPORT_DIR = 23;
    private static final String DEFAULT_EXPORT_PATH = "/storage/emulated/0/VideoTool/";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private TextureView textureView;
    private MediaPlayer mediaPlayer;
    private Surface playerSurface;
    private Uri currentVideoUri;
    private boolean playerPrepared;
    private int pendingSeekMs;
    private SeekBar seekBar;
    private TextView titleView;
    private TextView metaView;
    private TextView timeView;
    private TextView statusView;
    private TextView resultView;
    private TextView exportPathView;
    private EditText startEdit;
    private EditText endEdit;
    private EditText fpsEdit;
    private EditText thresholdEdit;
    private EditText sizeEdit;
    private EditText exportPrefixEdit;
    private EditText clipNameEdit;
    private Button playButton;

    private File currentVideo;
    private File undoVideo;
    private File sampleClip;
    private File outputDir;
    private File pendingDir;
    private Uri exportTreeUri;
    private VideoInfo currentInfo;
    private List<SimilarityFinder.Match> lastMatches = new ArrayList<>();
    private final List<File> batchVideos = new ArrayList<>();
    private final List<PendingOutput> pendingOutputs = new ArrayList<>();
    private PendingOutput pendingExtract;
    private String lastBatchReport = "";
    private boolean userSeeking;

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && mediaPlayer.isPlaying() && !userSeeking) {
                updatePosition(mediaPlayer.getCurrentPosition());
                ui.postDelayed(this, 180);
            }
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        outputDir = new File(Environment.getExternalStorageDirectory(), "VideoTool");
        pendingDir = new File(getCacheDir(), "pending");
        outputDir.mkdirs();
        pendingDir.mkdirs();
        buildUi();
        try {
            File sample = copyAssetSample();
            loadVideo(sample);
            status("已载入内置示例视频，默认导出目录: " + DEFAULT_EXPORT_PATH);
        } catch (Exception e) {
            status("示例视频载入失败: " + e.getMessage());
        }
        if (getIntent().getBooleanExtra("runSelfTest", false)) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    runSelfTest();
                }
            }, 600);
        }
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        executor.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        getWindow().setStatusBarColor(Color.rgb(248, 251, 255));
        getWindow().setNavigationBarColor(Color.rgb(248, 251, 255));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(248, 251, 255));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8) + systemBarHeight("status_bar_height"), dp(14), dp(14));
        scroll.addView(root, new ScrollView.LayoutParams(-1, -2));

        titleView = label("VideoTool", 18, true);
        root.addView(titleView);
        metaView = muted("硬件转码 · 片段识别 · Android 16");
        root.addView(metaView);
        TextView subtitle = muted("处理先暂存，确认后导出；剪辑完成会自动切换预览");
        root.addView(subtitle);

        LinearLayout topButtons = row();
        topButtons.addView(button("打开视频", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickVideo(REQ_VIDEO);
            }
        }), cell());
        topButtons.addView(button("选择样本", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickVideo(REQ_CLIP);
            }
        }), cell());
        topButtons.addView(button("真机自测", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSelfTest();
            }
        }), cell());
        root.addView(topButtons);

        LinearLayout batchButtons = row();
        batchButtons.addView(button("选择批量", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickVideo(REQ_BATCH);
            }
        }), cell());
        batchButtons.addView(button("批删时间", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                batchDeleteRange();
            }
        }), cell());
        batchButtons.addView(button("批删相似", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                batchDeleteSimilar();
            }
        }), cell());
        root.addView(batchButtons);

        FrameLayout previewFrame = new FrameLayout(this);
        previewFrame.setBackground(round(Color.BLACK, dp(8)));
        previewFrame.setClipToOutline(true);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(-1, dp(202));
        previewParams.setMargins(0, dp(8), 0, 0);
        root.addView(previewFrame, previewParams);

        textureView = new TextureView(this);
        textureView.setOpaque(false);
        previewFrame.addView(textureView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                preparePlayerIfPossible();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                applyPreviewTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                releasePlayer();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });

        seekBar = new SeekBar(this);
        seekBar.setPadding(0, dp(8), 0, dp(2));
        root.addView(seekBar, new LinearLayout.LayoutParams(-1, -2));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    seekPlayer(progress);
                    updatePosition(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                userSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                userSeeking = false;
                seekPlayer(seekBar.getProgress());
                updatePosition(seekBar.getProgress());
            }
        });

        LinearLayout playback = row();
        playback.addView(button("上一帧", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stepFrame(-1);
            }
        }), cell());
        playButton = button("播放", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        playback.addView(playButton, cell());
        playback.addView(button("下一帧", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stepFrame(1);
            }
        }), cell());
        root.addView(playback);

        LinearLayout previewActions = row();
        previewActions.addView(button("撤回", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                undoLastPreview();
            }
        }), cell());
        previewActions.addView(button("编辑目录", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseExportDir();
            }
        }), cell());
        root.addView(previewActions);

        exportPathView = muted("导出目录: " + DEFAULT_EXPORT_PATH);
        exportPathView.setPadding(dp(4), dp(4), dp(4), 0);
        root.addView(exportPathView);

        timeView = muted("00:00:00 / 00:00:00");
        timeView.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(timeView);

        LinearLayout range = row();
        startEdit = edit("00:00:01");
        endEdit = edit("00:00:03");
        range.addView(startEdit, cell());
        range.addView(endEdit, cell());
        root.addView(range);

        LinearLayout marks = row();
        marks.addView(button("设开始", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startEdit.setText(TimeUtil.formatMs(currentPositionMs()));
            }
        }), cell());
        marks.addView(button("设结束", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                endEdit.setText(TimeUtil.formatMs(currentPositionMs()));
            }
        }), cell());
        root.addView(marks);

        LinearLayout ops1 = row();
        ops1.addView(button("提取区间", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                extractCurrent();
            }
        }), cell());
        ops1.addView(button("删除区间", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                deleteCurrent();
            }
        }), cell());
        root.addView(ops1);

        LinearLayout ops2 = row();
        ops2.addView(button("查找相似", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                findSimilar();
            }
        }), cell());
        ops2.addView(button("识别并删除", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                autoDelete();
            }
        }), cell());
        root.addView(ops2);

        LinearLayout params = row();
        fpsEdit = edit("2");
        thresholdEdit = edit("0.72");
        sizeEdit = edit("720x1280");
        params.addView(wrapWithCaption("FPS", fpsEdit), paramCell());
        params.addView(wrapWithCaption("阈值", thresholdEdit), paramCell());
        params.addView(wrapWithCaption("竖屏尺寸", sizeEdit), paramCell());
        root.addView(params);

        LinearLayout exportParams = row();
        exportPrefixEdit = edit("VideoTool");
        clipNameEdit = edit("clip");
        exportParams.addView(wrapWithCaption("导出前缀", exportPrefixEdit), paramCell());
        exportParams.addView(wrapWithCaption("片段名", clipNameEdit), paramCell());
        root.addView(exportParams);

        root.addView(button("横屏按原比例转竖屏", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                convertVertical();
            }
        }), new LinearLayout.LayoutParams(-1, dp(42)));

        LinearLayout exportActions = row();
        exportActions.addView(button("导出结果", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportPendingResults();
            }
        }), cell());
        exportActions.addView(button("保存片段", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                savePendingExtract();
            }
        }), cell());
        root.addView(exportActions);

        resultView = label("相似结果会显示在这里", 12, false);
        resultView.setPadding(dp(12), dp(12), dp(12), dp(12));
        resultView.setBackground(round(Color.rgb(235, 244, 255), dp(8)));
        LinearLayout.LayoutParams resultParams = new LinearLayout.LayoutParams(-1, dp(126));
        resultParams.setMargins(0, dp(10), 0, dp(10));
        root.addView(resultView, resultParams);

        statusView = muted("准备就绪");
        root.addView(statusView);
        setContentView(scroll);
    }

    private void pickVideo(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        if (requestCode == REQ_BATCH) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        startActivityForResult(intent, requestCode);
    }

    private void chooseExportDir() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent, REQ_EXPORT_DIR);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        try {
            if (requestCode == REQ_EXPORT_DIR) {
                Uri uri = data.getData();
                if (uri != null) {
                    int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    try {
                        getContentResolver().takePersistableUriPermission(uri, flags);
                    } catch (Exception ignored) {
                    }
                    exportTreeUri = uri;
                    if (exportPathView != null) {
                        exportPathView.setText("导出目录: " + uri.toString());
                    }
                    status("已选择导出目录");
                }
                return;
            }
            if (requestCode == REQ_BATCH) {
                batchVideos.clear();
                ClipData clipData = data.getClipData();
                if (clipData != null) {
                    for (int i = 0; i < clipData.getItemCount(); i++) {
                        batchVideos.add(copyUri(clipData.getItemAt(i).getUri(), "batch_" + i));
                    }
                } else if (data.getData() != null) {
                    batchVideos.add(copyUri(data.getData(), "batch"));
                }
                if (!batchVideos.isEmpty()) {
                    loadVideo(batchVideos.get(0));
                }
                status("已选择批量视频: " + batchVideos.size() + " 个");
                return;
            }
            if (data.getData() == null) {
                return;
            }
            File copied = copyUri(data.getData(), requestCode == REQ_CLIP ? "clip" : "video");
            if (requestCode == REQ_CLIP) {
                sampleClip = copied;
                status("样本片段: " + copied.getName());
            } else {
                loadVideo(copied);
                status("已打开: " + copied.getName());
            }
        } catch (Exception e) {
            status("打开失败: " + e.getMessage());
        }
    }

    private void loadVideo(File file) {
        currentVideo = file;
        currentInfo = VideoInfo.read(file);
        titleView.setText(file.getName());
        metaView.setText(currentInfo.describe());
        seekBar.setMax((int) Math.max(1L, currentInfo.durationMs));
        currentVideoUri = Uri.fromFile(file);
        pendingSeekMs = 0;
        preparePlayerIfPossible();
        startEdit.setText("00:00:01");
        endEdit.setText(TimeUtil.formatMs(Math.min(3000L, currentInfo.durationMs)));
        updatePosition(0);
    }

    private void updatePreviewAfterOperation(File file, String label) {
        if (currentVideo != null && !currentVideo.equals(file)) {
            undoVideo = currentVideo;
        }
        loadVideo(file);
        status(label + "，预览已更新，可撤回一步");
    }

    private void undoLastPreview() {
        if (undoVideo == null || !undoVideo.exists()) {
            status("没有可撤回的上一步预览");
            return;
        }
        File restore = undoVideo;
        undoVideo = null;
        loadVideo(restore);
        status("已撤回到上一步预览");
    }

    private void togglePlay() {
        if (currentVideo == null) {
            status("请先打开视频");
            return;
        }
        if (mediaPlayer == null || !playerPrepared) {
            status("视频还在准备中");
            return;
        }
        if (mediaPlayer.isPlaying()) {
            mediaPlayer.pause();
            playButton.setText("播放");
        } else {
            mediaPlayer.start();
            playButton.setText("暂停");
            ui.post(progressTick);
        }
    }

    private void stepFrame(int direction) {
        if (currentInfo == null) {
            return;
        }
        int step = Math.max(1, Math.round(1000f / currentInfo.fps));
        int next = Math.max(0, Math.min((int) currentInfo.durationMs, currentPositionMs() + direction * step));
        seekPlayer(next);
        updatePosition(next);
    }

    private void preparePlayerIfPossible() {
        if (currentVideoUri == null || textureView == null || !textureView.isAvailable()) {
            return;
        }
        releasePlayer();
        playerPrepared = false;
        MediaPlayer player = new MediaPlayer();
        mediaPlayer = player;
        try {
            playerSurface = new Surface(textureView.getSurfaceTexture());
            player.setDataSource(this, currentVideoUri);
            player.setSurface(playerSurface);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    playerPrepared = true;
                    seekBar.setMax(Math.max(1, mp.getDuration()));
                    applyPreviewTransform();
                    seekPlayer(pendingSeekMs);
                    updatePosition(pendingSeekMs);
                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    playButton.setText("播放");
                    updatePosition(mp.getDuration());
                }
            });
            player.prepareAsync();
        } catch (Exception e) {
            releasePlayer();
            status("预览初始化失败: " + e.getMessage());
        }
    }

    private void releasePlayer() {
        playerPrepared = false;
        if (mediaPlayer != null) {
            try {
                pendingSeekMs = mediaPlayer.getCurrentPosition();
            } catch (Exception ignored) {
            }
            try {
                mediaPlayer.stop();
            } catch (Exception ignored) {
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
        if (playerSurface != null) {
            playerSurface.release();
            playerSurface = null;
        }
    }

    private void seekPlayer(int ms) {
        pendingSeekMs = Math.max(0, ms);
        if (mediaPlayer == null || !playerPrepared) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            mediaPlayer.seekTo(pendingSeekMs, MediaPlayer.SEEK_CLOSEST);
        } else {
            mediaPlayer.seekTo(pendingSeekMs);
        }
    }

    private int currentPositionMs() {
        if (mediaPlayer != null && playerPrepared) {
            return mediaPlayer.getCurrentPosition();
        }
        return pendingSeekMs;
    }

    private void applyPreviewTransform() {
        if (textureView == null || currentInfo == null || textureView.getWidth() <= 0 || textureView.getHeight() <= 0) {
            return;
        }
        float viewAspect = textureView.getWidth() / (float) textureView.getHeight();
        float videoAspect = currentInfo.height == 0 ? viewAspect : currentInfo.width / (float) currentInfo.height;
        float sx = 1f;
        float sy = 1f;
        if (videoAspect > viewAspect) {
            sy = viewAspect / videoAspect;
        } else {
            sx = videoAspect / viewAspect;
        }
        Matrix matrix = new Matrix();
        matrix.setScale(sx, sy, textureView.getWidth() / 2f, textureView.getHeight() / 2f);
        textureView.setTransform(matrix);
    }

    private void updatePosition(int ms) {
        seekBar.setProgress(Math.max(0, Math.min(seekBar.getMax(), ms)));
        long duration = currentInfo == null ? 0L : currentInfo.durationMs;
        timeView.setText(TimeUtil.formatMs(ms) + " / " + TimeUtil.formatMs(duration));
    }

    private void extractCurrent() {
        final long start = TimeUtil.parseMs(startEdit.getText().toString());
        final long end = TimeUtil.parseMs(endEdit.getText().toString());
        final File out = pendingFile("clip_" + start + "_" + end, currentVideo);
        runTask("正在提取区间...", new Callable<File>() {
            @Override
            public File call() throws Exception {
                VideoEditor.extract(currentVideo, out, start, end);
                return out;
            }
        }, new Done<File>() {
            @Override
            public void accept(File value) {
                pendingExtract = new PendingOutput(value, currentVideo.getName(), "clip");
                sampleClip = value;
                showPending("提取完成，片段已暂存，点“保存片段”后导出", pendingExtract);
                updatePreviewAfterOperation(value, "提取完成");
            }
        });
    }

    private void deleteCurrent() {
        final long start = TimeUtil.parseMs(startEdit.getText().toString());
        final long end = TimeUtil.parseMs(endEdit.getText().toString());
        final File out = pendingFile("deleted_" + start + "_" + end, currentVideo);
        final ArrayList<Segment> removed = new ArrayList<>();
        removed.add(new Segment(start * 1000L, end * 1000L));
        runTask("正在删除区间...", new Callable<File>() {
            @Override
            public File call() throws Exception {
                VideoEditor.delete(currentVideo, out, removed);
                return out;
            }
        }, new Done<File>() {
            @Override
            public void accept(File value) {
                ArrayList<PendingOutput> outputs = new ArrayList<>();
                outputs.add(new PendingOutput(value, currentVideo.getName(), "deleted"));
                stagePendingOutputs("删除完成，结果已暂存", outputs);
                updatePreviewAfterOperation(value, "删除完成");
            }
        });
    }

    private void findSimilar() {
        runTask("正在识别相似片段...", new Callable<List<SimilarityFinder.Match>>() {
            @Override
            public List<SimilarityFinder.Match> call() {
                double fps = Double.parseDouble(fpsEdit.getText().toString());
                double threshold = Double.parseDouble(thresholdEdit.getText().toString());
                if (sampleClip != null) {
                    return SimilarityFinder.findClip(currentVideo, sampleClip, fps, threshold, 20);
                }
                long start = TimeUtil.parseMs(startEdit.getText().toString());
                long end = TimeUtil.parseMs(endEdit.getText().toString());
                return SimilarityFinder.findRange(currentVideo, start, end, fps, threshold, 20);
            }
        }, new Done<List<SimilarityFinder.Match>>() {
            @Override
            public void accept(List<SimilarityFinder.Match> matches) {
                showMatches(matches);
            }
        });
    }

    private void autoDelete() {
        final File out = pendingFile("auto_deleted", currentVideo);
        runTask("正在识别并删除...", new Callable<File>() {
            @Override
            public File call() throws Exception {
                double fps = Double.parseDouble(fpsEdit.getText().toString());
                double threshold = Double.parseDouble(thresholdEdit.getText().toString());
                List<SimilarityFinder.Match> matches;
                if (sampleClip != null) {
                    matches = SimilarityFinder.findClip(currentVideo, sampleClip, fps, threshold, 20);
                } else {
                    long start = TimeUtil.parseMs(startEdit.getText().toString());
                    long end = TimeUtil.parseMs(endEdit.getText().toString());
                    matches = SimilarityFinder.findRange(currentVideo, start, end, fps, threshold, 20);
                }
                lastMatches = matches;
                ArrayList<Segment> removed = new ArrayList<>();
                for (SimilarityFinder.Match match : matches) {
                    removed.add(match.toSegment());
                }
                VideoEditor.delete(currentVideo, out, removed);
                return out;
            }
        }, new Done<File>() {
            @Override
            public void accept(File value) {
                showMatches(lastMatches);
                ArrayList<PendingOutput> outputs = new ArrayList<>();
                outputs.add(new PendingOutput(value, currentVideo.getName(), "auto_deleted"));
                stagePendingOutputs("识别并删除完成，结果已暂存", outputs);
                updatePreviewAfterOperation(value, "识别并删除完成");
            }
        });
    }

    private void convertVertical() {
        final int[] size = parseSize(sizeEdit.getText().toString());
        final File out = pendingFile("vertical_" + size[0] + "x" + size[1], currentVideo);
        runTask("正在使用 MediaCodec 转竖屏...", new Callable<File>() {
            @Override
            public File call() throws Exception {
                VerticalTranscoder.transcode(currentVideo, out, size[0], size[1], new VerticalTranscoder.Progress() {
                    @Override
                    public void onProgress(final double progress) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                status(String.format(Locale.US, "正在转竖屏 %.0f%%", progress * 100.0));
                            }
                        });
                    }
                });
                return out;
            }
        }, new Done<File>() {
            @Override
            public void accept(File value) {
                ArrayList<PendingOutput> outputs = new ArrayList<>();
                outputs.add(new PendingOutput(value, currentVideo.getName(), "vertical"));
                stagePendingOutputs("竖屏转换完成，结果已暂存", outputs);
                updatePreviewAfterOperation(value, "竖屏转换完成");
            }
        });
    }

    private void batchDeleteRange() {
        final ArrayList<File> targets = operationTargets();
        if (targets.isEmpty()) {
            status("请先选择批量视频或打开一个视频");
            return;
        }
        final long start = TimeUtil.parseMs(startEdit.getText().toString());
        final long end = TimeUtil.parseMs(endEdit.getText().toString());
        final ArrayList<Segment> removed = new ArrayList<>();
        removed.add(new Segment(start * 1000L, end * 1000L));
        runTask("正在批量删除同一时间段...", new Callable<List<PendingOutput>>() {
            @Override
            public List<PendingOutput> call() throws Exception {
                ArrayList<PendingOutput> outputs = new ArrayList<>();
                for (File source : targets) {
                    File out = pendingFile("batch_deleted_" + start + "_" + end, source);
                    VideoEditor.delete(source, out, removed);
                    outputs.add(new PendingOutput(out, source.getName(), "batch_deleted"));
                }
                return outputs;
            }
        }, new Done<List<PendingOutput>>() {
            @Override
            public void accept(List<PendingOutput> value) {
                stagePendingOutputs("批量删除时间段完成，结果已暂存", value);
                if (!value.isEmpty()) {
                    updatePreviewAfterOperation(value.get(0).file, "批量删除时间段完成");
                }
            }
        });
    }

    private void batchDeleteSimilar() {
        final ArrayList<File> targets = operationTargets();
        if (targets.isEmpty()) {
            status("请先选择批量视频或打开一个视频");
            return;
        }
        if (sampleClip == null) {
            status("请先选择样本片段");
            return;
        }
        runTask("正在批量识别相似片段并删除...", new Callable<List<PendingOutput>>() {
            @Override
            public List<PendingOutput> call() throws Exception {
                double fps = Double.parseDouble(fpsEdit.getText().toString());
                double threshold = Double.parseDouble(thresholdEdit.getText().toString());
                ArrayList<PendingOutput> outputs = new ArrayList<>();
                StringBuilder report = new StringBuilder();
                for (File source : targets) {
                    List<SimilarityFinder.Match> matches = SimilarityFinder.findClip(source, sampleClip, fps, threshold, 20);
                    report.append(source.getName()).append(": ").append(matches.size()).append(" 个匹配\n");
                    if (matches.isEmpty()) {
                        continue;
                    }
                    ArrayList<Segment> removed = new ArrayList<>();
                    for (SimilarityFinder.Match match : matches) {
                        removed.add(match.toSegment());
                    }
                    File out = pendingFile("batch_auto_deleted", source);
                    VideoEditor.delete(source, out, removed);
                    outputs.add(new PendingOutput(out, source.getName(), "batch_auto_deleted"));
                }
                if (outputs.isEmpty()) {
                    throw new IllegalStateException("批量视频里没有找到可删除的相似片段\n" + report);
                }
                lastBatchReport = report.toString();
                return outputs;
            }
        }, new Done<List<PendingOutput>>() {
            @Override
            public void accept(List<PendingOutput> value) {
                stagePendingOutputs("批量相似删除完成，结果已暂存", value);
                if (lastBatchReport != null && lastBatchReport.length() > 0) {
                    resultView.setText(lastBatchReport + "\n待导出: " + value.size() + " 个文件");
                }
                if (!value.isEmpty()) {
                    updatePreviewAfterOperation(value.get(0).file, "批量相似删除完成");
                }
            }
        });
    }

    private void runSelfTest() {
        runTask("正在执行 Android 16 真机自测...", new Callable<String>() {
            @Override
            public String call() throws Exception {
                File sample = copyAssetSample();
                File clip = pendingFile("self_clip_1_3", sample);
                File deleted = pendingFile("self_delete_1_2", sample);
                File vertical = pendingFile("self_vertical_720x1280", sample);
                File auto = pendingFile("self_auto_delete", sample);
                File batchDeleted = pendingFile("self_batch_delete_1_2", sample);
                String exportedClip = null;
                String exportedBatch = null;

                VideoInfo info = VideoInfo.read(sample);
                VideoEditor.extract(sample, clip, 1000L, 3000L);
                assertVideo(clip, "extract");
                ArrayList<Segment> removed = new ArrayList<>();
                removed.add(new Segment(1_000_000L, 2_000_000L));
                VideoEditor.delete(sample, deleted, removed);
                assertVideo(deleted, "delete");
                VideoEditor.delete(sample, batchDeleted, removed);
                assertVideo(batchDeleted, "batch-delete");
                VerticalTranscoder.transcode(sample, vertical, 720, 1280, null);
                assertVideo(vertical, "vertical");
                VideoInfo verticalInfo = VideoInfo.read(vertical);
                if (verticalInfo.width != 720 || verticalInfo.height != 1280) {
                    throw new IllegalStateException("vertical size mismatch: " + verticalInfo.width + "x" + verticalInfo.height);
                }
                List<SimilarityFinder.Match> rangeMatches = SimilarityFinder.findRange(sample, 1000L, 3000L, 2.0, 0.95, 20);
                if (rangeMatches.isEmpty()) {
                    throw new IllegalStateException("range similarity found no matches");
                }
                SimilarityFinder.Match precise = rangeMatches.get(0);
                if (Math.abs(precise.startMs - 1000L) > 600L) {
                    throw new IllegalStateException("range similarity offset too large: " + precise.describe());
                }
                List<SimilarityFinder.Match> clipMatches = SimilarityFinder.findClip(sample, clip, 2.0, 0.70, 20);
                if (clipMatches.isEmpty()) {
                    throw new IllegalStateException("clip similarity found no matches");
                }
                ArrayList<Segment> autoSegments = new ArrayList<>();
                for (SimilarityFinder.Match match : rangeMatches) {
                    autoSegments.add(match.toSegment());
                }
                VideoEditor.delete(sample, auto, autoSegments);
                assertVideo(auto, "auto-delete");
                exportedClip = exportOne(clip, "self_saved_clip.mp4");
                exportedBatch = exportOne(batchDeleted, "self_exported_batch_delete.mp4");

                StringBuilder sb = new StringBuilder();
                sb.append("DONE\n");
                sb.append("device=").append(Build.MODEL).append(" sdk=").append(Build.VERSION.SDK_INT).append('\n');
                sb.append("androidId=").append(Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID)).append('\n');
                sb.append("sample=").append(info.describe()).append('\n');
                sb.append("extract=").append(clip.length()).append('\n');
                sb.append("delete=").append(deleted.length()).append('\n');
                sb.append("batchDeletePending=").append(batchDeleted.length()).append('\n');
                sb.append("vertical=").append(verticalInfo.width).append('x').append(verticalInfo.height).append(" size=").append(vertical.length()).append('\n');
                sb.append("rangeMatch=").append(precise.describe()).append('\n');
                sb.append("clipMatch=").append(clipMatches.get(0).describe()).append('\n');
                sb.append("auto=").append(auto.length()).append('\n');
                sb.append("savedClip=").append(clip.length()).append(" -> ").append(exportedClip).append('\n');
                sb.append("exportedBatch=").append(batchDeleted.length()).append(" -> ").append(exportedBatch).append('\n');
                writeSelfTestResult(sb.toString());
                return sb.toString();
            }
        }, new Done<String>() {
            @Override
            public void accept(String value) {
                resultView.setText(value);
                status("真机自测通过");
            }
        });
    }

    private void showMatches(List<SimilarityFinder.Match> matches) {
        lastMatches = matches;
        if (matches.isEmpty()) {
            resultView.setText("未找到匹配片段");
            status("识别完成：0 个匹配");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (SimilarityFinder.Match match : matches) {
            sb.append(match.describe()).append('\n');
        }
        resultView.setText(sb.toString());
        status("识别完成：" + matches.size() + " 个匹配");
    }

    private ArrayList<File> operationTargets() {
        ArrayList<File> targets = new ArrayList<>();
        if (!batchVideos.isEmpty()) {
            targets.addAll(batchVideos);
        } else if (currentVideo != null) {
            targets.add(currentVideo);
        }
        return targets;
    }

    private void showPending(String label, PendingOutput output) {
        resultView.setText(label + "\n" + output.file.getName() + "\n暂存位置: " + output.file.getAbsolutePath());
        status(label);
    }

    private void stagePendingOutputs(String label, List<PendingOutput> outputs) {
        pendingOutputs.clear();
        pendingOutputs.addAll(outputs);
        StringBuilder sb = new StringBuilder();
        sb.append(label).append('\n');
        sb.append("待导出文件: ").append(outputs.size()).append('\n');
        for (PendingOutput output : outputs) {
            sb.append(output.file.getName()).append('\n');
        }
        resultView.setText(sb.toString());
        status(label + "，点“导出结果”保存到输出目录");
    }

    private void exportPendingResults() {
        if (pendingOutputs.isEmpty()) {
            status("没有待导出的处理结果");
            return;
        }
        final ArrayList<PendingOutput> outputs = new ArrayList<>(pendingOutputs);
        runTask("正在导出处理结果...", new Callable<List<String>>() {
            @Override
            public List<String> call() throws Exception {
                ArrayList<String> exported = new ArrayList<>();
                String prefix = safeName(exportPrefixEdit.getText().toString(), "VideoTool");
                for (int i = 0; i < outputs.size(); i++) {
                    PendingOutput output = outputs.get(i);
                    String source = baseName(output.sourceName);
                    String name = prefix + "_" + source + "_" + output.kind;
                    if (outputs.size() > 1) {
                        name += "_" + (i + 1);
                    }
                    exported.add(exportOne(output.file, name + ".mp4"));
                }
                return exported;
            }
        }, new Done<List<String>>() {
            @Override
            public void accept(List<String> files) {
                resultView.setText(pathsText("已导出处理结果", files));
                status("已导出 " + files.size() + " 个文件到: " + exportLocationLabel());
            }
        });
    }

    private void savePendingExtract() {
        if (pendingExtract == null || !pendingExtract.file.exists()) {
            status("没有待保存的提取片段");
            return;
        }
        runTask("正在保存提取片段...", new Callable<String>() {
            @Override
            public String call() throws Exception {
                String name = safeName(clipNameEdit.getText().toString(), "clip");
                return exportOne(pendingExtract.file, name + ".mp4");
            }
        }, new Done<String>() {
            @Override
            public void accept(String file) {
                ArrayList<String> files = new ArrayList<>();
                files.add(file);
                resultView.setText(pathsText("已保存提取片段", files));
                status("片段已保存: " + file);
            }
        });
    }

    private void finishFile(String label, File file) {
        MediaScannerConnection.scanFile(this, new String[]{file.getAbsolutePath()}, null, null);
        status(label + ": " + file.getAbsolutePath());
    }

    private void runTask(final String label, final Callable<?> task, final Done done) {
        if (currentVideo == null) {
            status("请先打开视频");
            return;
        }
        status(label);
        executor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    final Object result = task.call();
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            done.accept(result);
                        }
                    });
                } catch (final Exception e) {
                    try {
                        writeSelfTestResult("FAIL\n" + e.toString() + "\n");
                    } catch (Exception ignored) {
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            status("失败: " + e.getMessage());
                            resultView.setText(e.toString());
                        }
                    });
                }
            }
        });
    }

    private File copyAssetSample() throws Exception {
        File out = new File(getFilesDir(), "sample.mp4");
        if (out.exists() && out.length() > 0) {
            return out;
        }
        InputStream in = getAssets().open("sample.mp4");
        try {
            FileOutputStream fos = new FileOutputStream(out);
            try {
                byte[] buffer = new byte[128 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                }
            } finally {
                fos.close();
            }
        } finally {
            in.close();
        }
        return out;
    }

    private File copyUri(Uri uri, String prefix) throws Exception {
        File out = new File(getFilesDir(), prefix + "_" + System.currentTimeMillis() + ".mp4");
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IllegalArgumentException("无法读取视频");
        }
        try {
            FileOutputStream fos = new FileOutputStream(out);
            try {
                byte[] buffer = new byte[256 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                }
            } finally {
                fos.close();
            }
        } finally {
            in.close();
        }
        return out;
    }

    private File outputFile(String name) {
        outputDir.mkdirs();
        return new File(outputDir, name);
    }

    private File pendingFile(String name, File source) {
        pendingDir.mkdirs();
        String base = source == null ? "video" : baseName(source.getName());
        return new File(pendingDir, safeName(base + "_" + name, "pending") + "_" + System.currentTimeMillis() + ".mp4");
    }

    private File uniqueOutputFile(String name) {
        outputDir.mkdirs();
        String safe = safeName(baseName(name), "VideoTool") + ".mp4";
        File file = new File(outputDir, safe);
        int index = 1;
        while (file.exists()) {
            file = new File(outputDir, safeName(baseName(name), "VideoTool") + "_" + index + ".mp4");
            index++;
        }
        return file;
    }

    private String exportOne(File src, String displayName) throws Exception {
        String safeDisplayName = safeName(baseName(displayName), "VideoTool") + ".mp4";
        if (exportTreeUri != null) {
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(
                    exportTreeUri,
                    DocumentsContract.getTreeDocumentId(exportTreeUri)
            );
            Uri doc = DocumentsContract.createDocument(getContentResolver(), parent, "video/mp4", safeDisplayName);
            if (doc == null) {
                throw new IllegalStateException("无法在选择的目录创建文件");
            }
            copyFileToUri(src, doc);
            return doc.toString();
        }

        try {
            File dst = uniqueOutputFile(safeDisplayName);
            copyFile(src, dst);
            ArrayList<File> files = new ArrayList<>();
            files.add(dst);
            scanFiles(files);
            return dst.getAbsolutePath();
        } catch (Exception directWriteError) {
            try {
                Uri uri = exportViaMediaStore(src, safeDisplayName);
                return DEFAULT_EXPORT_PATH + safeDisplayName + " (" + uri.toString() + ")";
            } catch (Exception mediaStoreError) {
                throw new IllegalStateException("Android 16 未授权时不能直接写入 " + DEFAULT_EXPORT_PATH
                        + "。请点“编辑目录”选择 VideoTool 目录授权，或在系统设置授予所有文件访问。", mediaStoreError);
            }
        }
    }

    private Uri exportViaMediaStore(File src, String displayName) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "VideoTool/");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }
        ContentResolver resolver = getContentResolver();
        Uri uri = resolver.insert(MediaStore.Files.getContentUri("external"), values);
        if (uri == null) {
            throw new IllegalStateException("无法创建 MediaStore 导出项");
        }
        try {
            copyFileToUri(src, uri);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, done, null, null);
            }
            return uri;
        } catch (Exception e) {
            resolver.delete(uri, null, null);
            throw e;
        }
    }

    private void copyFileToUri(File src, Uri dst) throws Exception {
        OutputStream out = getContentResolver().openOutputStream(dst);
        if (out == null) {
            throw new IllegalStateException("无法打开导出目标");
        }
        FileInputStream in = new FileInputStream(src);
        try {
            byte[] buffer = new byte[256 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        } finally {
            try {
                in.close();
            } finally {
                out.close();
            }
        }
    }

    private void copyFile(File src, File dst) throws Exception {
        dst.getParentFile().mkdirs();
        FileInputStream in = new FileInputStream(src);
        try {
            FileOutputStream out = new FileOutputStream(dst);
            try {
                byte[] buffer = new byte[256 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }

    private void scanFiles(List<File> files) {
        String[] paths = new String[files.size()];
        for (int i = 0; i < files.size(); i++) {
            paths[i] = files.get(i).getAbsolutePath();
        }
        MediaScannerConnection.scanFile(this, paths, null, null);
    }

    private String pathsText(String title, List<String> files) {
        StringBuilder sb = new StringBuilder();
        sb.append(title).append('\n');
        for (String file : files) {
            sb.append(file).append('\n');
        }
        return sb.toString();
    }

    private String exportLocationLabel() {
        if (exportTreeUri != null) {
            return exportTreeUri.toString();
        }
        return DEFAULT_EXPORT_PATH;
    }

    private String baseName(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        return name;
    }

    private String safeName(String name, String fallback) {
        String text = name == null ? "" : name.trim();
        StringBuilder sb = new StringBuilder();
        boolean lastUnderscore = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            boolean keep = Character.isLetterOrDigit(ch) || ch == '.' || ch == '_' || ch == '-';
            if (keep) {
                sb.append(ch);
                lastUnderscore = false;
            } else if (!lastUnderscore) {
                sb.append('_');
                lastUnderscore = true;
            }
        }
        String cleaned = sb.toString();
        if (cleaned.length() == 0) {
            cleaned = fallback;
        }
        if (cleaned.length() > 80) {
            cleaned = cleaned.substring(0, 80);
        }
        return cleaned;
    }

    private void assertVideo(File file, String name) {
        if (!file.exists() || file.length() <= 0 || !VideoEditor.hasVideo(file)) {
            throw new IllegalStateException(name + " output invalid: " + file.getAbsolutePath());
        }
    }

    private void writeSelfTestResult(String text) throws Exception {
        FileOutputStream fos = new FileOutputStream(new File(getFilesDir(), "selftest_result.txt"));
        try {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
        } finally {
            fos.close();
        }
    }

    private int[] parseSize(String text) {
        String[] parts = text.toLowerCase(Locale.US).split("x");
        if (parts.length != 2) {
            throw new IllegalArgumentException("尺寸格式示例: 720x1280");
        }
        return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())};
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, 0);
        return row;
    }

    private LinearLayout.LayoutParams cell() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(38), 1f);
        params.setMargins(dp(3), 0, dp(3), 0);
        return params;
    }

    private LinearLayout.LayoutParams paramCell() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(64), 1f);
        params.setMargins(dp(3), 0, dp(3), 0);
        return params;
    }

    private LinearLayout wrapWithCaption(String caption, EditText edit) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView label = muted(caption);
        label.setTextSize(12);
        box.addView(label);
        box.addView(edit, new LinearLayout.LayoutParams(-1, dp(38)));
        return box;
    }

    private Button button(String text, boolean accent, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(accent ? Color.WHITE : Color.rgb(22, 44, 72));
        button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(round(accent ? Color.rgb(37, 99, 235) : Color.rgb(226, 237, 252), dp(8)));
        button.setOnClickListener(listener);
        return button;
    }

    private EditText edit(String text) {
        EditText edit = new EditText(this);
        edit.setText(text);
        edit.setSingleLine(true);
        edit.setTextColor(Color.rgb(18, 35, 58));
        edit.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        edit.setPadding(dp(10), 0, dp(10), 0);
        edit.setBackground(round(Color.rgb(241, 247, 255), dp(8)));
        return edit;
    }

    private TextView label(String text, int sp, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(Color.rgb(13, 33, 61));
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return view;
    }

    private TextView muted(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(Color.rgb(89, 111, 140));
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        return view;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    private int systemBarHeight(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        if (id <= 0) {
            return 0;
        }
        return getResources().getDimensionPixelSize(id);
    }

    private void status(String text) {
        statusView.setText(text);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    interface Done<T> {
        void accept(T value);
    }

    static final class PendingOutput {
        final File file;
        final String sourceName;
        final String kind;

        PendingOutput(File file, String sourceName, String kind) {
            this.file = file;
            this.sourceName = sourceName;
            this.kind = kind;
        }
    }
}
