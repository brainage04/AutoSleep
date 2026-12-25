# Development

This page covers only what differs from [Building and GameTests](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/GRADLE_RUN_TASKS.md).

This repo has a single loader, so the Gradle tasks run on the root project (`./gradlew build`, `./gradlew runClient`, `./gradlew spotlessApply`), not on `:fabric:` or `:neoforge:`.

Its bespoke `release.yml` runs the strict build and the client GameTests with a read-only token and publishes to GitHub only, with no NeoForge, Modrinth or CurseForge upload.

## Building

- Target: Minecraft 1.21.11, Fabric, client-only (servers need nothing)
- JDK 25 to run Gradle. The mod itself targets Java 21
- Decompiled source lives in `~/agent-work/mc-src/1.21.11/merged/`: vanilla decides beds through the `BED_RULE` environment attribute (`BedBlock#useWithoutItem`, `ServerPlayer#startSleepInBed`), which is not synced to clients (`EnvironmentAttributes.java:105`), so the client level reads the default rule (see the `AutoSleeper` class comment for the singleplayer and remote routes)

## Testing

```shell
./gradlew test
```

runs the Fabric-aware metadata tests and the tests of `BedLook`, the look at a bed, and `ViewTurn`, the turn during a walk.

The client GameTests in `src/gametest` run these steps in order. Each step's number and id show in the recording panel in the top-right corner (a 1.21.11 port of MinecraftModConventions' recording HUD), and the log has a `[CLIENT_GAMETEST_RECORDER]` line for it. The top-left panel shows the day time out of 24000, the Overworld's night by the clock, the dimension, and day or night by the clock with rain or a thunderstorm.

`AutoSleepClientGameTest` starts a dedicated server without the mod, joins it and loads a saved scene, `src/gametest/resources/data/autosleep_test/structure/bedroom.nbt`: an oak plank floor with the red bed's head at `(0, surface, 8)` and the blue bed's at `(10, surface, 8)`, facing south, out of reach of the player. Edit the scene with a structure block and keep `SCENE_CORNER_FROM_RED_BED` in step. Each scenario is placed and set to day before its step marker, so nothing is set up on camera. Film-only code (`Showcase`, the two HUD panels and `AutoSleepRecordingClient`) lives in `src/recording` and is loaded by `build.gradle` as part of the GameTest mod. Anything a test asserts about the mod stays in `src/gametest`. Each step is one setup filmed twice: about two seconds by day, where the mod must do nothing, then nightfall on the same setup, where it must act at once.

|Step|Id|Situation|By day|At nightfall|
|---|---|---|---|---|
|1|`out-of-reach`|the red bed four and a half blocks away|does nothing, does not even turn|starts walking within two ticks, reaches the bed, looks at it and sleeps|
|2|`in-reach`|the red bed in reach and in view, 30 degrees beside the crosshair|does nothing, does not even turn|turns to the bed at once and uses it on the next tick, within two ticks of nightfall, then sleeps|
|3|`nearest-bed-blue`|both beds on camera, the blue bed nearer|does nothing, does not even turn|starts walking within two ticks to the blue bed, not the red one, and sleeps|
|4|`nearest-bed-red`|the same two beds, the red bed nearer|does nothing, does not even turn|starts walking within two ticks to the red bed and sleeps|

After each night the test checks the player stays up once the night is skipped.

Every bed use is checked through a `UseBlockCallback` handler on the client, where the mod made the decision: the game's crosshair target must be a block hit on that bed, the player's eye must be within the vanilla 4.5-block block interaction range of it, and neither interaction range may have been modified.
The same handler on the server checks that the player's view, as the server last received it, was already on that bed when the use arrived.
A use that fails any of those, or any use while the player is out of reach of the bed, fails the test.

`BedRuleClientGameTest` checks the bed rules, first in a singleplayer world and then on a dedicated server, at midnight with a bed 8 blocks away. The test datapack in `src/gametest/resources/data/autosleep_test` adds two dimensions with a day-night cycle, `exploding_beds`, whose beds explode although they allow sleep, and `allowed_beds`, whose beds work, and a biome `exploding_beds` whose beds explode.

