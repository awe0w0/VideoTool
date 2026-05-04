from __future__ import annotations

import subprocess
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

import numpy as np

from .ffmpeg_utils import CREATE_NO_WINDOW, FFmpegError, ffmpeg_path


@dataclass(frozen=True)
class SimilarityMatch:
    start: float
    end: float
    score: float
    avg_distance: float
    frames: int


def _hash_frame(frame: np.ndarray) -> int:
    block = frame.reshape(8, 4, 8, 4).mean(axis=(1, 3))
    avg = float(block.mean())
    bits = (block >= avg).reshape(64)
    value = 0
    for bit in bits:
        value = (value << 1) | int(bit)
    return value


def extract_hashes(
    video_path: str | Path,
    sample_fps: float = 2.0,
    start: float | None = None,
    duration: float | None = None,
    size: int = 32,
) -> list[int]:
    if sample_fps <= 0:
        raise ValueError("sample_fps must be greater than zero")

    args: list[str] = [str(ffmpeg_path()), "-hide_banner", "-loglevel", "error", "-nostdin"]
    if start is not None:
        args.extend(["-ss", f"{max(0.0, start):.6f}"])
    args.extend(["-i", str(video_path)])
    if duration is not None:
        args.extend(["-t", f"{max(0.0, duration):.6f}"])
    args.extend(
        [
            "-an",
            "-vf",
            f"fps={sample_fps},scale={size}:{size}:flags=bilinear,format=gray",
            "-f",
            "rawvideo",
            "pipe:1",
        ]
    )

    proc = subprocess.Popen(
        args,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        creationflags=CREATE_NO_WINDOW,
    )
    stdout, stderr = proc.communicate()
    if proc.returncode != 0:
        raise FFmpegError(stderr.decode("utf-8", "ignore").strip() or "抽帧失败")

    frame_size = size * size
    count = len(stdout) // frame_size
    if count == 0:
        return []
    frames = np.frombuffer(stdout[: count * frame_size], dtype=np.uint8).reshape(count, size, size)
    return [_hash_frame(frame) for frame in frames]


def _avg_distance(window: list[int], template: list[int]) -> float:
    total = 0
    for source_hash, template_hash in zip(window, template):
        total += (source_hash ^ template_hash).bit_count()
    return total / len(template)


def _overlaps(candidate: SimilarityMatch, selected: Iterable[SimilarityMatch]) -> bool:
    for item in selected:
        inter = max(0.0, min(candidate.end, item.end) - max(candidate.start, item.start))
        union = max(candidate.end, item.end) - min(candidate.start, item.start)
        if union > 0 and inter / union > 0.2:
            return True
    return False


def match_hash_sequences(
    source_hashes: list[int],
    template_hashes: list[int],
    sample_fps: float,
    threshold: float = 0.82,
    max_matches: int = 20,
    template_duration: float | None = None,
) -> list[SimilarityMatch]:
    if not source_hashes or not template_hashes:
        return []
    if len(template_hashes) > len(source_hashes):
        return []

    threshold = min(max(threshold, 0.0), 1.0)
    window_size = len(template_hashes)
    candidates: list[SimilarityMatch] = []

    for index in range(0, len(source_hashes) - window_size + 1):
        window = source_hashes[index : index + window_size]
        distance = _avg_distance(window, template_hashes)
        score = 1.0 - distance / 64.0
        if score >= threshold:
            start = index / sample_fps
            end = start + (template_duration if template_duration is not None else window_size / sample_fps)
            candidates.append(SimilarityMatch(start, end, score, distance, window_size))

    candidates.sort(key=lambda item: item.score, reverse=True)
    selected: list[SimilarityMatch] = []
    for candidate in candidates:
        if not _overlaps(candidate, selected):
            selected.append(candidate)
            if len(selected) >= max_matches:
                break

    selected.sort(key=lambda item: item.start)
    return selected


def slice_template_hashes(source_hashes: list[int], start: float, end: float, sample_fps: float) -> list[int]:
    first = max(0, int(round(start * sample_fps)))
    last = max(first + 1, int(round(end * sample_fps)))
    return source_hashes[first:last]
