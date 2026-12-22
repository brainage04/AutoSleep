# AutoSleep

AutoSleep is a client-side only Fabric mod for Minecraft 1.21.11 that puts you to sleep in the nearest bed whenever the game would let you sleep (at night, or in a thunderstorm, in the Overworld) and you are not already in bed, walking you there if it is out of reach. It uses the bed as your own right click would, so servers need nothing installed. It does move you on its own, because it turns your view and walks you, which many servers' rules forbid, so check a server's rules before you use it there.

## Features

- **Bed choice**: finds the nearest bed within 24 blocks horizontally and 6 vertically, then checks its bed rule before walking to or using it, reading the rule from the integrated server in singleplayer and assuming it from the dimension type on a server
- **Bed use**: puts your view on a bed in reach in one frame and right-clicks it on the next tick, only when the crosshair is on the bed itself, as your own right click does
- **Walking**: walks you next to a bed out of reach over stairs, ladders, one-block steps and water and through doors and fence gates, without breaking or placing blocks, walking into lava or taking a drop that hurts
- **You first**: never starts a walk while you press a movement key, and one pressed during a walk hands control back to you until the next night
- **Staying up**: when you get out of bed or something wakes you while it is still night, the mod leaves you up until the next day in that dimension and world, also after a reconnect
- **Waiting**: waits while you sneak with anything in hand, while a screen is open, while a singleplayer game is paused and in spectator mode
- **Giving up**: tries a bed 3 times, gives up a bed it cannot walk to within 30 seconds, tells you once in chat and tries the next nearest bed, and after a refusal for monsters nearby it uses no other bed that night

## Requirements

- Minecraft 1.21.11
- Java 21+
- [Fabric Loader](https://fabricmc.net/use/) 0.19.2+ with [Fabric API](https://modrinth.com/mod/fabric-api) ([download the latest release](https://modrinth.com/mod/fabric-api/versions))

## Compatibility

- It was not tested against anti-cheat plugins

## Credits

- Generated from [ModernMinecraftModTemplate](https://github.com/brainage04/ModernMinecraftModTemplate), in its last Fabric 1.21.11 version

## Documentation

- [Building and GameTests](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/GRADLE_RUN_TASKS.md)
- [Releases](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/RELEASE.md)
- [Modrinth publishing](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/MODRINTH.md)
- [CurseForge publishing](https://github.com/brainage04/MinecraftModConventions/blob/main/docs/CURSEFORGE.md)
- [Behaviour](docs/BEHAVIOUR.md) - what the mod does in each situation
- [Development](docs/DEVELOPMENT.md) - the unit tests, the client GameTest steps and the recording
