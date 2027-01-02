package io.github.brainage04.autosleep;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

// Unsynced BED_RULE: ask the integrated server, guard remote play (EnvironmentAttributes.java:105).
public final class AutoSleeper {
    static final int RETRY_INTERVAL_TICKS = 20;

    static final int MISSED_LOOK_RETRY_TICKS = 2;

    static final int TRIES_PER_BED = 3;

    static final String BED_UNUSABLE_MESSAGE = "autosleep.message.bed_unusable";
    static final String BED_UNREACHABLE_MESSAGE = "autosleep.message.bed_unreachable";
    static final String BED_NOT_SAFE_MESSAGE = "autosleep.message.bed_not_safe";
    static final String STOPPED_MESSAGE = "autosleep.message.stopped";

    static final int NOT_SAFE_RETRY_TICKS = 100;

    static final int NOT_SAFE_GIVE_UP_TICKS = 600;

    static final int WALK_DEADLINE_TICKS = 600;

    private static final int SEARCH_RADIUS_HORIZONTAL = 24;
    private static final int SEARCH_RADIUS_VERTICAL = 6;

    // The server reach check is private (1.21.11 ServerPlayer.java:1242-1245).
    private static final double BED_RANGE_HORIZONTAL = 3.0D;

    private static final double BED_RANGE_VERTICAL = 2.0D;

    static final int TIME_SYNC_TICKS = 20;

    private int cooldownTicks;

    private @Nullable Night sleepingNight;

    private @Nullable ClientLevel lastLevel;

    private @Nullable LocalPlayer lastPlayer;

    private int levelTicks;

    private boolean maySleepHere;

    private @Nullable Night stayUp;

    // The server can set spawn before refusing for monsters (ServerPlayer.java:1192-1211).
    private @Nullable NotSafe notSafe;

    private int notSafeTicks;

    private final Map<Question, Integer> failedTries = new HashMap<>();

    private @Nullable Object failedWorld;

    /** Opened from its own doorway tonight: found shut again, it counts as a failed try. */
    private @Nullable BlockPos openedDoor;

    /** Until the server has had time to answer the last use of {@link #openedDoor}. */
    private int doorWaitTicks;

    private @Nullable Aim aim;

    private @Nullable Question usedBed;

    private final BedWalker walker = new BedWalker();

    private @Nullable Walk walk;

    private int walkTicks;

    private volatile @Nullable ServerAnswer serverAnswer;

    private @Nullable Question lastQuestion;
    private boolean awaitingPermission;

