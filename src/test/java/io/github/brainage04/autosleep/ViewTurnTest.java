package io.github.brainage04.autosleep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ViewTurnTest {
    private static final float ROUNDING = 1.0E-3F;
    private static final int TICK_LIMIT = 40;

    @ParameterizedTest
    @ValueSource(floats = {0.4F, 1.0F, 3.0F, 45.0F, -90.0F, 137.0F, -180.0F})
    void easesInAndOutAndStopsAtTheTarget(final float turn) {
        float remaining = turn;
        float speed = 0.0F;
        for (int tick = 0; tick < TICK_LIMIT; tick++) {
            final float next = ViewTurn.nextSpeed(speed, remaining);
            assertTrue(
                    Math.abs(next - speed) <= ViewTurn.SPEED_CHANGE_PER_TICK + ROUNDING,
                    "the speed jumps from " + speed + " to " + next);
            assertTrue(Math.abs(next) <= ViewTurn.MAX_DEGREES_PER_TICK, "too fast: " + next);
            speed = next;
            remaining -= speed;
            assertTrue(remaining * Math.signum(turn) >= -ROUNDING, "past the target");
        }
        assertEquals(0.0F, remaining, ROUNDING);
        assertEquals(0.0F, speed, ROUNDING);
    }
}
