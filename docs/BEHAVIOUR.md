# Behaviour

## Which beds it uses

While you are awake, the mod asks every tick whether the game would let you sleep in a bed here, and finds the nearest bed within 24 blocks horizontally and 6 vertically.
Vanilla decides that by the dimension's bed rule (the `gameplay/bed_rule` environment attribute at the bed): whether beds explode, and whether you can sleep always, never or only when it is dark outside.
Servers do not send that rule to clients, so the mod gets it like this:

- **Singleplayer, or the host of a LAN world:** it asks the game's own integrated server, so every dimension's and biome's bed rule counts, datapack and modded ones included.
- **On a server, in a vanilla dimension type** (`minecraft:...`): it uses vanilla's default rule, sleep when dark outside. The Nether and the End have no night, so beds there are never used.
- **On a server, in any other dimension type:** it never uses a bed, because that dimension's beds may explode and the client cannot tell.

On a server the mod assumes that no datapack changes the bed rule of a vanilla dimension type, of a biome or through a timeline.

## Using the bed

If you may sleep in the bed and it is in reach (vanilla's 3 blocks horizontally and 2 vertically, and your block interaction range), the mod puts your view on the bed in one frame and right-clicks it on the next tick, so the server has your new view before the click.
The mod asks the game for the crosshair target itself, so it uses the bed only when the crosshair is on the bed itself and the bed is within your block interaction range, exactly as when you right-click it yourself.
Otherwise the mod walks you next to the bed first, also when the bed is in reach behind a closed door or a wall and there is a way to it.
On a server the walk starts on the first tick the game lets you sleep. In singleplayer it starts a second later, because the mod first asks the integrated server about that bed.

## Walking to the bed

The mod finds the way with Minecraft's own mob path finder and presses the movement keys and jump for you. It looks again every second, so a changed world changes the way. The view turns with the way at up to 10 degrees a tick, and the walk follows the way even while the view still turns.
A walk opens doors that open by hand and fence gates, and leaves them open, climbs ladders, swims and steps up one block. It never breaks or places a block, and never takes a drop that would hurt you, more than 3 blocks at most.
It never walks through lava, fire, magma blocks, cactus or powder snow, and it slows down beside lava and brakes early on ice. It does not cross trapdoors, climb vines or scaffolding, or jump over gaps.

A walk starts only while you press no movement key (forward, back, left, right, jump or sneak) and ride nothing. A movement key pressed during a walk hands control back to you: the mod stops for the rest of the night and says so in chat. The next night it works again.
Moving while the mod waits out monsters at a bed does not stop it, because you may be fighting them: walk out of reach of the bed for that.
While a screen is open the walk stands still, and goes on when you close it.

## Staying up

When you get out of bed, or something wakes you, while it is still night, the mod leaves you up until the next day, also after a trip to another dimension or a reconnect to the same world. This holds only in the dimension and world where you left the bed: in another dimension where you may sleep, or on another server, the mod puts you to bed as usual.
The mod tells worlds apart by the save folder of a singleplayer world or by the server address, so two different worlds behind one address count as one world: a night the mod recorded in one can carry into the other while both are on the same day number.
Waking up in the morning works the same way until your client sees the new day, which the server sends once a second.

## When it waits or gives up

The mod waits, without turning your view, while you sneak with anything in either hand, because a right click then uses that item on the bed (placing a block on it, for example) instead of the bed.
It does nothing while a screen is open (the pause menu, your inventory, the death screen), while a singleplayer game is paused (also under the loading overlay of a resource reload) or while you are in spectator mode.

If the crosshair cannot reach the bed (a cat in the way, or a floor, a wall or an iron door that it finds no way round) or the server refuses the bed or a door right in front of it (someone else in the bed, a plugin), the mod tries that bed 3 times, tells you once in chat and leaves it alone until the next night.
A bed that the mod finds no way to, or does not reach within 30 seconds of walking (behind a door the server will not open, for example), is left alone at once, with a message too. Time with a screen open (the pause menu, for example) or with a singleplayer game paused does not count. Either way the mod then tries the next nearest bed.

Using a bed sets your respawn point there, as your own right click does, even when the server then refuses sleep. The mod picks the nearest bed within 24 blocks, which may be a bed in a village or in someone else's base, so your respawn point can move to it.
When the server refuses a bed because monsters are nearby, that bed now has your respawn point, so the mod uses no other bed in that world that night, in any dimension, also after a trip to another dimension or a reconnect. It tries that bed again every 5 seconds while you are in reach, never walks you back to it, and after 30 seconds it tells you once and stops trying it. The 30 seconds run on while a screen is open, since the world goes on behind it, but not while a singleplayer game is paused. The next day the mod uses beds as usual again.
A bed that someone breaks while you are away still counts as there: the mod cannot tell until you are near it again, so that night can go unused.
On a server whose world time never advances, the day number never changes, so the mod stops using beds in that world until you restart the game.