|Step|Id|Expected|
|---|---|---|
|5|`singleplayer-the_nether-bed`|stays put, never uses the bed|
|6|`singleplayer-the_end-bed`|stays put, never uses the bed|
|7|`singleplayer-exploding_beds-bed`|stays put, never uses the bed|
|8|`singleplayer-allowed_beds-bed`|walks to the bed and sleeps|
|9|`singleplayer-exploding_biome-bed`|walking to a bed in `allowed_beds`, put beside a second bed in the exploding biome: never uses the second bed|
|10|`singleplayer-other_dimension-bed`|walking to the bed in `allowed_beds`, put beside the bed at the same position in `exploding_beds`: never uses it|
|11|`singleplayer-stale_answer-bed`|walking to the bed in `allowed_beds`, out of range for 4 s while its biome becomes the exploding one, then back beside it: never uses it|
|12|`singleplayer-next_night-bed`|walking to the bed in `allowed_beds`, then day comes, its biome becomes the exploding one, and the next night falls with the player beside it: never uses it|
|13|`singleplayer-overworld-bed`|walks to the bed and sleeps, stays up after the night is skipped|
|14|`dedicated-the_nether-bed`|stays put, never uses the bed|
|15|`dedicated-the_end-bed`|stays put, never uses the bed|
|16|`dedicated-exploding_beds-bed`|stays put, never uses the bed|
|17|`dedicated-allowed_beds-bed`|stays put: the client cannot see this dimension's bed rule|
|18|`dedicated-overworld-bed`|walks to the bed and sleeps, stays up after the night is skipped|

Each of those steps starts its night from a day, because a player woken at night stays up until the next night.

`SafeguardsClientGameTest` checks what the player keeps control of and what the mod does with a bed it cannot use: steps 19 to 43 on a dedicated server, steps 44 to 48 in singleplayer. Each step builds its own stage by day and then sets midnight with time stopped.

