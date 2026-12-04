# Respect dimension and biome bed rules

AutoSleep decides whether a bed is safe and usable by checking Minecraft's `gameplay/bed_rule` environment attribute through the integrated server in singleplayer (respecting custom datapack dimensions and biomes without reusing stale answers) and falling back on remote servers to vanilla dimension types only (`minecraft:...` with a day-night cycle), leaving Nether, End, and non-vanilla remote dimensions alone so beds never explode.

## Sub-features

- `singleplayer-the_nether-bed`, `singleplayer-the_end-bed`, and `singleplayer-exploding_beds-bed` stay put and leave exploding beds untouched in singleplayer.
- `singleplayer-allowed_beds-bed` and `singleplayer-overworld-bed` walk to the bed and sleep in singleplayer, including a custom datapack dimension whose rule allows sleep.
- `singleplayer-exploding_biome-bed`, `singleplayer-other_dimension-bed`, `singleplayer-stale_answer-bed`, and `singleplayer-next_night-bed` prove an integrated-server answer is never reused for another bed, another dimension, after leaving range, or on the next night.
- `dedicated-the_nether-bed`, `dedicated-the_end-bed`, `dedicated-exploding_beds-bed`, and `dedicated-allowed_beds-bed` stay put on a remote server, refusing non-vanilla dimension types even if the server would allow sleep.
- `dedicated-overworld-bed` walks to the bed, sleeps through the night, and stays awake in the morning on a dedicated server.

## How to get to it (user POV)

- Stand 8 blocks from a bed at night in the Overworld, the Nether, the End, or a datapack dimension (both in singleplayer and connected to a dedicated server).
- In singleplayer, enter a biome or datapack dimension whose `gameplay/bed_rule` allows sleep or sets `explodes: true`.

## Driving it with runClientGameTest

Preconditions:

- Pre-flight check `.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"` passes.
- The test datapack under `src/gametest/resources/data/autosleep_test/` provides dimensions `autosleep_test:exploding_beds` and `autosleep_test:allowed_beds`, plus biome `autosleep_test:exploding_beds`.
- The job runs through `nomad-heavy --mem 12G --label autosleep-verify --lock "$PWD/.gametest.lock" --checkout "$PWD"`.

- **Singleplayer dimension rules (steps 5 to 8 and 13).** Driven by `BedRuleClientGameTest#runTest` calling `BedRuleClientGameTest#check` inside `TestSingleplayerContext`. Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step singleplayer-the_nether-bed,singleplayer-exploding_beds-bed,singleplayer-allowed_beds-bed,singleplayer-overworld-bed --out build/verify-proof/latest`. Proof: `summary.txt` logs `[BED_RULE] <id>: moved 0.0 blocks, the server saw 0 bed use(s), the bed is still there` for exploding/unsafe cases and `[BED_RULE] <id>: asleep` (plus morning `sleeping=false, the server saw 0 bed use(s)` for Overworld) for sleepable cases.
- **Singleplayer answer-cache safety (steps 9 to 12).** Driven by `BedRuleClientGameTest#checkAnswerIsNotReusedForAnotherBed` (`singleplayer-exploding_biome-bed`), `checkAnswerIsNotReusedInAnotherDimension` (`singleplayer-other_dimension-bed`), `checkAnswerIsNotReusedLater` (`singleplayer-stale_answer-bed`), and `checkAnswerIsNotReusedTheNextNight` (`singleplayer-next_night-bed`). Run `run-verify.sh` with those step IDs. Proof: `[BED_RULE] <id>: the server saw 0 bed use(s), the bed is still there` and `Left the bed alone for 8 s`.
- **Dedicated server dimension rules (steps 14 to 18).** Driven by `BedRuleClientGameTest#runTest` calling `BedRuleClientGameTest#check` against `TestDedicatedServerContext`. Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step dedicated-the_nether-bed,dedicated-exploding_beds-bed,dedicated-allowed_beds-bed,dedicated-overworld-bed --out build/verify-proof/latest`. Proof: `[BED_RULE] dedicated-allowed_beds-bed: moved 0.0 blocks, the server saw 0 bed use(s), the bed is still there` confirms the client stays safe on non-vanilla remote dimensions, while `dedicated-overworld-bed` logs `[BED_RULE] dedicated-overworld-bed: asleep` and `morning: sleeping=false, the server saw 0 bed use(s)`.

## Gotchas

- `README.md` covers hosting a LAN world alongside singleplayer, but `BedRuleClientGameTest` drives only `TestSingleplayerContext` (no remote player joining a LAN-opened world).
- On a remote server, Minecraft 1.21.11 does not sync `EnvironmentAttributes.BED_RULE` to clients (`EnvironmentAttributes.java:105`). If a server datapack alters `gameplay/bed_rule` inside a vanilla `minecraft:` dimension type, AutoSleep cannot detect it, and no GameTest drives that unsupported case.
- `BedRuleClientGameTest` gives the player infinite Resistance V during tests so a buggy bed explosion still fails cleanly through the `bedLeft` assertion instead of ending the run on a death screen.
