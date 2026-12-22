package io.github.brainage04.autosleep;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ViewTurnTest {
    private static final float ROUNDING = 1.0E-3F;
    private static final int TICK_LIMIT = 40;

    @Test
    void easesInAndOutAndStopsAtTheTarget() {
        assertAll(
                () -> turns(0.4F),
                () -> turns(1.0F),
                () -> turns(3.0F),
                () -> turns(45.0F),
                () -> turns(-90.0F),
                () -> turns(137.0F),
                () -> turns(-180.0F));
    }

    private static void turns(final float turn) {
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
