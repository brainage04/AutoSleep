package io.github.brainage04.autosleep;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import org.lwjgl.opengl.GL11;

/** Takes the two store pictures: the walk to a bed at dusk, and the player asleep in it. */
@SuppressWarnings("UnstableApiUsage") // Fabric marks its client GameTest API experimental
public final class AutoSleepGallery implements FabricClientGameTest {
    // The seed and the place of the other mods' galleries (clearing-frozen-peak-ring).
    private static final String SEED = "975447";
    private static final int X = 104;
    private static final int Z = 0;

    private static final int RENDER_DISTANCE = 24;
    private static final int GUI_SCALE = 3;
    private static final int LOAD_TIMEOUT_TICKS = 4_000;
    private static final int WALK_TIMEOUT_TICKS = 400;
    private static final int SETTLE_TICKS = 200;
    private static final int SAVE_TIMEOUT_TICKS = 200;

    /** Late enough to sleep (12542), early enough for light in the sky. */
    private static final long DUSK = 12_700L;

    private static final int CAMP_WIDTH = 4;
    private static final int CAMP_BEHIND = 2;
    private static final int CAMP_AHEAD = 12;
    private static final int CAMP_HEIGHT = 7;
    private static final int BED_DISTANCE = 9;

    /** The camera rises over the player's head, so the bed ahead stays in view. */
    private static final float VIEW_DOWN = 28.0F;

    private static final double WALKED_BLOCKS = 2.5D;

    /** The screen darkens for 100 ticks in bed. */
    private static final int ASLEEP_TICKS = 12;

