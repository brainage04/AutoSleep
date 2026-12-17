---
name: verify-autosleep
description: "Verify the AutoSleep Minecraft 1.21.11 Fabric client mod by running its headless client GameTest suite through nomad-heavy, checking startup and step markers, and saving screenshots and logs as proof. Use when a change to AutoSleep needs live-client proof, when checking bed rules, Baritone walking, stay-up state, or monster and safeguard handling."
---

# Verify AutoSleep

AutoSleep is a client-side Fabric mod for Minecraft 1.21.11 (`io.github.brainage04.autosleep.AutoSleepClient`) that puts the player to sleep in the nearest bed at night, turning the camera and walking with bundled Baritone (`baritone-api-fabric` 1.17.0). Its primary user surface is the Minecraft 1.21.11 client in singleplayer and multiplayer. Servers install nothing.

Verification uses the repo's client GameTest suite (`./gradlew --no-daemon runClientGameTest` and `scripts/record-client-gametest.sh`). Fabric's client GameTest runner (`FabricClientGameTestRunner`) executes all three `fabric-client-gametest` entrypoints declared in `src/gametest/resources/fabric.mod.json` sequentially in one batch run and exits when finished:

- `io.github.brainage04.autosleep.AutoSleepClientGameTest` (steps 1 to 4, dedicated server)
- `io.github.brainage04.autosleep.BedRuleClientGameTest` (steps 5 to 18, singleplayer then dedicated server)
- `io.github.brainage04.autosleep.SafeguardsClientGameTest` (steps 19 to 51, dedicated server then singleplayer)

Read the feature map index at `skill://verify-autosleep/features/README.md` before driving a feature.

## Launch

Every Gradle, JVM, or Minecraft run goes through `~/.omp/agent/tools/bin/nomad-heavy` with `--mem 12G` (or `--mem 8G` without video capture), never directly on the host and never with `--quick`. Everything runs headless under `xvfb-run` on the Nomad node. Never drive Thomas's live desktop (`WAYLAND_DISPLAY=wayland-0`), and never pass `--host pc` or `--pc-reason` unless Thomas explicitly asks for a PC-local run.

Client GameTests start from an empty run directory on every launch: Gradle runs `deleteGameTestRunDir` and `prepareClientGameTestRun` (`build.gradle`) to recreate `build/run/clientGameTest/options.txt` (1920x1080 window, GUI scale 3, `maxFps:30`, `renderDistance:5`, `-Ddevauth.enabled=false`). `GameTestServers.serverProperties()` binds each embedded dedicated test server to an ephemeral port (`new ServerSocket(0)`), so two separate checkouts can run concurrently on different Nomad mirrors. Concurrent runs inside the same checkout serialize through `--lock "$PWD/.gametest.lock"`.

Start a verified batch run with video capture and automatic proof extraction:

```bash
LOG=/srv/agent-ssd1/scratch/<task>/autosleep-verify.log
mkdir -p "$(dirname "$LOG")"
setsid --fork --wait ~/.omp/agent/tools/bin/nomad-heavy \
  --mem 12G \
  --label autosleep-verify \
  --lock "$PWD/.gametest.lock" \
  --checkout "$PWD" \
  --fetch build/verify-proof/ \
  --fetch build/run/clientGameTest/logs/ \
  -- .omp/skills/verify-autosleep/scripts/run-verify.sh \
     --step <step-id> \
     --out build/verify-proof/latest \
  > "$LOG" 2>&1
```

`run-verify.sh` clears `WAYLAND_DISPLAY` and `AUTOSLEEP_RECORDING_DISPLAY`, sets `AUTOSLEEP_RECORDING_DISPLAY_FILE=/dev/null`, and accepts `--out` only when it resolves to a descendant of `build/verify-proof/` inside the checkout (rejecting `build/verify-proof` itself, the checkout root, parent escapes, and symlinks).

Wait for completion with `~/.omp/agent/tools/bin/nomad-wait --timeout 1h "$LOG"` rather than polling.

