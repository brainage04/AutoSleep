# Walk to the nearest bed

When the nearest usable bed within 24 blocks horizontally and 6 vertically is out of reach at night, AutoSleep walks the player there with its own walker (`BedWalker`, on Minecraft's mob path finder), without breaking or placing blocks. It hands control back when the player presses a movement key, and gives up unreachable or stalled walks with one message.

## Sub-features

- `out-of-reach` starts walking within 2 ticks of nightfall to a bed 4.5 blocks away, sleeps, and stays awake in the morning.
- `nearest-bed-blue` and `nearest-bed-red` pick whichever bed in `bedroom.nbt` is nearer rather than a fixed bed.
- `bed-in-a-pit` and `walk-never-arrives` refuse to place water down a shaft, give up unreachable or 30-second stalled walks with one chat message (`autosleep.message.bed_unreachable`), and fall back to the next nearest bed.
- `walk-switches-beds` switches to a newly closer bed mid-walk.
- `moving-ends-the-walk` stops AutoSleep for the rest of the night when a movement key is pressed mid-walk, with one `autosleep.message.stopped` message.
- `moving-at-nightfall` holds the walk back while a movement key is down.
- `spectator-during-the-walk` gives a player who changes to spectator mode their movement back.
- `terrain-*` cross stairs, ladders, doors, gates, fences, steps, drops, water, lava and magma unhurt, and refuse drops and gaps.
- `walk-paused` and `walk-paused-overlay` freeze the 30-second walk deadline while a singleplayer game is paused by the pause menu or an overlay.

## How to get to it (user POV)

- Stand in survival mode more than 3 blocks away from a bed (within 24 blocks horizontally and 6 vertically) in the Overworld when night falls.
- Press a movement key during the walk to take over.

## Driving it with runClientGameTest

Preconditions:

- Pre-flight check `.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"` passes.
- The job runs through `nomad-heavy --mem 12G --label autosleep-verify --lock "$PWD/.gametest.lock" --checkout "$PWD"`.

- **Walk out of reach and nearest-bed selection (`out-of-reach`, `nearest-bed-blue`, `nearest-bed-red`).** Driven by `AutoSleepClientGameTest#runTest` on a dedicated server using `autosleep_test:bedroom` (`redBed` at `(0, y, 8)` and `blueBed` at `(10, y, 8)`). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step out-of-reach,nearest-bed-blue,nearest-bed-red --out build/verify-proof/latest`. Proof: `summary.txt` logs `Nothing happened for 30 ticks by day`, `Walking on tick <N> of the night` (`N <= 2`), `Asleep in the red bed` or `Asleep in the blue bed`, and `Woke up: the night was skipped`. PNG frames capture day idle, walking/asleep in the chosen bed, and morning awake.
- **Unreachable pit and 30-second stalled walk (`bed-in-a-pit`, `walk-never-arrives`).** Driven by `SafeguardsClientGameTest#neverUsesAWaterBucket` and `SafeguardsClientGameTest#givesUpAWalkThatNeverArrives` (server refuses oak door opens). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step bed-in-a-pit,walk-never-arrives --out build/verify-proof/latest`. Proof: `[SAFEGUARD] bed-in-a-pit: passed` and `[SAFEGUARD] walk-never-arrives: passed` confirm no water placed, one `autosleep.message.bed_unreachable` message, and sleeping in the fallback open bed.
- **Player control (`walk-switches-beds`, `moving-ends-the-walk`, `moving-at-nightfall`, `spectator-during-the-walk`).** Driven by `SafeguardsClientGameTest`. Run `run-verify.sh` with those step IDs. Proof: `[SAFEGUARD] <step-id>: passed` for each.
- **Terrain (`terrain-stairs` to `terrain-gap`, listed in `docs/DEVELOPMENT.md`).** Driven by `TerrainClientGameTest` in singleplayer. Proof: `[SAFEGUARD] terrain-<id>: passed` for each, which includes full health and never on fire.
- **Singleplayer pause handling (`walk-paused`, `walk-paused-overlay`).** Driven by `SafeguardsClientGameTest#keepsTheWalkThroughThePauseMenu` and `keepsTheWalkThroughAPausingOverlay`. Proof: `[SAFEGUARD] walk-paused: passed` and `[SAFEGUARD] walk-paused-overlay: passed` confirm a 31-second pause does not trip the 30-second walk deadline.

## Gotchas

- AutoSleep has not been tested against multiplayer anti-cheat plugins, though `AutoSleepClientGameTest` checks client crosshair raycast, vanilla reach attributes, and server-side rotation on every bed use.
