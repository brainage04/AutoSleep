package io.github.brainage04.autosleep;

import static io.github.brainage04.autosleep.ClientGameTestRecordingHud.step;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * What the player keeps control of, and what the mod does with a bed it cannot use, on a dedicated
 * server without the mod. Each step builds its own stage, far from the other tests' beds, by day,
 * and then sets midnight with time stopped.
 */
@SuppressWarnings("UnstableApiUsage")
public class SafeguardsClientGameTest implements FabricClientGameTest {
    private static final int Y = 100;
    private static final BlockPos CENTRE = new BlockPos(2000, Y, 0);

    /** The stone floor under the stage, at {@code Y - 1}. */
    private static final int FLOOR_RADIUS = 12;

    /** Cleared around the stage: the mod looks for beds 24 blocks away and 6 up or down. */
    private static final int CLEAR_RADIUS = 26;

    private static final long MORNING = 1000L;
    private static final long MIDNIGHT = 18000L;
    private static final int WATCH_TICKS = AutoSleeper.RETRY_INTERVAL_TICKS * 3;
    private static final int STAY_UP_TICKS = 200;
    private static final int SLEEP_TIMEOUT_TICKS = 400;
    private static final int STAGE_LOAD_TIMEOUT_TICKS = 600;
    private static final int MONSTER_WATCH_TICKS = AutoSleeper.RETRY_INTERVAL_TICKS * 6;

    /** A stone box to stand in for a moment, in the Nether or the second Overworld. */
    private static final BlockPos BOX_SPOT = new BlockPos(0, 100, 0);

    /** A datapack dimension of the Overworld's type, where a server lets the player sleep. */
    private static final ResourceKey<Level> SECOND_OVERWORLD =
            ResourceKey.create(
                    Registries.DIMENSION,
                    Identifier.fromNamespaceAndPath("autosleep_test", "second_overworld"));

    private static final long DAY_LENGTH = 24000L;

    private final List<String> failures = new ArrayList<>();
    private final List<BlockPos> serverBedUses = new CopyOnWriteArrayList<>();
    private final AtomicInteger clientBedUses = new AtomicInteger();
    private final List<String> serverChat = new CopyOnWriteArrayList<>();
    private final List<TranslatableContents> modMessages = new CopyOnWriteArrayList<>();
    private ClientGameTestContext context;
    private TestServerContext server;
    private TestDedicatedServerContext dedicated;
    private TestServerConnection connection;

    /** The server refuses every use of this bed, as a plugin may. */
    private volatile @Nullable BlockPos refusedBed;

    /** The server refuses every use of a door, as spawn protection or a claim plugin does. */
    private final AtomicBoolean refuseDoors = new AtomicBoolean();

    private final AtomicInteger refusedDoorUses = new AtomicInteger();

    // Read and written on the client thread only.
    private @Nullable List<BlockPos> watchedForWater;
    private boolean waterSeen;
    private float @Nullable [] sneakOnTurnFrom;

    @Override
    public void runTest(final ClientGameTestContext context) {
        this.context = context;
        UseBlockCallback.EVENT.register(
                (player, level, hand, hitResult) -> {
                    final BlockState state = level.getBlockState(hitResult.getBlockPos());
                    if (!level.isClientSide()
                            && this.refuseDoors.get()
                            && state.getBlock() instanceof DoorBlock) {
                        this.refusedDoorUses.incrementAndGet();
                        return InteractionResult.FAIL;
                    }
                    if (state.getBlock() instanceof BedBlock) {
                        if (level.isClientSide()) {
                            this.clientBedUses.incrementAndGet();
                        } else {
                            final BlockPos head = bedHead(level, hitResult.getBlockPos());
                            this.serverBedUses.add(head);
                            if (head.equals(this.refusedBed)) {
                                return InteractionResult.FAIL;
                            }
                        }
                    }
                    return InteractionResult.PASS;
                });
        ServerMessageEvents.CHAT_MESSAGE.register(
                (message, sender, params) -> this.serverChat.add(message.signedContent()));
        ClientReceiveMessageEvents.GAME.register(
                (message, overlay) -> {
                    if (message.getContents() instanceof TranslatableContents translatable
                            && translatable.getKey().startsWith(AutoSleep.MOD_ID + ".")) {
                        this.modMessages.add(translatable);
                    }
                });
        ClientTickEvents.END_CLIENT_TICK.register(this::watch);

        try (TestDedicatedServerContext dedicated =
                context.worldBuilder().createServer(GameTestServers.serverProperties())) {
            this.dedicated = dedicated;
            this.server = dedicated;
            this.connection = dedicated.connect();
            try {
                this.setUpServer();
                this.run("chat-reaches-the-server", this::chatReachesTheServer);
                this.run("stays-up-after-leaving-the-bed", this::staysUpAfterLeavingTheBed);
                this.run(
                        "stays-up-in-its-own-dimension",
                        this::sleepsInAnotherDimensionAfterStayingUp);
                this.run("stay-up-ends-the-next-day", this::staysUpUntilTheNextDayAnywhere);
                this.run("stays-up-in-its-own-world", this::sleepsInAnotherWorldAfterStayingUp);
                this.run("sneaking-with-blocks", this::waitsWhileSneakingWithBlocks);
                this.run("sneak-before-the-click", this::neverClicksWhenSneakingStartsAtTheTurn);
                this.run("bed-under-the-floor", this::givesUpABedTheCrosshairCannotReach);
                this.run("crosshair-short-of-the-bed", this::neverUsesABedTheCrosshairFallsShortOf);
                this.run("server-refuses-the-bed", this::givesUpABedTheServerRefuses);
                this.run("monsters-nearby", this::keepsToABedWithMonstersNearby);
                this.run("monster-stays", this::givesUpABedAMonsterNeverLeaves);
                this.run("monster-walk-away", this::neverWalksBackToAMonstersBed);
                this.run("monster-stop", this::stopsAtAMonstersBedOnStop);
                this.run("monster-reconnect", this::keepsToAMonstersBedAcrossAReconnect);
                this.run("monster-other-dimension", this::usesNoBedElsewhereAfterAMonstersBed);
                this.run("monster-bed-broken", this::forgetsAMonstersBedOnceItIsGone);
                this.run("bed-in-a-pit", this::neverUsesAWaterBucket);
                this.run("walk-never-arrives", this::givesUpAWalkThatNeverArrives);
                this.run(
                        "walk-switches-beds", this::keepsThePlayersSettingsWhenTheWalkSwitchesBeds);
                this.run("own-baritone-goal", this::leavesThePlayersBaritoneAlone);
                this.run("goal-from-another-mod", this::keepsAGoalAnotherModSets);
                this.run("stop-ends-the-walk", this::staysUpAfterStop);
                this.run("mine-during-the-walk", this::letsThePlayerMineDuringTheWalk);
                this.run("settings-file", this::keepsTheSettingsFileThePlayers);
                this.run("own-chat-control", this::keepsThePlayersOwnChatControl);
                this.run("screen-open", this::waitsWhileAScreenIsOpen);
                this.run("spectator", this::doesNothingInSpectatorMode);
            } finally {
                this.connection.close();
            }
        }

        // A singleplayer game pauses (Minecraft#isPaused) under the pause menu or an overlay.
        try (TestSingleplayerContext singleplayer = context.worldBuilder().create()) {
            this.server = singleplayer.getServer();
            this.setUpServer();
            this.run("walk-paused", this::keepsTheWalkThroughThePauseMenu);
            this.run("walk-paused-overlay", this::keepsTheWalkThroughAPausingOverlay);
            this.run("turn-paused-overlay", this::neverTurnsWhileAnOverlayPausesTheGame);
            this.run("monster-wait-paused", this::keepsTheMonsterWaitThroughThePauseMenu);
            this.run("stay-up-paused", this::staysUpThroughAPauseBeforeTheTimeArrives);
        }

        if (!this.failures.isEmpty()) {
            throw new AssertionError(
                    this.failures.size()
                            + " safeguard step(s) failed:\n  "
                            + String.join("\n  ", this.failures));
        }
    }

