package io.github.brainage04.autosleep;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

public final class AutoSleepRecordingClient implements ClientModInitializer {
    private boolean clearedChat;

    @Override
    public void onInitializeClient() {
        ClientGameTestRecordingHud.register();
        DayNightCycleHud.register();
        ClientTickEvents.END_CLIENT_TICK.register(
                client -> {
                    client.getToastManager().clear();
                    if (!this.clearedChat && client.player != null) {
                        client.gui.getChat().clearMessages(false);
                        this.clearedChat = true;
                    }
                });
    }
}
