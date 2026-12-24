package io.github.brainage04.autosleep;

import io.github.brainage04.autosleep.mixin.IClientLevelAccessor;
import java.util.concurrent.ForkJoinPool;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Runs the client GameTests faster than 20 ticks per second when {@code
 * autosleep.testTicksPerSecond} says so. The client and the server keep one tick per step, so a
 * test sees the same ticks.
 */
public final class TestSpeed {
    private static final int TICKS_PER_SECOND =
            Integer.parseInt(
                    System.getProperty(
                            "autosleep.testTicksPerSecond",
                            Integer.toString(SharedConstants.TICKS_PER_SECOND)));

    static {
        if (TICKS_PER_SECOND <= 0) {
            throw new IllegalArgumentException(
                    "autosleep.testTicksPerSecond must be positive: " + TICKS_PER_SECOND);
        }
    }

    private static final boolean ACTIVE = TICKS_PER_SECOND != SharedConstants.TICKS_PER_SECOND;

    private static volatile boolean fast;
    private static long lastRealMillis = Util.getMillis();

    /** Game time in 1/20 ms, so that no frame rounds its share away. */
    private static long gameTime = lastRealMillis * SharedConstants.TICKS_PER_SECOND;

    private static final long WORLD_DRAW_INTERVAL_MILLIS = 200L;

    private static boolean gameLoopFrame;
    private static long lastWorldDrawMillis;

    private TestSpeed() {}

    /**
     * Called once per frame. A tick limit on loading a world or its chunks needs normal ticks, so
     * those stay slow.
     */
    public static long gameTimeMillis(final long realMillis) {
        if (!ACTIVE) {
            return realMillis;
        }
        final Minecraft client = Minecraft.getInstance();
        fast =
                client.level != null
                        && client.player != null
                        && client.player.connection.hasClientLoaded()
                        && Util.backgroundExecutor().service() instanceof ForkJoinPool workers
                        && workers.isQuiescent()
                        && ((IClientLevelAccessor) client.level).getLightUpdateQueue().isEmpty()
                        && client.levelRenderer.hasRenderedAllSections()
                        && chunksInViewLoaded(client);
        final long elapsed = realMillis - lastRealMillis;
        lastRealMillis = realMillis;
        gameTime += elapsed * (fast ? TICKS_PER_SECOND : SharedConstants.TICKS_PER_SECOND);
        return gameTime / SharedConstants.TICKS_PER_SECOND;
    }

    private static boolean chunksInViewLoaded(final Minecraft client) {
        final ChunkPos centre = client.player.chunkPosition();
        final int distance = client.options.getEffectiveRenderDistance();
        for (int x = -distance; x <= distance; x++) {
            for (int z = -distance; z <= distance; z++) {
                if (ChunkTrackingView.isInViewDistance(0, 0, distance, x, z)
                        && client.level
                                        .getChunkSource()
                                        .getChunk(
                                                centre.x + x, centre.z + z, ChunkStatus.FULL, false)
                                == null) {
                    return false;
                }
            }
        }
        return true;
    }

    public static long serverTickNanos(final long normalNanos) {
        return fast
                ? normalNanos * SharedConstants.TICKS_PER_SECOND / TICKS_PER_SECOND
                : normalNanos;
    }

    /** Fabric runs at most one tick per frame, so a frame limit would limit the ticks. */
    public static int framerateLimit(final int normalLimit) {
        return fast ? Options.UNLIMITED_FRAMERATE_CUTOFF : normalLimit;
    }

    public static void gameLoopFrame(final boolean drawing) {
        gameLoopFrame = drawing;
    }

    /**
     * The game loop draws the world 5 times a second at most. Fabric draws a screenshot outside the
     * game loop.
     */
    public static boolean drawsWorld() {
        if (!fast || !gameLoopFrame) {
            return true;
        }
        final long now = Util.getMillis();
        if (now - lastWorldDrawMillis < WORLD_DRAW_INTERVAL_MILLIS) {
            return false;
        }
        lastWorldDrawMillis = now;
        return true;
    }
}
