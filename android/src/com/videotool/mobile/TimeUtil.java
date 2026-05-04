package com.videotool.mobile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class TimeUtil {
    private TimeUtil() {
    }

    static long parseMs(String value) {
        String text = value == null ? "" : value.trim().toLowerCase(Locale.US);
        if (text.endsWith("s")) {
            text = text.substring(0, text.length() - 1).trim();
        }
        if (text.length() == 0) {
            throw new IllegalArgumentException("时间不能为空");
        }
        String[] parts = text.split(":");
        double seconds;
        if (parts.length == 1) {
            seconds = Double.parseDouble(parts[0]);
        } else if (parts.length == 2) {
            seconds = Double.parseDouble(parts[0]) * 60.0 + Double.parseDouble(parts[1]);
        } else if (parts.length == 3) {
            seconds = Double.parseDouble(parts[0]) * 3600.0
                    + Double.parseDouble(parts[1]) * 60.0
                    + Double.parseDouble(parts[2]);
        } else {
            throw new IllegalArgumentException("时间格式错误");
        }
        if (seconds < 0) {
            throw new IllegalArgumentException("时间不能为负数");
        }
        return Math.round(seconds * 1000.0);
    }

    static String formatMs(long ms) {
        ms = Math.max(0L, ms);
        long whole = ms / 1000L;
        long milli = ms % 1000L;
        long h = whole / 3600L;
        long m = (whole % 3600L) / 60L;
        long s = whole % 60L;
        if (milli == 0L) {
            return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", h, m, s, milli);
    }

    static List<Segment> normalize(List<Segment> input, long durationUs) {
        ArrayList<Segment> list = new ArrayList<>();
        for (Segment segment : input) {
            long start = clamp(segment.startUs, 0L, durationUs);
            long end = clamp(segment.endUs, 0L, durationUs);
            if (end - start >= 20_000L) {
                list.add(new Segment(start, end));
            }
        }
        Collections.sort(list, new Comparator<Segment>() {
            @Override
            public int compare(Segment a, Segment b) {
                return Long.compare(a.startUs, b.startUs);
            }
        });
        ArrayList<Segment> merged = new ArrayList<>();
        for (Segment segment : list) {
            if (merged.isEmpty()) {
                merged.add(segment);
            } else {
                Segment last = merged.get(merged.size() - 1);
                if (segment.startUs > last.endUs + 10_000L) {
                    merged.add(segment);
                } else {
                    merged.set(merged.size() - 1, new Segment(last.startUs, Math.max(last.endUs, segment.endUs)));
                }
            }
        }
        return merged;
    }

    static List<Segment> invert(List<Segment> removed, long durationUs) {
        List<Segment> normalized = normalize(removed, durationUs);
        ArrayList<Segment> keeps = new ArrayList<>();
        long cursor = 0L;
        for (Segment segment : normalized) {
            if (segment.startUs > cursor + 20_000L) {
                keeps.add(new Segment(cursor, segment.startUs));
            }
            cursor = Math.max(cursor, segment.endUs);
        }
        if (cursor < durationUs - 20_000L) {
            keeps.add(new Segment(cursor, durationUs));
        }
        return keeps;
    }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}
