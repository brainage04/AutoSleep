package io.github.brainage04.autosleep;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

class NightStateTest {
    private static final Object WORLD = "world";
    private static final Object OTHER_WORLD = "other";
    private static final ResourceKey<Level> OVERWORLD =
            ResourceKey.create(
                    Registries.DIMENSION,
                    Identifier.fromNamespaceAndPath("minecraft", "overworld"));
    private static final ResourceKey<Level> NETHER =
            ResourceKey.create(
                    Registries.DIMENSION,
                    Identifier.fromNamespaceAndPath("minecraft", "the_nether"));
    private static final BlockPos HEAD = new BlockPos(0, 100, 0);
    private static final BlockPos OTHER_HEAD = HEAD.offset(1, 0, 0);

    @Test
    void aNightEndsOnTheNextDayOrWhenItsDimensionCannotSleep() {
        final AutoSleeper.Night night = new AutoSleeper.Night(WORLD, OVERWORLD, 4);
        assertAll(
                () -> assertFalse(night.isOver(WORLD, OVERWORLD, 4, true)),
                () -> assertTrue(night.isOver(WORLD, OVERWORLD, 5, true)),
                () -> assertTrue(night.isOver(WORLD, OVERWORLD, 4, false)),
                () -> assertFalse(night.isOver(WORLD, NETHER, 4, false)),
                () -> assertFalse(night.isOver(OTHER_WORLD, OVERWORLD, 5, false)));
    }

    @Test
    void wakingUpInTheMorningDoesNotStayUpForTheNewDay() {
        final AutoSleeper.Night slept = new AutoSleeper.Night(WORLD, OVERWORLD, 4);
        assertAll(
                () -> assertEquals(slept, AutoSleeper.nightToStayUpAfterWake(slept, WORLD, 4)),
                () -> assertNull(AutoSleeper.nightToStayUpAfterWake(slept, WORLD, 5)),
                () -> assertNull(AutoSleeper.nightToStayUpAfterWake(slept, OTHER_WORLD, 4)),
                () -> assertNull(AutoSleeper.nightToStayUpAfterWake(null, WORLD, 4)));
    }

    @Test
    void aMonsterRefusalBelongsToItsBedAndNight() {
        final AutoSleeper.Night night = new AutoSleeper.Night(WORLD, OVERWORLD, 4);
        final AutoSleeper.NotSafe refused = new AutoSleeper.NotSafe(night, HEAD, false);
        assertAll(
                () -> assertTrue(refused.allows(WORLD, OVERWORLD, HEAD)),
                () -> assertFalse(refused.allows(WORLD, OVERWORLD, OTHER_HEAD)),
                () -> assertFalse(refused.allows(WORLD, NETHER, HEAD)),
                () -> assertTrue(refused.allows(OTHER_WORLD, OVERWORLD, HEAD)),
                () -> assertTrue(refused.isBed(new AutoSleeper.NotSafe(night, HEAD, false))),
                () ->
                        assertFalse(
                                refused.isBed(
                                        new AutoSleeper.NotSafe(
                                                new AutoSleeper.Night(WORLD, OVERWORLD, 5),
                                                HEAD,
                                                false))),
                () ->
                        assertFalse(
                                refused.isBed(new AutoSleeper.NotSafe(night, OTHER_HEAD, false))));
    }

    @Test
    void aBedGivenUpForMonstersUsesNoBedInThatWorld() {
        final AutoSleeper.NotSafe givenUp =
                new AutoSleeper.NotSafe(new AutoSleeper.Night(WORLD, OVERWORLD, 4), HEAD, false)
                        .givenUpNow();
        assertAll(
                () -> assertFalse(givenUp.allows(WORLD, OVERWORLD, HEAD)),
                () -> assertFalse(givenUp.allows(WORLD, NETHER, HEAD)),
                () -> assertFalse(givenUp.allows(WORLD, OVERWORLD, OTHER_HEAD)),
                () -> assertTrue(givenUp.allows(OTHER_WORLD, OVERWORLD, HEAD)));
    }
}
