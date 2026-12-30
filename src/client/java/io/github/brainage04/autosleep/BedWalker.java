package io.github.brainage04.autosleep;

import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Walks the player to a bed along the path Minecraft's own mob path finder gives. */
final class BedWalker extends ClientInput {
    private static final int MAX_PATH_LENGTH = 96;
    private static final int REGION_RADIUS = 48;
    private static final int MAX_VISITED_NODES = 4_000;

    private static final double NODE_REACHED = 0.25D;
    private static final double NODE_CENTRED = 0.2D;
    private static final double NODE_REACHED_VERTICAL = 0.6D;
    private static final double NODE_REACHED_IN_WATER = 1.5D;

    /** Neighbouring nodes are at most a diagonal apart: farther off, the player left the path. */
    private static final double OFF_PATH = 1.8D;

    private static final float CAREFUL_SPEED = 0.3F;
    private static final int DOOR_RETRY_TICKS = 10;

    /** On the ground, times the block's friction (1.21.11 LivingEntity.java:2354). */
    private static final double SPEED_KEPT_PER_TICK = 0.91D;

    /** Below this part of full speed a direction is rounding error, not a key. */
    private static final float KEY_PRESSED = 0.01F;

    private final PathFinder pathFinder = new PathFinder(new PlayerNodes(), MAX_VISITED_NODES);

    private @Nullable Path path;
    private @Nullable ClientInput playersInput;
    private int doorCooldown;

    private final ViewTurn view = new ViewTurn();
    private Vec3 heading = Vec3.ZERO;
    private boolean jump;
    private boolean lost;

    boolean findPath(final LocalPlayer player, final BlockPos bed) {
        final BlockPos from = player.blockPosition();
        final PathNavigationRegion region =
                new PathNavigationRegion(
                        player.level(),
                        from.offset(-REGION_RADIUS, -REGION_RADIUS, -REGION_RADIUS),
                        from.offset(REGION_RADIUS, REGION_RADIUS, REGION_RADIUS));
        // A raised bed is in reach from the floor beside the block under it.
        final Path found =
                this.pathFinder.findPath(
                        region,
                        new Body(player),
                        Set.of(bed, bed.below()),
                        MAX_PATH_LENGTH,
                        1,
                        1.0F);
        this.path = found != null && found.canReach() ? found : null;
        return this.path != null;
    }

    /** Sets the next tick's input. False: the path no longer holds, so find another. */
    boolean steer(final Minecraft minecraft, final LocalPlayer player) {
        if (player.input != this) {
            this.playersInput = player.input;
            player.input = this;
        }
        player.setSprinting(false);
        this.heading = Vec3.ZERO;
        this.jump = false;
        final boolean onTheWay = this.followPath(minecraft, player);
        this.press(player);
        return onTheWay;
    }

    private boolean followPath(final Minecraft minecraft, final LocalPlayer player) {
        if (this.path == null) {
            return !this.lost || this.brake(player);
        }
        while (!this.path.isDone() && reached(player, this.path)) {
            this.path.advance();
        }
        if (this.path.isDone()) {
            return true;
        }

        final Node node = this.path.getNextNode();
        final Vec3 way = wayTo(player, node);
        final double distance = way.horizontalDistance();
        if (distance > OFF_PATH || !holds(player, node)) {
            this.path = null;
            this.lost = true;
            return this.brake(player);
        }
        final Vec3 slide = slide(player);
        final Vec3 push =
                (slide.equals(Vec3.ZERO) ? way : wayTo(player, endOfTheStraight(this.path)))
                        .subtract(slide)
                        .horizontal();
        final boolean walk = push.length() > NODE_CENTRED;
        final boolean stepUp = way.y > player.maxUpStep();
        final boolean careful =
                !stepUp
                        && (way.y < -1.0D
                                || node.type == PathType.DANGER_FIRE
                                || node.type == PathType.DANGER_OTHER);
        this.jump =
                player.isInWater()
                        || player.onClimbable() && way.y > 0.0D
                        || player.horizontalCollision && stepUp;
        if (walk) {
            this.heading = push.normalize().scale(careful ? CAREFUL_SPEED : 1.0D);
        }

        if (this.doorCooldown > 0) {
            this.doorCooldown--;
        } else if (walk
                && (player.horizontalCollision || node.type == PathType.WALKABLE_DOOR)
                && this.useDoorAhead(minecraft, player, way)) {
            return true;
        }
        this.lookAhead(player, this.path);
        return true;
    }