|Step|Id|Situation|Expected|
|---|---|---|---|
|19|`stays-up-after-leaving-the-bed`|a bed in reach, the player sleeps and then leaves the bed|no bed use for 10 s, nor after a trip to the Nether and back (the Overworld's time held back 5 ticks on the way back, as a network can) or a reconnect that night, then sleeps again the next night|
|20|`stays-up-in-its-own-dimension`|the player leaves the bed, then goes to a second dimension of the Overworld's type with a bed in reach|sleeps there|
|21|`stay-up-ends-the-next-day`|the player leaves the bed, the next day and the next night pass while they are in the Nether|back in the Overworld, sleeps in the bed|
|22|`stays-up-in-its-own-world`|the player leaves the bed, then joins the server under another address|sleeps there|
|23|`sneaking-with-blocks`|a bed in reach, the player sneaking with planks in hand|no turn, no use and nothing placed on the bed, then sleeps once the player stops sneaking|
|24|`sneak-before-the-click`|a bed in reach, planks in hand, the player starts sneaking on the tick the view turns to the bed|no use and nothing placed on the bed, then sleeps once the player stops sneaking|
|25|`bed-under-the-floor`|the nearest bed under the floor the player stands on, an open bed 8 blocks away|tells the player once that it leaves the first bed alone, then sleeps in the open bed|
|26|`crosshair-short-of-the-bed`|a bed in reach whose centre is beyond the 4.5-block interaction range, so the game's pick ends above it|never uses it, tells the player once, then leaves the view alone|
|27|`server-refuses-the-bed`|a bed in reach that the server refuses, another bed 8 blocks away|3 uses of the first bed, tells the player once, then sleeps in the other bed|
|28|`monsters-nearby`|a bed in reach with a monster beside it, another bed 11 blocks away|tries the first bed every 5 s, never the other, no message, sleeps in the first bed once the monster is gone|
|29|`monster-stays`|the same, the monster never leaves, the inventory open after the first refusal|after 30 s tells the player once and stops trying, never the other bed|
|30|`monster-walk-away`|the same, the player moves 11 blocks away after the first refusal|no walk back and no use|
|31|`monster-reconnect`|the same, the player moves 5 blocks from the other bed after the first refusal, reconnects (the first bed's chunk held back 3 s, as a server can send it late), then goes to the Nether and back|no use of the other bed that night, sleeps in it the next night|
|32|`monster-other-dimension`|the same, the player goes to a second dimension of the Overworld's type with a bed in reach after the first refusal|no use there|
|33|`monster-bed-broken`|the same, the first bed is broken after the first refusal|sleeps in the other bed|
|34|`bed-in-a-pit`|the nearest bed at the bottom of a 6-block shaft, a water bucket in hand, an open bed farther away|no water ever in the shaft, full health, tells the player once that it found no way to the first bed, sleeps in the open bed|
|35|`walk-never-arrives`|the nearest bed in a room whose door the server keeps shut, an open bed farther away|gives the room bed up after 30 s, tells the player once, sleeps in the open bed|
|36|`door-refused-at-first`|a bed in reach behind a closed door that the server keeps shut for a moment|tries the door again, sleeps in the bed|
|37|`door-refused`|a bed in reach behind a closed door that the server keeps shut, an open bed farther away|3 uses of the door, tells the player once, sleeps in the open bed|
|38|`walk-switches-beds`|a bed 12 blocks away, and a nearer bed beside the path once the walk starts|sleeps in the nearer bed|
|39|`moving-ends-the-walk`|two beds out of reach, the player holds a movement key during the walk to the nearer one, and taps it on the second night|tells the player once each night, no walk and no use for the rest of it, sleeps the third night|
|40|`moving-at-nightfall`|a bed out of reach, the player holds a movement key as night falls|no walk and no message while the key is down, then walks and sleeps|
|41|`screen-open`|a bed in reach, the inventory open|no turn and no use while it is open, sleeps once it is closed|
|42|`spectator`|a bed in reach, the player in spectator mode|no turn and no use, sleeps once back in survival|
|43|`spectator-during-the-walk`|the player changes to spectator mode during the walk|flies freely, sleeps once back in survival|
|44|`walk-paused`|singleplayer, a bed out of reach, the pause menu open for 31 s during the walk|no message, sleeps in that bed once the menu is closed|
|45|`walk-paused-overlay`|the same, the game paused for 31 s under an overlay with no screen, as during a resource reload|no message, sleeps in that bed once the overlay is gone|
|46|`turn-paused-overlay`|singleplayer, midnight, a bed out of the search range, and while an overlay pauses the game the player is moved into reach of it|no turn and no use while paused, sleeps once the overlay is gone|
|47|`monster-wait-paused`|singleplayer, a bed in reach with a monster beside it, the pause menu open for 31 s after the first refusal, then the monster is gone|no message, sleeps in that bed|
|48|`stay-up-paused`|singleplayer, the player leaves the bed, goes to the Nether and back, and the game is paused as the Overworld loads, before its time arrives (held back for 10 ticks of running game)|no bed use|

`TerrainClientGameTest` checks the walk itself in singleplayer, steps 49 to 80. Each course is a narrow strip in the air with the bed at its end, so a wrong step falls, burns or never arrives. The player must arrive with full health and never on fire, and the view must not turn more than 10 degrees in a tick during the walk and must also turn between ticks.

|Step|Id|Between the player and the bed|Expected|
|---|---|---|---|
|49|`terrain-stairs`|a flight of stairs up|sleeps|
|50|`terrain-ladder-up`|a ladder four blocks up|sleeps|
|51|`terrain-ladder-down`|a ladder five blocks down|sleeps|
|52|`terrain-door`|a closed door|sleeps|
|53|`terrain-door-one-block`|a closed door right beside the bed|sleeps|
|54|`terrain-door-two-blocks`|a closed door two blocks from the bed|sleeps|
|55|`terrain-door-three-blocks`|a closed door three blocks from the bed|sleeps|
|56|`terrain-door-in-reach`|a closed door right in front of the player, the bed in reach behind it|sleeps|
|57|`terrain-door-one-block-panel-inside`|a closed door whose panel is on the bed's side right beside the bed|sleeps|
|58|`terrain-door-two-blocks-panel-inside`|a closed door whose panel is on the bed's side two blocks from the bed|sleeps|
|59|`terrain-door-three-blocks-panel-inside`|a closed door whose panel is on the bed's side three blocks from the bed|sleeps|
|60|`terrain-door-in-reach-panel-inside`|a closed door whose panel is on the bed's side right in front of the player, the bed in reach behind it|sleeps|
|61|`terrain-double-door`|a closed double door|sleeps|
|62|`terrain-door-round-the-corner`|a wall ahead with the bed in reach behind it, and a closed door round the corner|sleeps|
|63|`terrain-iron-door`|a closed iron door, the bed in reach behind it|stays, tells the player once|
|64|`terrain-open-door-across`|an open door whose panel is across the way|sleeps|
|65|`terrain-gate`|a closed fence gate|sleeps|
|66|`terrain-fence`|a fence with a gap at the side|sleeps|
|67|`terrain-one-block-step`|a step one block up and down|sleeps|
|68|`terrain-drop`|a drop of three blocks|sleeps|
|69|`terrain-water`|a pool two blocks deep|sleeps|
|70|`terrain-lava`|a winding path one block wide in lava|sleeps|
|71|`terrain-magma`|magma blocks on two thirds of the way|sleeps|
|72|`terrain-deep-drop`|a drop of three and a half blocks, which hurts|stays, tells the player once|
|73|`terrain-gate-over-a-drop`|a closed fence gate over a drop|stays, tells the player once|
|74|`terrain-low-safe-fall`|a drop of three blocks, with the safe fall distance attribute at 2|stays, tells the player once|
|75|`terrain-broken-bridge`|a floor that goes during the walk|stops before the hole, tells the player once|
|76|`terrain-ice`|a winding path of packed ice, one block wide, over a deep drop|sleeps|
|77|`terrain-broken-ice-bridge`|a floor of packed ice that goes during the walk|stops before the hole, tells the player once|
|78|`terrain-broken-ice-bridge-ahead`|the same with the hole farther ahead, so the next search finds no way|stops sliding before the walk ends, tells the player once|
|79|`terrain-broken-ice-bridge-fast`|a bridge from stone onto packed ice that goes as the player, with Speed II, comes onto the ice fast enough to slide into the hole|stops before the hole, tells the player once|
|80|`terrain-gap`|a gap of five blocks|stays, tells the player once|

```shell
./gradlew runClientGameTest
```

On a headless Linux machine without a GPU display, run it under Xvfb:

```shell
ALSOFT_DRIVERS=null LIBGL_ALWAYS_SOFTWARE=1 \
xvfb-run -a --server-args="-screen 0 1920x1080x24" \
./gradlew --no-daemon runClientGameTest
```

`-PautosleepTestTicksPerSecond=100` runs the same steps at up to 100 ticks per second in a 640x360 window, which holds the same GUI pixels. Loading a world and its chunks stays at normal speed. Leave it out for a recording.

The client GameTest window is 1920x1080 at GUI scale 3, so it fills that screen with the same 640x360 GUI pixels these recordings have always shown.

`scripts/record-client-gametest.sh` builds the mod, runs the unit tests and records the client GameTests the same way into `build/recording/raw.mp4`.
On a host with a GPU display for recordings, name it in `AUTOSLEEP_RECORDING_DISPLAY` (`:1`) or in `/etc/gametest-recording-display` (`:1 NVIDIA`): the run then draws on that display, holds it under `/tmp/.gtr-recording-display-1.lock` for the whole take, and fails unless the client reports an NVIDIA renderer.
When a PulseAudio server is reachable it also records the game's sound: the game plays into a private null sink at 0.00 dB (`audio-sink-inputs.txt`), ffmpeg records that sink's monitor as 32-bit float (`-c:a pcm_f32le` before `-i`, avoiding 16-bit detail loss on -42 dBFS footsteps) into `build/recording/raw-audio.wav`, and the sink is removed afterwards, so the desktop's own output is never touched. Footsteps play at 0.15 volume (`Entity.java:1328`), so keep capture at unity rather than adding a fixed capture gain. The scene uses a plank floor because grass steps put 92% of their energy above 4 kHz compared with 0.2% for wood steps.
Without one (or with `AUTOSLEEP_RECORDING_AUDIO=off`) it records video only and says so.
Every step and observation the test makes prints a `[CLIENT_GAMETEST_RECORDER] <epoch millis>` line into the game log. With `ffmpeg-start` (the capture's epoch) those lines date each scenario in the recording.
`scripts/trim-scenarios.py` cuts the scenarios out of the raw capture on those lines, fades every cut for 30 ms, and raises the game's sound by one linear gain, the smaller of the two that reach -20 LUFS and a -2 dBFS true peak, so nothing compresses or limits it. `scripts/finalize-recording.sh <tag> <peak memory>` runs the cut, writes the video and sidecar into `$AUTOSLEEP_RECORDINGS`, and prints the audio levels and new-images-per-second measurement.

From the repo root on Nomad (`nomad-heavy`):

```shell
# Recording on server2 GPU display :1 (3.9-5G peak measured 11 Nov 2026, ~4-5 min)
nomad-heavy --host server2 --mem 10G --lock "$PWD/.gametest.lock" \
  --lock /tmp/autosleep-dedicated-server.lock --lock /tmp/gpu-recording-queue.lock \
  --checkout "$PWD" --fetch build/recording/ --fetch build/run/clientGameTest/logs/ \
  --fetch build/libs/ -- env AUTOSLEEP_RECORDING_DISPLAY=:1 scripts/record-client-gametest.sh

# Headless client GameTests without recording (never --quick: client runs are not quick jobs)
nomad-heavy --mem 8G --lock "$PWD/.gametest.lock" --checkout "$PWD" -- \
  xvfb-run -a -s "-screen 0 1920x1080x24" ./gradlew --no-daemon runClientGameTest
```

## Store pictures

`src/gallery` takes the store pictures with Iris and Complementary, in a mod of its own. It needs an NVIDIA card and `scripts/gallery-headless` of MinecraftModConventions beside this repo, and writes to `build/gallery`:

```shell
../MinecraftModConventions/scripts/gallery-headless --server-egl gamescope \
./gradlew --no-daemon runGallery -PshaderPack=/path/to/ComplementaryUnbound_r5.10.1.zip
```