    public void tick(final Minecraft minecraft) {
        final LocalPlayer player = minecraft.player;
        final ClientLevel level = minecraft.level;
        @Nullable final Object world = world(minecraft);
        final boolean levelChanged = level != this.lastLevel;
        if (levelChanged || player != this.lastPlayer) {
            if (levelChanged) {
                this.levelTicks = 0;
            }
            this.stopWalking();
            this.lastLevel = level;
            this.lastPlayer = player;
            this.cooldownTicks = 0;
            this.sleepingNight = null;
            this.clearTransient();
        } else if (counts(minecraft, EnumClock.WORLD)) {
            this.levelTicks++;
        }

        final boolean sleeping = player != null && player.isSleeping();
        if (this.sleepingNight != null && !sleeping && player != null && level != null) {
            this.stayUp = nightToStayUpAfterWake(this.sleepingNight, world, dayOf(level));
        }
        if (!sleeping || level == null) {
            this.sleepingNight = null;
        } else if (this.sleepingNight == null) {
            this.sleepingNight = Night.of(world, level);
        }

        if (player == null || level == null || minecraft.gameMode == null) {
            this.stopWalking();
            this.clearTransient();
            this.maySleepHere = false;
            return;
        }
        if (sleeping) {
            this.stopWalking();
            this.clearTransient();
            return;
        }

        final IntegratedServer server = minecraft.getSingleplayerServer();
        final boolean allowedNow =
                server != null
                        ? clientRuleAllows(level, player.blockPosition())
                        : remoteServerAllows(level, player.blockPosition());
        if (!Objects.equals(world, this.failedWorld)) {
            this.failedTries.clear();
            this.failedWorld = world;
        }
        if (this.levelTicks > TIME_SYNC_TICKS) {
            if (!this.failedTries.isEmpty()) {
                this.failedTries
                        .keySet()
                        .removeIf(bed -> bed.night().isOver(world, level, allowedNow));
            }
            if (this.stayUp != null && this.stayUp.isOver(world, level, allowedNow)) {
                this.stayUp = null;
            }
            if (this.notSafe != null && this.notSafe.night().isOver(world, level, allowedNow)) {
                this.notSafe = null;
            }
        }
        if (!allowedNow) {
            this.stopWalking();
            this.clearTransient();
            this.maySleepHere = false;
            return;
        }
        if (!this.maySleepHere) {
            this.maySleepHere = true;
            this.cooldownTicks = 0;
        }
        if (this.stayUp != null && this.stayUp.inDimension(world, level)) {
            return;
        }

        final boolean playerCanAct = counts(minecraft, EnumClock.PLAYER);
        if (this.walk != null && !playerCanAct) {
            this.walker.release(player);
            discardMovementPresses(minecraft.options);
        } else if (this.walk != null) {
            final Walk current = this.walk;
            if (movementKeyPressed(minecraft.options)) {
                this.stopWalking();
                this.stayUp = Night.of(world, level);
                tell(player, Component.translatable(STOPPED_MESSAGE));
                return;
            }
            if (player.isPassenger()) {
                this.stopWalking();
            } else if (++this.walkTicks > WALK_DEADLINE_TICKS) {
                this.stopWalking();
                this.fail(player, current.bed(), TRIES_PER_BED, BED_UNREACHABLE_MESSAGE);
                this.cooldownTicks = 0;
            } else if (inReach(player, current.target())
                            && (this.walker.arrived() || sees(player, level, current.target()))
                    || !this.walker.steer(minecraft, player)) {
                this.cooldownTicks = 0;
            }
        }
        this.forgetGoneNotSafeBed(world, level);
        if (this.notSafe != null
                && !this.notSafe.givenUp()
                && this.notSafe.night().inWorld(world)
                && counts(minecraft, EnumClock.WORLD)
                && ++this.notSafeTicks > NOT_SAFE_GIVE_UP_TICKS) {
            this.notSafe = this.notSafe.givenUpNow();
            tellGivenUp(player, BED_NOT_SAFE_MESSAGE, this.notSafe.head());
        }
        if (!playerCanAct) {
            this.aim = null;
            return;
        }
        if (this.doorWaitTicks > 0) {
            this.doorWaitTicks--;
        }
        if (this.aim != null) {
            final Aim aimed = this.aim;
            this.aim = null;
            this.use(minecraft, player, level, aimed);
            return;
        }
        // A singleplayer rule check is asynchronous. Act on its reply instead of walking
        // past a reachable bed or spending a full retry interval waiting for the first step.
        if (this.awaitingPermission) {
            final ServerAnswer answer = this.serverAnswer;
            if (answer != null && answer.question() == this.lastQuestion) {
                this.awaitingPermission = false;
                if (answer.maySleep()) {
                    this.cooldownTicks = 0;
                }
            }
        }
        if (this.cooldownTicks > 0) {
            this.cooldownTicks--;
            return;
        }
        this.cooldownTicks = RETRY_INTERVAL_TICKS;
        if (this.usedBed != null) {
            this.fail(player, this.usedBed, 1, BED_UNUSABLE_MESSAGE);
            this.usedBed = null;
        }

        final Question previousQuestion = this.lastQuestion;
        final ServerAnswer previousAnswer = this.serverAnswer;
        this.lastQuestion = null;
        this.serverAnswer = null;

        final Night night = Night.of(world, level);
        final BlockPos bed = this.findNearestBed(world, level, player, night);
        if (bed == null) {
            this.stopWalking();
            return;
        }
        final Question question = new Question(night, bedHead(level, bed));
        if (server != null
                && !this.integratedServerAllows(
                        server, question, previousQuestion, previousAnswer)) {
            this.stopWalking();
            return;
        }

        final boolean waitsForMonsters = this.waitsForMonsters(world);
        final boolean arrived =
                this.walk != null && this.walk.bed().equals(question) && this.walker.arrived();
        if (inReach(player, bed) && (waitsForMonsters || arrived || sees(player, level, bed))) {
            this.lookAt(player, question, bed);
        } else if (waitsForMonsters) {
            this.stopWalking();
        } else {
            this.walkTo(minecraft, player, question, bed);
        }
    }