    /** The last node before the path turns: on ice the player may slide that far. */
    private static Node endOfTheStraight(final Path path) {
        int end = path.getNextNodeIndex();
        while (end > 0
                && end + 1 < path.getNodeCount()
                && step(path, end).equals(step(path, end + 1))) {
            end++;
        }
        return path.getNode(end);
    }

    private static BlockPos step(final Path path, final int index) {
        return path.getNodePos(index).subtract(path.getNodePos(index - 1));
    }

    /** Off the path the ground ahead may be gone: stops first. False: the player stands. */
    boolean brake(final LocalPlayer player) {
        final Vec3 slide = slide(player).horizontal();
        this.lost = slide.length() > NODE_CENTRED;
        if (this.lost) {
            this.heading = slide.normalize().reverse();
        }
        return this.lost;
    }

    /** True from the loss of the path until the player stands: the walk must not end there. */
    boolean brakes() {
        return this.lost;
    }

    /** Looks at the node after the next one, so that the view starts to turn before a corner. */
    private void lookAhead(final LocalPlayer player, final Path path) {
        final int ahead = Math.min(path.getNextNodeIndex() + 1, path.getNodeCount() - 1);
        final Vec3 way = wayTo(player, path.getNode(ahead));
        final float yaw =
                way.horizontalDistance() > NODE_CENTRED
                        ? BedLook.yawTo(Vec3.ZERO, way)
                        : player.getYRot();
        this.view.tick(player, yaw, player.getXRot());
    }

    void frame(final LocalPlayer player, final float partOfTick) {
        this.view.frame(player, partOfTick);
    }