For a faster log-only run without `ffmpeg` capture, pass `--no-video` to `run-verify.sh` (or run `env ALSOFT_DRIVERS=null LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -a -s "-screen 0 1920x1080x24" ./gradlew --no-daemon runClientGameTest`).

The mod is usable inside the launched client when `build/run/clientGameTest/logs/latest.log` contains:

```text
AutoSleep client initialised.
```

If the log instead contains `AutoSleep is off: it needs Baritone's API`, Baritone's API failed to load and the run is invalid.

## Doctor

Because `runClientGameTest` is a batch run rather than a standing daemon, doctor runs in two phases through `.omp/skills/verify-autosleep/scripts/doctor.sh`:

1. Pre-flight before submitting to Nomad: confirms the checkout has `gradlew`, `build.gradle`, `scripts/record-client-gametest.sh`, and all three `fabric-client-gametest` entrypoints in `src/gametest/resources/fabric.mod.json`, and checks `nomad-heavy --status` and `heavy-hosts` for an eligible node and any already-running `autosleep-verify` jobs.

```bash
.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"
```

2. Post-flight on fetched logs after the job finishes (or after any surprise): confirms `latest.log` exists, `AutoSleep client initialised.` appeared, `AutoSleep is off:` did not appear, `[CLIENT_GAMETEST_RECORDER]` markers were emitted, and each checked step emitted its positive completion line (`[SAFEGUARD] <id>: passed` for safeguard steps, or the terminal showcase and `[BED_RULE]` outcome lines for showcase and bed-rule steps) without failure markers or assertion errors. Running `doctor.sh --log <latest.log>` without `--step` checks all 51 known steps.

```bash
.omp/skills/verify-autosleep/scripts/doctor.sh \
  --log build/run/clientGameTest/logs/latest.log \
  --step <step-id>
```

## Drive

Select the feature file from `skill://verify-autosleep/features/README.md`:

- `skill://verify-autosleep/features/sleep-in-reach.md`
- `skill://verify-autosleep/features/walk-to-bed.md`
- `skill://verify-autosleep/features/stay-up.md`
- `skill://verify-autosleep/features/bed-rule.md`
- `skill://verify-autosleep/features/unusable-and-monsters.md`

Each feature maps to exact GameTest classes, methods, and step IDs emitted by `ClientGameTestRecordingHud.step(id, title, expected)`. Because `FabricClientGameTestRunner` only filters by mod ID (`fabric-client-gametest` entrypoint provider), driving any single feature executes the full `runClientGameTest` suite and extracts the matching step's logs and frames. Pass comma-separated step IDs to `--step` (for example `--step in-reach,out-of-reach`) to collect proof for multiple features from one run.

For the unit-test-only Baritone-missing guard (`BaritoneMissingTest`), run `./gradlew --no-daemon test --tests io.github.brainage04.autosleep.BaritoneMissingTest` through `nomad-heavy --mem 6G --quick`. Note that `scripts/record-client-gametest.sh` runs `./gradlew --no-daemon build` first, which already executes the full JUnit suite (`AutoSleepMetadataTest`, `BedLookTest`, `BaritoneMissingTest`).

## Evidence

