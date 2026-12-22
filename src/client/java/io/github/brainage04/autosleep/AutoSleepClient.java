package io.github.brainage04.autosleep;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;

public class AutoSleepClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        final AutoSleeper autoSleeper = new AutoSleeper();
        ClientTickEvents.END_CLIENT_TICK.register(autoSleeper::tick);
        WorldRenderEvents.END_EXTRACTION.register(
                rendered -> autoSleeper.frame(Minecraft.getInstance()));
        ClientReceiveMessageEvents.GAME.register(autoSleeper::onGameMessage);
        AutoSleep.LOGGER.info("{} client initialised.", AutoSleep.MOD_NAME);
    }
}
