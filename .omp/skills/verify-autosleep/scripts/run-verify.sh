#!/usr/bin/env bash
# Runs the AutoSleep client GameTest suite headless inside a nomad-heavy job and extracts proof.
#
# usage:
#   run-verify.sh [--no-video] [--step <id[,id...]>] [--out <rel-dir>]
set -uo pipefail

script_dir=$(cd "$(dirname "$0")" && pwd)
repo_root=$(cd "$script_dir/../../../.." && pwd)

no_video=0
steps="in-reach"
out_dir="build/verify-proof"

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
			echo "usage: run-verify.sh [--no-video] [--step <id[,id...]>] [--out <rel-dir>]" >&2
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
rm -rf "$out_dir"
mkdir -p "$out_dir"

used_video=0
if [ "$no_video" -eq 0 ] && command -v ffmpeg >/dev/null 2>&1 && command -v ffprobe >/dev/null 2>&1; then
	used_video=1
	LIBGL_ALWAYS_SOFTWARE=1 \
	AUTOSLEEP_RECORDING_AUDIO=off \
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
	extract_args=(--log "$log_file" --step "$steps" --out "$out_dir")
	if [ "$used_video" -eq 1 ] && [ -f "build/recording/raw.mp4" ] && [ -f "build/recording/ffmpeg-start" ]; then
		extract_args+=(--raw "build/recording/raw.mp4" --start "build/recording/ffmpeg-start")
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
