from __future__ import annotations

import re
from typing import Iterable


_TIME_TOKEN = r"(?:\d+(?::\d+){1,2}(?:\.\d+)?|\d+(?:\.\d+)?s?)"
_SEGMENT_RE = re.compile(
    rf"(?P<start>{_TIME_TOKEN})\s*(?:->|-|~|,|到|至)\s*(?P<end>{_TIME_TOKEN})",
    re.IGNORECASE,
)


def parse_time(value: str | int | float) -> float:
    if isinstance(value, (int, float)):
        seconds = float(value)
    else:
        text = str(value).strip().lower()
        if not text:
            raise ValueError("empty time value")
        if text.endswith("s"):
            text = text[:-1].strip()
        if ":" in text:
            parts = [float(part) for part in text.split(":")]
            if len(parts) == 2:
                minutes, secs = parts
                seconds = minutes * 60 + secs
            elif len(parts) == 3:
                hours, minutes, secs = parts
                seconds = hours * 3600 + minutes * 60 + secs
            else:
                raise ValueError(f"invalid time value: {value!r}")
        else:
            seconds = float(text)

    if seconds < 0:
        raise ValueError(f"time must be non-negative: {value!r}")
    return seconds


def format_time(seconds: float) -> str:
    seconds = max(0.0, float(seconds))
    whole = int(seconds)
    millis = int(round((seconds - whole) * 1000))
    if millis == 1000:
        whole += 1
        millis = 0
    hours = whole // 3600
    minutes = (whole % 3600) // 60
    secs = whole % 60
    if millis:
        return f"{hours:02d}:{minutes:02d}:{secs:02d}.{millis:03d}"
    return f"{hours:02d}:{minutes:02d}:{secs:02d}"


def parse_segments(text: str, duration: float | None = None) -> list[tuple[float, float]]:
    segments: list[tuple[float, float]] = []
    for match in _SEGMENT_RE.finditer(text):
        start = parse_time(match.group("start"))
        end = parse_time(match.group("end"))
        segments.append((start, end))
    if not segments:
        raise ValueError("未找到时间段，请输入类似 1-3 或 00:00:01-00:00:03")
    return normalize_segments(segments, duration)


def normalize_segments(
    segments: Iterable[tuple[float, float]],
    duration: float | None = None,
    min_length: float = 0.02,
) -> list[tuple[float, float]]:
    cleaned: list[tuple[float, float]] = []
    for start, end in segments:
        start = parse_time(start)
        end = parse_time(end)
        if duration is not None:
            start = min(max(0.0, start), duration)
            end = min(max(0.0, end), duration)
        if end - start >= min_length:
            cleaned.append((start, end))
    cleaned.sort()

    merged: list[tuple[float, float]] = []
    for start, end in cleaned:
        if not merged or start > merged[-1][1] + 0.01:
            merged.append((start, end))
        else:
            merged[-1] = (merged[-1][0], max(merged[-1][1], end))
    return merged


def invert_segments(segments: Iterable[tuple[float, float]], duration: float) -> list[tuple[float, float]]:
    removed = normalize_segments(segments, duration)
    keeps: list[tuple[float, float]] = []
    cursor = 0.0
    for start, end in removed:
        if start > cursor + 0.02:
            keeps.append((cursor, start))
        cursor = max(cursor, end)
    if cursor < duration - 0.02:
        keeps.append((cursor, duration))
    return keeps
