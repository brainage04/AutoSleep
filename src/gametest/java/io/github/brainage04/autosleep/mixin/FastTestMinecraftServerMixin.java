package io.github.brainage04.autosleep.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.brainage04.autosleep.TestSpeed;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MinecraftServer.class)
public abstract class FastTestMinecraftServerMixin {
    @ModifyExpressionValue(
            method = "runServer",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/server/ServerTickRateManager;nanosecondsPerTick()J"))
    private long autosleep$nanosecondsPerTick(final long nanos) {
        return TestSpeed.serverTickNanos(nanos);
    }
}
