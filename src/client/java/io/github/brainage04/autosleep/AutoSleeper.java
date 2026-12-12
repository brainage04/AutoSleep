package io.github.brainage04.autosleep;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.command.ICommand;
import baritone.api.command.registry.Registry;
import baritone.api.event.events.PathEvent;
import baritone.api.event.listener.AbstractGameEventListener;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.process.IBaritoneProcess;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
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
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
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

    private boolean wasSleeping;

    private @Nullable ClientLevel lastLevel;

    private int levelTicks;

    private boolean maySleepHere;

    private @Nullable Night stayUp;

    // The server can set spawn before refusing for monsters (ServerPlayer.java:1192-1211).
    private @Nullable NotSafe notSafe;

    private int notSafeTicks;

    private int commandDepth;

    private boolean playerChatControl;

    private final Map<Question, Integer> failedTries = new HashMap<>();

    private @Nullable Aim aim;

    private @Nullable Question usedBed;

    private @Nullable Walk walk;

    private int walkTicks;

    private boolean walkFailed;

    private volatile @Nullable ServerAnswer serverAnswer;

    private @Nullable Question lastQuestion;

    AutoSleeper() {
        final Settings settings = BaritoneAPI.getSettings();
        this.playerChatControl = settings.chatControl.value;
        // Let chat like "help me" reach the server (SafeguardsClientGameTest.java:277-288).
        settings.chatControl.value = false;
        this.wrapCommands();
        baritone()
                .getGameEventHandler()
                .registerEventListener(
                        new AbstractGameEventListener() {
                            @Override
                            public void onPathEvent(final PathEvent event) {
                                if (event == PathEvent.CALC_FAILED
                                        && AutoSleeper.this.walk != null
                                        && ownsWalk(AutoSleeper.this.walk)) {
                                    AutoSleeper.this.walkFailed = true;
                                }
                            }
                        });
    }

    public void tick(final Minecraft minecraft) {
        final LocalPlayer player = minecraft.player;
        final ClientLevel level = minecraft.level;
        final boolean sleeping = player != null && player.isSleeping();
        if (this.wasSleeping && !sleeping && player != null && level != null) {
            this.stayUp = Night.of(world(minecraft), level);
        }
        this.wasSleeping = sleeping;
        if (level != this.lastLevel) {
            this.lastLevel = level;
            this.levelTicks = 0;
        } else if (counts(minecraft, EnumClock.WORLD)) {
            this.levelTicks++;
        }

        if (player == null || level == null || minecraft.gameMode == null) {
            this.endWalk();
            this.startNewNight();
            this.maySleepHere = false;
            return;
        }
        if (sleeping) {
            this.stopWalking();
            this.lastQuestion = null;
            this.aim = null;
            this.usedBed = null;
            return;
        }

        final IntegratedServer server = minecraft.getSingleplayerServer();
        final boolean allowedNow =
                server != null
                        ? clientRuleAllows(level, player.blockPosition())
                        : remoteServerAllows(level, player.blockPosition());
        @Nullable final Object world = world(minecraft);
        if (this.levelTicks > TIME_SYNC_TICKS) {
            if (this.stayUp != null && this.stayUp.isOver(world, level, allowedNow)) {
                this.stayUp = null;
            }
            if (this.notSafe != null && this.notSafe.night().isOver(world, level, allowedNow)) {
                this.notSafe = null;
            }
        }
        if (!allowedNow) {
            this.stopWalking();
            this.startNewNight();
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
        if (this.walk != null) {
            final Walk ended = this.walk;
            if (this.walkFailed || playerCanAct && ++this.walkTicks > WALK_DEADLINE_TICKS) {
                this.stopWalking();
                this.fail(player, ended.bed(), TRIES_PER_BED, BED_UNREACHABLE_MESSAGE);
                this.cooldownTicks = 0;
            } else if (!ownsWalk(ended)) {
                this.stopWalking();
                if (inReach(player, ended.target())) {
                    this.cooldownTicks = 0;
                }
            }
        }
        this.forgetGoneNotSafeBed(world, level);
        if (this.notSafe != null
                && !this.notSafe.givenUp()
                && this.notSafe.night().inWorld(world)
                && counts(minecraft, EnumClock.WORLD)
                && ++this.notSafeTicks > NOT_SAFE_GIVE_UP_TICKS) {
            this.notSafe = this.notSafe.givenUpNow();
            tell(player, BED_NOT_SAFE_MESSAGE, this.notSafe.head());
        }
        if (!playerCanAct || this.walk == null && baritoneBusy()) {
            this.aim = null;
            return;
        }
        if (this.aim != null) {
            final Aim aimed = this.aim;
            this.aim = null;
            this.use(minecraft, player, level, aimed);
            return;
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

        final BlockPos bed = this.findNearestBed(world, level, player);
        if (bed == null) {
            this.stopWalking();
            return;
        }
        final Question question = new Question(level, bedHead(level, bed));
        if (server != null
                && !this.integratedServerAllows(
                        server, question, previousQuestion, previousAnswer)) {
            this.stopWalking();
            return;
        }

        if (inReach(player, bed)) {
            this.stopWalking();
            if (!usesHeldItem(player)) {
                lookAt(player, bed);
                this.aim = new Aim(question, bed);
            }
        } else if (this.notSafe != null && this.notSafe.night().inWorld(world)) {
            this.stopWalking();
        } else if (this.walk == null || !this.walk.bed().equals(question)) {
            this.walkTo(question, bed);
        }
    }

    private static void lookAt(final LocalPlayer player, final BlockPos bed) {
        final Vec3 eye = player.getEyePosition();
        final Vec3 target = Vec3.atCenterOf(bed);
        final float yaw = BedLook.normalizeYaw(BedLook.yawTo(eye, target));
        final float pitch = BedLook.pitchTo(eye, target);
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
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
            this.fail(player, aimed.bed(), 1, BED_UNUSABLE_MESSAGE);
            this.cooldownTicks = MISSED_LOOK_RETRY_TICKS;
            return;
        }
        minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, blockHit);
        this.usedBed = aimed.bed();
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
            tell(player, message, bed.head());
        }
    }

    private static void tell(final LocalPlayer player, final String message, final BlockPos head) {
        player.displayClientMessage(
                Component.translatable(message, head.getX(), head.getY(), head.getZ()), false);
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
            final NotSafe refused =
                    new NotSafe(
                            Night.of(world(Minecraft.getInstance()), this.usedBed.level()),
                            this.usedBed.head(),
                            false);
            if (this.notSafe == null || !this.notSafe.isBed(refused)) {
                this.notSafe = refused;
                this.notSafeTicks = 0;
            }
            this.usedBed = null;
            this.cooldownTicks = NOT_SAFE_RETRY_TICKS;
        }
    }

    private void startNewNight() {
        this.failedTries.clear();
        this.aim = null;
        this.usedBed = null;
        this.lastQuestion = null;
        this.serverAnswer = null;
    }

    private void wrapCommands() {
        final Registry<ICommand> registry = baritone().getCommandManager().getRegistry();
        final List<ICommand> commands = new ArrayList<>(registry.entries);
        commands.forEach(registry::unregister);
        // Baritone prepends commands, so reverse to keep precedence (Registry.java:71-78).
        for (ICommand command : commands.reversed()) {
            registry.register(new PlayerCommand(command, this));
        }
    }

    void beforePlayerCommand() {
        if (this.commandDepth++ > 0) {
            return;
        }
        BaritoneAPI.getSettings().chatControl.value = this.playerChatControl;
        final Minecraft minecraft = Minecraft.getInstance();
        final LocalPlayer player = minecraft.player;
        final ClientLevel level = minecraft.level;
        @Nullable final Object world = world(minecraft);
        final boolean waitingOutMonsters =
                this.notSafe != null
                        && !this.notSafe.givenUp()
                        && this.notSafe.night().inWorld(world);
        if ((this.walk != null || waitingOutMonsters) && player != null && level != null) {
            this.stopWalking();
            this.stayUp = Night.of(world, level);
            if (waitingOutMonsters) {
                this.notSafe = this.notSafe.givenUpNow();
            }
            player.displayClientMessage(Component.translatable(STOPPED_MESSAGE), false);
        }
    }

    void afterPlayerCommand() {
        if (--this.commandDepth > 0) {
            return;
        }
        final Settings settings = BaritoneAPI.getSettings();
        this.playerChatControl = settings.chatControl.value;
        settings.chatControl.value = false;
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
        return previousAnswer != null
                && previousAnswer.question() == previousQuestion
                && question.equals(previousQuestion)
                && previousAnswer.maySleep();
    }

    private static ServerAnswer askServer(final IntegratedServer server, final Question question) {
        final ServerLevel level =
                server.isSameThread() ? server.getLevel(question.level().dimension()) : null;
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
            @Nullable final Object world, final ClientLevel level, final LocalPlayer player) {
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
            final double distance = player.position().distanceToSqr(Vec3.atBottomCenterOf(pos));
            if (distance >= nearestDistance
                    || !(level.getBlockState(pos).getBlock() instanceof BedBlock)) {
                continue;
            }
            final BlockPos head = bedHead(level, pos);
            if (!this.givenUp(new Question(level, head))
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

    private void walkTo(final Question bed, final BlockPos target) {
        final Settings settings = BaritoneAPI.getSettings();
        final SavedSettings saved =
                this.walk != null ? this.walk.saved() : SavedSettings.of(settings);
        settings.allowBreak.value = false;
        settings.allowPlace.value = false;
        settings.allowWaterBucketFall.value = false;
        final Goal goal = new GoalGetToBlock(target);
        this.walk = new Walk(bed, target, goal, saved);
        this.walkTicks = 0;
        this.walkFailed = false;
        baritone().getCustomGoalProcess().setGoalAndPath(goal);
    }

    private void stopWalking() {
        if (this.walk != null && ownsWalk(this.walk)) {
            baritone().getPathingBehavior().cancelEverything();
        }
        this.endWalk();
    }

    private void endWalk() {
        if (this.walk != null) {
            this.walk.saved().restore(BaritoneAPI.getSettings());
            this.walk = null;
        }
        this.walkFailed = false;
    }

    private static boolean ownsWalk(final Walk walk) {
        return baritone().getCustomGoalProcess().getGoal() == walk.goal();
    }

    private static boolean baritoneBusy() {
        return baritone()
                .getPathingControlManager()
                .mostRecentInControl()
                .filter(IBaritoneProcess::isActive)
                .isPresent();
    }

    private static IBaritone baritone() {
        return BaritoneAPI.getProvider().getPrimaryBaritone();
    }

    private record Question(ClientLevel level, BlockPos head) {}

    private record ServerAnswer(Question question, boolean maySleep) {}

    private record Aim(Question bed, BlockPos target) {}

    private record Walk(Question bed, BlockPos target, Goal goal, SavedSettings saved) {}

    private record Night(@Nullable Object world, ResourceKey<Level> dimension, long day) {
        static Night of(@Nullable final Object world, final ClientLevel level) {
            return new Night(world, level.dimension(), dayOf(level));
        }

        boolean inWorld(@Nullable final Object currentWorld) {
            return Objects.equals(this.world, currentWorld);
        }

        boolean inDimension(@Nullable final Object currentWorld, final ClientLevel level) {
            return this.inWorld(currentWorld) && level.dimension().equals(this.dimension);
        }

        boolean isOver(
                @Nullable final Object currentWorld,
                final ClientLevel level,
                final boolean allowedNow) {
            return this.inWorld(currentWorld)
                    && (dayOf(level) != this.day
                            || level.dimension().equals(this.dimension) && !allowedNow);
        }
    }

    private record NotSafe(Night night, BlockPos head, boolean givenUp) {
        boolean isBed(final NotSafe other) {
            return Objects.equals(this.night.world(), other.night().world())
                    && this.night.dimension().equals(other.night().dimension())
                    && this.head.equals(other.head());
        }

        NotSafe givenUpNow() {
            return new NotSafe(this.night, this.head, true);
        }

        boolean allows(
                @Nullable final Object currentWorld,
                final ClientLevel level,
                final BlockPos bedHead) {
            return !this.night.inWorld(currentWorld)
                    || !this.givenUp
                            && this.night.inDimension(currentWorld, level)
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

    private record SavedSettings(
            boolean allowBreak, boolean allowPlace, boolean allowWaterBucketFall) {
        static SavedSettings of(final Settings settings) {
            return new SavedSettings(
                    settings.allowBreak.value,
                    settings.allowPlace.value,
                    settings.allowWaterBucketFall.value);
        }

        void restore(final Settings settings) {
            settings.allowBreak.value = this.allowBreak;
            settings.allowPlace.value = this.allowPlace;
            settings.allowWaterBucketFall.value = this.allowWaterBucketFall;
        }
    }
}
