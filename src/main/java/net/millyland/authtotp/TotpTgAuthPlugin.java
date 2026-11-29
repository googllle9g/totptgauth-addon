package net.millyland.authtotp;

import net.millyland.auth.api.TgAuth;
import net.millyland.auth.api.TgAuthAPI;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

/**
 * TOTP (authenticator app) login for TgAuth. It is a {@link net.millyland.auth.api.LoginProvider} of the kind
 * NON_MESSENGER: TgAuth keeps the link and the secret in its own database, checks licence and trusted IP and logs
 * the player in; this plugin only checks the 6-digit codes.
 */
public final class TotpTgAuthPlugin extends JavaPlugin {

    private TgAuthAPI api;
    private Msg msg;
    private TotpProvider provider;
    private QrMap qr;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (YamlMerger.mergeMissingKeys(this, "config.yml", new File(getDataFolder(), "config.yml"))) {
            reloadConfig();
        }

        try {
            api = TgAuth.get();
        } catch (IllegalStateException e) {
            getLogger().severe("TgAuth is not enabled - disabling TotpTgAuth.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (api.getApiVersion() < 6) {
            getLogger().severe("This TgAuth is too old (API version " + api.getApiVersion()
                    + "). TotpTgAuth needs a TgAuth with API version 6 or newer.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        msg = new Msg(this);
        qr = new QrMap(this);
        getServer().getPluginManager().registerEvents(new QrListener(qr), this);
        provider = new TotpProvider(this);
        if (!api.registerLoginProvider(this, provider)) {
            getLogger().severe("TgAuth refused the \"totp\" login provider (another plugin registered it?).");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        var command = getCommand("totp");
        if (command != null) command.setExecutor(new TotpCommand(provider, msg));
        var add = getCommand("add-totp");
        if (add != null) add.setExecutor(new ManageCommand(provider, false));
        var revoke = getCommand("revoke-totp");
        if (revoke != null) revoke.setExecutor(new ManageCommand(provider, true));
        getLogger().info("TotpTgAuth enabled.");
    }

    @Override
    public void onDisable() {
        if (api != null && provider != null) api.unregisterLoginProvider(this, TotpProvider.ID);
        if (qr != null) qr.shutdown();
    }

    TgAuthAPI api() {
        return api;
    }

    Msg msg() {
        return msg;
    }

    QrMap qr() {
        return qr;
    }
}
