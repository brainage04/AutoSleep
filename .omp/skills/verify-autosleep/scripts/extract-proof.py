#!/usr/bin/env python3
from __future__ import annotations

import argparse
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

LOG_LINE_TIME_RE = re.compile(r"^\[(\d{2}):(\d{2}):(\d{2})\]")
RECORDER_RE = re.compile(r"\[CLIENT_GAMETEST_RECORDER\] (\d{13}) (.*)$")
STEP_RE = re.compile(r"^(\d+)\. ([a-z0-9_-]+) \| (.*)$")

STARTUP_MARKER = "AutoSleep client initialised."
DISABLED_MARKER = "AutoSleep is off:"

SECONDS_PER_DAY = 86400
HALF_DAY_SECONDS = 43200
MAX_FFMPEG_STARTUP_LAG_SECONDS = 5.0

START_OFFSET_SECONDS = 0.25
SHORT_STEP_START_OFFSET_SECONDS = 0.05
ACTION_OFFSET_SECONDS = 0.15
SLEEP_ACTION_OFFSET_SECONDS = 0.65
SAME_SECOND_ACTION_OFFSET_SECONDS = 0.45
SAME_SECOND_ACTION_LATE_OFFSET_SECONDS = 0.60
SAME_SECOND_END_OFFSET_SECONDS = 0.85
SAME_SECOND_END_LATE_OFFSET_SECONDS = 0.95
SAME_SECOND_END_STEP_SECONDS = 0.35
SHORT_STEP_MAX_DELTA_SECONDS = 1
LOG_ACTION_OFFSET_SECONDS = 0.35
NIGHT_WATCH_OFFSET_SECONDS = 1.00
WATCH_ACTION_OFFSET_SECONDS = 2.00
END_OFFSET_SECONDS = 0.15
END_BEFORE_BOUNDARY_SECONDS = 0.25
END_HOLD_MARGIN_SECONDS = 1.00
MIN_HOLD_SPAN_SECONDS = 2.00
BOUNDARY_GAP_SECONDS = 0.50
MIN_FRAME_GAP_SECONDS = 0.15
DURATION_MARGIN_SECONDS = 0.10
MIN_RECORDER_MARKERS_FOR_ACTION = 3

NEXT_STEP_SETUP_PATTERNS = (
    " on camera ",
    " is in reach ",
    "Client FPS at the end of the run:",
)

HOLD_END_PREFIXES = (
    "Awake for ",
    "Stayed put for ",
    "Left the bed alone for ",
)

RECORDER_ACTION_PATTERNS = (
    ("The bed was used", SLEEP_ACTION_OFFSET_SECONDS),
    ("Asleep in the", SLEEP_ACTION_OFFSET_SECONDS),
    ("Walking on tick", ACTION_OFFSET_SECONDS),
    ("Walking to ", ACTION_OFFSET_SECONDS),
    ("Stayed up for", ACTION_OFFSET_SECONDS),
    ("No other bed after", ACTION_OFFSET_SECONDS),
    ("Left the bed under the floor", ACTION_OFFSET_SECONDS),
    ("Night fell", ACTION_OFFSET_SECONDS),
)

RAW_ACTION_PATTERNS = (
    ("[CHAT] <Player", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[Not Secure] <Player", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] A Baritone command took over from AutoSleep", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] [Baritone] Mining ", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] [Baritone] > set ", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] [Baritone] Goal:", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] AutoSleep could not use the bed", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] AutoSleep found no way to the bed", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] Gave up on the bed", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] [Baritone] Finished finding a path", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("Saving and pausing game...", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("Killed Zombie", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("Set Player0's game mode to Survival Mode", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("Connecting to ", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[BED_RULE] ", WATCH_ACTION_OFFSET_SECONDS, WATCH_ACTION_OFFSET_SECONDS),
    ("Teleported Player0 to ", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("[CHAT] Respawn point set", SAME_SECOND_ACTION_OFFSET_SECONDS, LOG_ACTION_OFFSET_SECONDS),
    ("Set the time to 18000", NIGHT_WATCH_OFFSET_SECONDS, NIGHT_WATCH_OFFSET_SECONDS),
)