    public void frame(final Minecraft minecraft) {
        if (this.walk != null
                && minecraft.player == this.lastPlayer
                && minecraft.level == this.lastLevel) {
            this.walker.frame(
                    minecraft.player,
                    minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false));
        }
    }

    private void use(
            final Minecraft minecraft,
            final LocalPlayer player,
            final ClientLevel level,
            final Aim aimed) {
        if (!(level.getBlockState(aimed.target()).getBlock() instanceof BedBlock)
                || !inReach(player, aimed.target())
                || usesHeldItem(player)) {
            return;
        }
        final HitResult hit = player.raycastHitResult(1.0F, player);
        if (!(hit instanceof BlockHitResult blockHit)
                || blockHit.getType() != HitResult.Type.BLOCK
                || !sameBed(level, blockHit.getBlockPos(), aimed.target())) {
            if (hit instanceof BlockHitResult door
                    && isClosedDoor(level.getBlockState(door.getBlockPos()))
                    && !this.waitsForMonsters(world(minecraft))) {
                this.openDoor(minecraft, player, aimed.bed(), door);
                return;
            }
            this.fail(player, aimed.bed(), 1, BED_UNUSABLE_MESSAGE);
            this.cooldownTicks = MISSED_LOOK_RETRY_TICKS;
            return;
        }
        minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, blockHit);
        this.usedBed = aimed.bed();
    }

    private void openDoor(
            final Minecraft minecraft,
            final LocalPlayer player,
            final Question bed,
            final BlockHitResult door) {
        if (door.getBlockPos().equals(this.openedDoor)) {
            if (this.doorWaitTicks > 0) {
                this.cooldownTicks = this.doorWaitTicks;
                return;
            }
            this.fail(player, bed, 1, BED_UNUSABLE_MESSAGE);
            if (this.givenUp(bed)) {
                return;
            }
        }
        minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, door);
        this.openedDoor = door.getBlockPos();
        this.doorWaitTicks = RETRY_INTERVAL_TICKS;
        this.cooldownTicks = MISSED_LOOK_RETRY_TICKS;
    }

    private static boolean usesHeldItem(final LocalPlayer player) {
        return player.isSecondaryUseActive()
                && (!player.getMainHandItem().isEmpty() || !player.getOffhandItem().isEmpty());
    }

    private void fail(
            final LocalPlayer player, final Question bed, final int tries, final String message) {
        final int before = this.failedTries.getOrDefault(bed, 0);
        final int after = Math.min(TRIES_PER_BED, before + tries);
        this.failedTries.put(bed, after);
        if (before < TRIES_PER_BED && after == TRIES_PER_BED) {
            tellGivenUp(player, message, bed.head());
        }
    }

    private static void tellGivenUp(
            final LocalPlayer player, final String message, final BlockPos head) {
        tell(
                player,
                Component.translatable(message, head.getX(), head.getY(), head.getZ())
                        .withStyle(ChatFormatting.RED));
    }

    private static void tell(final LocalPlayer player, final Component message) {
        player.displayClientMessage(
                Component.empty()
                        .append(
                                Component.literal("[" + AutoSleep.MOD_NAME + "] ")
                                        .withStyle(ChatFormatting.GRAY))
                        .append(message),
                false);
    }

    private boolean givenUp(final Question bed) {
        return this.failedTries.getOrDefault(bed, 0) >= TRIES_PER_BED;
    }

    public void onGameMessage(final Component message, final boolean overlay) {
        final Component notSafeMessage = Player.BedSleepingProblem.NOT_SAFE.message();
        if (overlay
                && this.usedBed != null
                && notSafeMessage != null
                && message.getContents().equals(notSafeMessage.getContents())) {
            final NotSafe refused = new NotSafe(this.usedBed.night(), this.usedBed.head(), false);
            if (this.notSafe == null || !this.notSafe.isBed(refused)) {
                this.notSafe = refused;
                this.notSafeTicks = 0;
            }
            this.usedBed = null;
            this.cooldownTicks = NOT_SAFE_RETRY_TICKS;
        }
    }

    private void clearTransient() {
        this.openedDoor = null;
        this.doorWaitTicks = 0;
        this.aim = null;
        this.usedBed = null;
        this.lastQuestion = null;
        this.serverAnswer = null;
        this.awaitingPermission = false;
    }

    /** The night whose wake leaves the player up, or null when the new day has already arrived. */
    static @Nullable Night nightToStayUpAfterWake(
            @Nullable final Night slept,
            @Nullable final Object currentWorld,
            final long currentDay) {
        return slept != null && slept.inWorld(currentWorld) && slept.day() == currentDay
                ? slept
                : null;
    }

    private static boolean sameBed(
            final ClientLevel level, final BlockPos first, final BlockPos second) {
        return level.getBlockState(first).getBlock() instanceof BedBlock
                && level.getBlockState(second).getBlock() instanceof BedBlock
                && bedHead(level, first).equals(bedHead(level, second));
    }

    private boolean integratedServerAllows(
            final IntegratedServer server,
            final Question question,
            @Nullable final Question previousQuestion,
            @Nullable final ServerAnswer previousAnswer) {
        this.lastQuestion = question;
        server.execute(() -> this.serverAnswer = askServer(server, question));
        final boolean answered =
                previousAnswer != null
                        && previousAnswer.question() == previousQuestion
                        && question.equals(previousQuestion);
        this.awaitingPermission = !answered;
        return answered && previousAnswer.maySleep();
    }

    private static ServerAnswer askServer(final IntegratedServer server, final Question question) {
        final ServerLevel level =
                server.isSameThread() ? server.getLevel(question.night().dimension()) : null;
        boolean maySleep = false;
        if (level != null) {
            final BedRule rule =
                    level.environmentAttributes()
                            .getValue(EnvironmentAttributes.BED_RULE, question.head());
            maySleep = !rule.explodes() && rule.canSleep(level);
        }
        return new ServerAnswer(question, maySleep);
    }

    private static boolean clientRuleAllows(final ClientLevel level, final BlockPos pos) {
        final BedRule rule =
                level.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos);
        return !rule.explodes() && rule.canSleep(level);
    }

    private static boolean remoteServerAllows(final ClientLevel level, final BlockPos pos) {
        // vanilla-identity: BED_RULE is unsynced (1.21.11 EnvironmentAttributes.java:105-107).
        if (!level.dimensionTypeRegistration()
                .is(key -> key.identifier().getNamespace().equals(Identifier.DEFAULT_NAMESPACE))) {
            return false;
        }
        return clientRuleAllows(level, pos);
    }

    private static BlockPos bedHead(final ClientLevel level, final BlockPos bed) {
        final BlockState state = level.getBlockState(bed);
        return state.getValue(BedBlock.PART) == BedPart.HEAD
                ? bed
                : bed.relative(state.getValue(BedBlock.FACING));
    }

    private void forgetGoneNotSafeBed(@Nullable final Object world, final ClientLevel level) {
        if (this.notSafe != null
                && this.notSafe.night().inDimension(world, level)
                && level.isLoaded(this.notSafe.head())
                && !(level.getBlockState(this.notSafe.head()).getBlock() instanceof BedBlock)) {
            this.notSafe = null;
        }
    }

    private @Nullable BlockPos findNearestBed(
            @Nullable final Object world,
            final ClientLevel level,
            final LocalPlayer player,
            final Night night) {
        final BlockPos origin = player.blockPosition();
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (BlockPos pos :
                BlockPos.betweenClosed(
                        origin.offset(
                                -SEARCH_RADIUS_HORIZONTAL,
                                -SEARCH_RADIUS_VERTICAL,
                                -SEARCH_RADIUS_HORIZONTAL),
                        origin.offset(
                                SEARCH_RADIUS_HORIZONTAL,
                                SEARCH_RADIUS_VERTICAL,
                                SEARCH_RADIUS_HORIZONTAL))) {
            final double distance =
                    player.distanceToSqr(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
            if (distance >= nearestDistance
                    || !(level.getBlockState(pos).getBlock() instanceof BedBlock)) {
                continue;
            }
            final BlockPos head = bedHead(level, pos);
            if (!this.givenUp(new Question(night, head))
                    && (this.notSafe == null || this.notSafe.allows(world, level, head))) {
                nearest = pos.immutable();
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    static boolean inReach(final LocalPlayer player, final BlockPos bed) {
        final Vec3 bottomCenter = Vec3.atBottomCenterOf(bed);
        return Math.abs(player.getX() - bottomCenter.x) <= BED_RANGE_HORIZONTAL
                && Math.abs(player.getY() - bottomCenter.y) <= BED_RANGE_VERTICAL
                && Math.abs(player.getZ() - bottomCenter.z) <= BED_RANGE_HORIZONTAL
                && player.isWithinBlockInteractionRange(bed, 0.0D);
    }

    private boolean waitsForMonsters(@Nullable final Object world) {
        return this.notSafe != null && this.notSafe.night().inWorld(world);
    }

    /** In the doorway itself, a door that closes on the bed's side is still in front of the bed. */
    private static boolean isClosedDoor(final BlockState state) {
        return DoorBlock.isWoodenDoor(state) && !state.getValue(DoorBlock.OPEN);
    }

    /** Whether no block, such as a closed door, stands between the player's eyes and the bed. */
    private static boolean sees(
            final LocalPlayer player, final ClientLevel level, final BlockPos bed) {
        final BlockHitResult hit =
                level.clip(
                        new ClipContext(
                                player.getEyePosition(),
                                Vec3.atCenterOf(bed),
                                ClipContext.Block.OUTLINE,
                                ClipContext.Fluid.NONE,
                                player));
        return sameBed(level, hit.getBlockPos(), bed);
    }

    /** Ends a walk and looks at the bed, to use it on the next tick. */
    private void lookAt(final LocalPlayer player, final Question bed, final BlockPos target) {
        this.stopWalking();
        if (!usesHeldItem(player)) {
            BedLook.lookAt(player, Vec3.atCenterOf(target));
            this.aim = new Aim(bed, target);
        }
    }

    /** Starts a walk, or finds the path again each second of one: the world may have changed. */
    private void walkTo(
            final Minecraft minecraft,
            final LocalPlayer player,
            final Question bed,
            final BlockPos target) {
        if (!player.onGround() && !player.isInWater()
                || player.isPassenger()
                || this.walker.brakes()) {
            return;
        }
        final boolean newWalk = this.walk == null || !this.walk.bed().equals(bed);
        if (this.walk == null && movementKeyDown(minecraft.options)) {
            return;
        }
        if (!this.walker.findPath(player, target)) {
            if (this.walk != null && this.walker.brake(player)) {
                return;
            }
            if (inReach(player, target)) {
                this.lookAt(player, bed, target);
                return;
            }
            this.stopWalking();
            this.fail(player, bed, TRIES_PER_BED, BED_UNREACHABLE_MESSAGE);
            this.cooldownTicks = 0;
            return;
        }
        if (newWalk) {
            this.walkTicks = 0;
        }
        // A walk that goes on was steered this tick: again would turn the view twice.
        if (this.walk == null) {
            discardMovementPresses(minecraft.options);
            this.walker.steer(minecraft, player);
        }
        this.walk = new Walk(bed, target);
    }

    private void stopWalking() {
        if (this.walk != null) {
            this.walker.stop(this.lastPlayer);
            this.walk = null;
        }
    }

    private static KeyMapping[] movementKeys(final Options options) {
        return new KeyMapping[] {
            options.keyUp,
            options.keyDown,
            options.keyLeft,
            options.keyRight,
            options.keyJump,
            options.keyShift
        };
    }

    private static boolean movementKeyDown(final Options options) {
        for (final KeyMapping key : movementKeys(options)) {
            if (key.isDown()) {
                return true;
            }
        }
        return false;
    }

    /** Also a press that ended before this tick, which vanilla counts but never reads. */
    private static boolean movementKeyPressed(final Options options) {
        for (final KeyMapping key : movementKeys(options)) {
            if (key.isDown() || key.consumeClick()) {
                return true;
            }
        }
        return false;
    }

    private static void discardMovementPresses(final Options options) {
        for (final KeyMapping key : movementKeys(options)) {
            while (key.consumeClick()) {}
        }
    }

    private record Question(Night night, BlockPos head) {}

    private record ServerAnswer(Question question, boolean maySleep) {}

    private record Aim(Question bed, BlockPos target) {}

    private record Walk(Question bed, BlockPos target) {}

    record Night(@Nullable Object world, ResourceKey<Level> dimension, long day) {
        static Night of(@Nullable final Object world, final ClientLevel level) {
            return new Night(world, level.dimension(), dayOf(level));
        }

        boolean inWorld(@Nullable final Object currentWorld) {
            return Objects.equals(this.world, currentWorld);
        }

        boolean inDimension(@Nullable final Object currentWorld, final ClientLevel level) {
            return this.inDimension(currentWorld, level.dimension());
        }

        boolean inDimension(
                @Nullable final Object currentWorld, final ResourceKey<Level> dimension) {
            return this.inWorld(currentWorld) && dimension.equals(this.dimension);
        }

        boolean isOver(
                @Nullable final Object currentWorld,
                final ClientLevel level,
                final boolean allowedNow) {
            return this.isOver(currentWorld, level.dimension(), dayOf(level), allowedNow);
        }

        boolean isOver(
                @Nullable final Object currentWorld,
                final ResourceKey<Level> dimension,
                final long currentDay,
                final boolean allowedNow) {
            return this.inWorld(currentWorld)
                    && (currentDay != this.day || dimension.equals(this.dimension) && !allowedNow);
        }
    }

    record NotSafe(Night night, BlockPos head, boolean givenUp) {
        boolean isBed(final NotSafe other) {
            return this.night.equals(other.night()) && this.head.equals(other.head());
        }

        NotSafe givenUpNow() {
            return new NotSafe(this.night, this.head, true);
        }

        boolean allows(
                @Nullable final Object currentWorld,
                final ClientLevel level,
                final BlockPos bedHead) {
            return this.allows(currentWorld, level.dimension(), bedHead);
        }

        boolean allows(
                @Nullable final Object currentWorld,
                final ResourceKey<Level> dimension,
                final BlockPos bedHead) {
            return !this.night.inWorld(currentWorld)
                    || !this.givenUp
                            && this.night.inDimension(currentWorld, dimension)
                            && this.head.equals(bedHead);
        }
    }

    private enum EnumClock {
        WORLD,

        PLAYER
    }

    private static boolean counts(final Minecraft minecraft, final EnumClock clock) {
        if (minecraft.isPaused()) {
            return false;
        }
        return switch (clock) {
            case WORLD -> true;
            case PLAYER ->
                    minecraft.screen == null
                            && minecraft.player != null
                            && !minecraft.player.isSpectator();
        };
    }

    private static @Nullable Object world(final Minecraft minecraft) {
        final IntegratedServer server = minecraft.getSingleplayerServer();
        if (server != null) {
            return server.getWorldPath(LevelResource.ROOT);
        }
        final ServerData serverData = minecraft.getCurrentServer();
        return serverData != null ? serverData.ip : null;
    }

    private static long dayOf(final ClientLevel level) {
        return level.getDayTime() / SharedConstants.TICKS_PER_GAME_DAY;
    }
}
