package io.github.brainage04.autosleep.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.brainage04.autosleep.TestSpeed;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(Minecraft.class)
public abstract class FastTestMinecraftMixin {
    @ModifyArg(
            method = "runTick",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/DeltaTracker$Timer;advanceTime(JZ)I"),
            index = 0)
    private long autosleep$gameTime(final long realMillis) {
        return TestSpeed.gameTimeMillis(realMillis);
    }

    @ModifyExpressionValue(
            method = "runTick",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/mojang/blaze3d/platform/FramerateLimitTracker;getFramerateLimit()I"))
    private int autosleep$framerateLimit(final int limit) {
        return TestSpeed.framerateLimit(limit);
    }

    @WrapOperation(
            method = "runTick",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void autosleep$gameLoopFrame(
            final GameRenderer renderer,
            final DeltaTracker deltaTracker,
            final boolean drawsLevel,
            final Operation<Void> render) {
        TestSpeed.gameLoopFrame(true);
        try {
            render.call(renderer, deltaTracker, drawsLevel);
        } finally {
            TestSpeed.gameLoopFrame(false);
        }
    }
}