Copy fetched proof out of `build/verify-proof/latest/<step-id>/` into a persistent proof folder (under `~/agent-work/<Task>/verify/<feature-id>/`, or the task's designated proof directory) before cleaning scratch state:

```bash
PROOF_DIR=~/agent-work/<Task>/verify/<feature-id>
mkdir -p "$PROOF_DIR"
cp -a build/verify-proof/latest/<step-id>/. "$PROOF_DIR/"
cp build/run/clientGameTest/logs/latest.log "$PROOF_DIR/latest.log"
```

Valid proof for a feature contains:

- `summary.txt`: startup check (`AutoSleep client initialised.`), `run_exit` when invoked via `run-verify.sh`, positive `completion_evidence`, the step's `[CLIENT_GAMETEST_RECORDER]` lines, any `[BED_RULE]` or `[SAFEGUARD]` lines for that step, screenshot timestamps, and the PASS or FAIL verdict.
- `recorder-lines.txt`: all `[CLIENT_GAMETEST_RECORDER]` epoch-millisecond markers from the run.
- `latest.log`: the full client GameTest log from `build/run/clientGameTest/logs/latest.log`.
- `01-start.png`, `02-action.png`, `03-end.png`: 1920x1080 PNG frames extracted from `build/recording/raw.mp4` (when run without `--no-video`), showing both HUD panels (`DayNightCycleHud` on the top left and `ClientGameTestRecordingHud` on the top right) and the player in the world. Frame timestamps calibrate against `ffmpeg-start` and `ffmpeg-end`, hold a 1.0 s margin before scenario transitions on multi-second hold endings, and use `[CLIENT_GAMETEST_RECORDER]` markers, in-step action log lines, and completion events (`[SAFEGUARD] <id>: passed` and `[BED_RULE]` outcomes) so sparse-marker safeguard steps produce all three frames. Ordinary log lines carry whole seconds, so for a step without recorder outcomes `03-end.png` shows the state near its completion line's log time (its label says so), and the completion line proves the outcome. `extract-proof.py` fails the step explicitly, with the reason in `summary.txt`, when the log has no action or completion event, when the action falls too close to the end to show both, or when the next step starts right at the final outcome. In the 51-step run of 3 Dec 2026 this hit `singleplayer-allowed_beds-bed`, `screen-open` and `spectator`. Prove those three from `latest.log` and the completion lines.

For the full captioned showcase video of steps 1 to 4 (`out-of-reach`, `in-reach`, `nearest-bed-blue`, `nearest-bed-red`), follow `docs/DEVELOPMENT.md` to run `scripts/record-client-gametest.sh` on `server2` with `AUTOSLEEP_RECORDING_DISPLAY=:1` and cut with `scripts/finalize-recording.sh`.

## Cleanup

Stop only Nomad job IDs you recorded if a run is cancelled or left behind:

```bash
nomad job stop <nh-job-id>
```

Never kill processes by name (`pkill`, `killall`). Remove temporary scratch files under `/srv/agent-ssd1/scratch/<task>/` and fetched build artifacts (`build/verify-proof/`, `build/recording/`, `build/run/clientGameTest/`) after copying proof to `$PROOF_DIR`. Verify that `$PROOF_DIR` still holds the proof files after cleanup:

```bash
ls -la "$PROOF_DIR"
```

## Helpers

All helper scripts live in `.omp/skills/verify-autosleep/scripts/` and are executable:

- `.omp/skills/verify-autosleep/scripts/doctor.sh [checkout-dir]` checks checkout prerequisites and Nomad capacity before launch. `.omp/skills/verify-autosleep/scripts/doctor.sh --log <latest.log> [--step <step-id>]` verifies startup and step outcome after launch.
- `.omp/skills/verify-autosleep/scripts/run-verify.sh [--no-video] [--step <id[,id...]>] [--out <proof-subdir>]` validates that `--out` resolves inside `build/verify-proof/` (default `build/verify-proof/latest`), unsets `WAYLAND_DISPLAY` and `AUTOSLEEP_RECORDING_DISPLAY`, runs `scripts/record-client-gametest.sh` under headless Xvfb (or plain `runClientGameTest` with `--no-video`), and calls `extract-proof.py` with `--run-exit` and `--end` before returning the Gradle exit code.
- `.omp/skills/verify-autosleep/scripts/extract-proof.py --log <latest.log> --step <id[,id...]> --out <dir> [--raw <raw.mp4> --start <ffmpeg-start> --end <ffmpeg-end>] [--run-exit <code>]` validates positive per-step completion, filters per-step logs, and extracts before, action, and end PNG frames from the recorded capture (failing explicitly if any required frame event is missing).
