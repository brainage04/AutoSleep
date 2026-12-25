package io.github.brainage04.autosleep;

import static io.github.brainage04.autosleep.ClientGameTestRecordingHud.step;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerConnection;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.SharedConstants;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

@SuppressWarnings("UnstableApiUsage")
public class AutoSleepClientGameTest implements FabricClientGameTest {
    /**
     * Ten ticks before the Overworld's night, so the recording shows the trigger itself rather than
     * a wait.
     */
    private static final long TEN_TICKS_BEFORE_NIGHT = DayNightCycleHud.NIGHT_START - 10L;

    /**
     * Every scenario shows its setup by day first: a second and a half of daylight, then the ten
     * ticks of dusk, about two seconds in which the mod must do nothing, before night falls on the
     * same setup.
     */
    private static final int DAY_CHECK_TICKS = 30;

    /** Ticks for the player to settle after a teleport, before the scenario starts on camera. */
    private static final int SETTLE_TICKS = 5;

    private static final int AWAKE_CHECK_TICKS = AutoSleeper.RETRY_INTERVAL_TICKS * 5;
    private static final int WALK_AND_SLEEP_TIMEOUT_TICKS = 200;
    private static final int WAKE_UP_TIMEOUT_TICKS = 600;

    /**
     * The mod must start on the first tick that shows night: a tick or two of ordering slack,
     * nothing more.
     */
    private static final int TICKS_TO_ACT = 2;

    /**
     * The pre-built scene: an oak plank floor with the red bed's head at (0, surface, 8) and the
     * blue bed's head at (10, surface, 8), both facing south. Its corner sits at this offset from
     * the red bed's head.
     */
    private static final Identifier SCENE =
            Identifier.fromNamespaceAndPath("autosleep_test", "bedroom");

    private static final BlockPos SCENE_CORNER_FROM_RED_BED = new BlockPos(-3, -1, -9);

    /**
     * Four and a half blocks in front of the red bed's foot: the mod's 3-block reach is exceeded,
     * and the walk to the bed is short enough to show at once.
     */
    private static final double RED_BED_FOUR_AND_A_HALF_BLOCKS_AWAY_Z = 2.5D;

    /** In reach of the red bed, 2.7 blocks north of its foot, inside the reach box. */
    private static final double IN_REACH_OF_THE_RED_BED_Z = 4.8D;

    /** The red bed is south of the start position, at larger Z: looking at it is yaw 0. */
    private static final float TOWARD_THE_RED_BED = 0.0F;

    /**
     * Thirty degrees beside the red bed: the whole bed is in view, and the crosshair is on the
     * floor beside it.
     */
    private static final float BESIDE_THE_RED_BED = 30.0F;

    /** Farther from the other two beds than from its own. */
    private static final int HOUSE_X = 22;

    private static final int WALK_BEFORE_THE_KEY_TICKS = 12;
    private static final int SIDESTEP_TICKS = 6;
    private static final int IN_BED_TICKS = 20;

    /** The sky takes about five seconds to darken before the walk can start. */
    private static final int THUNDER_TIMEOUT_TICKS = 400;

    private static final float LOOK_DOWN_AT_THE_FLOOR = 12.0F;
    private static final float LOOK_DOWN_AT_THE_BED = 22.0F;

    private final AtomicInteger serverBedUses = new AtomicInteger();
    private final AtomicInteger clientBedUses = new AtomicInteger();
    private final AtomicReference<String> unplayableBedUse = new AtomicReference<>();
    private ClientGameTestContext context;
    private TestDedicatedServerContext server;
    private int y;
    private BlockPos redBed;
    private BlockPos blueBed;
    private BlockPos houseBed;

