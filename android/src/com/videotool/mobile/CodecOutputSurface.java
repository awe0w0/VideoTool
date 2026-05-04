package com.videotool.mobile;

import android.graphics.SurfaceTexture;
import android.view.Surface;

final class CodecOutputSurface implements SurfaceTexture.OnFrameAvailableListener {
    private final Object frameSync = new Object();
    private final TextureRenderer renderer;
    private SurfaceTexture surfaceTexture;
    private Surface surface;
    private boolean frameAvailable;

    CodecOutputSurface() {
        renderer = new TextureRenderer();
        renderer.surfaceCreated();
        surfaceTexture = new SurfaceTexture(renderer.textureId());
        surfaceTexture.setOnFrameAvailableListener(this);
        surface = new Surface(surfaceTexture);
    }

    Surface surface() {
        return surface;
    }

    void awaitNewImage() {
        final int timeoutMs = 2500;
        synchronized (frameSync) {
            while (!frameAvailable) {
                try {
                    frameSync.wait(timeoutMs);
                    if (!frameAvailable) {
                        throw new RuntimeException("等待解码帧超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            }
            frameAvailable = false;
        }
        surfaceTexture.updateTexImage();
    }

    void drawImage(int outWidth, int outHeight, int inWidth, int inHeight) {
        renderer.drawFrame(surfaceTexture, outWidth, outHeight, inWidth, inHeight);
    }

    void release() {
        if (surface != null) {
            surface.release();
            surface = null;
        }
        if (surfaceTexture != null) {
            surfaceTexture.release();
            surfaceTexture = null;
        }
        renderer.release();
    }

    @Override
    public void onFrameAvailable(SurfaceTexture surfaceTexture) {
        synchronized (frameSync) {
            frameAvailable = true;
            frameSync.notifyAll();
        }
    }
}
