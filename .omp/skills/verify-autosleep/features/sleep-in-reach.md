# Sleep in a bed in reach

When night falls in a dimension where sleeping is allowed and a bed is already within vanilla reach (3 blocks horizontally, 2 vertically, and inside the 4.5-block block interaction range), AutoSleep turns the player's view onto the bed in one frame and right-clicks it on the next tick using the game's own crosshair target, while staying idle by day or when the player is sneaking with an item, has a screen or pausing overlay open, or is in spectator mode.

## Sub-features

- `in-reach` turns onto a bed 30 degrees off the crosshair at nightfall and sleeps within 2 ticks, doing nothing by day and staying up after morning.
- `crosshair-short-of-the-bed` refuses to click when the bed's centre lies past the 4.5-block interaction raycast and leaves the bed alone after 3 failed looks.
- `sneaking-with-blocks` waits without turning or placing blocks while sneaking with an item in hand, then sleeps once sneaking stops.
- `sneak-before-the-click` cancels the click if sneaking starts on the tick the view turns to the bed, placing nothing on it.
- `screen-open` stays idle while a GUI screen (such as the inventory) is open and sleeps once it closes.
- `spectator` stays idle in spectator mode and sleeps once back in survival.
- `turn-paused-overlay` never turns or uses a bed while a singleplayer loading overlay pauses the game, then sleeps once the overlay clears.

## How to get to it (user POV)

- Stand in survival mode within 3 blocks horizontally and 2 vertically of a bed in the Overworld with clear line of sight and wait for nightfall (day time `12523`) or a thunderstorm.
- To hold the mod back while in reach, hold Sneak with any item in either hand, open any screen (inventory or pause menu), wait under a resource-reload overlay in singleplayer, or switch to spectator mode.

## Driving it with runClientGameTest

Preconditions:

- Pre-flight check `.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"` passes.
- The job runs through `nomad-heavy --mem 12G --label autosleep-verify --lock "$PWD/.gametest.lock" --checkout "$PWD"`.

- **Bed in reach at nightfall (`in-reach`).** Driven by `AutoSleepClientGameTest#runTest` (step 2) on a dedicated server with the saved `autosleep_test:bedroom` structure (`redBed` at `(0, y, 8)`). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step in-reach --out build/verify-proof/latest`. A `UseBlockCallback` asserts vanilla `4.5` block and `3.0` entity interaction ranges, a real crosshair block hit on the bed, and matching server-side player rotation. Proof: `summary.txt` logs `2. in-reach`, `Nothing happened for 30 ticks by day, in reach`, `The bed was used <N> ticks after nightfall` (with `N <= 2`), `Woke up: the night was skipped`, and `Awake for 100 ticks after waking up in the morning: no bed use`. Screenshots `01-start.png`, `02-action.png`, and `03-end.png` show daytime idle, asleep in the red bed at night, and awake in the morning.
- **Crosshair short of bed (`crosshair-short-of-the-bed`).** Driven by `SafeguardsClientGameTest#neverUsesABedTheCrosshairFallsShortOf` (step 27). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step crosshair-short-of-the-bed --out build/verify-proof/latest`. Proof: `summary.txt` logs `27. crosshair-short-of-the-bed` and `[SAFEGUARD] crosshair-short-of-the-bed: passed`, confirming zero bed uses and one `autosleep.message.bed_unusable` chat line.
- **Sneaking guards (`sneaking-with-blocks`, `sneak-before-the-click`).** Driven by `SafeguardsClientGameTest#waitsWhileSneakingWithBlocks` (step 24) and `SafeguardsClientGameTest#neverClicksWhenSneakingStartsAtTheTurn` (step 25) with oak planks in hotbar slot 0. Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step sneaking-with-blocks,sneak-before-the-click --out build/verify-proof/latest`. Proof: `[SAFEGUARD] sneaking-with-blocks: passed` and `[SAFEGUARD] sneak-before-the-click: passed` confirm no planks placed on the bed and sleep once sneaking ends.
- **Screen, spectator, and overlay pause guards (`screen-open`, `spectator`, `turn-paused-overlay`).** Driven by `SafeguardsClientGameTest#waitsWhileAScreenIsOpen` (step 45), `SafeguardsClientGameTest#doesNothingInSpectatorMode` (step 46), and `SafeguardsClientGameTest#neverTurnsWhileAnOverlayPausesTheGame` (step 49, singleplayer). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step screen-open,spectator,turn-paused-overlay --out build/verify-proof/latest`. Proof: `[SAFEGUARD] <step-id>: passed` for each step.

## Gotchas

- Daytime thunderstorm sleep (`weather thunder` in the Overworld) is promised in `README.md`, but no GameTest currently drives it: every GameTest class runs `weather clear`. Report thunderstorm coverage as unverified by the harness until a GameTest step is added.
- `runClientGameTest` always runs all 51 steps across all three entrypoints. Passing `--step` selects which steps `extract-proof.py` extracts logs and PNGs for, not which tests Gradle executes.
- `AutoSleepClientGameTest` runs on an embedded dedicated server with no mod installed, so client-side reach and server-side rotation are checked together. Do not substitute a singleplayer-only check for `in-reach`.
