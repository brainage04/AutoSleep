package io.github.brainage04.autosleep;

import baritone.api.command.ICommand;
import baritone.api.command.argument.IArgConsumer;
import java.util.List;
import java.util.stream.Stream;

/** A Baritone command that runs with the player's own settings; see {@link AutoSleeper}. */
final class PlayerCommand implements ICommand {
    private final ICommand command;
    private final AutoSleeper autoSleeper;

    PlayerCommand(final ICommand command, final AutoSleeper autoSleeper) {
        this.command = command;
        this.autoSleeper = autoSleeper;
    }

    @Override
    public void execute(final String label, final IArgConsumer args) {
        this.autoSleeper.beforePlayerCommand();
        try {
            this.command.execute(label, args);
        } finally {
            this.autoSleeper.afterPlayerCommand();
        }
    }

    @Override
    public Stream<String> tabComplete(final String label, final IArgConsumer args) {
        return this.command.tabComplete(label, args);
    }

    @Override
    public String getShortDesc() {
        return this.command.getShortDesc();
    }

    @Override
    public List<String> getLongDesc() {
        return this.command.getLongDesc();
    }

    @Override
    public List<String> getNames() {
        return this.command.getNames();
    }

    @Override
    public boolean hiddenFromHelp() {
        return this.command.hiddenFromHelp();
    }
}
