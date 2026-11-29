package net.millyland.authtotp;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * {@code /add-totp}: show the key again to set up another device with the same key.
 * {@code /revoke-totp}: issue a new key; the old one stops working once the new one is confirmed.
 */
final class ManageCommand implements CommandExecutor {

    private final TotpProvider provider;
    private final boolean revoke;

    ManageCommand(TotpProvider provider, boolean revoke) {
        this.provider = provider;
        this.revoke = revoke;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
                             @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use this command.");
            return true;
        }
        provider.beginAction(player, revoke);
        return true;
    }
}
