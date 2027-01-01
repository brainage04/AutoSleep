package io.github.brainage04.autosleep;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

public final class AutoSleepRecordingClient implements ClientModInitializer {
    private boolean clearedChat;

    @Override
    public void onInitializeClient() {
        ClientGameTestRecordingHud.register();
        DayNightCycleHud.register();
        if (Boolean.getBoolean("autosleep.showcase")) {
            ClientTickEvents.END_CLIENT_TICK.register(
                    client -> {
                        final var player = client.player;
                        if (player != null && player.input instanceof BedWalker) {
                            ClientGameTestRecordingHud.log(
                                    "Walking tick="
                                            + player.tickCount
                                            + " position="
                                            + player.position()
                                            + " yaw="
                                            + player.getYRot()
                                            + " pitch="
                                            + player.getXRot()
                                            + " collision="
                                            + player.horizontalCollision);
                        }
                    });
        }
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
