from __future__ import annotations

import json
import os
import shutil
import subprocess
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Sequence


CREATE_NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)
ROOT = Path(__file__).resolve().parents[1]


class FFmpegError(RuntimeError):
    pass


@dataclass(frozen=True)
class VideoMeta:
    path: Path
    duration: float
    width: int
    height: int
    fps: float
    has_audio: bool
    video_codec: str = ""
    audio_codec: str = ""

    @property
    def aspect(self) -> float:
        return self.width / self.height if self.height else 0.0

    def as_dict(self) -> dict[str, Any]:
        return {
            "path": str(self.path),
            "duration": self.duration,
            "width": self.width,
            "height": self.height,
            "fps": self.fps,
            "has_audio": self.has_audio,
            "video_codec": self.video_codec,
            "audio_codec": self.audio_codec,
        }


def _which(path_or_name: str | None) -> Path | None:
    if not path_or_name:
        return None
    path = Path(path_or_name)
    if path.exists():
        return path.resolve()
    found = shutil.which(path_or_name)
    return Path(found).resolve() if found else None


def _local_candidates(name: str) -> list[Path]:
    exe = f"{name}.exe" if os.name == "nt" else name
    candidates = [
        ROOT / "tools" / "ffmpeg" / "bin" / exe,
        ROOT / "tools" / "ffmpeg" / exe,
    ]
    candidates.extend((ROOT / "tools").glob(f"ffmpeg*/bin/{exe}"))
    candidates.extend((ROOT / "tools").glob(f"ffmpeg*/{exe}"))
    return candidates


def find_binary(name: str) -> Path:
    env_name = f"VIDEOTOOL_{name.upper()}"
    env_path = _which(os.environ.get(env_name))
    if env_path:
        return env_path

    for candidate in _local_candidates(name):
        if candidate.exists():
            return candidate.resolve()

    found = _which(name)
    if found:
        return found

    if name == "ffprobe":
        ffmpeg = _which(os.environ.get("VIDEOTOOL_FFMPEG"))
        if ffmpeg:
            sibling = ffmpeg.with_name("ffprobe.exe" if os.name == "nt" else "ffprobe")
            if sibling.exists():
                return sibling.resolve()

    raise FFmpegError(
        f"未找到 {name}。请运行 scripts\\install_ffmpeg.ps1，或设置 VIDEOTOOL_{name.upper()}。"
    )


def ffmpeg_path() -> Path:
    return find_binary("ffmpeg")


def ffprobe_path() -> Path:
    return find_binary("ffprobe")


def ensure_parent(path: str | Path) -> Path:
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    return target


def run_process(args: Sequence[str | os.PathLike[str]], timeout: float | None = None) -> subprocess.CompletedProcess[str]:
    text_args = [str(arg) for arg in args]
    result = subprocess.run(
        text_args,
        text=True,
        capture_output=True,
        timeout=timeout,
        creationflags=CREATE_NO_WINDOW,
    )
    if result.returncode != 0:
        detail = (result.stderr or result.stdout or "").strip()
        raise FFmpegError(detail or f"command failed: {' '.join(text_args)}")
    return result


def run_ffmpeg(args: Sequence[str | os.PathLike[str]], timeout: float | None = None) -> subprocess.CompletedProcess[str]:
    return run_process([ffmpeg_path(), "-hide_banner", "-y", "-nostdin", *args], timeout=timeout)


def run_ffprobe_json(args: Sequence[str | os.PathLike[str]]) -> dict[str, Any]:
    result = run_process([ffprobe_path(), "-v", "error", "-print_format", "json", *args])
    return json.loads(result.stdout)


def _parse_fraction(value: str | None, default: float = 0.0) -> float:
    if not value or value == "0/0":
        return default
    if "/" in value:
        num, den = value.split("/", 1)
        den_value = float(den)
        return float(num) / den_value if den_value else default
    return float(value)


def probe_video(path: str | Path) -> VideoMeta:
    source = Path(path).resolve()
    data = run_ffprobe_json(["-show_format", "-show_streams", source])
    streams = data.get("streams", [])
    video = next((stream for stream in streams if stream.get("codec_type") == "video"), None)
    if not video:
        raise FFmpegError(f"未找到视频流: {source}")

    audio = next((stream for stream in streams if stream.get("codec_type") == "audio"), None)
    duration = float(data.get("format", {}).get("duration") or video.get("duration") or 0.0)
    fps = _parse_fraction(video.get("avg_frame_rate") or video.get("r_frame_rate"), 25.0)
    if fps <= 0:
        fps = 25.0

    return VideoMeta(
        path=source,
        duration=duration,
        width=int(video.get("width") or 0),
        height=int(video.get("height") or 0),
        fps=fps,
        has_audio=audio is not None,
        video_codec=str(video.get("codec_name") or ""),
        audio_codec=str(audio.get("codec_name") or "") if audio else "",
    )
