#!/usr/bin/env bash
# Pre-flight and post-flight read-only doctor for AutoSleep verification.
#
# Pre-flight:
#   doctor.sh [checkout-dir]
# Post-flight:
#   doctor.sh --log <latest.log> [--step <step-id[,step-id...]>]
set -euo pipefail

script_dir=$(cd "$(dirname "$0")" && pwd)

usage() {
	cat >&2 <<'EOF'
usage:
  doctor.sh [checkout-dir]
  doctor.sh --log <latest.log> [--step <step-id[,step-id...]>]
EOF
	exit 2
}

log_path=""
steps=""
checkout="."

while [ "$#" -gt 0 ]; do
	case "$1" in
		--log)
			[ "$#" -ge 2 ] || usage
			log_path=$2
			shift 2
			;;
		--step)
			[ "$#" -ge 2 ] || usage
			steps=$2
			shift 2
			;;
		-h|--help)
			usage
			;;
		-*)
			usage
			;;
		*)
			checkout=$1
			shift
			;;
	esac
done

if [ -n "$log_path" ]; then
	args=(--log "$log_path" --check-only)
	if [ -n "$steps" ]; then
		args+=(--step "$steps")
	fi
	exec python3 "$script_dir/extract-proof.py" "${args[@]}"
fi

missing=0
for rel in gradlew build.gradle scripts/record-client-gametest.sh src/gametest/resources/fabric.mod.json; do
	if [ ! -e "$checkout/$rel" ]; then
		echo "doctor: missing $checkout/$rel" >&2
		missing=1
	fi
done

if [ "$missing" -ne 0 ]; then
	exit 1
fi

mod_json="$checkout/src/gametest/resources/fabric.mod.json"
for entrypoint in AutoSleepClientGameTest BedRuleClientGameTest SafeguardsClientGameTest; do
	if ! grep -qF "$entrypoint" "$mod_json"; then
		echo "doctor: entrypoint $entrypoint missing from $mod_json" >&2
		exit 1
	fi
done

echo "doctor: checkout OK ($checkout)"
echo "doctor: entrypoints present: AutoSleepClientGameTest, BedRuleClientGameTest, SafeguardsClientGameTest"

nomad_heavy="${HOME}/.omp/agent/tools/bin/nomad-heavy"
heavy_hosts="${HOME}/.omp/agent/tools/bin/heavy-hosts"

if [ -x "$nomad_heavy" ]; then
	status_out=$("$nomad_heavy" --status 2>&1) || {
		echo "doctor: nomad-heavy --status failed:" >&2
		echo "$status_out" >&2
		exit 1
	}
	echo "$status_out"
	if ! printf '%s\n' "$status_out" | grep -q 'ready'; then
		echo "doctor: no ready Nomad node found" >&2
		exit 1
	fi
else
	echo "doctor: nomad-heavy not found at $nomad_heavy" >&2
	exit 1
fi

if [ -x "$heavy_hosts" ]; then
	"$heavy_hosts" || true
fi

echo "doctor: pre-flight OK"
