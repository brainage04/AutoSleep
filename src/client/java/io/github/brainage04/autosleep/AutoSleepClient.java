package io.github.brainage04.autosleep;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;

public class AutoSleepClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        final AutoSleeper autoSleeper = new AutoSleeper();
        ClientTickEvents.END_CLIENT_TICK.register(autoSleeper::tick);
        ClientReceiveMessageEvents.GAME.register(autoSleeper::onGameMessage);
        AutoSleep.LOGGER.info("{} client initialised.", AutoSleep.MOD_NAME);
    }
}
