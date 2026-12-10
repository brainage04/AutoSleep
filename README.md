# AutoSleep

AutoSleep is a client-side only Fabric mod for Minecraft 1.21.11 that puts you to sleep in the nearest bed whenever the game would let you sleep (at night, or in a thunderstorm, in the Overworld) and you are not already in bed, walking you there if it is out of reach. It uses the bed as your own right click would, so servers need nothing installed. It does move you on its own, because it turns your view and walks you with [Baritone](https://github.com/cabaletta/baritone), which many servers' rules forbid, so check a server's rules before you use it there.

## Features

- **Bed choice**: finds the nearest bed within 24 blocks horizontally and 6 vertically, then checks its bed rule before walking to or using it, reading the rule from the integrated server in singleplayer and assuming it from the dimension type on a server
- **Bed use**: puts your view on a bed in reach in one frame and right-clicks it on the next tick, only when the crosshair is on the bed itself, as your own right click does
- **Walking**: Baritone walks you next to a bed out of reach without breaking or placing blocks or pouring water, and your own Baritone settings come back when the walk ends
- **Your Baritone tasks first**: never starts a walk while a task of yours such as `#goto`, `#goal` or `#mine` is running, never cancels one, and a Baritone command of yours takes over when the mod is putting you to bed
- **Chat control off**: turns off Baritone's `chatControl`, so a chat message that starts with a Baritone command such as "help me" goes to the server as chat while messages that start with `#` still go to Baritone
- **Staying up**: when you get out of bed or something wakes you while it is still night, the mod leaves you up until the next day in that dimension and world, also after a reconnect
- **Waiting**: waits while you sneak with anything in hand, while a screen is open, while a singleplayer game is paused and in spectator mode
- **Giving up**: tries a bed 3 times, gives up a bed Baritone cannot reach within 30 seconds, tells you once in chat and tries the next nearest bed, and after a refusal for monsters nearby it uses no other bed that night

## Requirements

- Minecraft 1.21.11
- Java 21+
- [Fabric Loader](https://fabricmc.net/use/) 0.19.2+ with [Fabric API](https://modrinth.com/mod/fabric-api) ([download the latest release](https://modrinth.com/mod/fabric-api/versions))

## Compatibility

- AutoSleep bundles the Baritone it needs, Baritone's API build (`baritone-api-fabric` 1.17.0), and Baritone's standalone jar (`baritone-standalone-fabric`) replaces the bundled one and has no API, so with that jar in the `mods` folder AutoSleep turns itself off and says so in chat
- A `baritone-api-fabric` 1.17.0 jar of your own works
- It was not tested against anti-cheat plugins

## Credits

- Generated from [ModernMinecraftModTemplate](https://github.com/brainage04/ModernMinecraftModTemplate), in its last Fabric 1.21.11 version
- Bundles [Baritone](https://github.com/cabaletta/baritone) 1.17.0 for walking to the bed, unmodified, and Baritone is under the GNU LGPL 3.0, so `NOTICE`, `COPYING.LESSER` and `COPYING`, which the mod's jar carries too, apply, and its source for this version is at <https://github.com/cabaletta/baritone/tree/v1.17.0>

## Documentation

- [Building and GameTests](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/GRADLE_RUN_TASKS.md)
- [Releases](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/RELEASE.md)
- [Modrinth publishing](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/MODRINTH.md)
- [CurseForge publishing](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/CURSEFORGE.md)
- [Behaviour](docs/BEHAVIOUR.md) - what the mod does in each situation
- [Development](docs/DEVELOPMENT.md) - the unit tests, the client GameTest steps and the recording
