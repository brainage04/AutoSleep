package io.github.brainage04.autosleep;

import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.network.chat.Component;

public class AutoSleepClient implements ClientModInitializer {
    static final String BARITONE_API_CLASS = "baritone.api.BaritoneAPI";

    static final String DISABLED_MESSAGE = "autosleep.message.disabled";

    @Override
    public void onInitializeClient() {
        if (hasBaritoneApi(AutoSleepClient.class.getClassLoader())) {
            try {
                final AutoSleeper autoSleeper = new AutoSleeper();
                ClientTickEvents.END_CLIENT_TICK.register(autoSleeper::tick);
                ClientReceiveMessageEvents.GAME.register(autoSleeper::onGameMessage);
                AutoSleep.LOGGER.info("{} client initialised.", AutoSleep.MOD_NAME);
                return;
            } catch (LinkageError e) {
                AutoSleep.LOGGER.error("Baritone's API failed to start.", e);
            }
        }
        disable();
    }

    static boolean hasBaritoneApi(final ClassLoader loader) {
        try {
            Class.forName(BARITONE_API_CLASS, false, loader);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static void disable() {
        AutoSleep.LOGGER.error(
                "{} is off: it needs Baritone's API ({}) from the baritone-api-fabric jar it bundles,"
                        + " and another Baritone jar in the mods folder, such as"
                        + " baritone-standalone-fabric, replaced it. Remove that jar.",
                AutoSleep.MOD_NAME,
                BARITONE_API_CLASS);
        final AtomicBoolean told = new AtomicBoolean();
        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) -> {
                    if (!told.getAndSet(true)) {
                        client.gui.getChat().addMessage(Component.translatable(DISABLED_MESSAGE));
                    }
                });
    }
}