    private void setUpServer() {
        this.server.runOnServer(
                minecraftServer -> {
                    minecraftServer.setDifficulty(Difficulty.PEACEFUL, true);
                    final GameRules rules = minecraftServer.overworld().getGameRules();
                    rules.set(GameRules.ADVANCE_TIME, false, minecraftServer);
                    rules.set(GameRules.ADVANCE_WEATHER, false, minecraftServer);
                    rules.set(GameRules.SHOW_ADVANCEMENT_MESSAGES, false, minecraftServer);
                    // The monster steps summon their own: no other may spawn while they run.
                    rules.set(GameRules.SPAWN_MONSTERS, false, minecraftServer);
                });
        this.command("gamemode survival @a");
        this.command("weather clear");
    }

    /** Runs one step; a failure is recorded, the player is put back in order, and the next runs. */
    private void run(final String id, final Runnable step) {
        try {
            step.run();
            System.out.println("[SAFEGUARD] " + id + ": passed");
        } catch (AssertionError e) {
            final String where =
                    Arrays.stream(e.getStackTrace())
                            .filter(frame -> frame.getClassName().equals(this.getClass().getName()))
                            .findFirst()
                            .map(frame -> " (line " + frame.getLineNumber() + ")")
                            .orElse("");
            this.failures.add(id + ": " + e.getMessage() + where);
            System.out.println("[SAFEGUARD] " + id + ": FAILED: " + e.getMessage() + where);
            ClientGameTestRecordingHud.log("FAILED: " + e.getMessage());
        } finally {
            this.refusedBed = null;
            this.refuseDoors.set(false);
            this.context.getInput().releaseKey(options -> options.keyShift);
            this.context.setScreen(() -> null);
            this.context.runOnClient(
                    client -> {
                        client.options.keyShift.setDown(false);
                        client.setOverlay(null);
                        this.sneakOnTurnFrom = null;
                        this.watchedForWater = null;
                        TimePacketHold.reset();
                        ChunkPacketHold.reset();
                        baritone().getPathingBehavior().cancelEverything();
                    });
            this.server.runOnServer(
                    minecraftServer -> minecraftServer.setDifficulty(Difficulty.PEACEFUL, true));
            this.command("kill @e[type=minecraft:zombie]");
            this.command("gamemode survival @a");
            this.command("clear @a");
            this.day();
        }
    }

    private void chatReachesTheServer() {
        step(
                "chat-reaches-the-server",
                "Chat \"help me\", which starts with a Baritone command",
                "The server gets the message: Baritone does not take it as a command");
        this.serverChat.clear();
        // What the chat screen sends (ChatScreen#handleChatInput), and where Baritone looks for
        // its commands (MixinClientPlayNetHandler#sendChatMessage in Baritone 1.17.0).
        this.context.runOnClient(client -> client.player.connection.sendChat("help me"));
        try {
            this.context.waitFor(client -> this.serverChat.contains("help me"), 40);
        } catch (AssertionError e) {
            throw new AssertionError(
                    "Expected the server to receive the chat message \"help me\", but it got "
                            + this.serverChat);
        }
    }

