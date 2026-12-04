# Handle unusable beds and nearby monsters

When a bed cannot be reached by the crosshair or is refused by the server, AutoSleep tries it 3 times, posts one chat notice, and moves on to the next nearest bed. When the server refuses sleep because monsters are nearby, that attempt sets the player's respawn point on that bed, so AutoSleep refuses to touch any other bed in that world that night, retries the same bed every 5 seconds while in reach without walking back to it, gives up after 30 seconds (counting with screens open but not while singleplayer is paused), and forgets the bed if it is broken.

## Sub-features

- `bed-under-the-floor` tries a bed hidden under the floor 3 times, sends `autosleep.message.bed_unusable` once, and sleeps in an open bed 8 blocks away.
- `server-refuses-the-bed` tries a server-refused bed 3 times, sends `autosleep.message.bed_unusable` once, and sleeps in a second bed 8 blocks away.
- `monsters-nearby` retries the monster-blocked bed every 5 seconds with no message, ignores a second bed 11 blocks away, and sleeps in the first bed once the zombie is gone.
- `monster-stays` gives up after 30 seconds even with the inventory screen open, sends `autosleep.message.bed_not_safe` once, and uses no other bed.
- `monster-walk-away` never walks the player back to the monster-blocked bed after moving 11 blocks away, and uses no other bed.
- `monster-stop` stops retrying on `#stop` (ignoring a subsequent `#help`) with one `autosleep.message.stopped` message.
- `monster-reconnect` and `monster-other-dimension` keep the world-wide lock across a reconnect (with the first bed's chunk delayed 3 seconds), a Nether round-trip, and a second Overworld-type dimension, then resume the next night.
- `monster-bed-broken` forgets the monster-blocked bed once it is broken and sleeps in the other bed.
- `monster-wait-paused` pauses the 30-second monster timer while the singleplayer pause menu is open for 31 seconds, then sleeps once the monster is gone.

## How to get to it (user POV)

- Stand near an obstructed bed (behind a floor or wall) or a bed refused by a server plugin, with an open bed nearby, when night falls.
- Stand near a bed with a hostile mob beside it and a second bed nearby when night falls. Clear the mob, wait 30 seconds, walk away, type `#stop`, reconnect, travel dimensions, or break the first bed.

## Driving it with runClientGameTest

Preconditions:

- Pre-flight check `.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"` passes.
- The job runs through `nomad-heavy --mem 12G --label autosleep-verify --lock "$PWD/.gametest.lock" --checkout "$PWD"`.

- **Blocked and server-refused beds (`bed-under-the-floor`, `server-refuses-the-bed`).** Driven by `SafeguardsClientGameTest#givesUpABedTheCrosshairCannotReach` (step 26) and `SafeguardsClientGameTest#givesUpABedTheServerRefuses` (step 28, `refusedBed` returning `InteractionResult.FAIL` in `UseBlockCallback`). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step bed-under-the-floor,server-refuses-the-bed --out build/verify-proof/latest`. Proof: `[SAFEGUARD] bed-under-the-floor: passed` and `[SAFEGUARD] server-refuses-the-bed: passed` confirm 3 tries, one `autosleep.message.bed_unusable` line, and sleeping in the open bed.
- **Nearby monster retry and 30-second timeout (`monsters-nearby`, `monster-stays`, `monster-wait-paused`).** Driven by `SafeguardsClientGameTest#keepsToABedWithMonstersNearby` (step 29), `givesUpABedAMonsterNeverLeaves` (step 30, inventory open), and `keepsTheMonsterWaitThroughThePauseMenu` (step 50, singleplayer pause menu open 31 s). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step monsters-nearby,monster-stays,monster-wait-paused --out build/verify-proof/latest`. Proof: `[SAFEGUARD] <step-id>: passed`, with step 30 asserting one `autosleep.message.bed_not_safe` message and step 50 asserting zero messages before sleeping.
- **Respawn-point lock across movement, stop, reconnect, dimension change, and broken bed (`monster-walk-away`, `monster-stop`, `monster-reconnect`, `monster-other-dimension`, `monster-bed-broken`).** Driven by `SafeguardsClientGameTest#neverWalksBackToAMonstersBed` (step 31), `stopsAtAMonstersBedOnStop` (step 32), `keepsToAMonstersBedAcrossAReconnect` (step 33, using `ChunkPacketHold.armForNextLevel` for 60 ticks), `usesNoBedElsewhereAfterAMonstersBed` (step 34, using `autosleep_test:second_overworld`), and `forgetsAMonstersBedOnceItIsGone` (step 35). Run `run-verify.sh` with those step IDs. Proof: `[SAFEGUARD] <step-id>: passed` for each step, plus `No other bed after a reconnect and the Nether` in step 33.

## Gotchas

- If another player breaks a monster-blocked bed while its chunk is unloaded on your client, AutoSleep cannot observe the break until you return near it (`README.md`). No GameTest drives an unloaded-chunk bed break followed by returning.
- `SafeguardsClientGameTest` disables natural monster spawning (`GameRules.SPAWN_MONSTERS = false`) and summons a single zombie per monster step so stray mobs never flake the retry timing.
- Steps 30 (`monster-stays`) and 50 (`monster-wait-paused`) each wait over 30 real-time seconds (600+ ticks), which is why full `runClientGameTest` takes several minutes and must never use `nomad-heavy --quick`.
