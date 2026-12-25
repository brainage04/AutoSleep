package io.github.brainage04.autosleep;

import static io.github.brainage04.autosleep.ClientGameTestRecordingHud.step;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/**
 * The walk to a bed over terrain: each course is a narrow strip in the air with one obstacle on it,
 * so a wrong step falls, burns or never arrives.
 */
@SuppressWarnings("UnstableApiUsage") // Fabric marks the client GameTest API unstable
public class TerrainClientGameTest implements FabricClientGameTest {
    /** The player's feet at the start; every course runs south from here. */
    private static final BlockPos START = new BlockPos(3000, 100, 0);

    private static final int BED_Z = 12;

    /** The bed's foot is two blocks from the player at the start. */
    private static final int BED_IN_REACH_Z = 3;

    private static final int CLEAR_RADIUS = 26;
    private static final int CLEAR_DOWN = 9;
    private static final int CLEAR_UP = 9;
    private static final int SLEEP_TIMEOUT_TICKS = 400;
    private static final int GIVE_UP_WATCH_TICKS = 100;
    private static final int LOAD_TIMEOUT_TICKS = 600;

    /** A vanilla mob's head speed, 10 degrees (1.21.11 Mob.java:731), and float rounding. */
    private static final float MAX_TURN_PER_TICK = 10.01F;

    private static final float FACING_DEGREES = 20.0F;

    /** How far, in blocks, the player may still slide when a walk on ice ends. */
    private static final double STANDING = 0.2D;

    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState PACKED_ICE = Blocks.PACKED_ICE.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final List<String> failures = new ArrayList<>();
    private final List<TranslatableContents> modMessages = new CopyOnWriteArrayList<>();
    private ClientGameTestContext context;
    private TestServerContext server;

    // Read and written on the client thread only.
    private float lowestHealth;
    private boolean burned;
    private float lastYaw;
    private float lastPitch;
    private float largestTurn;
    private boolean facedTheBed;
    private boolean walked;
    private double slideAtTheEnd;
    private int bedZ = BED_Z;
    private volatile boolean turnedBetweenTicks;

    /** Sets blocks at positions relative to {@link #START}. */
    private record Course(ServerLevel level) {
        void fill(
                final int x1,
                final int y1,
                final int z1,
                final int x2,
                final int y2,
                final int z2,
                final BlockState state) {
            for (BlockPos pos :
                    BlockPos.betweenClosed(START.offset(x1, y1, z1), START.offset(x2, y2, z2))) {
                this.level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            }
        }

        void set(final int x, final int y, final int z, final BlockState state) {
            this.fill(x, y, z, x, y, z, state);
        }

        /** Three blocks wide; {@code y} is where feet go. */
        void floor(final int y, final int fromZ, final int toZ) {
            this.fill(-1, y - 1, fromZ, 1, y - 1, toZ, STONE);
        }

