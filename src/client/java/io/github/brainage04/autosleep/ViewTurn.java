package io.github.brainage04.autosleep;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

/** Turns the view towards a yaw and a pitch over several ticks, a part of each tick per frame. */
final class ViewTurn {
    /**
     * A vanilla mob turns its head this fast (1.21.11 Mob.java:731, getHeadRotSpeed). The player is
     * no mob, so there is no value to ask it for.
     */
    static final float MAX_DEGREES_PER_TICK = 10.0F;

    /** Full speed after a fifth of a second. */
    static final float SPEED_CHANGE_PER_TICK = MAX_DEGREES_PER_TICK / 4.0F;

    private float yawSpeed;
    private float pitchSpeed;
    private float turnedPart;

    /** Finishes the last tick's turn and sets the next one's. */
    void tick(final LocalPlayer player, final float targetYaw, final float targetPitch) {
        this.frame(player, 1.0F);
        this.turnedPart = 0.0F;
        this.yawSpeed =
                nextSpeed(this.yawSpeed, Mth.degreesDifference(player.getYRot(), targetYaw));
        this.pitchSpeed = nextSpeed(this.pitchSpeed, targetPitch - player.getXRot());
    }

    /** Turns the view as the player's own mouse does (Entity.turn), up to this part of the tick. */
    void frame(final LocalPlayer player, final float partOfTick) {
        final float part = partOfTick - this.turnedPart;
        if (part <= 0.0F) {
            return;
        }
        this.turnedPart = partOfTick;
        final float yaw = this.yawSpeed * part;
        final float pitch = this.pitchSpeed * part;
        player.setYRot(player.getYRot() + yaw);
        player.setXRot(player.getXRot() + pitch);
        player.yRotO += yaw;
        player.xRotO += pitch;
    }

    void stop() {
        this.yawSpeed = 0.0F;
        this.pitchSpeed = 0.0F;
    }

    /** Speeds up, and slows down in time to stop at the target. */
    static float nextSpeed(final float speed, final float remaining) {
        float distance = Math.abs(remaining);
        float stoppable = 0.0F;
        int ticks = 1;
        while (stoppable < MAX_DEGREES_PER_TICK && distance > ticks * SPEED_CHANGE_PER_TICK) {
            distance -= ticks * SPEED_CHANGE_PER_TICK;
            stoppable += SPEED_CHANGE_PER_TICK;
            ticks++;
        }
        stoppable = Math.min(stoppable + distance / ticks, MAX_DEGREES_PER_TICK);
        return Mth.approach(speed, Math.copySign(stoppable, remaining), SPEED_CHANGE_PER_TICK);
    }
}
