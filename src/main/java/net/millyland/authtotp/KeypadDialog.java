package net.millyland.authtotp;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The vanilla Dialog (Minecraft 1.21.6+, Paper Dialog API) with a 12-button keypad for the login code. Only this
 * class touches the dialog classes and the provider only uses it after {@link #available()} returned true, so older
 * servers never load it.
 *
 * <p>The dialog has no state of its own: every press goes to the server ({@code keypadPress}), which keeps the
 * digits typed so far and shows the dialog again with the new state.
 */
final class KeypadDialog {

    /** Button keys passed to {@code TotpProvider#keypadPress}. */
    static final String BACK = "back";
    static final String CLEAR = "clear";

    private KeypadDialog() {
    }

    static boolean available() {
        try {
            Class.forName("io.papermc.paper.dialog.Dialog");
            Class.forName("io.papermc.paper.registry.data.dialog.body.DialogBody");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * @param entered the digits typed so far
     * @param digits  how many digits the code has (the slots shown)
     * @param hide    show dots instead of the typed digits
     * @param error   a line shown under the code (a wrong code, ...) or null
     */
    static void show(TotpTgAuthPlugin plugin, TotpProvider provider, Player player, String entered, int digits,
                     boolean hide, Component error) {
        Msg msg = plugin.msg();

        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(msg.comp("keypad.prompt")));
        body.add(DialogBody.plainMessage(slots(msg, entered, digits, hide)));
        if (error != null) body.add(DialogBody.plainMessage(error));

        List<ActionButton> buttons = new ArrayList<>();
        // phone layout: 1 2 3 / 4 5 6 / 7 8 9 / back 0 clear
        for (String key : new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9", BACK, "0", CLEAR}) {
            Component label = switch (key) {
                case BACK -> msg.comp("keypad.back");
                case CLEAR -> msg.comp("keypad.clear");
                default -> msg.fromRaw("&f&l" + key);
            };
            buttons.add(ActionButton.create(label, null, 50, DialogAction.customClick((view, audience) ->
                            // the callback is not guaranteed to run on the main thread
                            Bukkit.getScheduler().runTask(plugin, () -> {
                                if (player.isOnline()) provider.keypadPress(player, key);
                            }),
                    ClickCallback.Options.builder().uses(ClickCallback.UNLIMITED_USES)
                            .lifetime(Duration.ofMinutes(2)).build())));
        }

        // pause(false): vanilla rejects pausing together with afterAction NONE (and a server cannot pause anyway).
        // NONE keeps the dialog open after a press; the next show() replaces it.
        DialogBase base = DialogBase.builder(msg.comp("keypad.title")).pause(false).canCloseWithEscape(true)
                .afterAction(DialogBase.DialogAfterAction.NONE).body(body).build();
        Dialog dialog = Dialog.create(f -> f.empty().base(base).type(DialogType.multiAction(buttons, null, 3)));
        player.showDialog(dialog);
    }

    static void close(Player player) {
        player.closeDialog();
    }

    /** "1 2 3 _ _ _" (or dots): the digits typed so far and the empty slots. */
    private static Component slots(Msg msg, String entered, int digits, boolean hide) {
        StringBuilder sb = new StringBuilder("&a&l");
        for (int i = 0; i < digits; i++) {
            if (i > 0) sb.append(' ');
            if (i < entered.length()) sb.append(hide ? "●" : String.valueOf(entered.charAt(i)));
            else sb.append("&7_&a&l");
        }
        return msg.fromRaw(sb.toString());
    }
}