SHOWCASE_REQUIRED_RECORDER_REGEXES: dict[str, tuple[str, ...]] = {
    "out-of-reach": (
        r"Nothing happened for 30 ticks by day, out of reach",
        r"Walking on tick \d+ of the night",
        r"Asleep in the red bed at \d+:",
        r"Woke up: the night was skipped",
        r"Awake for 100 ticks after waking up in the morning: no bed use",
    ),
    "in-reach": (
        r"Nothing happened for 30 ticks by day, in reach",
        r"The bed was used \d+ ticks after nightfall",
        r"Woke up: the night was skipped",
        r"Awake for 100 ticks after waking up in the morning: no bed use",
    ),
    "nearest-bed-blue": (
        r"Nothing happened for 30 ticks by day, with the blue bed nearer",
        r"Walking on tick \d+ of the night",
        r"Asleep in the blue bed at \d+:",
        r"Woke up: the night was skipped",
        r"Awake for 100 ticks after waking up in the morning: no bed use",
    ),
    "nearest-bed-red": (
        r"Nothing happened for 30 ticks by day, with the red bed nearer",
        r"Walking on tick \d+ of the night",
        r"Asleep in the red bed at \d+:",
        r"Woke up: the night was skipped",
        r"Awake for 100 ticks after waking up in the morning: no bed use",
    ),
}

BED_RULE_STAYS_PUT_STEPS = (
    "singleplayer-the_nether-bed",
    "singleplayer-the_end-bed",
    "singleplayer-exploding_beds-bed",
    "dedicated-the_nether-bed",
    "dedicated-the_end-bed",
    "dedicated-exploding_beds-bed",
    "dedicated-allowed_beds-bed",
)

BED_RULE_SLEEPS_STEPS = (
    "singleplayer-allowed_beds-bed",
)

BED_RULE_SLEEPS_THROUGH_NIGHT_STEPS = (
    "singleplayer-overworld-bed",
    "dedicated-overworld-bed",
)

BED_RULE_NO_REUSE_STEPS = (
    "singleplayer-exploding_biome-bed",
    "singleplayer-other_dimension-bed",
    "singleplayer-stale_answer-bed",
    "singleplayer-next_night-bed",
)

SAFEGUARD_STEPS = (
    "chat-reaches-the-server",
    "stays-up-after-leaving-the-bed",
    "stays-up-in-its-own-dimension",
    "stay-up-ends-the-next-day",
    "stays-up-in-its-own-world",
    "sneaking-with-blocks",
    "sneak-before-the-click",
    "bed-under-the-floor",
    "crosshair-short-of-the-bed",
    "server-refuses-the-bed",
    "monsters-nearby",
    "monster-stays",
    "monster-walk-away",
    "monster-stop",
    "monster-reconnect",
    "monster-other-dimension",
    "monster-bed-broken",
    "bed-in-a-pit",
    "walk-never-arrives",
    "walk-switches-beds",
    "own-baritone-goal",
    "goal-from-another-mod",
    "stop-ends-the-walk",
    "mine-during-the-walk",
    "settings-file",
    "own-chat-control",
    "screen-open",
    "spectator",
    "walk-paused",
    "walk-paused-overlay",
    "turn-paused-overlay",
    "monster-wait-paused",
    "stay-up-paused",
)

ALL_KNOWN_STEPS: tuple[str, ...] = (
    *SHOWCASE_REQUIRED_RECORDER_REGEXES.keys(),
    *BED_RULE_STAYS_PUT_STEPS,
    *BED_RULE_SLEEPS_STEPS,
    *BED_RULE_NO_REUSE_STEPS,
    *BED_RULE_SLEEPS_THROUGH_NIGHT_STEPS,
    *SAFEGUARD_STEPS,
)

SUITE_ERROR_MARKERS = (
    "AssertionError",
    "AutoSleep used a bed as no player could:",
    "bed-rule case(s) failed:",
    "safeguard step(s) failed:",
)


@dataclass(frozen=True)
class RecorderMarker:
    line_idx: int
    ts_ms: int
    text: str