    private void staysUpAfterLeavingTheBed() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "stays-up-after-leaving-the-bed",
                "Midnight, a bed in reach; the player sleeps, then leaves the bed",
                "Stays up for the rest of the night, and sleeps again the next night");
        this.night();
        this.leaveTheBed(bed);
        this.assertStaysUp("in the " + STAY_UP_TICKS / 20 + " s after leaving the bed");
        ClientGameTestRecordingHud.log("Stayed up for " + STAY_UP_TICKS / 20 + " s");
        this.visitTheNether();
        // The Overworld's time reaches the client 5 ticks after the level, as it can over a
        // network: until then the client sees day time 0, a morning.
        this.context.runOnClient(client -> TimePacketHold.armForNextLevel(client.level, 5));
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.standAt(CENTRE, 180.0F);
        this.assertStaysUp("after a trip to the Nether and back the same night");
        this.reconnect();
        this.assertStaysUp("after a reconnect the same night");
        ClientGameTestRecordingHud.log("Still up after the Nether and a reconnect");
        this.day();
        this.night();
        this.fallAsleepIn(bed, AutoSleeper.RETRY_INTERVAL_TICKS * 2);
        ClientGameTestRecordingHud.log("Asleep again the next night");
    }

    private void sleepsInAnotherDimensionAfterStayingUp() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "stays-up-in-its-own-dimension",
                "Midnight; the player leaves the bed, then goes to another dimension of the"
                        + " Overworld's type, with a bed in reach",
                "Sleeps there: staying up holds only in the dimension where the player left the"
                        + " bed");
        this.night();
        this.leaveTheBed(bed);
        this.assertStaysUp("after leaving the bed");
        final BlockPos otherBed = this.standInABox(SECOND_OVERWORLD, true);
        this.fallAsleepIn(otherBed, SLEEP_TIMEOUT_TICKS);
    }

    private void staysUpUntilTheNextDayAnywhere() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "stay-up-ends-the-next-day",
                "Midnight; the player leaves the bed, the next day and the next night pass while"
                        + " they are in the Nether, then they come back",
                "Sleeps in the bed: the new day in the Nether ended staying up");
        this.night();
        this.leaveTheBed(bed);
        this.assertStaysUp("after leaving the bed");
        this.visitTheNether();
        this.command("time set " + (MORNING + DAY_LENGTH));
        this.context.waitFor(client -> client.level.getDayTime() == MORNING + DAY_LENGTH, 100);
        this.context.waitTicks(5);
        this.command("time set " + (MIDNIGHT + DAY_LENGTH));
        this.context.waitFor(client -> client.level.getDayTime() == MIDNIGHT + DAY_LENGTH, 100);
        this.standAt(CENTRE, 180.0F);
        this.fallAsleepIn(bed, SLEEP_TIMEOUT_TICKS);
    }

    private void sleepsInAnotherWorldAfterStayingUp() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "stays-up-in-its-own-world",
                "Midnight; the player leaves the bed, then joins the server under another address,"
                        + " which the mod takes for another world",
                "Sleeps there: staying up holds only in the world where the player left the bed");
        this.night();
        this.leaveTheBed(bed);
        this.assertStaysUp("after leaving the bed");
        this.connection.close();
        final int port =
                this.dedicated.computeOnServer(minecraftServer -> minecraftServer.getPort());
        try {
            this.joinAs("127.0.0.1:" + port);
            this.fallAsleepIn(bed, SLEEP_TIMEOUT_TICKS);
        } finally {
            this.leaveTheServer();
            this.connection = this.dedicated.connect();
        }
    }

    private void waitsWhileSneakingWithBlocks() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        this.command("item replace entity @a hotbar.0 with minecraft:oak_planks 64");
        this.context.getInput().holdKey(options -> options.keyShift);
        this.context.waitFor(client -> client.player.isShiftKeyDown(), 20);
        step(
                "sneaking-with-blocks",
                "Midnight, a bed in reach; the player sneaks with planks in hand",
                "Does nothing while the player sneaks, then sleeps once they stop");
        final float[] view = this.view();
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.night();
        this.context.waitTicks(WATCH_TICKS);
        this.assertNoBedUse("while sneaking with planks");
        this.assertViewStill(view, "while sneaking with planks");
        this.assertNothingPlacedOn(bed, "while sneaking");
        this.context.getInput().releaseKey(options -> options.keyShift);
        this.fallAsleepIn(bed, AutoSleeper.RETRY_INTERVAL_TICKS * 3);
    }

    private void givesUpABedTheCrosshairCannotReach() {
        this.day();
        this.buildStage();
        // Under the floor the player stands on: in vanilla reach, but the floor is in the way.
        final BlockPos underTheFloor = CENTRE.offset(0, -2, 0);
        final BlockPos open = CENTRE.offset(0, 0, 8);
        this.placeBed(underTheFloor);
        this.placeBed(open);
        this.standAt(CENTRE, 180.0F);
        step(
                "bed-under-the-floor",
                "Midnight, the nearest bed under the floor, an open bed 8 blocks away",
                "Tries the bed under the floor "
                        + AutoSleeper.TRIES_PER_BED
                        + " times, says so once, then sleeps in the open bed");
        this.modMessages.clear();
        this.serverBedUses.clear();
        this.night();
        this.fallAsleepIn(open, SLEEP_TIMEOUT_TICKS);
        this.assertToldOnce(AutoSleeper.BED_UNUSABLE_MESSAGE, underTheFloor);
        if (this.serverBedUses.contains(underTheFloor)) {
            throw new AssertionError("Expected no use of the bed under the floor.");
        }
        ClientGameTestRecordingHud.log("Left the bed under the floor, asleep in the open bed");
    }

    private void neverUsesABedTheCrosshairFallsShortOf() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE;
        this.placeBed(bed);
        // Feet 2 blocks above the bed and (3, 2.5) away from its head: in the mod's reach, but the
        // block interaction range (4.5) ends above the bed, inside the bed's block. The game's pick
        // then returns a miss that carries the bed's position (BlockGetter.java:85).
        this.server.runOnServer(
                minecraftServer -> {
                    final ServerLevel level = minecraftServer.overworld();
                    level.setBlockAndUpdate(bed.offset(3, 1, 2), Blocks.STONE.defaultBlockState());
                    level.setBlockAndUpdate(bed.offset(3, 1, 3), Blocks.STONE.defaultBlockState());
                });
        final Vec3 feet = new Vec3(bed.getX() + 3.5D, Y + 2.0D, bed.getZ() + 3.0D);
        this.teleport(feet, 0.0F);
        final String geometry =
                this.context.computeOnClient(
                        client -> {
                            final Vec3 centre = Vec3.atCenterOf(bed);
                            final double toCentre =
                                    client.player.getEyePosition().distanceTo(centre);
                            final boolean inReach = AutoSleeper.inReach(client.player, bed);
                            return inReach && toCentre > client.player.blockInteractionRange()
                                    ? null
                                    : "in reach " + inReach + ", eye to centre " + toCentre;
                        });
        if (geometry != null) {
            throw new AssertionError("The stage does not set up a short pick: " + geometry);
        }
        step(
                "crosshair-short-of-the-bed",
                "Midnight, a bed in reach whose centre is beyond the interaction range",
                "Never uses it: the pick ends short of the bed; after "
                        + AutoSleeper.TRIES_PER_BED
                        + " tries it leaves the view alone");
        this.modMessages.clear();
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.night();
        this.context.waitTicks(WATCH_TICKS);
        if (this.clientBedUses.get() != 0 || !this.serverBedUses.isEmpty()) {
            throw new AssertionError(
                    "Expected no bed use with the crosshair short of the bed, but the client sent "
                            + this.clientBedUses.get()
                            + " and the server saw "
                            + this.serverBedUses.size());
        }
        this.assertToldOnce(AutoSleeper.BED_UNUSABLE_MESSAGE, bed);
        // Given up: the view the player turns to now stays there.
        this.context.runOnClient(
                client -> {
                    client.player.setYRot(90.0F);
                    client.player.setXRot(0.0F);
                });
        final float[] away = this.view();
        this.context.waitTicks(WATCH_TICKS);
        this.assertViewStill(away, "after the bed was given up");
    }

    private void neverUsesAWaterBucket() {
        this.day();
        this.buildStage();
        // A shaft 6 blocks deep, 2x2, with a bed at its bottom: only a water-bucket fall gets
        // there. The open bed is farther away.
        final BlockPos pitBed = CENTRE.offset(-1, -6, 3);
        final BlockPos open = CENTRE.offset(9, 0, 0);
        final List<BlockPos> shaft = new ArrayList<>();
        this.server.runOnServer(
                minecraftServer -> {
                    final ServerLevel level = minecraftServer.overworld();
                    for (BlockPos pos :
                            BlockPos.betweenClosed(
                                    CENTRE.offset(-3, -7, 0), CENTRE.offset(2, -1, 5))) {
                        level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                    for (BlockPos pos :
                            BlockPos.betweenClosed(
                                    CENTRE.offset(-1, -6, 2), CENTRE.offset(0, -1, 3))) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                });
        for (BlockPos pos :
                BlockPos.betweenClosed(CENTRE.offset(-1, -6, 2), CENTRE.offset(0, 0, 3))) {
            shaft.add(pos.immutable());
        }
        this.placeBed(pitBed);
        this.placeBed(open);
        this.standAt(CENTRE, 0.0F);
        this.command("item replace entity @a hotbar.0 with minecraft:water_bucket");
        this.context.waitFor(client -> !client.player.getMainHandItem().isEmpty(), 20);
        step(
                "bed-in-a-pit",
                "Midnight, the nearest bed 6 blocks down a shaft, a water bucket in hand",
                "Never falls in with the bucket: says the bed is out of reach, sleeps in the open bed");
        this.modMessages.clear();
        this.context.runOnClient(
                client -> {
                    this.watchedForWater = shaft;
                    this.waterSeen = false;
                });
        this.night();
        this.fallAsleepIn(open, SLEEP_TIMEOUT_TICKS);
        final boolean water = this.context.computeOnClient(client -> this.waterSeen);
        if (water) {
            throw new AssertionError("Expected no water in the shaft, but Baritone placed some.");
        }
        final float health = this.context.computeOnClient(client -> client.player.getHealth());
        final float maxHealth =
                this.context.computeOnClient(client -> client.player.getMaxHealth());
        if (health < maxHealth) {
            throw new AssertionError("Expected full health, but the player has " + health + ".");
        }
        this.assertToldOnce(AutoSleeper.BED_UNREACHABLE_MESSAGE, pitBed);
    }

    private void leavesThePlayersBaritoneAlone() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 7);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "own-baritone-goal",
                "The player's own Baritone goal set by day, then nightfall",
                "Keeps the player's goal and settings, and changes the settings only for its own walk");
        this.assertSettings(true, "by day, before any walk");
        final BlockPos goalPos = CENTRE.offset(-8, 0, 0);
        final Goal playersGoal =
                this.context.computeOnClient(
                        client -> {
                            baritone()
                                    .getCommandManager()
                                    .execute(
                                            "goal "
                                                    + goalPos.getX()
                                                    + " "
                                                    + goalPos.getY()
                                                    + " "
                                                    + goalPos.getZ());
                            return baritone().getCustomGoalProcess().getGoal();
                        });
        if (playersGoal == null) {
            throw new AssertionError("Baritone's goal command set no goal.");
        }
        this.night();
        this.context.waitTicks(WATCH_TICKS);
        this.assertGoal(playersGoal, "at night");
        this.day();
        this.context.waitTicks(5);
        this.assertGoal(playersGoal, "at daybreak");
        this.context.runOnClient(client -> baritone().getCommandManager().execute("stop"));
        this.context.waitFor(client -> baritone().getCustomGoalProcess().getGoal() == null, 20);

        this.night();
        this.context.waitFor(client -> baritone().getCustomGoalProcess().isActive(), 10);
        this.assertSettings(false, "during AutoSleep's walk");
        this.fallAsleepIn(bed, SLEEP_TIMEOUT_TICKS);
        this.assertSettings(true, "after AutoSleep's walk ended in bed");
    }

    private void waitsWhileAScreenIsOpen() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        this.context.setScreen(() -> new InventoryScreen(Minecraft.getInstance().player));
        step(
                "screen-open",
                "Midnight, a bed in reach, the inventory open",
                "Does nothing while the inventory is open, then sleeps once it is closed");
        final float[] view = this.view();
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.night();
        this.context.waitTicks(WATCH_TICKS);
        this.assertNoBedUse("while the inventory is open");
        this.assertViewStill(view, "while the inventory is open");
        this.context.setScreen(() -> null);
        this.fallAsleepIn(bed, AutoSleeper.RETRY_INTERVAL_TICKS * 3);
    }

    private void doesNothingInSpectatorMode() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.command("gamemode spectator @a");
        this.context.waitFor(client -> client.player.isSpectator(), 40);
        this.standAt(CENTRE, 180.0F);
        step(
                "spectator",
                "Midnight, a bed in reach, the player in spectator mode",
                "Does nothing in spectator mode, then sleeps once back in survival");
        final float[] view = this.view();
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.night();
        this.context.waitTicks(WATCH_TICKS);
        this.assertNoBedUse("in spectator mode");
        this.assertViewStill(view, "in spectator mode");
        this.command("gamemode survival @a");
        this.fallAsleepIn(bed, AutoSleeper.RETRY_INTERVAL_TICKS * 3);
    }

    private void neverClicksWhenSneakingStartsAtTheTurn() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        this.command("item replace entity @a hotbar.0 with minecraft:oak_planks 64");
        this.context.waitFor(client -> !client.player.getMainHandItem().isEmpty(), 20);
        step(
                "sneak-before-the-click",
                "Midnight, a bed in reach, planks in hand; the player starts sneaking on the tick"
                        + " the view turns to the bed",
                "No click on the next tick or while sneaking, nothing placed on the bed; sleeps"
                        + " once they stop");
        final float[] view = this.view();
        this.context.runOnClient(client -> this.sneakOnTurnFrom = view);
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.night();
        this.context.waitFor(
                client -> this.sneakOnTurnFrom == null, AutoSleeper.RETRY_INTERVAL_TICKS);
        this.context.waitTicks(WATCH_TICKS);
        this.assertNoBedUse("after sneaking started on the tick of the turn");
        this.assertNothingPlacedOn(bed, "after sneaking started on the tick of the turn");
        this.context.runOnClient(client -> client.options.keyShift.setDown(false));
        this.fallAsleepIn(bed, AutoSleeper.RETRY_INTERVAL_TICKS * 3);
    }

    private void givesUpABedTheServerRefuses() {
        this.day();
        this.buildStage();
        final BlockPos refused = CENTRE.offset(0, 0, 3);
        final BlockPos other = CENTRE.offset(0, 0, -8);
        this.placeBed(refused);
        this.placeBed(other);
        this.standAt(CENTRE, 180.0F);
        step(
                "server-refuses-the-bed",
                "Midnight, a bed in reach the server refuses, another bed 8 blocks away",
                "Uses the refused bed "
                        + AutoSleeper.TRIES_PER_BED
                        + " times, says so once, then sleeps in the other bed");
        this.modMessages.clear();
        this.serverBedUses.clear();
        this.refusedBed = refused;
        this.night();
        this.fallAsleepIn(other, SLEEP_TIMEOUT_TICKS);
        final long uses = this.serverBedUses.stream().filter(refused::equals).count();
        if (uses != AutoSleeper.TRIES_PER_BED) {
            throw new AssertionError(
                    "Expected "
                            + AutoSleeper.TRIES_PER_BED
                            + " uses of the refused bed, but the server saw "
                            + uses);
        }
        this.assertToldOnce(AutoSleeper.BED_UNUSABLE_MESSAGE, refused);
    }

    /** The near bed (in reach) with a monster beside it, and a far bed 11 blocks away. */
    private record MonsterStage(BlockPos near, BlockPos far) {}

    private MonsterStage buildMonsterStage() {
        this.day();
        this.buildStage();
        final MonsterStage stage =
                new MonsterStage(CENTRE.offset(0, 0, 3), CENTRE.offset(0, 0, -11));
        this.placeBed(stage.near());
        this.placeBed(stage.far());
        this.standAt(CENTRE, 180.0F);
        // Within the 8 x 5 x 8 blocks around the near bed that ServerPlayer#startSleepInBed checks
        // (ServerPlayer.java:1203-1214 in 1.21.11), far from the other bed.
        final Vec3 monster = Vec3.atBottomCenterOf(CENTRE.offset(3, 0, 6));
        this.server.runOnServer(
                minecraftServer -> minecraftServer.setDifficulty(Difficulty.EASY, true));
        this.command(
                "summon minecraft:zombie "
                        + monster.x
                        + " "
                        + monster.y
                        + " "
                        + monster.z
                        + " {NoAI:1b,PersistenceRequired:1b,Silent:1b}");
        this.context.waitFor(
                client ->
                        !client.level
                                .getEntitiesOfClass(
                                        Zombie.class, new AABB(stage.near()).inflate(8.0D))
                                .isEmpty(),
                100);
        this.modMessages.clear();
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        return stage;
    }

    /** Night falls; waits for the first use of the near bed, which the server refuses. */
    private void waitForTheFirstRefusal(final MonsterStage stage) {
        this.night();
        this.context.waitFor(client -> this.serverBedUses.contains(stage.near()), 100);
        this.context.waitTicks(5);
    }

    private void keepsToABedWithMonstersNearby() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monsters-nearby",
                "Midnight, a bed in reach with a monster beside it, another bed 11 blocks away",
                "Tries the first bed, which has the respawn point now, every "
                        + AutoSleeper.NOT_SAFE_RETRY_TICKS / 20
                        + " s and never the other; sleeps once the monster is gone");
        this.waitForTheFirstRefusal(stage);
        this.serverBedUses.clear();
        final int watch = AutoSleeper.NOT_SAFE_RETRY_TICKS * 2 + 10;
        this.context.waitTicks(watch);
        final long nearUses = this.serverBedUses.stream().filter(stage.near()::equals).count();
        if (nearUses < 1
                || nearUses > 2
                || this.serverBedUses.contains(stage.far())
                || !this.modMessages.isEmpty()) {
            throw new AssertionError(
                    "Expected the bed with the monster beside it tried once or twice in "
                            + watch
                            + " ticks, the other bed never and no message, but the server saw "
                            + this.serverBedUses
                            + " and the mod said "
                            + this.modMessages.stream().map(TranslatableContents::getKey).toList());
        }
        this.command("kill @e[type=minecraft:zombie]");
        this.fallAsleepIn(stage.near(), SLEEP_TIMEOUT_TICKS);
    }

    private void givesUpABedAMonsterNeverLeaves() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monster-stays",
                "Midnight, a bed in reach with a monster beside it that never leaves; the player"
                        + " has the inventory open after the first refusal",
                "Gives the bed up after "
                        + AutoSleeper.NOT_SAFE_GIVE_UP_TICKS / 20
                        + " s, open inventory included, says so once, uses no other bed");
        this.waitForTheFirstRefusal(stage);
        // On a server the world runs behind a screen, so the monster could have left.
        this.context.setScreen(() -> new InventoryScreen(Minecraft.getInstance().player));
        this.context.waitTicks(AutoSleeper.NOT_SAFE_GIVE_UP_TICKS + 20);
        this.context.setScreen(() -> null);
        this.assertToldOnce(AutoSleeper.BED_NOT_SAFE_MESSAGE, stage.near());
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.context.waitTicks(AutoSleeper.NOT_SAFE_RETRY_TICKS * 2);
        this.assertNoBedUse("after the bed was given up");
    }

    private void neverWalksBackToAMonstersBed() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monster-walk-away",
                "Midnight, a bed in reach with a monster beside it; after the first refusal the"
                        + " player moves 11 blocks away",
                "Never walks the player back to that bed, and uses no other");
        this.waitForTheFirstRefusal(stage);
        final BlockPos away = CENTRE.offset(-6, 0, -6);
        this.standAt(away, 180.0F);
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.context.waitTicks(AutoSleeper.NOT_SAFE_RETRY_TICKS * 2);
        final boolean walking =
                this.context.computeOnClient(
                        client -> baritone().getCustomGoalProcess().isActive());
        final BlockPos at = this.context.computeOnClient(client -> client.player.blockPosition());
        if (walking || !at.equals(away)) {
            throw new AssertionError(
                    "Expected the player left where they moved to, at "
                            + away.toShortString()
                            + ", but they are at "
                            + at.toShortString()
                            + (walking ? " and Baritone walks" : ""));
        }
        this.assertNoBedUse("after the player moved away");
    }

    private void stopsAtAMonstersBedOnStop() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monster-stop",
                "Midnight, a bed in reach with a monster beside it; after the first refusal the"
                        + " player types #stop, then #help",
                "Stops for the night, says so once");
        this.waitForTheFirstRefusal(stage);
        this.playerCommand("#stop");
        this.playerCommand("#help");
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.context.waitTicks(AutoSleeper.NOT_SAFE_RETRY_TICKS * 2);
        this.assertNoBedUse("after #stop");
        this.assertToldOnce(AutoSleeper.STOPPED_MESSAGE);
    }

    private void keepsToAMonstersBedAcrossAReconnect() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monster-reconnect",
                "Midnight, a bed in reach with a monster beside it; after the first refusal the"
                        + " player moves 5 blocks from the other bed, reconnects (the first bed's"
                        + " chunk arriving 3 s after the rest), then goes to the Nether and back",
                "Uses no other bed that night, and the other bed the next night");
        this.waitForTheFirstRefusal(stage);
        final BlockPos nearTheOther = CENTRE.offset(0, 0, -6);
        this.standAt(nearTheOther, 180.0F);
        // Until that chunk arrives, the client reads air where the first bed is.
        this.context.runOnClient(
                client ->
                        ChunkPacketHold.armForNextLevel(
                                client.level, new ChunkPos(stage.near()), 60));
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.reconnect();
        this.assertStaysUp("after a reconnect");
        this.visitTheNether();
        this.standAt(nearTheOther, 180.0F);
        this.assertStaysUp("after a trip to the Nether and back");
        ClientGameTestRecordingHud.log("No other bed after a reconnect and the Nether");
        this.day();
        this.night();
        this.fallAsleepIn(stage.far(), SLEEP_TIMEOUT_TICKS);
    }

    private void usesNoBedElsewhereAfterAMonstersBed() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monster-other-dimension",
                "Midnight, a bed in reach with a monster beside it; after the first refusal the"
                        + " player goes to another dimension of the Overworld's type, with a bed in"
                        + " reach",
                "Uses no bed there: the first bed has the respawn point");
        this.waitForTheFirstRefusal(stage);
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.standInABox(SECOND_OVERWORLD, true);
        this.assertStaysUp("in the other dimension");
    }

    private void forgetsAMonstersBedOnceItIsGone() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monster-bed-broken",
                "Midnight, a bed in reach with a monster beside it; after the first refusal that"
                        + " bed is broken",
                "Sleeps in the other bed");
        this.waitForTheFirstRefusal(stage);
        this.server.runOnServer(
                minecraftServer -> {
                    final ServerLevel level = minecraftServer.overworld();
                    level.setBlock(stage.near(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    level.setBlock(
                            stage.near().relative(Direction.NORTH),
                            Blocks.AIR.defaultBlockState(),
                            Block.UPDATE_ALL);
                });
        this.fallAsleepIn(stage.far(), SLEEP_TIMEOUT_TICKS);
    }

    private void givesUpAWalkThatNeverArrives() {
        this.day();
        this.buildStage();
        // A closed stone room whose oak door the server refuses to open, as spawn protection or a
        // claim plugin does: Baritone has a path, but the walk never arrives.
        final BlockPos door = CENTRE;
        final BlockPos roomBed = CENTRE.offset(0, 0, 6);
        final BlockPos open = CENTRE.offset(12, 0, -6);
        this.server.runOnServer(
                minecraftServer -> {
                    final ServerLevel level = minecraftServer.overworld();
                    for (BlockPos pos :
                            BlockPos.betweenClosed(
                                    CENTRE.offset(-3, 0, 0), CENTRE.offset(3, 3, 8))) {
                        final int dx = pos.getX() - CENTRE.getX();
                        final int dz = pos.getZ() - CENTRE.getZ();
                        if (Math.abs(dx) == 3 || dz == 0 || dz == 8 || pos.getY() == Y + 3) {
                            level.setBlock(
                                    pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                        }
                    }
                    final BlockState doorState =
                            Blocks.OAK_DOOR
                                    .defaultBlockState()
                                    .setValue(DoorBlock.FACING, Direction.NORTH);
                    level.setBlock(
                            door,
                            doorState.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER),
                            Block.UPDATE_CLIENTS);
                    level.setBlock(
                            door.above(),
                            doorState.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
                            Block.UPDATE_CLIENTS);
                });
        this.placeBed(roomBed);
        this.placeBed(open);
        this.standAt(CENTRE.offset(0, 0, -6), 180.0F);
        this.context.waitFor(
                client -> client.level.getBlockState(door).getBlock() instanceof DoorBlock, 100);
        step(
                "walk-never-arrives",
                "Midnight, the nearest bed in a room whose door the server keeps shut, an open bed"
                        + " farther away",
                "Gives the room bed up after "
                        + AutoSleeper.WALK_DEADLINE_TICKS / 20
                        + " s, says so once, then sleeps in the open bed");
        this.modMessages.clear();
        this.refusedDoorUses.set(0);
        this.refuseDoors.set(true);
        this.night();
        this.fallAsleepIn(open, AutoSleeper.WALK_DEADLINE_TICKS + SLEEP_TIMEOUT_TICKS);
        if (this.refusedDoorUses.get() == 0) {
            throw new AssertionError("Expected the server to refuse the door at least once.");
        }
        this.assertToldOnce(AutoSleeper.BED_UNREACHABLE_MESSAGE, roomBed);
    }

    private void keepsThePlayersSettingsWhenTheWalkSwitchesBeds() {
        this.day();
        this.buildStage();
        final BlockPos far = CENTRE.offset(0, 0, 12);
        // Beside the path to the far bed, never in reach of it: the walk has to switch.
        final BlockPos near = CENTRE.offset(4, 0, 6);
        this.placeBed(far);
        this.standAt(CENTRE, 180.0F);
        step(
                "walk-switches-beds",
                "Midnight, a bed 12 blocks away; once the walk starts, a nearer bed appears beside"
                        + " the path",
                "Walks to the nearer bed and gives the player's own Baritone settings back once"
                        + " asleep in it");
        this.assertSettings(true, "by day");
        this.night();
        this.waitForTheWalk();
        this.placeBed(near);
        this.fallAsleepIn(near, SLEEP_TIMEOUT_TICKS);
        this.assertSettings(true, "after the walk switched beds and ended in bed");
    }

    private void keepsAGoalAnotherModSets() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 10);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "goal-from-another-mod",
                "Midnight; during the mod's walk another mod sends Baritone elsewhere through its API",
                "Leaves that walk alone: the player arrives there");
        this.night();
        this.waitForTheWalk();
        final BlockPos elsewhere = CENTRE.offset(-8, 0, 0);
        this.context.runOnClient(
                client ->
                        baritone().getCustomGoalProcess().setGoalAndPath(new GoalBlock(elsewhere)));
        try {
            this.context.waitFor(
                    client -> client.player.blockPosition().equals(elsewhere), SLEEP_TIMEOUT_TICKS);
        } catch (AssertionError e) {
            final BlockPos at =
                    this.context.computeOnClient(client -> client.player.blockPosition());
            final Goal goal =
                    this.context.computeOnClient(
                            client -> baritone().getCustomGoalProcess().getGoal());
            throw new AssertionError(
                    "Expected the other mod's walk to reach "
                            + elsewhere.toShortString()
                            + ", but the player is at "
                            + at.toShortString()
                            + " and Baritone's goal is "
                            + goal);
        }
    }

    private void staysUpAfterStop() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 8);
        final BlockPos other = CENTRE.offset(0, 0, -12);
        this.placeBed(bed);
        this.placeBed(other);
        this.standAt(CENTRE, 180.0F);
        step(
                "stop-ends-the-walk",
                "Midnight, two beds out of reach; the player types #stop during the walk to the"
                        + " nearer one",
                "Stops, says so once, gives the player's settings back, uses no bed for the rest of"
                        + " the night, and sleeps the next night");
        this.modMessages.clear();
        this.night();
        this.waitForTheWalk();
        this.playerCommand("#stop");
        this.assertSettings(true, "after #stop");
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.context.waitTicks(WATCH_TICKS * 3);
        final boolean walking =
                this.context.computeOnClient(
                        client -> baritone().getCustomGoalProcess().isActive());
        if (walking) {
            throw new AssertionError("Expected no walk after #stop, but Baritone walks again.");
        }
        this.assertNoBedUse("after #stop");
        this.assertToldOnce(AutoSleeper.STOPPED_MESSAGE);
        this.day();
        this.standAt(CENTRE, 180.0F);
        this.night();
        this.fallAsleepIn(bed, SLEEP_TIMEOUT_TICKS);
    }

    private void letsThePlayerMineDuringTheWalk() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 10);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "mine-during-the-walk",
                "Midnight; during the mod's walk the player types #mine stone",
                "Baritone mines with the player's own settings: the mod's walk ends first");
        this.night();
        this.waitForTheWalk();
        this.playerCommand("#mine stone");
        final boolean mining =
                this.context.computeOnClient(client -> baritone().getMineProcess().isActive());
        if (!mining) {
            throw new AssertionError("Expected Baritone to mine, but it refused #mine.");
        }
        this.assertSettings(true, "while the player's #mine runs");
    }

    /**
     * Reads {@code baritone/settings.txt} from disk: the player's own values only, whatever the
     * mod's walk was doing when Baritone saved it. Closing the game mid-walk cannot be a step (the
     * test runs inside that game); Baritone writes the file only from {@code #set}
     * (SetCommand.java:58,131,205 in Baritone 1.17.0), so a closed game leaves the last save.
     */
    private void keepsTheSettingsFileThePlayers() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 8);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "settings-file",
                "The player saves a Baritone setting by day; then a walk, a #set during a walk, a"
                        + " reconnect and a trip to the Nether during walks",
                "baritone/settings.txt only ever holds the player's own values");
        this.playerCommand("#set chatDebug true");
        final String saved = this.settingsFile();
        if (!saved.lines().toList().contains("chatDebug true")) {
            throw new AssertionError(
                    "Expected the player's #set saved, but the file is:\n" + saved);
        }
        assertNoForcedValues(saved, "after the player's own #set by day");

        this.night();
        this.fallAsleepIn(bed, SLEEP_TIMEOUT_TICKS);
        this.assertSettingsFile(saved, "after a walk to bed");

        this.day();
        this.standAt(CENTRE, 180.0F);
        this.night();
        this.waitForTheWalk();
        this.playerCommand("#set chatDebug false");
        final String afterSet = this.settingsFile();
        assertNoForcedValues(afterSet, "after a #set during a walk");
        this.assertSettingsFile(
                saved.replace("chatDebug true\n", ""),
                "after #set chatDebug false during a walk (only that line gone)");

        this.day();
        this.standAt(CENTRE, 180.0F);
        this.night();
        this.waitForTheWalk();
        this.reconnect();
        this.playerCommand("#set chatDebug true");
        this.assertSettingsFile(saved, "after a reconnect during a walk, then #set chatDebug true");

        this.day();
        this.standAt(CENTRE, 180.0F);
        this.night();
        this.waitForTheWalk();
        this.visitTheNether();
        this.standAt(CENTRE, 180.0F);
        this.playerCommand("#set chatDebug false");
        this.assertSettingsFile(
                afterSet, "after a trip to the Nether during a walk, then #set chatDebug false");

        // Aliases run their target command through the command manager (CommandAlias.java:46-48
        // in Baritone 1.17.0), so the wrapped target runs inside the wrapped alias.
        this.day();
        this.playerCommand("#modified");
        this.playerCommand("#set chatDebug true");
        this.assertSettingsFile(saved, "after #modified, then #set chatDebug true");
        this.playerCommand("#reset all");
        assertNoForcedValues(this.settingsFile(), "after #reset all");
        this.playerCommand("#set chatDebug true");
        final List<String> afterReset = this.settingsFile().lines().toList();
        if (!afterReset.equals(List.of("chatDebug true"))) {
            throw new AssertionError(
                    "Expected baritone/settings.txt after #reset all, then #set chatDebug true, to"
                            + " hold only chatDebug true, but it reads "
                            + afterReset);
        }
    }

    private void keepsThePlayersOwnChatControl() {
        step(
                "own-chat-control",
                "By day the player turns Baritone's chatControl off with #set, then sets another"
                        + " setting",
                "baritone/settings.txt keeps the player's chatControl false");
        this.playerCommand("#set chatControl false");
        this.playerCommand("#set chatDebug false");
        final List<String> lines = this.settingsFile().lines().toList();
        this.playerCommand("#set chatControl true");
        if (!lines.contains("chatControl false")) {
            throw new AssertionError(
                    "Expected the player's chatControl false kept in baritone/settings.txt, but it"
                            + " reads "
                            + lines);
        }
    }

    private void keepsTheWalkThroughThePauseMenu() {
        this.walksOnAfterAPause("walk-paused", "the pause menu is open", false);
    }

    private void keepsTheWalkThroughAPausingOverlay() {
        this.walksOnAfterAPause(
                "walk-paused-overlay",
                "the game is paused under an overlay with no screen, as while resource packs"
                        + " reload,",
                true);
    }

    private void walksOnAfterAPause(final String id, final String pause, final boolean overlay) {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 10);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                id,
                "Singleplayer, midnight, a bed out of reach; "
                        + pause
                        + " for "
                        + (AutoSleeper.WALK_DEADLINE_TICKS + 20) / 20
                        + " s during the walk",
                "Goes on with the walk once the game runs again, and sleeps in that bed");
        this.modMessages.clear();
        this.night();
        this.waitForTheWalk();
        this.pause(overlay);
        this.context.waitTicks(AutoSleeper.WALK_DEADLINE_TICKS + 20);
        this.unpause();
        this.fallAsleepIn(bed, SLEEP_TIMEOUT_TICKS);
        this.assertNoMessage();
    }

    private void neverTurnsWhileAnOverlayPausesTheGame() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        // A pillar top 8 blocks above the floor: the bed is beyond the search's 6 blocks down.
        final BlockPos pillar = CENTRE.offset(0, 7, 0);
        this.server.runOnServer(
                minecraftServer ->
                        minecraftServer
                                .overworld()
                                .setBlockAndUpdate(pillar, Blocks.STONE.defaultBlockState()));
        this.standAt(pillar.above(), 180.0F);
        step(
                "turn-paused-overlay",
                "Singleplayer, midnight, a bed out of the search range; the game is paused under an"
                        + " overlay with no screen, and the player is moved into reach of the bed",
                "No turn and no use while the game is paused, then sleeps");
        this.night();
        this.pause(true);
        this.standAt(CENTRE, 180.0F);
        this.server.runOnServer(
                minecraftServer ->
                        minecraftServer
                                .overworld()
                                .setBlockAndUpdate(pillar, Blocks.AIR.defaultBlockState()));
        final float[] view = this.view();
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        this.context.waitTicks(WATCH_TICKS);
        this.assertNoBedUse("while the game is paused");
        this.assertViewStill(view, "while the game is paused");
        this.unpause();
        this.fallAsleepIn(bed, AutoSleeper.RETRY_INTERVAL_TICKS * 3);
    }

    private void keepsTheMonsterWaitThroughThePauseMenu() {
        final MonsterStage stage = this.buildMonsterStage();
        step(
                "monster-wait-paused",
                "Singleplayer, midnight, a bed in reach with a monster beside it; after the first"
                        + " refusal the pause menu is open for "
                        + (AutoSleeper.NOT_SAFE_GIVE_UP_TICKS + 20) / 20
                        + " s, then the monster is gone",
                "No message, and sleeps in that bed");
        this.waitForTheFirstRefusal(stage);
        this.pause(false);
        this.context.waitTicks(AutoSleeper.NOT_SAFE_GIVE_UP_TICKS + 20);
        this.unpause();
        this.command("kill @e[type=minecraft:zombie]");
        this.fallAsleepIn(stage.near(), SLEEP_TIMEOUT_TICKS);
        this.assertNoMessage();
    }

    private void staysUpThroughAPauseBeforeTheTimeArrives() {
        this.day();
        this.buildStage();
        final BlockPos bed = CENTRE.offset(0, 0, 3);
        this.placeBed(bed);
        this.standAt(CENTRE, 180.0F);
        step(
                "stay-up-paused",
                "Singleplayer, midnight; the player leaves the bed, goes to the Nether and back,"
                        + " and the pause menu opens as the Overworld loads, before its time arrives",
                "Stays up: the paused seconds are no wait for the server's time");
        this.night();
        this.leaveTheBed(bed);
        this.visitTheNether();
        // The Overworld's time arrives after half the wait the mod gives it, counting only ticks
        // in which the game runs.
        this.context.runOnClient(
                client ->
                        TimePacketHold.armForNextLevel(
                                client.level, AutoSleeper.TIME_SYNC_TICKS / 2));
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
        final Vec3 feet = Vec3.atBottomCenterOf(CENTRE);
        this.command("tp @a " + feet.x + " " + feet.y + " " + feet.z + " 180 10");
        this.context.waitFor(
                client -> client.level.dimension() == Level.OVERWORLD, STAGE_LOAD_TIMEOUT_TICKS);
        this.pause(false);
        this.context.waitTicks(AutoSleeper.TIME_SYNC_TICKS * 2);
        this.unpause();
        this.assertStaysUp("after the pause");
    }

    /**
     * Pauses a singleplayer game with the pause menu, or with an overlay and no screen, as a
     * resource reload does ({@code Overlay#isPauseScreen} is true unless overridden).
     */
    private void pause(final boolean overlay) {
        if (overlay) {
            this.context.runOnClient(
                    client ->
                            client.setOverlay(
                                    new Overlay() {
                                        @Override
                                        public void render(
                                                final GuiGraphics graphics,
                                                final int mouseX,
                                                final int mouseY,
                                                final float partialTick) {}
                                    }));
        } else {
            this.context.setScreen(() -> new PauseScreen(true));
        }
        this.context.waitFor(Minecraft::isPaused, 20);
    }

    private void unpause() {
        this.context.runOnClient(client -> client.setOverlay(null));
        this.context.setScreen(() -> null);
    }

    private void assertNoMessage() {
        if (!this.modMessages.isEmpty()) {
            throw new AssertionError(
                    "Expected no message, but the mod said "
                            + this.modMessages.stream().map(TranslatableContents::getKey).toList());
        }
    }

    /**
     * Every tick on the client, after the mod's tick: notes water in the watched blocks, however
     * briefly it is there, and starts sneaking on the tick the mod turns the view.
     */
    private void watch(final Minecraft client) {
        TimePacketHold.tick(client);
        ChunkPacketHold.tick(client);
        if (client.level == null || client.player == null) {
            return;
        }
        if (this.sneakOnTurnFrom != null
                && (client.player.getYRot() != this.sneakOnTurnFrom[0]
                        || client.player.getXRot() != this.sneakOnTurnFrom[1])) {
            client.options.keyShift.setDown(true);
            this.sneakOnTurnFrom = null;
        }
        if (this.watchedForWater != null) {
            for (BlockPos pos : this.watchedForWater) {
                if (!client.level.getFluidState(pos).isEmpty()) {
                    this.waterSeen = true;
                }
            }
        }
    }

    /**
     * Clears the stage and puts the player on its floor, so the client has its chunks before any
     * bed is placed.
     */
    private void buildStage() {
        this.server.runOnServer(
                minecraftServer -> {
                    final ServerLevel level = minecraftServer.overworld();
                    for (BlockPos pos :
                            BlockPos.betweenClosed(
                                    CENTRE.offset(-CLEAR_RADIUS, -8, -CLEAR_RADIUS),
                                    CENTRE.offset(CLEAR_RADIUS, 6, CLEAR_RADIUS))) {
                        final boolean floor =
                                pos.getY() == Y - 1
                                        && Math.abs(pos.getX() - CENTRE.getX()) <= FLOOR_RADIUS
                                        && Math.abs(pos.getZ() - CENTRE.getZ()) <= FLOOR_RADIUS;
                        level.setBlock(
                                pos,
                                floor
                                        ? Blocks.STONE.defaultBlockState()
                                        : Blocks.AIR.defaultBlockState(),
                                Block.UPDATE_CLIENTS);
                    }
                });
        this.standAt(CENTRE, 180.0F);
        // The first stage is 2000 blocks from spawn: its chunks can take a while to generate.
        this.context.waitFor(
                client -> client.level.getBlockState(CENTRE.below()).is(Blocks.STONE),
                STAGE_LOAD_TIMEOUT_TICKS);
        // Steps build their stage by day: a morning the mod sees in the Overworld ends any stay-up
        // the last step left, once the new level has waited for the server's time.
        this.context.waitTicks(AutoSleeper.TIME_SYNC_TICKS + 5);
    }

    /** A bed with its head at {@code head}, facing south. */
    private void placeBed(final BlockPos head) {
        this.server.runOnServer(
                minecraftServer -> {
                    final ServerLevel level = minecraftServer.overworld();
                    final BlockState bed =
                            Blocks.RED_BED
                                    .defaultBlockState()
                                    .setValue(BedBlock.FACING, Direction.SOUTH);
                    level.setBlockAndUpdate(
                            head.relative(Direction.NORTH),
                            bed.setValue(BedBlock.PART, BedPart.FOOT));
                    level.setBlockAndUpdate(head, bed.setValue(BedBlock.PART, BedPart.HEAD));
                });
        this.context.waitFor(
                client -> client.level.getBlockState(head).getBlock() instanceof BedBlock, 100);
    }

    private void standAt(final BlockPos feet, final float yaw) {
        this.teleport(Vec3.atBottomCenterOf(feet), yaw);
    }

    private void teleport(final Vec3 feet, final float yaw) {
        this.command("tp @a " + feet.x + " " + feet.y + " " + feet.z + " " + yaw + " 10");
        this.context.waitFor(client -> client.player.position().distanceTo(feet) < 0.1D, 100);
        this.context.waitTicks(5);
    }

    private void day() {
        this.command("time set " + MORNING);
        this.context.waitFor(
                client -> !client.level.isDarkOutside() && !client.player.isSleeping(), 100);
        this.context.waitTicks(2);
    }

    private void night() {
        this.command("time set " + MIDNIGHT);
        this.context.waitFor(client -> client.level.isDarkOutside(), 100);
    }

    private void fallAsleepIn(final BlockPos head, final int timeoutTicks) {
        try {
            this.context.waitFor(client -> client.player.isSleeping(), timeoutTicks);
        } catch (AssertionError e) {
            throw new AssertionError(
                    "Expected the player to fall asleep in the bed at "
                            + head.toShortString()
                            + " within "
                            + timeoutTicks
                            + " ticks.");
        }
        final BlockPos in =
                this.context.computeOnClient(client -> client.player.getSleepingPos().orElse(null));
        if (!head.equals(in)) {
            throw new AssertionError(
                    "Expected the player asleep in the bed at "
                            + head.toShortString()
                            + ", but they are in "
                            + in);
        }
    }

    private float[] view() {
        return this.context.computeOnClient(
                client -> new float[] {client.player.getYRot(), client.player.getXRot()});
    }

    private void assertViewStill(final float[] before, final String when) {
        final float[] after = this.view();
        if (!Arrays.equals(before, after)) {
            throw new AssertionError(
                    "Expected the view to stay put "
                            + when
                            + ", but it turned from "
                            + Arrays.toString(before)
                            + " to "
                            + Arrays.toString(after));
        }
    }

    private void assertNoBedUse(final String when) {
        final boolean sleeping = this.context.computeOnClient(client -> client.player.isSleeping());
        if (sleeping || !this.serverBedUses.isEmpty() || this.clientBedUses.get() != 0) {
            throw new AssertionError(
                    "Expected no bed use "
                            + when
                            + ", but sleeping="
                            + sleeping
                            + ", the client sent "
                            + this.clientBedUses.get()
                            + " use(s) and the server saw "
                            + this.serverBedUses.size());
        }
    }

    private void assertToldOnce(final String key, final BlockPos head) {
        final List<Object> args = List.of(head.getX(), head.getY(), head.getZ());
        final long told =
                this.modMessages.stream()
                        .filter(
                                message ->
                                        message.getKey().equals(key)
                                                && Arrays.asList(message.getArgs()).equals(args))
                        .count();
        if (told != 1) {
            throw new AssertionError(
                    "Expected the player told once ("
                            + key
                            + ") about the bed at "
                            + head.toShortString()
                            + ", but told "
                            + told
                            + " times.");
        }
    }

    private void assertToldOnce(final String key) {
        final long told =
                this.modMessages.stream().filter(message -> message.getKey().equals(key)).count();
        if (told != 1) {
            throw new AssertionError(
                    "Expected the player told once (" + key + "), but told " + told + " times.");
        }
    }

    private void assertGoal(final Goal expected, final String when) {
        final Goal goal =
                this.context.computeOnClient(client -> baritone().getCustomGoalProcess().getGoal());
        if (goal != expected) {
            throw new AssertionError(
                    "Expected the player's Baritone goal "
                            + expected
                            + " to stay "
                            + when
                            + ", but the goal is "
                            + goal);
        }
    }

    private void assertSettings(final boolean expected, final String when) {
        final String values =
                this.context.computeOnClient(
                        client -> {
                            final Settings settings = BaritoneAPI.getSettings();
                            return settings.allowBreak.value
                                    + " "
                                    + settings.allowPlace.value
                                    + " "
                                    + settings.allowWaterBucketFall.value;
                        });
        final String wanted = expected + " " + expected + " " + expected;
        if (!values.equals(wanted)) {
            throw new AssertionError(
                    "Expected allowBreak, allowPlace and allowWaterBucketFall to be "
                            + wanted
                            + " "
                            + when
                            + ", but they are "
                            + values);
        }
    }

    private void waitForTheWalk() {
        try {
            this.context.waitFor(
                    client -> baritone().getCustomGoalProcess().isActive(),
                    AutoSleeper.RETRY_INTERVAL_TICKS * 2);
        } catch (AssertionError e) {
            throw new AssertionError("Expected the mod to start walking to the bed.");
        }
    }

    /** What the chat screen sends, where Baritone looks for its {@code #} commands. */
    private void playerCommand(final String message) {
        this.context.runOnClient(client -> client.player.connection.sendChat(message));
        this.context.waitTicks(2);
    }

    private String settingsFile() {
        final Path file =
                this.context.computeOnClient(
                        client ->
                                client.gameDirectory
                                        .toPath()
                                        .resolve("baritone")
                                        .resolve("settings.txt"));
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new AssertionError("Could not read " + file + ": " + e);
        }
    }

    private void assertSettingsFile(final String expected, final String when) {
        final String actual = this.settingsFile();
        assertNoForcedValues(actual, when);
        if (!actual.equals(expected)) {
            throw new AssertionError(
                    "Expected baritone/settings.txt "
                            + when
                            + " to read\n"
                            + expected
                            + "but it reads\n"
                            + actual);
        }
    }

    /** The values the mod sets: the player's defaults are the opposite. */
    private static void assertNoForcedValues(final String file, final String when) {
        final List<String> forced =
                file.lines()
                        .filter(
                                line ->
                                        List.of(
                                                        "allowBreak false",
                                                        "allowPlace false",
                                                        "allowWaterBucketFall false",
                                                        "chatControl false")
                                                .contains(line))
                        .toList();
        if (!forced.isEmpty()) {
            throw new AssertionError(
                    "Expected none of the mod's values in baritone/settings.txt "
                            + when
                            + ", but it has "
                            + forced);
        }
    }

    /** Disconnects and joins the same server again, where the player was. */
    private void reconnect() {
        this.connection.close();
        this.connection = this.dedicated.connect();
        this.context.waitTicks(20);
    }

    /**
     * Joins the dedicated server under another address, the way the harness's {@code connect()}
     * does with its own ({@code TestDedicatedServerContextImpl#connect}).
     */
    private void joinAs(final String address) {
        this.context.runOnClient(
                client ->
                        ConnectScreen.startConnecting(
                                client.screen,
                                client,
                                ServerAddress.parseString(address),
                                new ServerData("other address", address, ServerData.Type.OTHER),
                                false,
                                null));
        this.context.waitFor(
                client ->
                        client.level != null
                                && client.player != null
                                && !(client.screen instanceof LevelLoadingScreen),
                STAGE_LOAD_TIMEOUT_TICKS);
        this.context.waitTicks(20);
    }

    /** Leaves a server joined with {@link #joinAs}, as {@code TestServerConnection#close} does. */
    private void leaveTheServer() {
        this.context.runOnClient(
                client -> {
                    if (client.level != null) {
                        client.level.disconnect(Component.literal("Disconnecting"));
                        client.disconnectWithSavingScreen();
                    }
                });
        this.context.waitFor(client -> client.level == null);
        this.context.setScreen(TitleScreen::new);
    }

    /** The player sleeps in the bed and then leaves it, as with the Leave Bed button. */
    private void leaveTheBed(final BlockPos bed) {
        this.fallAsleepIn(bed, AutoSleeper.RETRY_INTERVAL_TICKS * 2);
        // What the Leave Bed button sends (InBedChatScreen#sendWakeUp).
        this.context.runOnClient(
                client ->
                        client.player.connection.send(
                                new ServerboundPlayerCommandPacket(
                                        client.player,
                                        ServerboundPlayerCommandPacket.Action.STOP_SLEEPING)));
        this.context.waitFor(client -> !client.player.isSleeping(), 40);
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
    }

    /** No bed use in the next {@link #STAY_UP_TICKS}. */
    private void assertStaysUp(final String when) {
        this.context.waitTicks(STAY_UP_TICKS);
        this.assertNoBedUse(when);
        this.serverBedUses.clear();
        this.clientBedUses.set(0);
    }

    /** A second in a stone box in the Nether. */
    private void visitTheNether() {
        this.standInABox(Level.NETHER, false);
    }

    /**
     * Puts the player in a stone box at {@link #BOX_SPOT} in that dimension, with a bed in reach if
     * asked for, and returns the bed's head.
     */
    private @Nullable BlockPos standInABox(
            final ResourceKey<Level> dimension, final boolean withBed) {
        final BlockPos head = BOX_SPOT.offset(0, 0, 2);
        this.server.runOnServer(
                minecraftServer -> {
                    final ServerLevel level = minecraftServer.getLevel(dimension);
                    for (BlockPos pos :
                            BlockPos.betweenClosed(
                                    BOX_SPOT.offset(-3, -1, -3), BOX_SPOT.offset(3, 3, 3))) {
                        final boolean wall =
                                Math.abs(pos.getX() - BOX_SPOT.getX()) == 3
                                        || Math.abs(pos.getZ() - BOX_SPOT.getZ()) == 3
                                        || pos.getY() == BOX_SPOT.getY() - 1
                                        || pos.getY() == BOX_SPOT.getY() + 3;
                        level.setBlock(
                                pos,
                                wall
                                        ? Blocks.STONE.defaultBlockState()
                                        : Blocks.AIR.defaultBlockState(),
                                Block.UPDATE_CLIENTS);
                    }
                    if (withBed) {
                        final BlockState bed =
                                Blocks.RED_BED
                                        .defaultBlockState()
                                        .setValue(BedBlock.FACING, Direction.SOUTH);
                        level.setBlockAndUpdate(
                                head.relative(Direction.NORTH),
                                bed.setValue(BedBlock.PART, BedPart.FOOT));
                        level.setBlockAndUpdate(head, bed.setValue(BedBlock.PART, BedPart.HEAD));
                    }
                });
        final Vec3 feet = Vec3.atBottomCenterOf(BOX_SPOT);
        this.command(
                "execute in "
                        + dimension.identifier()
                        + " run tp @a "
                        + feet.x
                        + " "
                        + feet.y
                        + " "
                        + feet.z);
        this.context.waitFor(
                client ->
                        client.level.dimension() == dimension
                                && client.player.position().distanceTo(feet) < 0.1D,
                STAGE_LOAD_TIMEOUT_TICKS);
        this.context.waitTicks(20);
        return withBed ? head : null;
    }

    private void assertNothingPlacedOn(final BlockPos bed, final String when) {
        final boolean clear =
                this.server.computeOnServer(
                        minecraftServer ->
                                minecraftServer.overworld().getBlockState(bed.above()).isAir()
                                        && minecraftServer
                                                .overworld()
                                                .getBlockState(bed.north().above())
                                                .isAir());
        if (!clear) {
            throw new AssertionError("Expected nothing placed on the bed " + when + ".");
        }
    }

    private void command(final String command) {
        this.server.runCommand(command);
    }

    private static IBaritone baritone() {
        return BaritoneAPI.getProvider().getPrimaryBaritone();
    }

    private static BlockPos bedHead(final Level level, final BlockPos bed) {
        final BlockState state = level.getBlockState(bed);
        return state.getValue(BedBlock.PART) == BedPart.HEAD
                ? bed
                : bed.relative(state.getValue(BedBlock.FACING));
    }
}