        void door(final int x, final int z, final BlockState door) {
            this.set(x, 0, z, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
            this.set(x, 1, z, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        }
    }

    private interface IBuild {
        void on(Course course);
    }

    @Override
    public void runTest(final ClientGameTestContext context) {
        this.context = context;
        ClientReceiveMessageEvents.GAME.register(
                (message, overlay) -> {
                    for (final Component part : message.getSiblings()) {
                        if (part.getContents() instanceof TranslatableContents translatable
                                && translatable.getKey().startsWith(AutoSleep.MOD_ID + ".")) {
                            this.modMessages.add(translatable);
                        }
                    }
                });
        ClientTickEvents.END_CLIENT_TICK.register(this::watch);
        // After the mod's own listener: the yaw of the last tick's end is lastYaw.
        WorldRenderEvents.END_EXTRACTION.register(
                rendered -> {
                    final LocalPlayer player = Minecraft.getInstance().player;
                    this.turnedBetweenTicks |=
                            player != null
                                    && player.input instanceof BedWalker
                                    && player.getYRot() != this.lastYaw;
                });
        try (TestSingleplayerContext singleplayer = context.worldBuilder().create()) {
            this.server = singleplayer.getServer();
            this.server.runOnServer(
                    minecraftServer -> {
                        minecraftServer.setDifficulty(Difficulty.PEACEFUL, true);
                        final GameRules rules = minecraftServer.overworld().getGameRules();
                        rules.set(GameRules.ADVANCE_TIME, false, minecraftServer);
                        rules.set(GameRules.ADVANCE_WEATHER, false, minecraftServer);
                        // Lava lights the air beside a bed, and a fire at the end of a course closes
                        // the way.
                        rules.set(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0, minecraftServer);
                    });
            this.server.runCommand("gamemode survival @a");
            this.reaches("stairs", "a flight of stairs up to the bed", 3, this::stairs);
            this.reaches("ladder-up", "a ladder up to the bed", 4, this::ladderUp);
            this.reaches("ladder-down", "a ladder down to the bed", -5, this::ladderDown);
            this.reaches("door", "a closed door", 0, this::door);
            for (final Direction panel : new Direction[] {Direction.SOUTH, Direction.NORTH}) {
                final String side = panel == Direction.SOUTH ? "" : "-panel-inside";
                this.reaches(
                        "door-one-block" + side,
                        "a door right beside it",
                        0,
                        course -> room(course, BED_Z - 2, panel));
                this.reaches(
                        "door-two-blocks" + side,
                        "a door two blocks away",
                        0,
                        course -> room(course, BED_Z - 3, panel));
                this.reaches(
                        "door-three-blocks" + side,
                        "a door three blocks away",
                        0,
                        course -> room(course, BED_Z - 4, panel));
                this.bedZ = BED_IN_REACH_Z;
                this.reaches(
                        "door-in-reach" + side,
                        "a door, both in reach",
                        0,
                        course -> room(course, 1, panel));
                this.bedZ = BED_Z;
            }
            this.reaches("double-door", "a double door", 0, this::doubleDoor);
            this.reaches("door-round-the-corner", "a door round the corner", 0, this::sideDoor);
            this.bedZ = BED_IN_REACH_Z;
            this.staysOutside("iron-door", "an iron door, both in reach", this::ironDoor);
            this.bedZ = BED_Z;
            this.reaches("open-door-across", "an open door across the way", 0, this::openDoor);
            this.reaches("gate", "a closed fence gate", 0, this::gate);
            this.reaches("fence", "a fence with a gap at the side", 0, this::fence);
            this.reaches("one-block-step", "a step one block up and down", 0, this::oneBlockStep);
            this.reaches("drop", "a drop of three blocks", -3, this::drop);
            this.reaches("water", "a pool two blocks deep", 0, this::water);
            this.reaches("lava", "a winding path one block wide in lava", 0, this::lava);
            this.reaches("magma", "magma blocks on two thirds of the way", 0, this::magma);
            this.givesUp("deep-drop", "a drop of three and a half blocks", -3, this::deepDrop);
            this.givesUp("gate-over-a-drop", "a fence gate over a drop", 0, this::gateOverADrop);
            this.server.runCommand("attribute @p minecraft:safe_fall_distance base set 2");
            this.givesUp("low-safe-fall", "a drop that hurts this player", -3, this::drop);
            this.server.runCommand("attribute @p minecraft:safe_fall_distance base reset");
            this.walkOnto("broken-bridge", course -> bridge(course, STONE), 2);
            this.stopsBeforeAHole("broken-bridge", 5, this.failures.size());
            this.reaches("ice", "a winding path of ice over a deep drop", 0, this::ice);
            this.walkOnto("broken-ice-bridge", course -> bridge(course, PACKED_ICE), 2);
            this.stopsBeforeAHole("broken-ice-bridge", 3, this.failures.size());
            // Far enough ahead that the next search finds the way gone, not the next step.
            this.walkOnto("broken-ice-bridge-ahead", course -> bridge(course, PACKED_ICE), 2);
            this.stopsBeforeAHole("broken-ice-bridge-ahead", 8, this.failures.size());
            this.server.runCommand("effect give @p minecraft:speed infinite 1");
            this.walkOnto("broken-ice-bridge-fast", this::stoneThenIce, 4);
            final int failuresBefore = this.failures.size();
            this.assertWouldSlideInto("broken-ice-bridge-fast", 5);
            this.stopsBeforeAHole("broken-ice-bridge-fast", 5, failuresBefore);
            this.server.runCommand("effect clear @p minecraft:speed");
            this.givesUp("gap", "a gap of five blocks", 0, this::gap);
        }
        if (!this.turnedBetweenTicks) {
            this.failures.add("the view turned only on ticks, not with the frames between them");
        }
        if (!this.failures.isEmpty()) {
            throw new AssertionError(
                    this.failures.size()
                            + " terrain step(s) failed:\n  "
                            + String.join("\n  ", this.failures));
        }
    }

    private void stairs(final Course course) {
        course.floor(0, -1, 2);
        final BlockState stairs =
                Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.SOUTH);
        for (int i = 0; i < 3; i++) {
            course.fill(-1, i, 3 + i, 1, i, 3 + i, stairs);
        }
        course.floor(3, 6, BED_Z + 1);
    }