@dataclass(frozen=True)
class StepSlice:
    step_id: str
    start_line_idx: int
    end_line_idx: int
    active_end_line_idx: int
    markers: list[RecorderMarker]
    next_boundary_ms: int | None
    bed_rule_lines: list[str]
    safeguard_lines: list[str]
    completion_line_idx: int | None
    completion_line: str | None


def parse_hms_seconds(line: str) -> int | None:
    match = LOG_LINE_TIME_RE.match(line)
    if not match:
        return None
    hours, minutes, seconds = int(match.group(1)), int(match.group(2)), int(match.group(3))
    return hours * 3600 + minutes * 60 + seconds


def line_epoch_seconds(
    line: str, start_line: str, start_ms: int
) -> tuple[float, int] | None:
    start_hms = parse_hms_seconds(start_line)
    line_hms = parse_hms_seconds(line)
    if start_hms is None or line_hms is None:
        return None
    delta_s = (line_hms - start_hms) % SECONDS_PER_DAY
    if delta_s > HALF_DAY_SECONDS:
        delta_s = 0
    return float((start_ms // 1000) + delta_s), delta_s


def parse_log(log_path: Path) -> tuple[bool, bool, list[str], list[RecorderMarker]]:
    if not log_path.is_file():
        raise FileNotFoundError(f"log not found: {log_path}")
    lines = log_path.read_text(encoding="utf-8", errors="replace").splitlines()
    started = any(STARTUP_MARKER in line for line in lines)
    disabled = any(DISABLED_MARKER in line for line in lines)
    markers: list[RecorderMarker] = []
    for line_idx, line in enumerate(lines):
        match = RECORDER_RE.search(line)
        if match:
            markers.append(RecorderMarker(line_idx, int(match.group(1)), match.group(2).strip()))
    return started, disabled, lines, markers


def find_step_slice(
    all_lines: list[str], markers: list[RecorderMarker], step_id: str
) -> StepSlice | None:
    start_marker_idx = None
    for idx, marker in enumerate(markers):
        match = STEP_RE.match(marker.text)
        if match and match.group(2) == step_id:
            start_marker_idx = idx
            break
    if start_marker_idx is None:
        return None

    end_marker_idx = len(markers)
    for idx in range(start_marker_idx + 1, len(markers)):
        if STEP_RE.match(markers[idx].text):
            end_marker_idx = idx
            break

    step_markers = list(markers[start_marker_idx:end_marker_idx])
    start_line_idx = step_markers[0].line_idx
    end_line_idx = (
        markers[end_marker_idx].line_idx if end_marker_idx < len(markers) else len(all_lines)
    )
    next_boundary_ms = (
        markers[end_marker_idx].ts_ms if end_marker_idx < len(markers) else None
    )

    active_end_line_idx = end_line_idx
    while len(step_markers) > 1 and any(
        pattern in step_markers[-1].text for pattern in NEXT_STEP_SETUP_PATTERNS
    ):
        trimmed = step_markers.pop()
        next_boundary_ms = trimmed.ts_ms
        active_end_line_idx = trimmed.line_idx

    raw_slice = all_lines[start_line_idx:active_end_line_idx]
    bed_rule_lines = [line for line in raw_slice if f"[BED_RULE] {step_id}" in line]
    safeguard_lines = [line for line in raw_slice if f"[SAFEGUARD] {step_id}:" in line]

    completion_line_idx: int | None = None
    completion_line: str | None = None
    for offset, line in enumerate(raw_slice):
        if f"[SAFEGUARD] {step_id}: passed" in line:
            completion_line_idx = start_line_idx + offset
            completion_line = line
            active_end_line_idx = completion_line_idx + 1
            break

    return StepSlice(
        step_id=step_id,
        start_line_idx=start_line_idx,
        end_line_idx=end_line_idx,
        active_end_line_idx=active_end_line_idx,
        markers=step_markers,
        next_boundary_ms=next_boundary_ms,
        bed_rule_lines=bed_rule_lines,
        safeguard_lines=safeguard_lines,
        completion_line_idx=completion_line_idx,
        completion_line=completion_line,
    )


def evaluate_step_completion(
    all_lines: list[str], step_slice: StepSlice
) -> tuple[bool, list[str], list[str]]:
    step_id = step_slice.step_id
    marker_texts = [marker.text for marker in step_slice.markers]
    active_lines = all_lines[step_slice.start_line_idx : step_slice.active_end_line_idx]

    reasons: list[str] = []
    evidence: list[str] = []

    for text in marker_texts:
        if "FAILED:" in text:
            reasons.append(f"recorder failure marker: {text}")
    for line in step_slice.safeguard_lines:
        if ": FAILED:" in line:
            reasons.append(f"safeguard failure: {line}")
    for line in active_lines:
        for err_marker in SUITE_ERROR_MARKERS:
            if err_marker in line:
                reasons.append(f"error in step log: {line.strip()}")
                break

    if step_id in SHOWCASE_REQUIRED_RECORDER_REGEXES:
        for pattern in SHOWCASE_REQUIRED_RECORDER_REGEXES[step_id]:
            matched = next((t for t in marker_texts if re.search(pattern, t)), None)
            if matched is None:
                reasons.append(f"missing showcase completion marker matching /{pattern}/")
            else:
                evidence.append(matched)
    elif step_id in BED_RULE_STAYS_PUT_STEPS:
        rec_pat = r"Stayed put for \d+ s, no bed use"
        br_pat = (
            rf"\[BED_RULE\] {re.escape(step_id)}: moved [0-9.]+ blocks, "
            r"the server saw 0 bed use\(s\), the bed is still there"
        )
        matched_rec = next((t for t in marker_texts if re.search(rec_pat, t)), None)
        matched_br = next((l for l in step_slice.bed_rule_lines if re.search(br_pat, l)), None)
        if matched_rec is None:
            reasons.append(f"missing bed-rule recorder completion matching /{rec_pat}/")
        else:
            evidence.append(matched_rec)
        if matched_br is None:
            reasons.append(f"missing [BED_RULE] stays-put outcome for {step_id}")
        else:
            evidence.append(matched_br)
    elif step_id in BED_RULE_SLEEPS_STEPS:
        matched_rec = next((t for t in marker_texts if "Asleep in the bed" in t), None)
        br_marker = f"[BED_RULE] {step_id}: asleep"
        matched_br = next((l for l in step_slice.bed_rule_lines if br_marker in l), None)
        if matched_rec is None:
            reasons.append("missing recorder marker 'Asleep in the bed'")
        else:
            evidence.append(matched_rec)
        if matched_br is None:
            reasons.append(f"missing '{br_marker}'")
        else:
            evidence.append(matched_br)
    elif step_id in BED_RULE_SLEEPS_THROUGH_NIGHT_STEPS:
        rec_checks = (
            r"Asleep in the bed",
            r"Woke up: the night was skipped",
            r"Awake for \d+ s in the morning, no bed use",
        )
        for pattern in rec_checks:
            matched = next((t for t in marker_texts if re.search(pattern, t)), None)
            if matched is None:
                reasons.append(f"missing bed-rule recorder completion matching /{pattern}/")
            else:
                evidence.append(matched)
        br_checks = (
            f"[BED_RULE] {step_id}: asleep",
            f"[BED_RULE] {step_id} morning: sleeping=false, the server saw 0 bed use(s)",
        )
        for marker in br_checks:
            matched = next((l for l in step_slice.bed_rule_lines if marker in l), None)
            if matched is None:
                reasons.append(f"missing '{marker}'")
            else:
                evidence.append(matched)
    elif step_id in BED_RULE_NO_REUSE_STEPS:
        rec_pat = r"Left the bed alone for \d+ s"
        br_marker = f"[BED_RULE] {step_id}: the server saw 0 bed use(s), the bed is still there"
        matched_rec = next((t for t in marker_texts if re.search(rec_pat, t)), None)
        matched_br = next((l for l in step_slice.bed_rule_lines if br_marker in l), None)
        if matched_rec is None:
            reasons.append(f"missing bed-rule recorder completion matching /{rec_pat}/")
        else:
            evidence.append(matched_rec)
        if matched_br is None:
            reasons.append(f"missing '{br_marker}'")
        else:
            evidence.append(matched_br)
    elif step_id in SAFEGUARD_STEPS:
        pass_marker = f"[SAFEGUARD] {step_id}: passed"
        if step_slice.completion_line is None or pass_marker not in step_slice.completion_line:
            reasons.append(f"missing '{pass_marker}'")
        else:
            evidence.append(step_slice.completion_line)
    else:
        reasons.append(f"unknown step '{step_id}': no positive completion rule defined")

    return len(reasons) == 0, evidence, reasons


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


def calibrate_capture_start(
    raw_start: float, duration: float, end_path: Path | None
) -> tuple[float, float]:
    # scripts/capture-client-gametest.sh:27-28 writes ffmpeg-start before launching ffmpeg,
    # so frame 0 begins after ffmpeg startup, and ffmpeg-end (line 63) aligns the stream end.
    if end_path is not None and end_path.is_file():
        capture_end = float(end_path.read_text(encoding="utf-8").strip())
        startup_lag = (capture_end - raw_start) - duration
        if 0.0 <= startup_lag <= MAX_FFMPEG_STARTUP_LAG_SECONDS:
            return raw_start + startup_lag, startup_lag
    return raw_start, 0.0


def clamp_time(seconds: float, duration: float) -> float:
    upper = max(duration - DURATION_MARGIN_SECONDS, 0.0)
    return min(max(seconds, 0.0), upper)


def pick_action_event(
    all_lines: list[str], step_slice: StepSlice
) -> tuple[float, str] | None:
    markers = step_slice.markers
    start_ms = markers[0].ts_ms
    start_s = start_ms / 1000.0
    start_line = all_lines[step_slice.start_line_idx]

    if len(markers) >= MIN_RECORDER_MARKERS_FOR_ACTION:
        inner = markers[1:-1]
        for pattern, offset in RECORDER_ACTION_PATTERNS:
            for marker in inner:
                if pattern in marker.text:
                    return marker.ts_ms / 1000.0 + offset, marker.text
        for pattern, offset in RECORDER_ACTION_PATTERNS:
            for marker in markers[1:]:
                if pattern in marker.text:
                    return marker.ts_ms / 1000.0 + offset, marker.text
        mid = markers[len(markers) // 2]
        return mid.ts_ms / 1000.0 + ACTION_OFFSET_SECONDS, mid.text

    body_end = step_slice.active_end_line_idx
    if step_slice.completion_line_idx is not None:
        body_end = step_slice.completion_line_idx
    body_lines = all_lines[step_slice.start_line_idx + 1 : body_end]

    for pattern, same_sec_offset, later_sec_offset in RAW_ACTION_PATTERNS:
        for line in body_lines:
            if pattern not in line:
                continue
            if pattern == "[BED_RULE] " and f"[BED_RULE] {step_slice.step_id}" in line:
                continue
            epoch_info = line_epoch_seconds(line, start_line, start_ms)
            if epoch_info is None:
                continue
            event_epoch_s, delta_s = epoch_info
            if delta_s == 0:
                ts_epoch = start_s + same_sec_offset
            else:
                ts_epoch = event_epoch_s + later_sec_offset
            return ts_epoch, line.strip()

    return None


def pick_frame_times(
    all_lines: list[str],
    step_slice: StepSlice,
    capture_start: float,
    duration: float,
) -> tuple[list[tuple[str, float, str]] | None, str | None]:
    markers = step_slice.markers
    start_ms = markers[0].ts_ms
    start_epoch = start_ms / 1000.0
    start_line = all_lines[step_slice.start_line_idx]

    action_event = pick_action_event(all_lines, step_slice)
    if action_event is None:
        return None, (
            f"cannot locate an action event in the log for '{step_slice.step_id}' "
            "to extract 02-action.png"
        )
    action_epoch, action_label = action_event

    boundary_epoch = (
        step_slice.next_boundary_ms / 1000.0
        if step_slice.next_boundary_ms is not None
        else None
    )

    completion_delta_s: int | None = None
    if step_slice.completion_line is not None:
        comp_info = line_epoch_seconds(step_slice.completion_line, start_line, start_ms)
        if comp_info is not None:
            comp_epoch, completion_delta_s = comp_info
        else:
            comp_epoch = None
    else:
        comp_epoch = None

    short_step = (
        completion_delta_s is not None
        and completion_delta_s <= SHORT_STEP_MAX_DELTA_SECONDS
        and len(markers) == 1
    )
    start_offset = SHORT_STEP_START_OFFSET_SECONDS if short_step else START_OFFSET_SECONDS
    start_ts = clamp_time(start_epoch - capture_start + start_offset, duration)

    if len(markers) > 1 and comp_epoch is None:
        last_epoch = markers[-1].ts_ms / 1000.0
        prev_epoch = markers[-2].ts_ms / 1000.0
        end_label = markers[-1].text
        is_hold_end = any(prefix in markers[-1].text for prefix in HOLD_END_PREFIXES)
        hold_span = last_epoch - prev_epoch
        if is_hold_end and hold_span >= MIN_HOLD_SPAN_SECONDS:
            anchor = min(last_epoch, boundary_epoch) if boundary_epoch is not None else last_epoch
            end_epoch = max(prev_epoch + MIN_FRAME_GAP_SECONDS, anchor - END_HOLD_MARGIN_SECONDS)
            end_label = f"{markers[-1].text} ({END_HOLD_MARGIN_SECONDS:.2f}s before transition)"
        elif boundary_epoch is not None:
            if boundary_epoch - last_epoch < BOUNDARY_GAP_SECONDS:
                return None, (
                    f"the next step starts {boundary_epoch - last_epoch:.2f}s after "
                    f"'{markers[-1].text}', so no frame of '{step_slice.step_id}' shows it"
                )
            else:
                end_epoch = min(
                    last_epoch + END_OFFSET_SECONDS,
                    boundary_epoch - END_BEFORE_BOUNDARY_SECONDS,
                )
        else:
            end_epoch = last_epoch + END_OFFSET_SECONDS
    elif len(markers) > 1 and comp_epoch is not None:
        end_epoch = markers[-1].ts_ms / 1000.0
        end_label = markers[-1].text
    elif comp_epoch is not None and step_slice.completion_line is not None:
        # The log stamps whole seconds, so this frame may come before the completion line within its second.
        end_label = f"state in the second of: {step_slice.completion_line.strip()}"
        if short_step:
            if completion_delta_s == 0:
                action_epoch = max(action_epoch, start_epoch + SAME_SECOND_ACTION_OFFSET_SECONDS)
                end_epoch = max(
                    action_epoch + SAME_SECOND_END_STEP_SECONDS,
                    start_epoch + SAME_SECOND_END_OFFSET_SECONDS,
                )
            else:
                action_epoch = max(
                    start_epoch + SAME_SECOND_ACTION_OFFSET_SECONDS,
                    comp_epoch + SAME_SECOND_ACTION_LATE_OFFSET_SECONDS,
                )
                end_epoch = max(
                    action_epoch + SAME_SECOND_END_STEP_SECONDS,
                    comp_epoch + SAME_SECOND_END_LATE_OFFSET_SECONDS,
                )
            if boundary_epoch is not None:
                end_epoch = min(end_epoch, boundary_epoch - END_BEFORE_BOUNDARY_SECONDS)
        else:
            # [SAFEGUARD] <id>: passed logs right before the finally block resets the stage,
            # so anchoring at the start of its log second keeps the frame before teardown.
            end_epoch = max(start_epoch + start_offset + MIN_FRAME_GAP_SECONDS, comp_epoch)
            if boundary_epoch is not None:
                end_epoch = min(end_epoch, boundary_epoch - END_BEFORE_BOUNDARY_SECONDS)
    else:
        return None, (
            f"cannot locate a completion event in the log for '{step_slice.step_id}' "
            "to extract 03-end.png"
        )

    if action_epoch > end_epoch - MIN_FRAME_GAP_SECONDS:
        return None, (
            f"the log places '{action_label}' less than {MIN_FRAME_GAP_SECONDS:.2f}s before "
            f"the end of '{step_slice.step_id}', so no frame pair shows the action and its result"
        )

    act_ts = clamp_time(action_epoch - capture_start, duration)
    end_ts = clamp_time(end_epoch - capture_start, duration)

    frames = [
        ("01-start.png", start_ts, markers[0].text),
        ("02-action.png", act_ts, action_label),
        ("03-end.png", end_ts, end_label),
    ]
    return frames, None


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
    parser.add_argument("--end", default="", help="optional path to build/recording/ffmpeg-end")
    parser.add_argument("--run-exit", type=int, default=None, help="exit status of the test command")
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
        failed_steps: list[str] = []
        for known_step in ALL_KNOWN_STEPS:
            step_slice = find_step_slice(all_lines, markers, known_step)
            if step_slice is None:
                failed_steps.append(f"{known_step}: missing")
                continue
            step_ok, _, reasons = evaluate_step_completion(all_lines, step_slice)
            if not step_ok:
                failed_steps.append(f"{known_step}: {', '.join(reasons)}")
        suite_errors = [
            line.strip()
            for line in all_lines
            if any(err in line for err in SUITE_ERROR_MARKERS)
        ]
        if failed_steps or suite_errors:
            for item in failed_steps:
                print(f"doctor: FAILED - {item}", file=sys.stderr)
            for item in suite_errors:
                print(f"doctor: FAILED - suite error: {item}", file=sys.stderr)
            return 1
        print(
            f"doctor: log OK ({len(ALL_KNOWN_STEPS)} steps verified, "
            f"{len(markers)} recorder markers, mod initialised)"
        )
        return 0

    if not args.check_only and not args.out:
        print("--out is required unless --check-only is set", file=sys.stderr)
        return 2

    raw_path = Path(args.raw) if args.raw else None
    start_path = Path(args.start) if args.start else None
    end_path = Path(args.end) if args.end else None
    capture_start = None
    startup_lag = 0.0
    duration = None
    if not args.check_only and raw_path and start_path and raw_path.is_file() and start_path.is_file():
        raw_start = float(start_path.read_text(encoding="utf-8").strip())
        duration = video_duration(raw_path)
        capture_start, startup_lag = calibrate_capture_start(raw_start, duration, end_path)

    overall_ok = True
    all_recorder_lines = [line for line in all_lines if "[CLIENT_GAMETEST_RECORDER]" in line]

    for step_id in step_ids:
        step_slice = find_step_slice(all_lines, markers, step_id)
        if step_slice is None:
            print(f"extract-proof: FAILED - step '{step_id}' not found in {log_path}", file=sys.stderr)
            overall_ok = False
            continue

        step_ok, evidence, reasons = evaluate_step_completion(all_lines, step_slice)
        if args.run_exit is not None and args.run_exit != 0:
            step_ok = False
            reasons.append(f"test command exited with status {args.run_exit}")

        frames: list[tuple[str, float, str]] | None = None
        if capture_start is not None and duration is not None and raw_path is not None:
            frames, frame_error = pick_frame_times(all_lines, step_slice, capture_start, duration)
            if frame_error is not None:
                step_ok = False
                reasons.append(frame_error)
                print(f"extract-proof: FAILED - {frame_error}", file=sys.stderr)

        if not step_ok:
            overall_ok = False

        if args.check_only:
            verdict = "OK" if step_ok else "FAILED"
            detail = "" if step_ok else f" ({', '.join(reasons)})"
            print(
                f"doctor: step {step_id}: {verdict} "
                f"({len(step_slice.markers)} recorder markers){detail}"
            )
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
        ]
        if args.run_exit is not None:
            summary_lines.append(f"run_exit: {args.run_exit}")
        if capture_start is not None:
            summary_lines.append(f"ffmpeg_startup_lag_s: {startup_lag:.3f}")
        if evidence:
            summary_lines += ["", "completion_evidence:", *[f"  {item}" for item in evidence]]
        if reasons:
            summary_lines += ["", "failure_reasons:", *[f"  {item}" for item in reasons]]

        summary_lines += [
            "",
            "recorder_markers:",
            *[f"  {m.ts_ms} {m.text}" for m in step_slice.markers],
        ]
        if step_slice.bed_rule_lines:
            summary_lines += ["", "bed_rule_lines:", *[f"  {line}" for line in step_slice.bed_rule_lines]]
        if step_slice.safeguard_lines:
            summary_lines += ["", "safeguard_lines:", *[f"  {line}" for line in step_slice.safeguard_lines]]

        if frames is not None and raw_path is not None:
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
