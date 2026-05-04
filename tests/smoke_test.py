from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from videotool.operations import (
    auto_delete_clip,
    convert_to_vertical,
    delete_segments,
    extract_segment,
    find_similar_clip,
    probe_video,
)
from videotool.timecode import format_time


SAMPLE = ROOT / "samples" / "sample.mp4"
OUT = ROOT / "out" / "smoke"


def assert_file(path: Path) -> None:
    if not path.exists() or path.stat().st_size <= 0:
        raise AssertionError(f"missing output: {path}")


def main() -> int:
    if not SAMPLE.exists():
        raise SystemExit("samples/sample.mp4 not found. Run scripts/download_sample.ps1 first.")

    OUT.mkdir(parents=True, exist_ok=True)
    meta = probe_video(SAMPLE)
    print(f"sample: {meta.width}x{meta.height}, {format_time(meta.duration)}, {meta.fps:.2f}fps")

    clip = extract_segment(SAMPLE, OUT / "clip_1_3.mp4", 1.0, 3.0)
    assert_file(clip)
    print(f"extract ok: {clip}")

    deleted = delete_segments(SAMPLE, OUT / "delete_1_2.mp4", [(1.0, 2.0)])
    assert_file(deleted)
    print(f"delete ok: {deleted}")

    vertical = convert_to_vertical(SAMPLE, OUT / "vertical_720x1280.mp4", 720, 1280, "blur")
    assert_file(vertical)
    vertical_meta = probe_video(vertical)
    if (vertical_meta.width, vertical_meta.height) != (720, 1280):
        raise AssertionError(f"vertical size mismatch: {vertical_meta.width}x{vertical_meta.height}")
    print(f"vertical ok: {vertical}")

    matches = find_similar_clip(SAMPLE, clip, sample_fps=2.0, threshold=0.82)
    if not matches:
        raise AssertionError("expected at least one similar match")
    print("find ok:")
    for match in matches[:5]:
        print(f"  {format_time(match.start)}-{format_time(match.end)} score={match.score:.3f}")

    auto = OUT / "auto_delete_clip.mp4"
    auto_matches = auto_delete_clip(SAMPLE, auto, clip, sample_fps=2.0, threshold=0.82)
    assert_file(auto)
    if not auto_matches:
        raise AssertionError("expected auto-delete matches")
    print(f"auto-delete ok: {auto}")

    print("smoke test passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
