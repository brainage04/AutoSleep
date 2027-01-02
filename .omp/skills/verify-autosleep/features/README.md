# AutoSleep verification map

This directory is the maintained map for verifying the user-facing behavior of AutoSleep. Read this index before running a verification job, then follow the matching feature file as the recipe.

## Baseline preconditions

- Submit every Gradle or Minecraft run through `~/.omp/agent/tools/bin/nomad-heavy --mem 12G --label autosleep-verify --lock "$PWD/.gametest.lock" --checkout "$PWD"`.
- Run `.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"` before submitting and confirm an eligible Nomad node can take the job.
- Render on a graphics-card display (`AUTOSLEEP_RECORDING_DISPLAY=:1` on server2, or the display in `/etc/gametest-recording-display`); never on Xvfb or software GL. Talk to the display over X11, never `WAYLAND_DISPLAY=wayland-0`.
- Let Gradle recreate `build/run/clientGameTest/` via `deleteGameTestRunDir` and `prepareClientGameTestRun` so every run starts from a clean options file (`1920x1080`, GUI scale 3, `-Ddevauth.enabled=false`).
- Pass the display through `AUTOSLEEP_RECORDING_DISPLAY=:1` (or `AUTOSLEEP_RECORDING_DISPLAY_FILE`); a run without a card fails before the client starts.
- Keep scratch logs under `/srv/agent-ssd1/scratch/<task>/` and copy proof out of `build/verify-proof/` into a persistent proof directory before cleanup.

## Driving conventions

- Drive every feature through `.omp/skills/verify-autosleep/scripts/run-verify.sh --step <step-id> --out build/verify-proof/latest` inside `nomad-heavy`. `--out` must resolve to a subdirectory inside `build/verify-proof/` (the root `build/verify-proof`, checkout paths, and symlinks are refused).
- Treat step IDs, class names, and method names as literal. All 63 steps run in one batch `runClientGameTest` execution, so pass comma-separated step IDs to collect proof for several features in one run.
- Confirm `AutoSleep client initialised.` and positive step completion lines in `build/run/clientGameTest/logs/latest.log` via `doctor.sh --log ... --step ...` before accepting any step result.
- Never claim a feature without a GameTest (such as daytime thunderstorm sleep) was verified by `runClientGameTest`. Report the gap or cite the separate unit test explicitly.

## Proof and skip reporting

- Capture both the action and the resulting state. Recorded runs extract `01-start.png`, `02-action.png`, and `03-end.png` from `build/recording/raw.mp4` using `[CLIENT_GAMETEST_RECORDER]` markers, in-step action log events, and completion events (`[SAFEGUARD] <id>: passed` and `[BED_RULE]` lines), calibrated with `ffmpeg-start` and `ffmpeg-end`, with `DayNightCycleHud` and `ClientGameTestRecordingHud` visible on screen. Extraction fails explicitly when the log cannot locate an action or completion event, when the action falls too close to the end, or when the next step starts right at the final recorder marker. Ordinary log lines carry whole seconds, so for a step without recorder outcomes `03-end.png` shows the state near its completion line's log time, and that line, not the frame, proves the outcome.
- Every proof directory includes `summary.txt`, `recorder-lines.txt`, and `latest.log`, plus the PNG screenshots when run without `--no-video`.
- Record the Nomad job ID, exact command, exit code, and feature step ID with the proof.
- Retain proof artifacts outside `build/` when cleaning scratch state.

## Feature entry contract

Each feature file starts with an H1 title and one paragraph describing the user-visible behavior. It then uses four H2 sections in this order:

1. `Sub-features` lists short IDs with one line for each behavior.
2. `How to get to it (user POV)` lists every user entry point.
3. `Driving it with runClientGameTest` starts with `Preconditions:` and uses labeled bullets pairing each user scenario with the GameTest class, method, command, and observable proof.
4. `Gotchas` lists harness limits, unmapped user paths, and traps that can invalidate a run.

## Features

- [Sleep in a bed in reach](skill://verify-autosleep/features/sleep-in-reach.md) covers turning to and right-clicking a bed within vanilla reach at nightfall, crosshair and reach checks, and pausing for sneaking, screens, overlays, or spectator mode.
- [Walk to the nearest bed](skill://verify-autosleep/features/walk-to-bed.md) covers walking out-of-reach to the nearest bed, crossing terrain unhurt, yielding to the player's movement keys, and handling unreachable paths or pauses.
- [Stay up after leaving bed](skill://verify-autosleep/features/stay-up.md) covers staying awake for the rest of the night after waking or leaving bed, scoping stay-up to the current world and dimension, surviving Nether trips and reconnects, and resetting the next day.
- [Respect dimension and biome bed rules](skill://verify-autosleep/features/bed-rule.md) covers singleplayer integrated-server bed-rule checks (including custom datapack dimensions and biomes) and remote-server vanilla-dimension safety.
- [Handle unusable beds and nearby monsters](skill://verify-autosleep/features/unusable-and-monsters.md) covers retrying blocked or server-refused beds three times before moving on, sticking to a monster-blocked bed for 30 seconds to protect the respawn point, and recovering if that bed breaks.