    /** The view turned since {@link #steer}: press the keys that still lead to the next node. */
    @Override
    public void tick() {
        final LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            this.press(player);
        }
    }

    /** Presses the keys that move the player along the heading, wherever the view points. */
    private void press(final LocalPlayer player) {
        final Vec3 seen = this.heading.yRot(player.getYRot() * Mth.DEG_TO_RAD);
        final float left = (float) seen.x;
        final float forward = (float) seen.z;
        this.keyPresses =
                new Input(
                        forward > KEY_PRESSED,
                        forward < -KEY_PRESSED,
                        left > KEY_PRESSED,
                        left < -KEY_PRESSED,
                        this.jump,
                        false,
                        false);
        // The game speeds a diagonal up to the edge of a square (LocalPlayer.java:699): undo it.
        final float length = Mth.sqrt(left * left + forward * forward);
        final float slower =
                length > 0.0F ? Math.max(Math.abs(left), Math.abs(forward)) / length : 0.0F;
        this.moveVector = new Vec2(left * slower, forward * slower);
    }

    boolean arrived() {
        return this.path != null && this.path.isDone();
    }

    void stop(@Nullable final LocalPlayer player) {
        this.path = null;
        this.lost = false;
        this.release(player);
    }

    /** Gives the player their own input back until the next {@link #steer}. */
    void release(@Nullable final LocalPlayer player) {
        if (player != null && player.input == this) {
            player.input = this.playersInput;
        }
        this.view.stop();
        this.playersInput = null;
    }

    /** How far the player still slides on ice without a key: the walk brakes for it. */
    private static Vec3 slide(final LocalPlayer player) {
        final float friction =
                player.level()
                        .getBlockState(player.getBlockPosBelowThatAffectsMyMovement())
                        .getBlock()
                        .getFriction();
        if (!player.onGround() || friction <= Blocks.STONE.getFriction()) {
            return Vec3.ZERO;
        }
        return player.getDeltaMovement().scale(1.0D / (1.0D - friction * SPEED_KEPT_PER_TICK));
    }

    private static boolean holds(final LocalPlayer player, final Node node) {
        final BlockPos pos = node.asBlockPos();
        final BlockPos ground = pos.below();
        if (node.type == PathType.WATER) {
            return player.level().getFluidState(pos).is(FluidTags.WATER);
        }
        if (node.type == PathType.OPEN) {
            return isLadder(player.level().getBlockState(pos))
                    || isLadder(player.level().getBlockState(ground));
        }
        return player.level().getFluidState(pos).isEmpty()
                && !player.level()
                        .getBlockState(ground)
                        .getCollisionShape(player.level(), ground)
                        .isEmpty();
    }

    private static boolean isLadder(final BlockState state) {
        return state.getBlock() instanceof LadderBlock && state.is(BlockTags.CLIMBABLE);
    }

    private static boolean reached(final LocalPlayer player, final Path path) {
        final Vec3 way = wayTo(player, path.getNextNode());
        final double vertical = player.isInWater() ? NODE_REACHED_IN_WATER : NODE_REACHED_VERTICAL;
        if (Math.abs(way.y) > vertical) {
            return false;
        }
        final int next = path.getNextNodeIndex() + 1;
        if (next < path.getNodeCount()) {
            // Past the node on the straight line to the next one: do not turn back for it.
            final Node after = path.getNode(next);
            final Node node = path.getNextNode();
            final Vec3 leg = new Vec3(after.x - node.x, 0.0D, after.z - node.z).normalize();
            final double past = -way.dot(leg);
            final double beside = Math.abs(way.x * leg.z - way.z * leg.x);
            if (past > 0.0D && past < 1.0D && beside < NODE_REACHED) {
                return true;
            }
        }
        return way.horizontalDistance() < NODE_REACHED;
    }

    private static Vec3 wayTo(final LocalPlayer player, final Node node) {
        final BlockPos pos = node.asBlockPos();
        final boolean hanging = node.type == PathType.OPEN || node.type == PathType.WATER;
        final double floor =
                hanging ? node.y : WalkNodeEvaluator.getFloorLevel(player.level(), pos);
        return Vec3.upFromBottomCenterOf(pos, floor - node.y).subtract(player.position());
    }

    /** Turns to a door or gate in the way and uses it once the crosshair is on it. */
    private boolean useDoorAhead(
            final Minecraft minecraft, final LocalPlayer player, final Vec3 way) {
        final Vec3 from = player.position().add(0.0D, 0.5D, 0.0D);
        final Vec3 to = from.add(way.multiply(1.0D, 0.0D, 1.0D).normalize());
        final BlockHitResult door =
                player.level()
                        .clip(
                                new ClipContext(
                                        from,
                                        to,
                                        ClipContext.Block.OUTLINE,
                                        ClipContext.Fluid.NONE,
                                        player));
        final BlockState state = player.level().getBlockState(door.getBlockPos());
        if (door.getType() != HitResult.Type.BLOCK
                || !DoorBlock.isWoodenDoor(state)
                        && !(state.getBlock() instanceof FenceGateBlock)) {
            return false;
        }
        final BlockPos lower = door.getBlockPos();
        final boolean wooden = DoorBlock.isWoodenDoor(state);
        if (state.getValue(DoorBlock.OPEN) && !player.horizontalCollision) {
            return false;
        }
        // At close range the near edge can enter the crosshair halfway through a turn.
        // Finish facing the doorway before opening it and handing the view over to bed use.
        final Vec3 eye = player.getEyePosition();
        final float yaw = BedLook.yawTo(eye, door.getLocation());
        if (Mth.degreesDifferenceAbs(player.getYRot(), yaw) <= ViewTurn.MAX_DEGREES_PER_TICK
                && player.raycastHitResult(1.0F, player) instanceof BlockHitResult seen
                && seen.getType() == HitResult.Type.BLOCK
                && (seen.getBlockPos().equals(lower)
                        || wooden
                                && seen.getBlockPos().equals(lower.above())
                                && player.level()
                                        .getBlockState(seen.getBlockPos())
                                        .is(state.getBlock()))) {
            minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, seen);
            this.doorCooldown = DOOR_RETRY_TICKS;
            return true;
        }
        // Either half opens a door. Keep the aim at eye level instead of looking down
        // at the bottom panel just as the player reaches it.
        final Vec3 target = wooden ? door.getLocation().add(0.0D, 1.0D, 0.0D) : door.getLocation();
        this.view.tick(player, yaw, BedLook.pitchTo(eye, target));
        return true;
    }

    /** The path finder asks a mob for its size and place: this one is never in the level. */
    private static final class Body extends Mob {
        private final boolean inWater;
        private final int safeFall;

        Body(final LocalPlayer player) {
            super(EntityType.ZOMBIE, player.level());
            this.inWater = player.isInWater();
            this.safeFall = Mth.floor(player.getAttributeValue(Attributes.SAFE_FALL_DISTANCE));
            this.setPos(player.position());
            this.setOnGround(player.onGround());
            this.setPathfindingMalus(PathType.DAMAGE_FIRE, -1.0F);
            this.setPathfindingMalus(PathType.DAMAGE_CAUTIOUS, -1.0F);
            this.setPathfindingMalus(PathType.DANGER_POWDER_SNOW, -1.0F);
            // The path finder does not look for a drop under an open trapdoor.
            this.setPathfindingMalus(PathType.TRAPDOOR, -1.0F);
            this.setPathfindingMalus(PathType.DANGER_TRAPDOOR, -1.0F);
        }

        @Override
        public int getMaxFallDistance() {
            return Math.min(super.getMaxFallDistance(), this.safeFall);
        }

        @Override
        public boolean isInWater() {
            return this.inWater;
        }
    }

    /** What a player can do and a mob cannot: open fence gates and climb ladders. */
    private static final class PlayerNodes extends WalkNodeEvaluator {
        private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

        PlayerNodes() {
            this.setCanOpenDoors(true);
            this.setCanFloat(true);
        }

        @Override
        public PathType getPathType(
                final PathfindingContext pathContext, final int x, final int y, final int z) {
            final BlockState state = pathContext.getBlockState(this.probe.set(x, y, z));
            // A gate, unlike a door, can hang over a drop or lava.
            return state.getBlock() instanceof FenceGateBlock
                            && !state.getValue(FenceGateBlock.OPEN)
                            && pathContext.getPathTypeFromState(x, y - 1, z) == PathType.BLOCKED
                    ? PathType.DOOR_WOOD_CLOSED
                    : super.getPathType(pathContext, x, y, z);
        }

        @Override
        public int getNeighbors(final Node[] neighbors, final Node node) {
            int count = super.getNeighbors(neighbors, node);
            if (this.isLadder(node.x, node.y, node.z)) {
                count = this.addClimb(neighbors, count, node, 1);
            }
            if (this.isLadder(node.x, node.y - 1, node.z)) {
                count = this.addClimb(neighbors, count, node, -1);
            }
            return count;
        }

        private int addClimb(
                final Node[] neighbors, final int count, final Node node, final int step) {
            final PathType type = this.getCachedPathType(node.x, node.y + step, node.z);
            final Node climbed = this.getNode(node.x, node.y + step, node.z);
            if (climbed.closed || this.mob.getPathfindingMalus(type) < 0.0F) {
                return count;
            }
            climbed.type = type;
            neighbors[count] = climbed;
            return count + 1;
        }

        @Override
        protected @Nullable Node findAcceptedNode(
                final int x,
                final int y,
                final int z,
                final int jumps,
                final double floor,
                final Direction direction,
                final PathType from) {
            if ((this.isLadder(x, y, z) || this.isLadder(x, y - 1, z))
                    && this.getCachedPathType(x, y, z) == PathType.OPEN) {
                final Node ladder = this.getNode(x, y, z);
                ladder.type = PathType.OPEN;
                return ladder;
            }
            final Node node = super.findAcceptedNode(x, y, z, jumps, floor, direction, from);
            if (node == null || node.type == PathType.WATER) {
                return node;
            }
            // The path finder counts whole blocks: down to a slab is half a block more.
            final double drop = floor - this.getFloorLevel(node.asBlockPos());
            return drop > this.mob.getMaxFallDistance()
                            || drop > 1.0D && node.type == PathType.DANGER_FIRE
                    ? null
                    : node;
        }

        /** A mob cuts the corner over lava or a deep drop, which it only sees one block lower. */
        @Override
        protected boolean isDiagonalValid(
                final Node node, @Nullable final Node first, @Nullable final Node second) {
            return super.isDiagonalValid(node, first, second)
                    && first.costMalus >= 0.0F
                    && second.costMalus >= 0.0F;
        }

        private boolean isLadder(final int x, final int y, final int z) {
            return BedWalker.isLadder(this.currentContext.getBlockState(this.probe.set(x, y, z)));
        }
    }
}
