package io.github.brainage04.autosleep;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import net.fabricmc.api.ClientModInitializer;
import org.junit.jupiter.api.Test;

/**
 * Baritone's standalone jar replaces the API jar AutoSleep bundles and has no {@code baritone.api}
 * classes the mod uses. This loads AutoSleep's own classes afresh in a class loader that hides
 * {@code baritone.api}, as that jar does.
 */
class BaritoneMissingTest {
    private static final String MOD_PACKAGE = "io.github.brainage04.autosleep.";

    @Test
    void startsWithoutCrashingWhenTheBaritoneApiIsMissing() throws ReflectiveOperationException {
        final ClassLoader withoutApi = new WithoutBaritoneApi(this.getClass().getClassLoader());
        final ClientModInitializer client =
                (ClientModInitializer)
                        withoutApi
                                .loadClass(MOD_PACKAGE + "AutoSleepClient")
                                .getDeclaredConstructor()
                                .newInstance();

        assertDoesNotThrow(client::onInitializeClient);
    }

    @Test
    void seesWhetherTheBaritoneApiIsThere() {
        assertTrue(AutoSleepClient.hasBaritoneApi(this.getClass().getClassLoader()));
        assertFalse(
                AutoSleepClient.hasBaritoneApi(
                        new WithoutBaritoneApi(this.getClass().getClassLoader())));
    }

    /**
     * Defines AutoSleep's classes itself, so they resolve Baritone through it, and hides its API.
     */
    private static final class WithoutBaritoneApi extends ClassLoader {
        WithoutBaritoneApi(final ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve)
                throws ClassNotFoundException {
            if (name.startsWith("baritone.api.")) {
                throw new ClassNotFoundException(name);
            }
            if (!name.startsWith(MOD_PACKAGE)) {
                return super.loadClass(name, resolve);
            }
            synchronized (this.getClassLoadingLock(name)) {
                Class<?> loaded = this.findLoadedClass(name);
                if (loaded == null) {
                    loaded = this.defineModClass(name);
                }
                if (resolve) {
                    this.resolveClass(loaded);
                }
                return loaded;
            }
        }

        private Class<?> defineModClass(final String name) throws ClassNotFoundException {
            try (InputStream in =
                    this.getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                final byte[] bytes = in.readAllBytes();
                return this.defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }
}
