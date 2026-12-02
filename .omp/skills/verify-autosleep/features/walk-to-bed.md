# Walk to the nearest bed with Baritone

When the nearest usable bed within 24 blocks horizontally and 6 vertically is out of reach at night, AutoSleep walks the player there with bundled Baritone while keeping `allowBreak`, `allowPlace`, and `allowWaterBucketFall` off for its own walk, restoring the player's Baritone settings afterwards, keeping plain chat out of Baritone (`chatControl` off), yielding immediately to player Baritone commands or active goals, and giving up unreachable or stalled walks cleanly.

## Sub-features

- `out-of-reach` starts walking within 2 ticks of nightfall to a bed 4.5 blocks away, sleeps, and stays awake in the morning.
- `nearest-bed-blue` and `nearest-bed-red` pick whichever bed in `bedroom.nbt` is nearer rather than a fixed bed.
- `bed-in-a-pit` and `walk-never-arrives` refuse to place water down a shaft, give up unreachable or 30-second stalled walks with one chat message (`autosleep.message.bed_unreachable`), and fall back to the next nearest bed.
- `walk-switches-beds` switches to a newly closer bed mid-walk and still restores the player's Baritone settings.
- `own-baritone-goal` and `goal-from-another-mod` never start over an existing player goal and never cancel a goal another mod sets mid-walk.
- `stop-ends-the-walk` and `mine-during-the-walk` let `#stop` or `#mine stone` take over immediately with the player's own settings, stopping AutoSleep for the rest of the night with one `autosleep.message.stopped` message.
- `chat-reaches-the-server`, `settings-file`, and `own-chat-control` keep plain chat like `"help me"` going to the server and keep `baritone/settings.txt` free of AutoSleep's temporary overrides.
- `walk-paused` and `walk-paused-overlay` freeze the 30-second walk deadline while a singleplayer game is paused by the pause menu or an overlay.

## How to get to it (user POV)

- Stand in survival mode more than 3 blocks away from a bed (within 24 blocks horizontally and 6 vertically) in the Overworld when night falls.
- Type `#stop`, `#mine <block>`, or `#set <setting> <value>` in chat to take over from a walk or edit Baritone settings, or send ordinary chat messages starting with words like `help me`.

## Driving it with runClientGameTest

Preconditions:

- Pre-flight check `.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"` passes.
- The job runs through `nomad-heavy --mem 12G --label autosleep-verify --lock "$PWD/.gametest.lock" --checkout "$PWD"`.

- **Walk out of reach and nearest-bed selection (`out-of-reach`, `nearest-bed-blue`, `nearest-bed-red`).** Driven by `AutoSleepClientGameTest#runTest` (steps 1, 3, and 4) on a dedicated server using `autosleep_test:bedroom` (`redBed` at `(0, y, 8)` and `blueBed` at `(10, y, 8)`). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step out-of-reach,nearest-bed-blue,nearest-bed-red --out build/verify-proof/latest`. Proof: `summary.txt` logs `Nothing happened for 30 ticks by day`, `Walking on tick <N> of the night` (`N <= 2`), `Asleep in the red bed` or `Asleep in the blue bed`, and `Woke up: the night was skipped`. PNG frames capture day idle, walking/asleep in the chosen bed, and morning awake.
- **Unreachable pit and 30-second stalled walk (`bed-in-a-pit`, `walk-never-arrives`).** Driven by `SafeguardsClientGameTest#neverUsesAWaterBucket` (step 36) and `SafeguardsClientGameTest#givesUpAWalkThatNeverArrives` (step 37, server refuses oak door opens). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step bed-in-a-pit,walk-never-arrives --out build/verify-proof/latest`. Proof: `[SAFEGUARD] bed-in-a-pit: passed` and `[SAFEGUARD] walk-never-arrives: passed` confirm no water placed, one `autosleep.message.bed_unreachable` message, and sleeping in the fallback open bed.
- **Player control, chat, and settings preservation (`chat-reaches-the-server`, `walk-switches-beds`, `own-baritone-goal`, `goal-from-another-mod`, `stop-ends-the-walk`, `mine-during-the-walk`, `settings-file`, `own-chat-control`).** Driven by `SafeguardsClientGameTest#chatReachesTheServer` (step 19), `keepsThePlayersSettingsWhenTheWalkSwitchesBeds` (step 38), `leavesThePlayersBaritoneAlone` (step 39), `keepsAGoalAnotherModSets` (step 40), `staysUpAfterStop` (step 41), `letsThePlayerMineDuringTheWalk` (step 42), `keepsTheSettingsFileThePlayers` (step 43), and `keepsThePlayersOwnChatControl` (step 44). Run `run-verify.sh` with those step IDs. Proof: `[SAFEGUARD] <step-id>: passed` for each, with step 43 verifying raw bytes of `baritone/settings.txt` on disk.
- **Singleplayer pause handling (`walk-paused`, `walk-paused-overlay`).** Driven by `SafeguardsClientGameTest#keepsTheWalkThroughThePauseMenu` (step 47) and `keepsTheWalkThroughAPausingOverlay` (step 48). Proof: `[SAFEGUARD] walk-paused: passed` and `[SAFEGUARD] walk-paused-overlay: passed` confirm a 31-second pause does not trip the 30-second walk deadline.

## Gotchas

- Closing the Minecraft client mid-walk cannot be driven by a Client GameTest because the test executes inside that client process (`SafeguardsClientGameTest#keepsTheSettingsFileThePlayers` documents this limit).
- Installing `baritone-standalone-fabric` alongside AutoSleep so AutoSleep disables itself with `autosleep.message.disabled` is not driven by a Client GameTest. It is driven only by the JUnit unit test `BaritoneMissingTest#startsWithoutCrashingWhenTheBaritoneApiIsMissing` (run inside `./gradlew --no-daemon build` or `./gradlew --no-daemon test`).
- AutoSleep has not been tested against multiplayer anti-cheat plugins, though `AutoSleepClientGameTest` checks client crosshair raycast, vanilla reach attributes, and server-side rotation on every bed use.
