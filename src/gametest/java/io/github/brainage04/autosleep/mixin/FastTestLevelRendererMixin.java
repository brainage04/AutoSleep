package io.github.brainage04.autosleep.mixin;

import io.github.brainage04.autosleep.TestSpeed;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraft.util.profiling.Profiler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class FastTestLevelRendererMixin {
    @Shadow @Final private LevelRenderState levelRenderState;

    // After Fabric's END_EXTRACTION, which turns the view: the mod must see every frame.
    @Inject(
            method = "renderLevel",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/mojang/blaze3d/systems/RenderSystem;getModelViewStack()Lorg/joml/Matrix4fStack;"),
            cancellable = true)
    private void autosleep$drawLess(final CallbackInfo callback) {
        if (!TestSpeed.drawsWorld()) {
            Profiler.get().pop();
            this.levelRenderState.reset();
            callback.cancel();
        }
    }
}
