package com.videotool.mobile;

final class Segment {
    final long startUs;
    final long endUs;

    Segment(long startUs, long endUs) {
        this.startUs = Math.max(0L, startUs);
        this.endUs = Math.max(this.startUs, endUs);
    }

    long durationUs() {
        return Math.max(0L, endUs - startUs);
    }
}
