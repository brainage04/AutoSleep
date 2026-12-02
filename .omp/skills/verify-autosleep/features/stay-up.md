# Stay up after leaving bed

When a player leaves a bed or is woken while it is still night, AutoSleep stops putting them back to bed for the rest of that night in that dimension and world, surviving Nether trips, delayed time-sync packets, singleplayer pauses, and reconnects, while still sleeping normally in other dimensions, in other worlds, and once the next day arrives.

## Sub-features

- `stays-up-after-leaving-the-bed` leaves the player awake for 10 seconds after leaving bed, across a Nether round-trip (with the Overworld time packet delayed 5 ticks), and across a reconnect, then sleeps again the next night.
- `stays-up-in-its-own-dimension` still puts the player to sleep in a second Overworld-type dimension on the same night.
- `stay-up-ends-the-next-day` clears stay-up when the next day passes while the player is in the Nether, so returning to the Overworld the following night sleeps again.
- `stays-up-in-its-own-world` still puts the player to sleep after connecting to another server address on the same night.
- `stay-up-paused` keeps stay-up active when singleplayer is paused as the Overworld loads before the server's time packet arrives (held back 10 running ticks).

## How to get to it (user POV)

- Let AutoSleep put you in bed at night, click `Leave Bed` while it is still night, and stay near the bed, travel to the Nether and back, or disconnect and reconnect to the same server.
- Travel to a different sleepable dimension or join a different server to sleep immediately, or wait for the next day number so AutoSleep resumes the following night.

## Driving it with runClientGameTest

Preconditions:

- Pre-flight check `.omp/skills/verify-autosleep/scripts/doctor.sh "$PWD"` passes.
- The job runs through `nomad-heavy --mem 12G --label autosleep-verify --lock "$PWD/.gametest.lock" --checkout "$PWD"`.

- **Core stay-up across Nether and reconnect (`stays-up-after-leaving-the-bed`).** Driven by `SafeguardsClientGameTest#staysUpAfterLeavingTheBed` (step 20) on a dedicated server, using `TimePacketHold.armForNextLevel(client.level, 5)` on the return from the Nether. Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step stays-up-after-leaving-the-bed --out build/verify-proof/latest`. Proof: `summary.txt` logs `20. stays-up-after-leaving-the-bed`, `Stayed up for 10 s`, `Still up after the Nether and a reconnect`, `Asleep again the next night`, and `[SAFEGUARD] stays-up-after-leaving-the-bed: passed`.
- **Dimension, next-day, and world scoping (`stays-up-in-its-own-dimension`, `stay-up-ends-the-next-day`, `stays-up-in-its-own-world`).** Driven by `SafeguardsClientGameTest#sleepsInAnotherDimensionAfterStayingUp` (step 21, using `autosleep_test:second_overworld`), `SafeguardsClientGameTest#staysUpUntilTheNextDayAnywhere` (step 22), and `SafeguardsClientGameTest#sleepsInAnotherWorldAfterStayingUp` (step 23, reconnecting via `127.0.0.1:<port>`). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step stays-up-in-its-own-dimension,stay-up-ends-the-next-day,stays-up-in-its-own-world --out build/verify-proof/latest`. Proof: `[SAFEGUARD] <step-id>: passed` for all three steps.
- **Singleplayer pause before time sync (`stay-up-paused`).** Driven by `SafeguardsClientGameTest#staysUpThroughAPauseBeforeTheTimeArrives` (step 51, singleplayer). Run `.omp/skills/verify-autosleep/scripts/run-verify.sh --step stay-up-paused --out build/verify-proof/latest`. Proof: `[SAFEGUARD] stay-up-paused: passed` confirms zero bed uses after pausing during level load.
- **Morning stay-up after skipping the night.** Also asserted after every night in `AutoSleepClientGameTest#sleepThroughTheNight` (`Awake for 100 ticks after waking up in the morning: no bed use`) and `BedRuleClientGameTest#stayUpAfterTheNightIsSkipped` (`[BED_RULE] <id> morning: sleeping=false, the server saw 0 bed use(s)`).

## Gotchas

- Two distinct worlds behind a single proxy or server address share one stay-up key in AutoSleep (keyed by server address in multiplayer and save folder in singleplayer). No GameTest drives a multi-world proxy behind one address.
- On a server where world time never advances, stay-up persists until the client restarts. Client restart is outside a single `runClientGameTest` process and has no GameTest step.
- Every bed-rule or safeguard step must advance through daytime before starting a new night, otherwise stay-up from a prior interrupted sleep suppresses the next test.
