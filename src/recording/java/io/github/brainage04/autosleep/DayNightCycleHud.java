package io.github.brainage04.autosleep;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.SharedConstants;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import org.apache.commons.lang3.StringUtils;

public final class DayNightCycleHud {
    private static final Identifier HUD_ID =
            Identifier.fromNamespaceAndPath(AutoSleep.MOD_ID, "gametest_day_night_cycle");
    private static final int SCREEN_MARGIN = 5;

    /** Below the stopwatch that trim-scenarios.py draws at the top left, 16 high. */
    private static final int PANEL_TOP = SCREEN_MARGIN + 16 + SCREEN_MARGIN;

    private static final int PANEL_PADDING = 4;
    private static final int LINE_GAP = 2;
    private static final int BACKGROUND_COLOR = 0xA0000000;
    private static final int TEXT_COLOR = 0xFFFFFFFF;
    private static final int LABEL_COLOR = 0xFFAAAAAA;
    private static final int DAY_COLOR = 0xFFFFD54F;
    private static final int NIGHT_COLOR = 0xFF7FA7FF;

    /**
     * Readout only; the mod does not use them. The day times at which a clear Overworld sky is dark
     * enough for vanilla to let players sleep (the {@code sky_light_level} track of {@code
     * timeline/day.json} in 1.21.11).
     */
    public static final long NIGHT_START = 12523L;

    static final long NIGHT_END = 23478L;

    private DayNightCycleHud() {}

    static void register() {
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.SCOREBOARD, HUD_ID, DayNightCycleHud::render);
    }

    static int rightEdge(final Minecraft client) {
        int width = 0;
        for (Line line : lines(client)) {
            width = Math.max(width, client.font.width(line.text()));
        }
        return SCREEN_MARGIN + PANEL_PADDING * 2 + width;
    }

    private static void render(final GuiGraphics graphics, final DeltaTracker deltaTracker) {
        final Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null) {
            return;
        }

        final List<Line> lines = lines(client);

        final Font font = client.font;
        int width = 0;
        for (Line line : lines) {
            width = Math.max(width, font.width(line.text()));
        }
        final int lineHeight = font.lineHeight + LINE_GAP;
        final int panelHeight = lines.size() * lineHeight + PANEL_PADDING * 2 - LINE_GAP;
        graphics.fill(
                SCREEN_MARGIN,
                PANEL_TOP,
                SCREEN_MARGIN + width + PANEL_PADDING * 2,
                PANEL_TOP + panelHeight,
                BACKGROUND_COLOR);

        int textY = PANEL_TOP + PANEL_PADDING;
        for (Line line : lines) {
            graphics.drawString(
                    font, line.text(), SCREEN_MARGIN + PANEL_PADDING, textY, line.color(), true);
            textY += lineHeight;
        }
    }

    /** What the panel says, for the GameTests. */
    static List<String> text(final Minecraft client) {
        return lines(client).stream().map(Line::text).toList();
    }

    private static List<Line> lines(final Minecraft client) {
        if (client.level == null) {
            return List.of();
        }
        final long dayTime =
                Math.floorMod(client.level.getDayTime(), SharedConstants.TICKS_PER_GAME_DAY);
        final Line state;
        if (client.level.dimensionType().hasFixedTime()) {
            state = new Line("No day-night cycle", DAY_COLOR);
        } else if (dayTime >= NIGHT_START && dayTime < NIGHT_END) {
            state = new Line("Night" + weather(client.level), NIGHT_COLOR);
        } else {
            state = new Line("Day" + weather(client.level), DAY_COLOR);
        }
        return List.of(
                new Line(
                        "Day time: " + dayTime + " / " + SharedConstants.TICKS_PER_GAME_DAY,
                        TEXT_COLOR),
                new Line("Night starts: " + NIGHT_START, LABEL_COLOR),
                new Line("Night ends: " + NIGHT_END, LABEL_COLOR),
                new Line("Dimension: " + name(client.level.dimension().identifier()), LABEL_COLOR),
                state);
    }

    /** Rain lengthens the time for sleeping, and a thunderstorm allows it all day. */
    private static String weather(final ClientLevel level) {
        if (level.isThundering()) {
            return ", thunderstorm";
        }
        return level.isRaining() ? ", rain" : "";
    }

    /**
     * {@code The Nether} for {@code minecraft:the_nether}: dimensions have no name of their own.
     */
    private static String name(final Identifier dimension) {
        return Arrays.stream(dimension.getPath().split("[_/]"))
                .map(StringUtils::capitalize)
                .collect(Collectors.joining(" "));
    }

    private record Line(String text, int color) {}
}