    @Override
    public void runTest(final ClientGameTestContext context) {
        this.context = context;
        Showcase.checkRenderer(context);
        UseBlockCallback.EVENT.register(
                (player, level, hand, hitResult) -> {
                    if (!(level.getBlockState(hitResult.getBlockPos()).getBlock()
                            instanceof BedBlock)) {
                        return InteractionResult.PASS;
                    }
                    if (level.isClientSide() && player instanceof LocalPlayer localPlayer) {
                        this.clientBedUses.incrementAndGet();
                        final String problem = unplayableUse(localPlayer, hitResult);
                        if (problem != null) {
                            this.unplayableBedUse.compareAndSet(null, problem);
                        }
                    } else if (!level.isClientSide()) {
                        this.serverBedUses.incrementAndGet();
                        final String problem = unseenByTheServer(player, hitResult);
                        if (problem != null) {
                            this.unplayableBedUse.compareAndSet(null, problem);
                        }
                    }
                    return InteractionResult.PASS;
                });

        final Properties serverProperties = GameTestServers.serverProperties();

        try (TestDedicatedServerContext server =
                        context.worldBuilder().createServer(serverProperties);
                TestServerConnection ignored = server.connect()) {
            this.server = server;
            this.y =
                    server.computeOnServer(
                            minecraftServer -> {
                                final ServerLevel level = minecraftServer.overworld();
                                minecraftServer.setDifficulty(Difficulty.PEACEFUL, true);
                                level.getGameRules()
                                        .set(GameRules.ADVANCE_TIME, true, minecraftServer);
                                level.getGameRules()
                                        .set(GameRules.ADVANCE_WEATHER, false, minecraftServer);
                                level.getGameRules()
                                        .set(
                                                GameRules.SHOW_ADVANCEMENT_MESSAGES,
                                                false,
                                                minecraftServer);
                                return level.getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0);
                            });
            // Ten blocks apart and both facing the player, so a scenario can stand nearer either
            // one and show that the mod picks the nearest bed rather than a fixed one.
            this.redBed = new BlockPos(0, this.y, 8);
            this.blueBed = new BlockPos(10, this.y, 8);
            this.houseBed = new BlockPos(HOUSE_X, this.y + 1, 8);
            server.runOnServer(
                    minecraftServer -> {
                        this.placeScene(minecraftServer.overworld());
                        this.buildHouse(minecraftServer.overworld());
                    });
            this.command("gamemode survival @a");
            this.command("weather clear");
            this.command("time set day");
            this.teleport(0.5D, RED_BED_FOUR_AND_A_HALF_BLOCKS_AWAY_Z, TOWARD_THE_RED_BED);
            context.waitFor(
                    client ->
                            client.level.getBlockState(this.blueBed).getBlock() instanceof BedBlock,
                    200);

            // Every scenario is one shot of one setup: by day the mod must do nothing, then night
            // falls on the same setup and it must act at once. The setup happens before the step
            // marker, which the cut starts after, so each clip opens on its scene, already in
            // place.
            this.startScenario(
                    "out-of-reach",
                    "Day, the red bed 4.5 blocks away: nothing happens.",
                    "Night falls: it walks to the bed at once and sleeps.");
            this.assertStaysStill("by day, out of reach", DAY_CHECK_TICKS);
            this.nightFalls();
            this.assertWalksAtOnce();
            this.assertOutOfReach("before walking");
            this.fallAsleepIn(this.redBed, "when night falls", WALK_AND_SLEEP_TIMEOUT_TICKS);
            this.sleepThroughTheNight();

            this.teleport(
                    0.5D, IN_REACH_OF_THE_RED_BED_Z, BESIDE_THE_RED_BED, LOOK_DOWN_AT_THE_BED);
            this.assertInReach("beside the crosshair");
            Showcase.assertBedsInView(context, "beside the crosshair", this.redBed);
            this.assertCrosshairOffTheBed();
            this.startScenario(
                    "in-reach",
                    "Day, the red bed in reach beside the crosshair: nothing happens.",
                    "Night falls: it looks at the bed and uses it in one tick.");
            this.assertStaysStill("by day, in reach", DAY_CHECK_TICKS);
            this.nightFalls();
            // The use itself, not the sleeping state: the pose reaches the client a tick or two
            // after the server accepts it, and this is what the mod decides on its own.
            final int ticksToUse = context.waitFor(client -> this.clientBedUses.get() > 0, 20);
            if (ticksToUse > TICKS_TO_ACT) {
                throw new AssertionError(
                        "Expected the bed to be used within "
                                + TICKS_TO_ACT
                                + " ticks of the client"
                                + " seeing night, but it took "
                                + ticksToUse
                                + " ticks.");
            }
            context.waitFor(client -> client.player.isSleeping(), 20);
            this.assertSleepingPos(Optional.of(this.redBed), "with the bed in reach");
            this.assertNoUnplayableUse();
            ClientGameTestRecordingHud.log(
                    "The bed was used " + ticksToUse + " ticks after nightfall");
            this.sleepThroughTheNight();

            this.standBetweenTheBeds(9.0D, 1.0D);
            Showcase.assertBedsInView(
                    context, "with the blue bed nearer", this.redBed, this.blueBed);
            this.startScenario(
                    "nearest-bed-blue",
                    "Day, two beds in view, the blue one nearer: nothing happens.",
                    "Night falls: it walks to the blue bed and sleeps.");
            this.assertStaysStill("by day, with the blue bed nearer", DAY_CHECK_TICKS);
            this.nightFalls();
            this.assertWalksAtOnce();
            this.assertOutOfReach("before walking to the blue bed");
            this.fallAsleepIn(
                    this.blueBed, "when the blue bed is nearest", WALK_AND_SLEEP_TIMEOUT_TICKS);
            this.sleepThroughTheNight();

            this.standBetweenTheBeds(2.0D, 1.0D);
            Showcase.assertBedsInView(
                    context, "with the red bed nearer", this.redBed, this.blueBed);
            this.startScenario(
                    "nearest-bed-red",
                    "Day, the same two beds, the red one nearer: nothing happens.",
                    "Night falls: it walks to the red bed and sleeps.");
            this.assertStaysStill("by day, with the red bed nearer", DAY_CHECK_TICKS);
            this.nightFalls();
            this.assertWalksAtOnce();
            this.assertOutOfReach("before walking to the red bed");
            this.fallAsleepIn(
                    this.redBed, "when the red bed is nearest", WALK_AND_SLEEP_TIMEOUT_TICKS);
            this.sleepThroughTheNight();

            this.teleport(HOUSE_X + 0.5D, 0.5D, TOWARD_THE_RED_BED);
            this.startScenario(
                    "house",
                    "Day, a green bed in a small bedroom behind a door: nothing happens.",
                    "Night falls: it climbs the stairs, opens the door and sleeps.");
            this.assertStaysStill("by day, outside the house", DAY_CHECK_TICKS);
            this.nightFalls();
            this.assertWalksAtOnce();
            this.fallAsleepIn(
                    this.houseBed, "when the bed is in the house", WALK_AND_SLEEP_TIMEOUT_TICKS);
            this.sleepThroughTheNight();

            this.teleport(0.5D, 0.5D, TOWARD_THE_RED_BED);
            this.startScenario(
                    "you-first",
                    "Night falls and it starts to walk.",
                    "You press a movement key: it stops and leaves you up tonight.");
            this.nightFalls();
            this.assertWalksAtOnce();
            context.waitTicks(WALK_BEFORE_THE_KEY_TICKS);
            context.getInput().holdKeyFor(options -> options.keyLeft, SIDESTEP_TICKS);
            this.assertStaysAwake("after you moved", AWAKE_CHECK_TICKS);

            this.command("time set day");
            context.waitTicks(DAY_CHECK_TICKS);
            this.teleport(0.5D, IN_REACH_OF_THE_RED_BED_Z, TOWARD_THE_RED_BED);
            this.startScenario(
                    "stay-up",
                    "Night falls and it puts you to bed.",
                    "You leave the bed: it leaves you up until tomorrow.");
            this.nightFalls();
            this.fallAsleepIn(this.redBed, "before you leave the bed", 40);
            context.waitTicks(IN_BED_TICKS);
            context.getInput().pressKey(InputConstants.KEY_ESCAPE);
            context.waitFor(client -> !client.player.isSleeping(), 40);
            this.serverBedUses.set(0);
            this.clientBedUses.set(0);
            this.assertStaysAwake("after you left the bed", AWAKE_CHECK_TICKS);

            this.command("time set day");
            context.waitTicks(DAY_CHECK_TICKS);
            this.teleport(0.5D, RED_BED_FOUR_AND_A_HALF_BLOCKS_AWAY_Z, TOWARD_THE_RED_BED);
            this.startScenario(
                    "thunderstorm",
                    "Day and clear: nothing happens.",
                    "A thunderstorm comes: it walks to the bed and sleeps.");
            this.assertStaysStill("on a clear day", DAY_CHECK_TICKS);
            this.command("weather thunder");
            this.fallAsleepIn(this.redBed, "in the thunderstorm", THUNDER_TIMEOUT_TICKS);
            Showcase.hold(context);
        }
    }

    /**
     * Loads the pre-built scene, a saved structure, and checks the beds landed where the scenarios
     * expect them: a moved structure would otherwise show up only as a walk to the wrong place.
     */
    private void placeScene(final ServerLevel level) {
        final StructureTemplate scene =
                level.getServer()
                        .getStructureManager()
                        .get(SCENE)
                        .orElseThrow(
                                () ->
                                        new AssertionError(
                                                "The test scene " + SCENE + " is missing."));
        final BlockPos corner = this.redBed.offset(SCENE_CORNER_FROM_RED_BED);
        scene.placeInWorld(
                level,
                corner,
                corner,
                new StructurePlaceSettings(),
                level.getRandom(),
                Block.UPDATE_ALL);
        for (BlockPos head : new BlockPos[] {this.redBed, this.blueBed}) {
            final BlockState state = level.getBlockState(head);
            if (!(state.getBlock() instanceof BedBlock)
                    || state.getValue(BedBlock.PART) != BedPart.HEAD
                    || state.getValue(BedBlock.FACING) != Direction.SOUTH) {
                throw new AssertionError(
                        "Expected the scene to put a bed's head, facing south, at "
                                + head
                                + ", but found "
                                + state
                                + ".");
            }
        }
        if (level.getBlockState(this.redBed).getBlock() != Blocks.RED_BED
                || level.getBlockState(this.blueBed).getBlock() != Blocks.BLUE_BED) {
            throw new AssertionError(
                    "Expected the red bed at "
                            + this.redBed
                            + " and the blue bed at "
                            + this.blueBed
                            + ".");
        }
    }

    /** A raised house with a glass front, so its bed is in view: stairs, a door, then the bed. */
    private void buildHouse(final ServerLevel level) {
        final BlockPos corner = new BlockPos(HOUSE_X - 2, this.y, 4);
        for (BlockPos pos : BlockPos.betweenClosed(corner, corner.offset(4, 0, 6))) {
            level.setBlockAndUpdate(pos, Blocks.SPRUCE_PLANKS.defaultBlockState());
        }
        for (BlockPos pos :
                BlockPos.betweenClosed(corner.offset(0, 1, 1), corner.offset(4, 3, 1))) {
            level.setBlockAndUpdate(pos, Blocks.GLASS.defaultBlockState());
        }
        final BlockPos door = new BlockPos(HOUSE_X, this.y + 1, 5);
        level.setBlockAndUpdate(
                door.offset(0, -1, -2),
                Blocks.SPRUCE_STAIRS
                        .defaultBlockState()
                        .setValue(StairBlock.FACING, Direction.SOUTH));
        final BlockState lower =
                Blocks.SPRUCE_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH);
        level.setBlock(door, lower, Block.UPDATE_CLIENTS);
        level.setBlock(
                door.above(),
                lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
                Block.UPDATE_CLIENTS);
        final BlockState foot =
                Blocks.GREEN_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
        level.setBlock(this.houseBed.north(), foot, Block.UPDATE_CLIENTS);
        level.setBlock(
                this.houseBed, foot.setValue(BedBlock.PART, BedPart.HEAD), Block.UPDATE_CLIENTS);
    }

    /**
     * Sets daylight, lets the player settle where the scenario put them, empties the chat and only
     * then prints the step marker: the cut starts after the marker, so the clip opens on the
     * finished scene.
     */
    private void startScenario(final String id, final String title, final String expected) {
        this.command("time set day");
        this.context.waitTicks(SETTLE_TICKS);
        this.serverBedUses.set(0);
        this.clientBedUses.set(0);
        Showcase.clearChat(this.context);
        step(id, title, expected);
    }

