package net.millyland.authtotp;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/** {@code /totp <code>}: usable before login (TgAuth allows it through {@code LoginProvider#getAllowedCommands}). */
final class TotpCommand implements CommandExecutor {

    private final TotpProvider provider;
    private final Msg msg;

    TotpCommand(TotpProvider provider, Msg msg) {
        this.provider = provider;
        this.msg = msg;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
                             @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use /totp.");
            return true;
        }
        provider.handleCode(player, args);
        return true;
    }
}
