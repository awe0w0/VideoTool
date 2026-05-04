from __future__ import annotations

import argparse
import json
from pathlib import Path

from videotool.operations import (
    auto_delete_clip,
    auto_delete_range,
    convert_to_vertical,
    delete_segments,
    extract_segment,
    find_similar_clip,
    find_similar_range,
    probe_video,
)
from videotool.timecode import format_time, parse_segments, parse_time


def _matches_to_json(matches):
    return [
        {
            "start": round(match.start, 3),
            "end": round(match.end, 3),
            "start_text": format_time(match.start),
            "end_text": format_time(match.end),
            "score": round(match.score, 4),
            "distance": round(match.avg_distance, 3),
        }
        for match in matches
    ]


def main() -> int:
    parser = argparse.ArgumentParser(prog="videotool", description="FFmpeg video processing toolkit")
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("probe", help="Read video metadata")
    p.add_argument("input")

    p = sub.add_parser("extract", help="Extract a time range")
    p.add_argument("input")
    p.add_argument("output")
    p.add_argument("--start", required=True)
    p.add_argument("--end", required=True)
    p.add_argument("--copy", action="store_true", help="Use stream copy for speed")

    p = sub.add_parser("delete", help="Delete one or more time ranges")
    p.add_argument("input")
    p.add_argument("output")
    p.add_argument("--segments", required=True, help='Example: "1-2, 00:00:05-00:00:08"')

    p = sub.add_parser("vertical", help="Convert to vertical video")
    p.add_argument("input")
    p.add_argument("output")
    p.add_argument("--width", type=int, default=1080)
    p.add_argument("--height", type=int, default=1920)
    p.add_argument("--background", choices=["blur", "black"], default="blur")

    p = sub.add_parser("find", help="Find a clip inside a video")
    p.add_argument("input")
    p.add_argument("clip")
    p.add_argument("--fps", type=float, default=2.0)
    p.add_argument("--threshold", type=float, default=0.82)
    p.add_argument("--max-matches", type=int, default=20)

    p = sub.add_parser("find-range", help="Use a range from the input video as the search template")
    p.add_argument("input")
    p.add_argument("--start", required=True)
    p.add_argument("--end", required=True)
    p.add_argument("--fps", type=float, default=2.0)
    p.add_argument("--threshold", type=float, default=0.82)
    p.add_argument("--max-matches", type=int, default=20)

    p = sub.add_parser("auto-delete", help="Find and delete matching clip/range")
    p.add_argument("input")
    p.add_argument("output")
    group = p.add_mutually_exclusive_group(required=True)
    group.add_argument("--clip")
    group.add_argument("--range", nargs=2, metavar=("START", "END"))
    p.add_argument("--fps", type=float, default=2.0)
    p.add_argument("--threshold", type=float, default=0.82)

    args = parser.parse_args()

    if args.command == "probe":
        print(json.dumps(probe_video(args.input).as_dict(), ensure_ascii=False, indent=2))
        return 0

    if args.command == "extract":
        extract_segment(args.input, args.output, parse_time(args.start), parse_time(args.end), precise=not args.copy)
        print(f"saved: {Path(args.output).resolve()}")
        return 0

    if args.command == "delete":
        meta = probe_video(args.input)
        segments = parse_segments(args.segments, duration=meta.duration)
        delete_segments(args.input, args.output, segments)
        print(f"saved: {Path(args.output).resolve()}")
        return 0

    if args.command == "vertical":
        convert_to_vertical(args.input, args.output, args.width, args.height, args.background)
        print(f"saved: {Path(args.output).resolve()}")
        return 0

    if args.command == "find":
        matches = find_similar_clip(
            args.input,
            args.clip,
            sample_fps=args.fps,
            threshold=args.threshold,
            max_matches=args.max_matches,
        )
        print(json.dumps(_matches_to_json(matches), ensure_ascii=False, indent=2))
        return 0

    if args.command == "find-range":
        matches = find_similar_range(
            args.input,
            parse_time(args.start),
            parse_time(args.end),
            sample_fps=args.fps,
            threshold=args.threshold,
            max_matches=args.max_matches,
        )
        print(json.dumps(_matches_to_json(matches), ensure_ascii=False, indent=2))
        return 0

    if args.command == "auto-delete":
        if args.clip:
            matches = auto_delete_clip(
                args.input,
                args.output,
                args.clip,
                sample_fps=args.fps,
                threshold=args.threshold,
            )
        else:
            start, end = args.range
            matches = auto_delete_range(
                args.input,
                args.output,
                parse_time(start),
                parse_time(end),
                sample_fps=args.fps,
                threshold=args.threshold,
            )
        print(json.dumps(_matches_to_json(matches), ensure_ascii=False, indent=2))
        print(f"saved: {Path(args.output).resolve()}")
        return 0

    parser.error("unknown command")
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
