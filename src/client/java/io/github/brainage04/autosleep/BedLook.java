package io.github.brainage04.autosleep;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

final class BedLook {
    private static final float QUARTER_TURN_DEGREES = 90.0F;

    private BedLook() {}

    static void lookAt(final LocalPlayer player, final Vec3 target) {
        final Vec3 eye = player.getEyePosition();
        final float yaw = normalizeYaw(yawTo(eye, target));
        final float pitch = pitchTo(eye, target);
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
    }

    static float yawTo(final Vec3 eye, final Vec3 target) {
        return (float) Math.toDegrees(Mth.atan2(target.z - eye.z, target.x - eye.x))
                - QUARTER_TURN_DEGREES;
    }

    static float pitchTo(final Vec3 eye, final Vec3 target) {
        final double horizontal =
                Math.sqrt(Mth.square(target.x - eye.x) + Mth.square(target.z - eye.z));
        return (float) -Math.toDegrees(Mth.atan2(target.y - eye.y, horizontal));
    }

    static float normalizeYaw(final float yaw) {
        return Mth.wrapDegrees(yaw);
    }
}
