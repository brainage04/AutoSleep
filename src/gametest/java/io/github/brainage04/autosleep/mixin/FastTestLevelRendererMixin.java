package io.github.brainage04.autosleep.mixin;

import io.github.brainage04.autosleep.TestSpeed;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class FastTestLevelRendererMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"), cancellable = true)
    private void autosleep$drawLess(final CallbackInfo callback) {
        if (!TestSpeed.drawsWorld()) {
            callback.cancel();
        }
    }
}