    private void ladderUp(final Course course) {
        course.floor(0, -1, 4);
        course.fill(-1, -1, 5, 1, 3, BED_Z + 1, STONE);
        course.fill(0, 0, 4, 0, 3, 4, ladder());
    }

    private void ladderDown(final Course course) {
        course.floor(0, -1, 5);
        course.floor(-5, 3, BED_Z + 1);
        course.fill(0, -5, 5, 0, -1, 5, STONE);
        course.fill(0, -5, 4, 0, -1, 4, ladder());
    }

    private static BlockState ladder() {
        return Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.NORTH);
    }

    private void door(final Course course) {
        course.floor(0, -1, BED_Z + 1);
        course.fill(-1, 0, 4, 1, 2, 4, STONE);
        course.door(
                0,
                4,
                Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH));
    }

    /** A wall across the way with a closed door in it. */
    private static void room(final Course course, final int doorZ, final Direction facing) {
        room(course, doorZ, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, facing));
    }

    private static void room(final Course course, final int doorZ, final BlockState door) {
        course.floor(0, -1, BED_Z + 1);
        course.fill(-1, 0, doorZ, 1, 2, doorZ, STONE);
        course.door(0, doorZ, door);
    }

    private void ironDoor(final Course course) {
        room(
                course,
                1,
                Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH));
    }

    private void doubleDoor(final Course course) {
        final BlockState door =
                Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH);
        room(course, BED_Z - 3, door.setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT));
        course.door(1, BED_Z - 3, door.setValue(DoorBlock.HINGE, DoorHingeSide.LEFT));
    }

    /** The bed is in reach through the wall ahead, and the door is in the wall to the side. */
    private void sideDoor(final Course course) {
        course.fill(-1, -1, -1, 4, -1, BED_Z + 1, STONE);
        course.fill(-1, 0, BED_Z - 3, 2, 2, BED_Z - 3, STONE);
        course.fill(2, 0, BED_Z - 3, 2, 2, BED_Z + 1, STONE);
        course.door(
                2,
                BED_Z - 1,
                Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.WEST));
    }

    private void openDoor(final Course course) {
        course.floor(0, -1, BED_Z + 1);
        course.fill(-1, 0, 4, 1, 2, 4, STONE);
        course.door(
                0,
                4,
                Blocks.OAK_DOOR
                        .defaultBlockState()
                        .setValue(DoorBlock.FACING, Direction.EAST)
                        .setValue(DoorBlock.OPEN, true));
    }

    private void gate(final Course course) {
        course.floor(0, -1, BED_Z + 1);
        course.fill(-1, 0, 4, 1, 0, 4, Blocks.OAK_FENCE.defaultBlockState());
        course.set(0, 0, 4, Blocks.OAK_FENCE_GATE.defaultBlockState());
    }

    private void fence(final Course course) {
        course.fill(-2, -1, -1, 2, -1, BED_Z + 1, STONE);
        course.fill(-2, 0, 4, 1, 0, 4, Blocks.OAK_FENCE.defaultBlockState());
    }

    private void oneBlockStep(final Course course) {
        course.floor(0, -1, BED_Z + 1);
        course.fill(-1, 0, 4, 1, 0, 5, STONE);
    }

    private void drop(final Course course) {
        course.floor(0, -1, 3);
        course.floor(-3, 4, BED_Z + 1);
    }

    private void water(final Course course) {
        course.fill(-2, -3, -1, 2, -1, BED_Z + 1, STONE);
        course.fill(-1, -2, 3, 1, -1, 6, Blocks.WATER.defaultBlockState());
        // Nowhere to walk around the pool.
        course.fill(-2, 0, 3, -2, 2, 6, STONE);
        course.fill(2, 0, 3, 2, 2, 6, STONE);
    }

    private void lava(final Course course) {
        course.fill(-4, -2, -1, 7, -1, BED_Z + 1, STONE);
        course.fill(-3, -1, 1, 6, -1, 9, Blocks.LAVA.defaultBlockState());
        course.fill(0, -1, 1, 0, -1, 4, STONE);
        course.fill(0, -1, 4, 3, -1, 4, STONE);
        course.fill(3, -1, 4, 3, -1, 7, STONE);
        course.fill(0, -1, 7, 3, -1, 7, STONE);
        course.fill(0, -1, 7, 0, -1, 9, STONE);
        // Only the winding path crosses.
        course.fill(-4, 0, 1, -4, 2, 9, STONE);
        course.fill(7, 0, 1, 7, 2, 9, STONE);
    }

    private void ice(final Course course) {
        course.floor(0, -1, 0);
        course.fill(0, -1, 1, 0, -1, 4, PACKED_ICE);
        course.fill(0, -1, 4, 3, -1, 4, PACKED_ICE);
        course.fill(3, -1, 4, 3, -1, 7, PACKED_ICE);
        course.fill(0, -1, 7, 3, -1, 7, PACKED_ICE);
        course.fill(0, -1, 7, 0, -1, 9, PACKED_ICE);
        course.floor(0, 10, BED_Z + 1);
    }

    private void magma(final Course course) {
        course.floor(0, -1, BED_Z + 1);
        course.fill(-1, -1, 3, 0, -1, 6, Blocks.MAGMA_BLOCK.defaultBlockState());
    }

    private void deepDrop(final Course course) {
        course.floor(0, -1, 3);
        course.floor(-3, 9, BED_Z + 1);
        course.fill(-1, -4, 4, 1, -4, 8, Blocks.STONE_SLAB.defaultBlockState());
    }

    private void gateOverADrop(final Course course) {
        course.floor(0, -1, BED_Z + 1);
        course.fill(-1, -1, 4, 1, -1, 4, AIR);
        course.fill(-1, 0, 4, 1, 0, 4, Blocks.OAK_FENCE.defaultBlockState());
        course.set(0, 0, 4, Blocks.OAK_FENCE_GATE.defaultBlockState());
    }

    private void gap(final Course course) {
        course.floor(0, -1, 3);
        course.floor(0, 9, BED_Z + 1);
    }

    private void reaches(
            final String id, final String obstacle, final int bedY, final IBuild build) {
        final BlockPos bed = this.prepare(bedY, build);
        step(
                "terrain-" + id,
                "Midnight, the bed behind " + obstacle,
                "Walks to the bed unhurt and sleeps");
        final int failuresBefore = this.failures.size();
        this.server.runCommand("time set midnight");
        final long start = this.gameTime();
        try {
            this.context.waitFor(client -> client.player.isSleeping(), SLEEP_TIMEOUT_TICKS);
            System.out.println(
                    "[SAFEGUARD] terrain-"
                            + id
                            + ": asleep after "
                            + (this.gameTime() - start)
                            + " ticks, the view turned at most "
                            + this.context.computeOnClient(client -> this.largestTurn)
                            + " degrees in a tick");
        } catch (AssertionError e) {
            this.fail(id, "not asleep in the bed at " + bed.toShortString());
        }
        this.assertSmoothView(id);
        this.assertUnhurt(id);
        this.reportPass(id, failuresBefore);
    }

    private static void bridge(final Course course, final BlockState floor) {
        course.fill(-1, -1, -1, 1, -1, BED_Z + 1, floor);
    }

    private void stoneThenIce(final Course course) {
        bridge(course, PACKED_ICE);
        course.floor(0, -1, 3);
    }

    private void walkOnto(final String id, final IBuild build, final int walkedZ) {
        this.prepare(0, build);
        step(
                "terrain-" + id,
                "Midnight; during the walk the floor ahead of the player goes",
                "Stops before the hole, unhurt, and says once that it found no way");
        this.server.runCommand("time set midnight");
        this.context.waitFor(
                client -> client.player.getZ() > START.getZ() + walkedZ, SLEEP_TIMEOUT_TICKS);
    }

    private void stopsBeforeAHole(final String id, final int holeZ, final int failuresBefore) {
        this.server.runOnServer(
                minecraftServer ->
                        new Course(minecraftServer.overworld()).fill(-1, -1, holeZ, 1, -1, 9, AIR));
        this.context.waitTicks(GIVE_UP_WATCH_TICKS);
        final double y = this.context.computeOnClient(client -> client.player.getY());
        if (y < START.getY()) {
            this.fail(id, "fell");
        }
        final double slide = this.context.computeOnClient(client -> this.slideAtTheEnd);
        if (slide > STANDING) {
            this.fail(id, "the walk ended with the player still sliding for " + slide);
        }
        this.assertToldNoWay(id);
        this.assertUnhurt(id);
        this.reportPass(id, failuresBefore);
    }

    private static double slideOnIce(final double speed) {
        return speed / (1.0D - Blocks.PACKED_ICE.getFriction() * 0.91D);
    }

    /** Without braking the player's speed on the ice carries it over the edge of the hole. */
    private void assertWouldSlideInto(final String id, final int holeZ) {
        final double rest =
                this.context.computeOnClient(
                        client ->
                                client.player.getZ()
                                        + slideOnIce(client.player.getDeltaMovement().z));
        final double overTheEdge =
                START.getZ() + holeZ + EntityType.PLAYER.getDimensions().width() / 2.0D;
        if (rest < overTheEdge) {
            this.fail(id, "too slow to test the braking: slides only to " + rest);
        }
    }

    /** The bed is in reach, but behind something the player cannot open. */
    private void staysOutside(final String id, final String obstacle, final IBuild build) {
        this.prepare(0, build);
        step(
                "terrain-" + id,
                "Midnight, the bed behind " + obstacle,
                "Stays where it is and says once that it could not use the bed");
        final int failuresBefore = this.failures.size();
        this.server.runCommand("time set midnight");
        this.context.waitTicks(GIVE_UP_WATCH_TICKS);
        this.assertTold(id, AutoSleeper.BED_UNUSABLE_MESSAGE);
        if (this.context.computeOnClient(client -> client.player.getZ()) > START.getZ() + 1.0D) {
            this.fail(id, "went through the door");
        }
        if (this.context.computeOnClient(
                client -> client.level.getBlockState(START.south()).getValue(DoorBlock.OPEN))) {
            this.fail(id, "opened the door");
        }
        this.reportPass(id, failuresBefore);
    }

    private void assertToldNoWay(final String id) {
        this.assertTold(id, AutoSleeper.BED_UNREACHABLE_MESSAGE);
    }

    private void assertTold(final String id, final String message) {
        final List<String> told =
                this.modMessages.stream().map(TranslatableContents::getKey).toList();
        if (!told.equals(List.of(message))) {
            this.fail(id, "the mod said " + told);
        }
    }

    private void reportPass(final String id, final int failuresBefore) {
        if (this.failures.size() == failuresBefore) {
            System.out.println("[SAFEGUARD] terrain-" + id + ": passed");
        }
    }

    private void givesUp(
            final String id, final String obstacle, final int bedY, final IBuild build) {
        this.prepare(bedY, build);
        step(
                "terrain-" + id,
                "Midnight, the bed behind " + obstacle,
                "Stays where it is unhurt and says once that it found no way");
        final int failuresBefore = this.failures.size();
        this.server.runCommand("time set midnight");
        this.context.waitTicks(GIVE_UP_WATCH_TICKS);
        this.assertToldNoWay(id);
        this.assertUnhurt(id);
        this.reportPass(id, failuresBefore);
    }

    /** Builds the course by day and puts the player at its start; returns the bed. */
    private BlockPos prepare(final int bedY, final IBuild build) {
        this.server.runCommand("time set day");
        this.context.waitFor(
                client -> !client.level.isDarkOutside() && !client.player.isSleeping(), 100);
        final BlockPos bed = START.offset(0, bedY, this.bedZ);
        this.server.runOnServer(
                minecraftServer -> {
                    final Course course = new Course(minecraftServer.overworld());
                    course.fill(
                            -CLEAR_RADIUS,
                            -CLEAR_DOWN,
                            -CLEAR_RADIUS,
                            CLEAR_RADIUS,
                            CLEAR_UP,
                            CLEAR_RADIUS,
                            AIR);
                    build.on(course);
                    final BlockState state =
                            Blocks.RED_BED
                                    .defaultBlockState()
                                    .setValue(BedBlock.FACING, Direction.SOUTH);
                    course.set(0, bedY, this.bedZ - 1, state.setValue(BedBlock.PART, BedPart.FOOT));
                    course.set(0, bedY, this.bedZ, state.setValue(BedBlock.PART, BedPart.HEAD));
                });
        final Vec3 feet = Vec3.atBottomCenterOf(START);
        this.server.runCommand("tp @a " + feet.x + " " + feet.y + " " + feet.z + " 180 10");
        this.server.runCommand("effect give @a minecraft:instant_health 1 10 true");
        this.context.waitFor(
                client ->
                        client.player.position().distanceTo(feet) < 0.1D
                                && client.level.getBlockState(bed).getBlock() instanceof BedBlock,
                LOAD_TIMEOUT_TICKS);
        this.context.waitTicks(AutoSleeper.TIME_SYNC_TICKS + 5);
        this.modMessages.clear();
        this.context.runOnClient(
                client -> {
                    this.lowestHealth = client.player.getHealth();
                    this.burned = false;
                    this.lastYaw = client.player.getYRot();
                    this.lastPitch = client.player.getXRot();
                    this.largestTurn = 0.0F;
                    this.facedTheBed = false;
                });
        return bed;
    }

    private void watch(final Minecraft client) {
        if (client.player != null) {
            this.lowestHealth = Math.min(this.lowestHealth, client.player.getHealth());
            this.burned |= client.player.isOnFire();
            this.watchView(client.player);
        }
    }

    /** Only during the walk: the last look at the bed is one turn, as the README says. */
    private void watchView(final LocalPlayer player) {
        final float yaw = player.getYRot();
        final float pitch = player.getXRot();
        final boolean walks = player.input instanceof BedWalker;
        if (this.walked && !walks) {
            final boolean onIce =
                    player.level()
                            .getBlockState(player.getBlockPosBelowThatAffectsMyMovement())
                            .is(Blocks.PACKED_ICE);
            this.slideAtTheEnd =
                    onIce ? slideOnIce(player.getDeltaMovement().horizontalDistance()) : 0.0D;
        }
        this.walked = walks;
        if (walks) {
            this.largestTurn =
                    Math.max(
                            this.largestTurn,
                            Math.max(
                                    Mth.degreesDifferenceAbs(this.lastYaw, yaw),
                                    Math.abs(pitch - this.lastPitch)));
            // Every course runs south, yaw 0, and starts with the view to the north.
            this.facedTheBed |= Math.abs(Mth.wrapDegrees(yaw)) < FACING_DEGREES;
        }
        this.lastYaw = yaw;
        this.lastPitch = pitch;
    }

    private void assertSmoothView(final String id) {
        final float turn = this.context.computeOnClient(client -> this.largestTurn);
        if (turn > MAX_TURN_PER_TICK) {
            this.fail(id, "the view turned " + turn + " degrees in one tick");
        }
        // One step into the doorway needs no turn.
        if (!id.equals("door-in-reach-panel-inside")
                && !this.context.computeOnClient(client -> this.facedTheBed)) {
            this.fail(id, "the view never turned to the way");
        }
    }

    private long gameTime() {
        return this.context.computeOnClient(client -> client.level.getGameTime());
    }

    private void assertUnhurt(final String id) {
        final float lowest = this.context.computeOnClient(client -> this.lowestHealth);
        final boolean onFire = this.context.computeOnClient(client -> this.burned);
        final float full = this.context.computeOnClient(client -> client.player.getMaxHealth());
        if (lowest < full || onFire) {
            this.fail(id, "hurt: health down to " + lowest + (onFire ? ", on fire" : ""));
        }
    }

    private void fail(final String id, final String what) {
        final Vec3 at = this.context.computeOnClient(client -> client.player.position());
        final String failure =
                id
                        + ": "
                        + what
                        + "; the player is at "
                        + at.subtract(Vec3.atLowerCornerOf(START))
                        + " from the start";
        this.failures.add(failure);
        System.out.println("[SAFEGUARD] terrain-" + id + ": FAILED: " + failure);
    }
}