<<<<<<< HEAD
=======
    /** The sky is dark enough to sleep in a storm by day, and the panel once called that night. */
    private void assertPanelNamesADaytimeStorm() {
        this.command("time set day");
        this.command("weather thunder");
        this.context.waitFor(
                client -> client.level.isThundering() && client.level.isDarkOutside(), 400);
        this.assertPanelSays("Day, thunderstorm");
    }

    private void assertPanelSays(final String state) {
        final List<String> panel = this.context.computeOnClient(DayNightCycleHud::text);
        if (!panel.contains(state) || !panel.contains("Dimension: Overworld")) {
            throw new AssertionError(
                    "Expected the panel to say "
                            + state
                            + " in the Overworld, but it says "
                            + panel);
        }
    }

>>>>>>> origin/fix/look-audit
    /** Dusk, ten ticks before night, then waits until the client sees night. */
    private void nightFalls() {
        this.command("time set " + TEN_TICKS_BEFORE_NIGHT);
        final int ticksToNight = this.context.waitFor(client -> client.level.isDarkOutside(), 100);
        ClientGameTestRecordingHud.log("Night fell after " + ticksToNight + " ticks of dusk");
    }

    private void assertWalksAtOnce() {
        final int ticksToWalk =
                this.context.waitFor(client -> client.player.input instanceof BedWalker, 20);
        if (ticksToWalk > TICKS_TO_ACT) {
            throw new AssertionError(
                    "Expected the walk to start within "
                            + TICKS_TO_ACT
                            + " ticks of the client"
                            + " seeing night, but it started "
                            + ticksToWalk
                            + " ticks later.");
        }
        ClientGameTestRecordingHud.log("Walking on tick " + ticksToWalk + " of the night");
    }

    /**
     * The in-reach scenario's bed is in view but not under the crosshair, so the mod has to turn to
     * it.
     */
    private void assertCrosshairOffTheBed() {
        final String onBed =
                this.context.computeOnClient(
                        client -> {
                            final HitResult crosshair =
                                    client.player.raycastHitResult(1.0F, client.player);
                            return crosshair instanceof BlockHitResult looked
                                            && client.level
                                                            .getBlockState(looked.getBlockPos())
                                                            .getBlock()
                                                    instanceof BedBlock
                                    ? looked.getBlockPos().toShortString()
                                    : null;
                        });
        if (onBed != null) {
            throw new AssertionError(
                    "Expected the crosshair beside the red bed, but it is on the bed at "
                            + onBed
                            + ".");
        }
    }

    /**
     * Stands the player at a spot and turns the view so both beds sit in the middle of it, half
     * each side: the yaw between them, the short way round. The position goes first, because the
     * turn is measured from where the player now is; the second teleport is absolute, since
     * relative coordinates in {@code /tp} resolve against the command source and would put the
     * player at the world spawn instead.
     */
    private void standBetweenTheBeds(final double x, final double z) {
        this.teleport(x, z, TOWARD_THE_RED_BED);
        final float yaw =
                this.context.computeOnClient(
                        client -> {
                            final Vec3 eye = client.player.getEyePosition();
                            final float toRed = BedLook.yawTo(eye, Vec3.atCenterOf(this.redBed));
                            final float toBlue = BedLook.yawTo(eye, Vec3.atCenterOf(this.blueBed));
                            return BedLook.normalizeYaw(
                                    toRed + Mth.wrapDegrees(toBlue - toRed) / 2.0F);
                        });
        this.command(
                "tp @a " + x + " " + this.y + " " + z + " " + yaw + " " + LOOK_DOWN_AT_THE_FLOOR);
        this.context.waitFor(
                client -> Math.abs(Mth.wrapDegrees(client.player.getYRot() - yaw)) < 1.0F, 40);
    }

    /**
     * The rule a player cannot break, checked on the client where the mod decided to use the bed:
     * the crosshair was on that bed, the player was within vanilla reach of it, and no interaction
     * range was changed.
     *
     * @return what the use broke, or null when it would have been a normal right click
     */
    private static @Nullable String unplayableUse(
            final LocalPlayer player, final BlockHitResult used) {
        final AttributeInstance blockRange =
                player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE);
        if (blockRange == null
                || blockRange.getValue() != 4.5D
                || !blockRange.getModifiers().isEmpty()) {
            return "the block interaction range is "
                    + (blockRange == null
                            ? "missing"
                            : blockRange.getValue() + " " + blockRange.getModifiers())
                    + " instead of vanilla's 4.5";
        }
        final AttributeInstance entityRange =
                player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE);
        if (entityRange == null
                || entityRange.getValue() != 3.0D
                || !entityRange.getModifiers().isEmpty()) {
            return "the entity interaction range is "
                    + (entityRange == null
                            ? "missing"
                            : entityRange.getValue() + " " + entityRange.getModifiers())
                    + " instead of vanilla's 3.0";
        }
        final HitResult crosshair = player.raycastHitResult(1.0F, player);
        if (!(crosshair instanceof BlockHitResult looked)
                || looked.getType() != HitResult.Type.BLOCK) {
            return "the crosshair was on nothing, not on the bed at " + used.getBlockPos();
        }
        if (!sameBed(player.level(), looked.getBlockPos(), used.getBlockPos())) {
            return "the crosshair was on "
                    + looked.getBlockPos()
                    + ", not on the bed at "
                    + used.getBlockPos();
        }
        if (!player.isWithinBlockInteractionRange(used.getBlockPos(), 0.0D)) {
            return "the bed at "
                    + used.getBlockPos()
                    + " was out of reach of "
                    + player.getEyePosition();
        }
        return null;
    }

    /**
     * The look the server has for the player when the use arrives, from the rotation of the last
     * move packet: an anti-cheat compares the use with it, so it must already be on the bed, as
     * after a player's own turn and click. {@code Entity#pick} would use the head rotation instead
     * (LivingEntity.java:3197), which in a test run still held the view from before the turn.
     *
     * @return what the server saw instead, or null when the server's view was on the bed
     */
    private static @Nullable String unseenByTheServer(
            final Player player, final BlockHitResult used) {
        final Vec3 eye = player.getEyePosition();
        final Vec3 end =
                eye.add(
                        player.calculateViewVector(player.getXRot(), player.getYRot())
                                .scale(player.blockInteractionRange()));
        final BlockHitResult seen =
                player.level()
                        .clip(
                                new ClipContext(
                                        eye,
                                        end,
                                        ClipContext.Block.OUTLINE,
                                        ClipContext.Fluid.NONE,
                                        player));
        if (seen.getType() == HitResult.Type.BLOCK
                && sameBed(player.level(), seen.getBlockPos(), used.getBlockPos())) {
            return null;
        }
        return "the server's view of the player (yaw "
                + player.getYRot()
                + ", pitch "
                + player.getXRot()
                + ") was on "
                + seen.getBlockPos().immutable()
                + " ("
                + seen.getType()
                + ") when the use of the bed at "
                + used.getBlockPos()
                + " arrived";
    }

    private static boolean sameBed(final Level level, final BlockPos first, final BlockPos second) {
        return level.getBlockState(first).getBlock() instanceof BedBlock
                && level.getBlockState(second).getBlock() instanceof BedBlock
                && bedHead(level, first).equals(bedHead(level, second));
    }

    private static BlockPos bedHead(final Level level, final BlockPos bed) {
        final BlockState state = level.getBlockState(bed);
        return state.getValue(BedBlock.PART) == BedPart.HEAD
                ? bed
                : bed.relative(state.getValue(BedBlock.FACING));
    }

    private void command(final String command) {
        this.server.runCommand(command);
    }

    private void teleport(final double x, final double z, final float yaw) {
        this.teleport(x, z, yaw, LOOK_DOWN_AT_THE_FLOOR);
    }

    private void teleport(final double x, final double z, final float yaw, final float pitch) {
        this.command("tp @a " + x + " " + this.y + " " + z + " " + yaw + " " + pitch);
        final BlockPos target = BlockPos.containing(x, this.y, z);
        this.context.waitFor(client -> client.player.blockPosition().equals(target), 100);
    }

    private void assertOutOfReach(final String when) {
        final boolean outOfReach =
                this.context.computeOnClient(
                        client ->
                                !inReachOfEitherHalf(client.player, this.redBed)
                                        && !inReachOfEitherHalf(client.player, this.blueBed));
        if (!outOfReach) {
            throw new AssertionError(
                    "Expected the player to be out of reach of both beds " + when + ".");
        }
        ClientGameTestRecordingHud.log("Out of reach of both beds " + when);
    }

    private void assertInReach(final String when) {
        final boolean inReach =
                this.context.computeOnClient(
                        client -> inReachOfEitherHalf(client.player, this.redBed));
        if (!inReach) {
            throw new AssertionError("Expected the red bed to be in reach " + when + ".");
        }
        ClientGameTestRecordingHud.log("The red bed is in reach " + when);
    }

    /**
     * The mod measures reach to the nearer half of the bed, so the player may be in reach of the
     * foot and not the head.
     */
    private static boolean inReachOfEitherHalf(final LocalPlayer player, final BlockPos head) {
        final BlockPos foot = head.relative(Direction.NORTH);
        return AutoSleeper.inReach(player, head) || AutoSleeper.inReach(player, foot);
    }

    private void assertStaysStill(final String when, final int ticks) {
        final Vec3 start = this.context.computeOnClient(client -> client.player.position());
        final float yaw = this.context.computeOnClient(client -> client.player.getYRot());
        final float pitch = this.context.computeOnClient(client -> client.player.getXRot());
        this.context.waitTicks(ticks);
        final Vec3 moved =
                this.context.computeOnClient(client -> client.player.position().subtract(start));
        if (moved.length() > 0.1D) {
            throw new AssertionError(
                    "Expected the player to stay put " + when + ", but they moved " + moved + ".");
        }
        final float yawAfter = this.context.computeOnClient(client -> client.player.getYRot());
        final float pitchAfter = this.context.computeOnClient(client -> client.player.getXRot());
        if (Math.abs(yawAfter - yaw) > 1.0E-3F || Math.abs(pitchAfter - pitch) > 1.0E-3F) {
            throw new AssertionError(
                    "Expected the view to stay put "
                            + when
                            + ", but it turned from "
                            + yaw
                            + "/"
                            + pitch
                            + " to "
                            + yawAfter
                            + "/"
                            + pitchAfter
                            + ".");
        }
        this.assertSleepingPos(Optional.empty(), when);
        final int uses = this.serverBedUses.get();
        if (uses != 0) {
            throw new AssertionError(
                    "Expected no bed use " + when + ", but the server saw " + uses + ".");
        }
        ClientGameTestRecordingHud.log("Nothing happened for " + ticks + " ticks " + when);
        this.assertNoUnplayableUse();
    }

    private void fallAsleepIn(final BlockPos bed, final String when, final int timeoutTicks) {
        this.context.waitFor(client -> client.player.isSleeping(), timeoutTicks);
        this.assertSleepingPos(Optional.of(bed), when);
        this.assertNoUnplayableUse();
        final int clientUses = this.clientBedUses.get();
        if (clientUses == 0) {
            throw new AssertionError(
                    "The client never ran a bed use "
                            + when
                            + ", so the look-at-bed and reach rules were not checked.");
        }
        final long dayTime =
                this.context.computeOnClient(
                        client ->
                                Math.floorMod(
                                        client.level.getDayTime(),
                                        SharedConstants.TICKS_PER_GAME_DAY));
        ClientGameTestRecordingHud.log(
                "Asleep in the "
                        + (bed.equals(this.redBed)
                                ? "red"
                                : bed.equals(this.blueBed) ? "blue" : "green")
                        + " bed at "
                        + dayTime
                        + ": "
                        + clientUses
                        + " client and "
                        + this.serverBedUses.get()
                        + " server use");
    }

    private void assertNoUnplayableUse() {
        final String unplayable = this.unplayableBedUse.get();
        if (unplayable != null) {
            throw new AssertionError("AutoSleep used a bed as no player could: " + unplayable);
        }
    }

    private void sleepThroughTheNight() {
        this.assertPanelSays("Night");
        // Count from before the wake-up, so an attempt sent in the very tick the player wakes is
        // not missed.
        this.serverBedUses.set(0);
        this.clientBedUses.set(0);
        this.context.waitFor(client -> !client.player.isSleeping(), WAKE_UP_TIMEOUT_TICKS);
        ClientGameTestRecordingHud.log("Woke up: the night was skipped");
        this.assertStaysAwake("after waking up in the morning", AWAKE_CHECK_TICKS);
    }

    private void assertStaysAwake(final String when, final int ticks) {
        this.context.waitTicks(ticks);
        this.assertSleepingPos(Optional.empty(), when);
        final int uses = this.serverBedUses.get();
        if (uses != 0) {
            throw new AssertionError(
                    "Expected no bed use " + when + ", but the server saw " + uses + ".");
        }
        ClientGameTestRecordingHud.log("Awake for " + ticks + " ticks " + when + ": no bed use");
        this.assertNoUnplayableUse();
    }

    private void assertSleepingPos(final Optional<BlockPos> expected, final String when) {
        final Optional<BlockPos> actual =
                this.context.computeOnClient(client -> client.player.getSleepingPos());
        if (!actual.equals(expected)) {
            throw new AssertionError(
                    "Expected the player's bed "
                            + when
                            + " to be "
                            + expected
                            + ", but was "
                            + actual
                            + ".");
        }
    }
}
