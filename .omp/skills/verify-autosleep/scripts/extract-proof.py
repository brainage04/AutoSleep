#!/usr/bin/env python3
"""Verify AutoSleep client GameTest logs and extract per-step proof logs and PNG frames."""
from __future__ import annotations

import argparse
import re
import subprocess
import sys
from pathlib import Path

RECORDER_RE = re.compile(r"\[CLIENT_GAMETEST_RECORDER\] (\d{13}) (.*)$")
STEP_RE = re.compile(r"^(\d+)\. ([a-z0-9_-]+) \| (.*)$")

STARTUP_MARKER = "AutoSleep client initialised."
DISABLED_MARKER = "AutoSleep is off:"

START_OFFSET_SECONDS = 0.15
ACTION_OFFSET_SECONDS = 0.15
SLEEP_ACTION_OFFSET_SECONDS = 0.40
END_OFFSET_SECONDS = 0.15
END_BEFORE_BOUNDARY_SECONDS = 0.10
BOUNDARY_GAP_SECONDS = 0.50
SINGLE_MARKER_END_LEAD_SECONDS = 1.50
SINGLE_MARKER_MIN_SPAN_SECONDS = 2.00
DURATION_MARGIN_SECONDS = 0.10
MIN_MARKERS_FOR_ACTION = 3

NEXT_STEP_SETUP_PATTERNS = (
    " on camera ",
    " is in reach ",
    "Client FPS at the end of the run:",
)

ACTION_PATTERNS = (
    ("The bed was used", SLEEP_ACTION_OFFSET_SECONDS),
    ("Asleep in the", SLEEP_ACTION_OFFSET_SECONDS),
    ("Walking on tick", ACTION_OFFSET_SECONDS),
    ("Stayed up for", ACTION_OFFSET_SECONDS),
    ("Left the bed alone", ACTION_OFFSET_SECONDS),
    ("Stayed put", ACTION_OFFSET_SECONDS),
    ("Night fell", ACTION_OFFSET_SECONDS),
)


def parse_log(log_path: Path) -> tuple[bool, bool, list[str], list[tuple[int, str]]]:
    if not log_path.is_file():
        raise FileNotFoundError(f"log not found: {log_path}")
    lines = log_path.read_text(encoding="utf-8", errors="replace").splitlines()
    started = any(STARTUP_MARKER in line for line in lines)
    disabled = any(DISABLED_MARKER in line for line in lines)
    markers: list[tuple[int, str]] = []
    for line in lines:
        match = RECORDER_RE.search(line)
        if match:
            markers.append((int(match.group(1)), match.group(2).strip()))
    return started, disabled, lines, markers


def find_step_slice(
    markers: list[tuple[int, str]], step_id: str
) -> tuple[list[tuple[int, str]], int | None]:
    start_idx = None
    for idx, (_, text) in enumerate(markers):
        match = STEP_RE.match(text)
        if match and match.group(2) == step_id:
            start_idx = idx
            break
    if start_idx is None:
        return [], None
    end_idx = len(markers)
    for idx in range(start_idx + 1, len(markers)):
        if STEP_RE.match(markers[idx][1]):
            end_idx = idx
            break
    step_markers = list(markers[start_idx:end_idx])
    next_boundary_ms = markers[end_idx][0] if end_idx < len(markers) else None
    while len(step_markers) > 1 and any(
        pattern in step_markers[-1][1] for pattern in NEXT_STEP_SETUP_PATTERNS
    ):
        next_boundary_ms = step_markers.pop()[0]
    return step_markers, next_boundary_ms


def video_duration(raw_path: Path) -> float:
    result = subprocess.run(
        [
            "ffprobe",
            "-v",
            "error",
            "-show_entries",
            "format=duration",
            "-of",
            "default=noprint_wrappers=1:nokey=1",
            str(raw_path),
        ],
        capture_output=True,
        text=True,
        check=True,
    )
    return float(result.stdout.strip())


def clamp_time(seconds: float, duration: float) -> float:
    upper = max(duration - DURATION_MARGIN_SECONDS, 0.0)
    return min(max(seconds, 0.0), upper)


