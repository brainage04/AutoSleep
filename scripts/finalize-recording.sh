#!/usr/bin/env bash
set -uo pipefail

: "${AUTOSLEEP_RECORDINGS:?set AUTOSLEEP_RECORDINGS to the folder for the video and sidecar}"
: "${AUTOSLEEP_CONVENTIONS:?set AUTOSLEEP_CONVENTIONS to a MinecraftModConventions checkout, for its stopwatch}"
conventions=$(realpath "$AUTOSLEEP_CONVENTIONS")
recordings=$(realpath "$AUTOSLEEP_RECORDINGS")
tag=${1:?usage: finalize-recording.sh OUT_TAG JOB_PEAK_MEMORY}
peak=${2:?usage: finalize-recording.sh OUT_TAG JOB_PEAK_MEMORY}
video="$recordings/autosleep-$(date +%Y%m%d)-$tag.mp4"

cd build/recording || exit 1

python3 ../../scripts/trim-scenarios.py --raw raw.mp4 --log recorder-lines.txt --start ffmpeg-start \
	--audio --audio-file raw-audio.wav --conventions "$conventions" --out "$video" | tee "trim-$tag.txt" || exit 1
sed -n '/^{/,$p' "trim-$tag.txt" > "segments-$tag.json"

renderer=$(sed -n 's/.* - OpenGL: //p' recorder-lines.txt | head -1)
if [ -z "$renderer" ]; then
	echo "recorder-lines.txt has no OpenGL line: the take did not check its renderer, so it cannot be delivered." >&2
	exit 1
fi

python3 ../../scripts/make-sidecar.py --video "$video" --segments "segments-$tag.json" \
	--out "${video%.mp4}.json" --host "${AUTOSLEEP_HOST:-$(hostname)}" --peak "$peak" --renderer "$renderer" \
	--commit "$(git -C ../.. rev-parse --short HEAD)" --audio \
	--raw "$(pwd)/raw.mp4" --ask A-0384 --ask A-0383 \
	--note "One uninterrupted shot per scenario, cut on the client GameTest log markers by scripts/trim-scenarios.py. The two manual interruptions keep the first part of the five-second check for no further bed use." \
	--note "The walking scenes show one second of daylight, then dusk or the onset of a thunderstorm. The client checks singleplayer bed rules with the integrated server before moving." \
	--note "The scene is a saved structure, src/gametest/resources/data/autosleep_test/structure/bedroom.nbt: an oak plank floor with the red and the blue bed. It is loaded before the first scenario, and the player is placed before each step marker, so no setup is on camera." \
	--note "Sound: the game's own mix, played into a private PulseAudio null sink at unity gain and recorded from its monitor as 32-bit float (raw-audio.wav), then raised by one linear gain toward -20 LUFS, stopping where the true peak reaches -2 dBFS before the AAC encode. Nothing compresses or limits it." \
	--note "The audio fades for 30 ms at cuts and for 0.8 seconds at the end of the storm." \
	--note "The 13 bed-rule and dimension steps are not in this showcase; they are in autosleep-client-gametest-bedrule.mp4 (9 Nov 2026)." || exit 1

echo "=== audio ==="
ffmpeg -hide_banner -nostats -i "$video" -map 0:a:0 -af volumedetect -f null - 2>&1 | grep -E "mean_volume|max_volume"
ffmpeg -hide_banner -nostats -i "$video" -map 0:a:0 -af astats -f null - 2>&1 | grep -E "Peak level dB|RMS level dB|Number of samples"
ffmpeg -hide_banner -nostats -i "$video" -map 0:a:0 -af ebur128=peak=true -f null - 2>&1 | grep -A20 "Summary:" \
	| grep -E "I:|Peak:"

echo "=== new images per second (mpdecimate over 1 s windows) ==="
ffmpeg -hide_banner -nostats -i "$video" -vf mpdecimate,showinfo -an -f null - 2>&1 \
	| grep -c "n:" | awk '{printf "unique frames: %d in ", $1}'
ffprobe -v error -show_entries format=duration -of default=nw=1:nk=1 "$video"
