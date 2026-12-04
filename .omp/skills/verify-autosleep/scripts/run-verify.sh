#!/usr/bin/env bash
# usage:
#   run-verify.sh [--no-video] [--step <id[,id...]>] [--out <proof-subdir>]
set -uo pipefail

script_dir=$(cd "$(dirname "$0")" && pwd)
repo_root=$(cd "$script_dir/../../../.." && pwd)

no_video=0
steps="in-reach"
out_dir="build/verify-proof/latest"

while [ "$#" -gt 0 ]; do
	case "$1" in
		--no-video)
			no_video=1
			shift
			;;
		--step)
			steps=${2:?--step requires a value}
			shift 2
			;;
		--out)
			out_dir=${2:?--out requires a value}
			shift 2
			;;
		-h|--help)
			echo "usage: run-verify.sh [--no-video] [--step <id[,id...]>] [--out <proof-subdir>]" >&2
			exit 2
			;;
		*)
			echo "unknown argument: $1" >&2
			exit 2
			;;
	esac
done

cd "$repo_root" || exit 1
unset WAYLAND_DISPLAY
unset AUTOSLEEP_RECORDING_DISPLAY

resolved_out=$(python3 - "$repo_root" "$out_dir" <<'PY'
import sys
from pathlib import Path

repo_root = Path(sys.argv[1]).resolve(strict=True)
out_arg = sys.argv[2]
if not out_arg:
    print("run-verify: --out must not be empty", file=sys.stderr)
    raise SystemExit(2)

proof_root = repo_root / "build" / "verify-proof"
for ancestor in (repo_root / "build", proof_root):
    if ancestor.is_symlink():
        print(f"run-verify: refusing symlink proof root ancestor: {ancestor}", file=sys.stderr)
        raise SystemExit(2)
    if ancestor.exists() and not ancestor.is_dir():
        print(f"run-verify: proof root ancestor is not a directory: {ancestor}", file=sys.stderr)
        raise SystemExit(2)

raw_path = Path(out_arg)
candidate = raw_path if raw_path.is_absolute() else (repo_root / raw_path)

if candidate.is_symlink():
    print(f"run-verify: refusing symlink --out target: {out_arg}", file=sys.stderr)
    raise SystemExit(2)

probe = candidate
checked = []
while probe != probe.parent:
    checked.append(probe)
    if probe == repo_root or probe == proof_root:
        break
    probe = probe.parent
for part_path in reversed(checked):
    if part_path.is_symlink():
        print(f"run-verify: refusing --out traversing symlink: {part_path}", file=sys.stderr)
        raise SystemExit(2)

resolved_proof_root = proof_root.resolve(strict=False)
resolved_target = candidate.resolve(strict=False)
if resolved_target == resolved_proof_root or not resolved_target.is_relative_to(resolved_proof_root):
    print(
        f"run-verify: --out must be a descendant of {resolved_proof_root}, got {out_arg} ({resolved_target})",
        file=sys.stderr,
    )
    raise SystemExit(2)

cur = resolved_proof_root
for part in resolved_target.relative_to(resolved_proof_root).parts:
    cur = cur / part
    if cur.is_symlink():
        print(f"run-verify: refusing --out traversing symlink: {cur}", file=sys.stderr)
        raise SystemExit(2)

print(resolved_target)
PY
) || exit $?

rm -rf -- "$resolved_out" || exit 1
mkdir -p -- "$resolved_out" || exit 1

used_video=0
if [ "$no_video" -eq 0 ] && command -v ffmpeg >/dev/null 2>&1 && command -v ffprobe >/dev/null 2>&1; then
	used_video=1
	LIBGL_ALWAYS_SOFTWARE=1 \
	AUTOSLEEP_RECORDING_AUDIO=off \
	AUTOSLEEP_RECORDING_DISPLAY="" \
	AUTOSLEEP_RECORDING_DISPLAY_FILE=/dev/null \
	scripts/record-client-gametest.sh
	run_status=$?
else
	ALSOFT_DRIVERS=null \
	LIBGL_ALWAYS_SOFTWARE=1 \
	xvfb-run -a -s "-screen 0 1920x1080x24" \
	./gradlew --no-daemon runClientGameTest
	run_status=$?
fi

log_file="build/run/clientGameTest/logs/latest.log"
extract_status=0
if [ -f "$log_file" ]; then
	extract_args=(--log "$log_file" --step "$steps" --out "$resolved_out" --run-exit "$run_status")
	if [ "$used_video" -eq 1 ] && [ -f "build/recording/raw.mp4" ] && [ -f "build/recording/ffmpeg-start" ]; then
		extract_args+=(--raw "build/recording/raw.mp4" --start "build/recording/ffmpeg-start")
		if [ -f "build/recording/ffmpeg-end" ]; then
			extract_args+=(--end "build/recording/ffmpeg-end")
		fi
	fi
	python3 "$script_dir/extract-proof.py" "${extract_args[@]}"
	extract_status=$?
else
	echo "run-verify: missing $log_file" >&2
	extract_status=1
fi

if [ "$run_status" -ne 0 ]; then
	exit "$run_status"
fi
exit "$extract_status"