def pick_action_marker(
    step_markers: list[tuple[int, str]],
) -> tuple[int, str, float] | None:
    if len(step_markers) < MIN_MARKERS_FOR_ACTION:
        return None
    inner = step_markers[1:]
    for pattern, offset in ACTION_PATTERNS:
        for ts_ms, text in inner:
            if pattern in text:
                return ts_ms, text, offset
    mid_ts, mid_text = step_markers[len(step_markers) // 2]
    return mid_ts, mid_text, ACTION_OFFSET_SECONDS


def extract_frame(raw_path: Path, timestamp: float, out_png: Path) -> None:
    subprocess.run(
        [
            "ffmpeg",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-ss",
            f"{timestamp:.3f}",
            "-i",
            str(raw_path),
            "-frames:v",
            "1",
            str(out_png),
        ],
        check=True,
    )
    if not out_png.is_file() or out_png.stat().st_size == 0:
        raise RuntimeError(f"extracted PNG is empty: {out_png}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--log", required=True, help="path to clientGameTest latest.log")
    parser.add_argument("--step", default="", help="comma-separated step IDs to check or extract")
    parser.add_argument("--out", default="", help="output directory for proof files")
    parser.add_argument("--raw", default="", help="optional path to build/recording/raw.mp4")
    parser.add_argument("--start", default="", help="optional path to build/recording/ffmpeg-start")
    parser.add_argument("--check-only", action="store_true", help="validate log without writing files")
    args = parser.parse_args()

    log_path = Path(args.log)
    started, disabled, all_lines, markers = parse_log(log_path)

    if disabled:
        print(f"doctor: FAILED - log contains '{DISABLED_MARKER}'", file=sys.stderr)
        return 1
    if not started:
        print(f"doctor: FAILED - missing '{STARTUP_MARKER}' in {log_path}", file=sys.stderr)
        return 1
    if not markers:
        print(f"doctor: FAILED - no [CLIENT_GAMETEST_RECORDER] markers in {log_path}", file=sys.stderr)
        return 1

    step_ids = [s.strip() for s in args.step.split(",") if s.strip()]
    if args.check_only and not step_ids:
        print(f"doctor: log OK ({len(markers)} recorder markers, mod initialised)")
        return 0

    if not args.check_only and not args.out:
        print("--out is required unless --check-only is set", file=sys.stderr)
        return 2

    raw_path = Path(args.raw) if args.raw else None
    start_path = Path(args.start) if args.start else None
    capture_start = None
    duration = None
    if not args.check_only and raw_path and start_path and raw_path.is_file() and start_path.is_file():
        capture_start = float(start_path.read_text(encoding="utf-8").strip())
        duration = video_duration(raw_path)

    overall_ok = True
    all_recorder_lines = [line for line in all_lines if "[CLIENT_GAMETEST_RECORDER]" in line]

    for step_id in step_ids:
        step_markers, next_boundary_ms = find_step_slice(markers, step_id)
        bed_rule_lines = [
            line for line in all_lines if f"[BED_RULE] {step_id}" in line
        ]
        safeguard_lines = [
            line for line in all_lines if f"[SAFEGUARD] {step_id}:" in line
        ]
        if not step_markers:
            print(f"extract-proof: FAILED - step '{step_id}' not found in {log_path}", file=sys.stderr)
            overall_ok = False
            continue

        failed_markers = [text for _, text in step_markers if "FAILED:" in text]
        failed_safeguards = [line for line in safeguard_lines if ": FAILED:" in line]
        step_ok = not failed_markers and not failed_safeguards
        if not step_ok:
            overall_ok = False

        if args.check_only:
            verdict = "OK" if step_ok else "FAILED"
            print(f"doctor: step {step_id}: {verdict} ({len(step_markers)} recorder markers)")
            continue

        step_dir = Path(args.out) / step_id
        step_dir.mkdir(parents=True, exist_ok=True)
        (step_dir / "recorder-lines.txt").write_text(
            "\n".join(all_recorder_lines) + "\n", encoding="utf-8"
        )

        summary_lines = [
            f"step: {step_id}",
            f"startup_marker: {STARTUP_MARKER}",
            f"verdict: {'PASS' if step_ok else 'FAIL'}",
            "",
            "recorder_markers:",
            *[f"  {ts} {text}" for ts, text in step_markers],
        ]
        if bed_rule_lines:
            summary_lines += ["", "bed_rule_lines:", *[f"  {line}" for line in bed_rule_lines]]
        if safeguard_lines:
            summary_lines += ["", "safeguard_lines:", *[f"  {line}" for line in safeguard_lines]]

        if capture_start is not None and duration is not None and raw_path is not None:
            frames: list[tuple[str, float, str]] = []
            start_ts = clamp_time(
                step_markers[0][0] / 1000.0 - capture_start + START_OFFSET_SECONDS,
                duration,
            )
            frames.append(("01-start.png", start_ts, step_markers[0][1]))

            action = pick_action_marker(step_markers)
            if action is not None:
                act_ms, act_text, act_offset = action
                act_ts = clamp_time(
                    act_ms / 1000.0 - capture_start + act_offset,
                    duration,
                )
                frames.append(("02-action.png", act_ts, act_text))

            if len(step_markers) == 1 and next_boundary_ms is not None:
                span_s = (next_boundary_ms - step_markers[0][0]) / 1000.0
                if span_s > SINGLE_MARKER_MIN_SPAN_SECONDS:
                    raw_end_ts = (
                        next_boundary_ms / 1000.0
                        - capture_start
                        - SINGLE_MARKER_END_LEAD_SECONDS
                    )
                else:
                    raw_end_ts = (
                        (step_markers[0][0] + next_boundary_ms) / 2000.0 - capture_start
                    )
                end_label = f"{step_markers[0][1]} (before next step)"
            else:
                last_s = step_markers[-1][0] / 1000.0 - capture_start
                if next_boundary_ms is not None:
                    boundary_s = next_boundary_ms / 1000.0 - capture_start
                    if boundary_s - last_s < BOUNDARY_GAP_SECONDS:
                        raw_end_ts = max(start_ts, last_s - END_BEFORE_BOUNDARY_SECONDS)
                    else:
                        raw_end_ts = min(
                            last_s + END_OFFSET_SECONDS,
                            boundary_s - END_BEFORE_BOUNDARY_SECONDS,
                        )
                else:
                    raw_end_ts = last_s + END_OFFSET_SECONDS
                end_label = step_markers[-1][1]
            end_ts = clamp_time(raw_end_ts, duration)
            frames.append(("03-end.png", end_ts, end_label))

            summary_lines += ["", "screenshots:"]
            for name, ts, label in frames:
                out_png = step_dir / name
                extract_frame(raw_path, ts, out_png)
                summary_lines.append(f"  {name} @ {ts:.3f}s ({label})")

        (step_dir / "summary.txt").write_text(
            "\n".join(summary_lines) + "\n", encoding="utf-8"
        )
        print(f"extract-proof: wrote proof for {step_id} to {step_dir}")

    return 0 if overall_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
