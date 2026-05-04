from __future__ import annotations

import tempfile
from pathlib import Path

from .ffmpeg_utils import ensure_parent, probe_video as _probe_video, run_ffmpeg
from .similarity import SimilarityMatch, extract_hashes, match_hash_sequences, slice_template_hashes
from .timecode import invert_segments, normalize_segments


def probe_video(path: str | Path):
    return _probe_video(path)


def _audio_map_args(has_audio: bool) -> list[str]:
    return ["-map", "0:a?", "-c:a", "copy"] if has_audio else []


def extract_segment(
    input_path: str | Path,
    output_path: str | Path,
    start: float,
    end: float,
    precise: bool = True,
) -> Path:
    if end <= start:
        raise ValueError("结束时间必须大于开始时间")
    output = ensure_parent(output_path)
    duration = end - start
    meta = probe_video(input_path)
    base = ["-ss", f"{start:.6f}", "-i", input_path, "-t", f"{duration:.6f}", "-map", "0:v:0"]
    if meta.has_audio:
        base.extend(["-map", "0:a:0?"])
    if precise:
        codec = ["-c:v", "libx264", "-preset", "veryfast", "-crf", "18", "-pix_fmt", "yuv420p"]
        if meta.has_audio:
            codec.extend(["-c:a", "aac", "-b:a", "160k"])
    else:
        codec = ["-c", "copy", "-avoid_negative_ts", "make_zero"]
    run_ffmpeg([*base, *codec, "-movflags", "+faststart", output])
    return output


def delete_segments(
    input_path: str | Path,
    output_path: str | Path,
    segments: list[tuple[float, float]],
) -> Path:
    meta = probe_video(input_path)
    removed = normalize_segments(segments, meta.duration)
    output = ensure_parent(output_path)
    if not removed:
        run_ffmpeg(["-i", input_path, "-map", "0", "-c", "copy", output])
        return output

    keeps = invert_segments(removed, meta.duration)
    if not keeps:
        raise ValueError("删除区间覆盖了整段视频，无法生成空视频")

    parts: list[str] = []
    concat_inputs: list[str] = []
    for index, (start, end) in enumerate(keeps):
        parts.append(f"[0:v:0]trim=start={start:.6f}:end={end:.6f},setpts=PTS-STARTPTS[v{index}]")
        concat_inputs.append(f"[v{index}]")
        if meta.has_audio:
            parts.append(f"[0:a:0]atrim=start={start:.6f}:end={end:.6f},asetpts=PTS-STARTPTS[a{index}]")
            concat_inputs.append(f"[a{index}]")

    if meta.has_audio:
        parts.append("".join(concat_inputs) + f"concat=n={len(keeps)}:v=1:a=1[v][a]")
        maps = ["-map", "[v]", "-map", "[a]"]
        audio = ["-c:a", "aac", "-b:a", "160k"]
    else:
        parts.append("".join(concat_inputs) + f"concat=n={len(keeps)}:v=1:a=0[v]")
        maps = ["-map", "[v]"]
        audio = []

    run_ffmpeg(
        [
            "-i",
            input_path,
            "-filter_complex",
            ";".join(parts),
            *maps,
            "-c:v",
            "libx264",
            "-preset",
            "veryfast",
            "-crf",
            "18",
            "-pix_fmt",
            "yuv420p",
            *audio,
            "-movflags",
            "+faststart",
            output,
        ]
    )
    return output


def convert_to_vertical(
    input_path: str | Path,
    output_path: str | Path,
    width: int = 1080,
    height: int = 1920,
    background: str = "blur",
) -> Path:
    if width <= 0 or height <= 0 or width >= height:
        raise ValueError("竖屏尺寸必须满足 0 < width < height")
    output = ensure_parent(output_path)
    meta = probe_video(input_path)

    if background == "black":
        graph = (
            f"scale={width}:{height}:force_original_aspect_ratio=decrease,"
            f"pad={width}:{height}:(ow-iw)/2:(oh-ih)/2:color=black,setsar=1[v]"
        )
    else:
        graph = (
            f"[0:v:0]split=2[base][fg];"
            f"[base]scale={width}:{height}:force_original_aspect_ratio=increase,"
            f"crop={width}:{height},boxblur=30:1[bg];"
            f"[fg]scale={width}:{height}:force_original_aspect_ratio=decrease[front];"
            f"[bg][front]overlay=(W-w)/2:(H-h)/2,setsar=1[v]"
        )

    run_ffmpeg(
        [
            "-i",
            input_path,
            "-filter_complex",
            graph,
            "-map",
            "[v]",
            *_audio_map_args(meta.has_audio),
            "-c:v",
            "libx264",
            "-preset",
            "veryfast",
            "-crf",
            "18",
            "-pix_fmt",
            "yuv420p",
            "-movflags",
            "+faststart",
            output,
        ]
    )
    return output


def preview_frame(
    input_path: str | Path,
    output_path: str | Path,
    time_sec: float,
    max_width: int = 960,
    max_height: int = 540,
) -> Path:
    output = ensure_parent(output_path)
    graph = f"scale={max_width}:{max_height}:force_original_aspect_ratio=decrease"
    run_ffmpeg(
        [
            "-ss",
            f"{max(0.0, time_sec):.6f}",
            "-i",
            input_path,
            "-frames:v",
            "1",
            "-vf",
            graph,
            "-q:v",
            "2",
            output,
        ],
        timeout=20,
    )
    return output


def find_similar_clip(
    input_path: str | Path,
    clip_path: str | Path,
    sample_fps: float = 2.0,
    threshold: float = 0.82,
    max_matches: int = 20,
) -> list[SimilarityMatch]:
    clip_meta = probe_video(clip_path)
    source_hashes = extract_hashes(input_path, sample_fps)
    clip_hashes = extract_hashes(clip_path, sample_fps)
    return match_hash_sequences(
        source_hashes,
        clip_hashes,
        sample_fps,
        threshold=threshold,
        max_matches=max_matches,
        template_duration=clip_meta.duration,
    )


def find_similar_range(
    input_path: str | Path,
    start: float,
    end: float,
    sample_fps: float = 2.0,
    threshold: float = 0.82,
    max_matches: int = 20,
) -> list[SimilarityMatch]:
    if end <= start:
        raise ValueError("结束时间必须大于开始时间")
    source_hashes = extract_hashes(input_path, sample_fps)
    template_hashes = slice_template_hashes(source_hashes, start, end, sample_fps)
    return match_hash_sequences(
        source_hashes,
        template_hashes,
        sample_fps,
        threshold=threshold,
        max_matches=max_matches,
        template_duration=end - start,
    )


def auto_delete_clip(
    input_path: str | Path,
    output_path: str | Path,
    clip_path: str | Path,
    sample_fps: float = 2.0,
    threshold: float = 0.82,
) -> list[SimilarityMatch]:
    matches = find_similar_clip(input_path, clip_path, sample_fps=sample_fps, threshold=threshold)
    delete_segments(input_path, output_path, [(match.start, match.end) for match in matches])
    return matches


def auto_delete_range(
    input_path: str | Path,
    output_path: str | Path,
    start: float,
    end: float,
    sample_fps: float = 2.0,
    threshold: float = 0.82,
) -> list[SimilarityMatch]:
    matches = find_similar_range(input_path, start, end, sample_fps=sample_fps, threshold=threshold)
    delete_segments(input_path, output_path, [(match.start, match.end) for match in matches])
    return matches


def temp_preview_path() -> Path:
    return Path(tempfile.gettempdir()) / "videotool_preview.jpg"