    @Override
    public void runTest(final ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    final String card = GL11.glGetString(GL11.GL_RENDERER);
                    if (!card.contains("NVIDIA")) {
                        throw new AssertionError("The client draws with " + card);
                    }
                    client.options.renderDistance().set(RENDER_DISTANCE);
                    client.options.guiScale().set(GUI_SCALE);
                    client.options.cloudStatus().set(CloudStatus.FANCY);
                    client.options.entityShadows().set(true);
                    client.options.ambientOcclusion().set(true);
                    client.resizeDisplay();
                });
        try (TestSingleplayerContext world =
                context.worldBuilder()
                        .setUseConsistentSettings(false)
                        .adjustSettings(
                                settings -> {
                                    settings.setSeed(SEED);
                                    settings.setAllowCommands(true);
                                })
                        .create()) {
            final int y = world.getServer().computeOnServer(AutoSleepGallery::prepare);
            context.waitFor(
                    client -> client.player.blockPosition().equals(new BlockPos(X, y, Z)),
                    LOAD_TIMEOUT_TICKS);
            context.waitFor(AutoSleepGallery::hasDrawnTheView, LOAD_TIMEOUT_TICKS);
            context.runOnClient(
                    client -> {
                        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                        client.player.setXRot(VIEW_DOWN);
                    });
            // film-setting: no monster may keep the player awake
            world.getServer().runCommand("difficulty peaceful");
            world.getServer().runCommand("weather clear");
            world.getServer().runCommand("kill @e[type=!player]");
            // Its toast would cover the picture of the sleeping player.
            world.getServer()
                    .runCommand("advancement grant @a only minecraft:adventure/sleep_in_bed");
            context.waitTicks(SETTLE_TICKS);
            context.runOnClient(client -> client.gui.getChat().clearMessages(false));
            world.getServer().runOnServer(server -> server.overworld().setDayTime(DUSK));
            context.waitFor(client -> client.player.getZ() > Z + WALKED_BLOCKS, WALK_TIMEOUT_TICKS);
            capture(context, "01-walks-you-to-bed");
            context.waitFor(client -> client.player.isSleeping(), WALK_TIMEOUT_TICKS);
            context.waitTicks(ASLEEP_TICKS);
            context.runOnClient(client -> client.gui.getChat().clearMessages(false));
            capture(context, "02-asleep-by-itself");
        }
    }

    /**
     * The framework waits for a whole square of chunks, but the server leaves its corners out at
     * this render distance.
     */
    private static boolean hasDrawnTheView(final Minecraft client) {
        final ChunkPos centre = client.player.chunkPosition();
        for (int x = centre.x - RENDER_DISTANCE; x <= centre.x + RENDER_DISTANCE; x++) {
            for (int z = centre.z - RENDER_DISTANCE; z <= centre.z + RENDER_DISTANCE; z++) {
                if (ChunkTrackingView.isInViewDistance(centre.x, centre.z, RENDER_DISTANCE, x, z)
                        && client.level.getChunk(x, z, ChunkStatus.FULL, false) == null) {
                    return false;
                }
            }
        }
        return client.levelRenderer.hasRenderedAllSections();
    }

    /** Builds the camp and returns the height of its ground. */
    private static int prepare(final MinecraftServer server) {
        final ServerLevel level = server.overworld();
        level.getChunk(X >> 4, Z >> 4);
        final int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, X, Z);
        final BlockPos feet = new BlockPos(X, y, Z);
        for (BlockPos pos :
                BlockPos.betweenClosed(
                        feet.offset(-CAMP_WIDTH, -1, -CAMP_BEHIND),
                        feet.offset(CAMP_WIDTH, CAMP_HEIGHT, CAMP_AHEAD))) {
            level.setBlockAndUpdate(
                    pos,
                    pos.getY() < y
                            ? Blocks.GRASS_BLOCK.defaultBlockState()
                            : Blocks.AIR.defaultBlockState());
        }
        final BlockPos foot = feet.south(BED_DISTANCE);
        final BlockState bed =
                Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
        level.setBlockAndUpdate(foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
        level.setBlockAndUpdate(foot.south(), bed.setValue(BedBlock.PART, BedPart.HEAD));
        level.setBlockAndUpdate(foot.offset(2, 0, 1), Blocks.CRAFTING_TABLE.defaultBlockState());
        level.setBlockAndUpdate(foot.offset(2, 1, 1), Blocks.LANTERN.defaultBlockState());
        // A chest is a present around Christmas.
        level.setBlockAndUpdate(foot.offset(3, 0, 1), Blocks.BARREL.defaultBlockState());
        level.setBlockAndUpdate(foot.offset(-1, 0, 1), Blocks.LANTERN.defaultBlockState());
        level.setBlockAndUpdate(foot.offset(3, 0, -4), Blocks.LANTERN.defaultBlockState());
        level.setBlockAndUpdate(foot.offset(-3, 0, -2), Blocks.CAMPFIRE.defaultBlockState());

        final ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        player.setGameMode(GameType.SURVIVAL);
        player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        player.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        player.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
        final ItemStack[] hotbar = {
            new ItemStack(Items.DIAMOND_SWORD),
            new ItemStack(Items.IRON_AXE),
            new ItemStack(Items.IRON_SHOVEL),
            new ItemStack(Items.DIAMOND_PICKAXE),
            new ItemStack(Items.BREAD, 23),
            new ItemStack(Items.GOLDEN_APPLE, 3),
            new ItemStack(Items.LAVA_BUCKET),
            new ItemStack(Items.COBBLESTONE, 52),
            new ItemStack(Items.WATER_BUCKET)
        };
        for (int slot = 0; slot < hotbar.length; slot++) {
            player.getInventory().setItem(slot, hotbar[slot]);
        }
        player.teleportTo(X + 0.5D, y, Z + 0.5D);
        return y;
    }

    /** Saves the frame on screen. The framework draws its own, which stays empty under Iris. */
    private static void capture(final ClientGameTestContext context, final String name) {
        final Path file = Path.of(System.getProperty("gallery.outputDir")).resolve(name + ".png");
        context.runOnClient(
                client ->
                        Screenshot.takeScreenshot(
                                client.getMainRenderTarget(), image -> write(image, file)));
        context.waitFor(client -> Files.exists(file), SAVE_TIMEOUT_TICKS);
    }

    private static void write(final NativeImage image, final Path file) {
        try (image) {
            image.writeToFile(file);
        } catch (final IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
