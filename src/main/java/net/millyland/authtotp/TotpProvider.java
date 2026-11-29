package net.millyland.authtotp;

import net.kyori.adventure.text.Component;
import net.millyland.auth.api.ConfirmationRequest;
import net.millyland.auth.api.ExternalLinkInfo;
import net.millyland.auth.api.LinkInstructions;
import net.millyland.auth.api.LinkResult;
import net.millyland.auth.api.LinkSession;
import net.millyland.auth.api.LoginProvider;
import net.millyland.auth.api.ProviderKind;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The TOTP login method. The secret of a player is stored by TgAuth, with the player's link, in TgAuth's database
 * (the provider data of the link); nothing is kept in files here.
 */
final class TotpProvider implements LoginProvider {

    static final String ID = "totp";

    private record PendingLink(LinkSession session, String secret, AtomicBoolean busy) {
    }

    private record PendingConfirm(ConfirmationRequest request, String secret) {
    }

    private static final class Throttle {
        int fails;
        long lockedUntil;
    }

    /** /add-totp (show the existing key again) and /revoke-totp (issue a new key); both start with a current code. */
    private enum ActionType { ADD, REVOKE }

    private static final class Action {
        final ActionType type;
        final String secret;          // the current key: the first code is checked against it
        volatile boolean verifyingNew; // /revoke-totp: the new key was shown, a code of it confirms it
        volatile String newSecret;
        volatile boolean saving;
        volatile long expiresAt;

        Action(ActionType type, String secret) {
            this.type = type;
            this.secret = secret;
            this.expiresAt = System.currentTimeMillis() + 5 * 60_000L;
        }
    }

    private final TotpTgAuthPlugin plugin;
    private final Map<UUID, Action> actions = new ConcurrentHashMap<>();
    private final Map<UUID, PendingLink> links = new ConcurrentHashMap<>();
    private final Map<UUID, PendingConfirm> confirms = new ConcurrentHashMap<>();
    private final Map<UUID, Throttle> throttles = new ConcurrentHashMap<>();
    /** The last accepted time step per player: a code cannot be used twice. Memory only, a code lives 90 s at most. */
    private final Map<UUID, Long> lastSteps = new ConcurrentHashMap<>();
    /** The digits typed so far on the keypad dialog. */
    private final Map<UUID, StringBuilder> entered = new ConcurrentHashMap<>();

    TotpProvider(TotpTgAuthPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ LoginProvider

    @Override
    public @NotNull String getId() {
        return ID;
    }

    @Override
    public @NotNull String getDisplayName() {
        return plugin.msg().raw("provider.name");
    }

    @Override
    public @NotNull Component getChoiceLabel() {
        return plugin.msg().comp("choice.label");
    }

    @Override
    public @NotNull Component getChoiceHover() {
        return plugin.msg().comp("choice.hover");
    }

    /** An authenticator app is not a messenger account: see TgAuth's auth.require-messenger-auth. */
    @Override
    public @NotNull ProviderKind getKind() {
        return ProviderKind.NON_MESSENGER;
    }

    @Override
    public @NotNull Collection<String> getAllowedCommands() {
        return List.of("totp");
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public void beginLink(@NotNull Player player, @NotNull LinkSession session) {
        String secret = Totp.generateSecret();
        links.put(player.getUniqueId(), new PendingLink(session, secret, new AtomicBoolean()));

        Msg msg = plugin.msg();
        String grouped = Totp.group(secret);
        String[] pairs = {"%secret%", grouped, "%player%", player.getName(), "%issuer%", issuer()};
        List<Component> lines = new java.util.ArrayList<>(msg.list("link.lines", pairs).stream()
                .map(line -> msg.withCopy(msg.fromRaw(line), grouped, secret)).toList());
        boolean qr = plugin.qr().give(player, otpauthUri(player.getName(), secret));
        if (qr) lines.add(msg.comp("link.qr-hint"));
        Component reminder = msg.comp("link.reminder", pairs);
        // With a QR map the instructions go to chat even when the vanilla dialog is on: a dialog would cover the map.
        session.showInstructions(new LinkInstructions(msg.comp("link.title"), lines, null, reminder)
                .withCopyText(secret).withChatOnly(qr));
    }

    @Override
    public void requestConfirmation(@NotNull Player player, @NotNull ExternalLinkInfo link,
                                    @NotNull ConfirmationRequest request) {
        UUID id = player.getUniqueId();
        plugin.api().getProviderData(plugin, ID, id).whenComplete((data, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline()) return;
                    if (error != null || data == null || data.isEmpty()) {
                        player.sendMessage(plugin.msg().comp("confirm.no-secret"));
                        return;
                    }
                    confirms.put(id, new PendingConfirm(request, data.get()));
                    entered.remove(id);
                    player.sendMessage(plugin.msg().comp(keypadWanted() ? "confirm.prompt-keypad" : "confirm.prompt"));
                    if (keypadWanted()) showKeypad(player, null);
                }));
    }

    @Override
    public void onSessionEnded(@NotNull UUID playerUuid) {
        links.remove(playerUuid);
        confirms.remove(playerUuid);
        entered.remove(playerUuid);
        plugin.qr().remove(Bukkit.getPlayer(playerUuid));
    }

    // ------------------------------------------------------------------ /totp <code> and the keypad

    /** The pending /add-totp or /revoke-totp of the player, or null (expired ones are dropped). */
    private Action action(UUID id) {
        Action action = actions.get(id);
        if (action != null && action.expiresAt < System.currentTimeMillis()) {
            actions.remove(id, action);
            plugin.qr().remove(Bukkit.getPlayer(id));
            return null;
        }
        return action;
    }

    /** When the request expires without a confirmation, the QR map and the request go away on their own. */
    private void scheduleExpiry(Player player, Action action) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            UUID id = player.getUniqueId();
            if (actions.get(id) != action) return; // finished or replaced
            if (action.saving) return;
            if (action.expiresAt > System.currentTimeMillis()) { // extended by a later step
                scheduleExpiry(player, action);
                return;
            }
            actions.remove(id, action);
            plugin.qr().remove(player);
            if (player.isOnline()) player.sendMessage(plugin.msg().comp("manage.expired"));
        }, 20L * 60 * 5 + 20L);
    }

    private boolean pending(UUID id) {
        return confirms.containsKey(id) || action(id) != null;
    }

    /** The result of checking a code. */
    private enum Kind { NOTHING, OK, WRONG, LOCKED, DENIED }

    private record Outcome(Kind kind, long number) {
        static Outcome of(Kind kind) {
            return new Outcome(kind, 0);
        }
    }

    private static final int DIGITS = 6;

    /** The keypad dialog is switched on in the config and this server has the Dialog API. */
    private boolean keypadWanted() {
        return plugin.getConfig().getBoolean("login.keypad.enabled", true) && keypadSupported;
    }

    private final boolean keypadSupported = KeypadDialog.available();

    private boolean hideDigits() {
        return plugin.getConfig().getBoolean("login.keypad.hide-digits", false);
    }

    /** Shows the keypad with the digits typed so far; falls back to the chat prompt if the dialog cannot be shown. */
    private void showKeypad(Player player, Component error) {
        StringBuilder sb = entered.get(player.getUniqueId());
        try {
            KeypadDialog.show(plugin, this, player, sb == null ? "" : sb.toString(), DIGITS, hideDigits(), error);
        } catch (Throwable t) {
            plugin.getLogger().warning("Could not show the keypad dialog: " + t);
            player.sendMessage(plugin.msg().comp("confirm.prompt"));
        }
    }

    /** {@code /totp <code>}; without a code and with a login waiting it opens the keypad again. */
    void handleCode(Player player, String[] args) {
        Msg msg = plugin.msg();
        UUID id = player.getUniqueId();
        String typed = String.join("", args).replaceAll("\\s", "");
        if (typed.isEmpty()) {
            if (pending(id) && keypadWanted()) {
                showKeypad(player, null);
            } else {
                player.sendMessage(msg.comp(links.containsKey(id) || pending(id)
                        ? "command.usage" : "command.nothing"));
            }
            return;
        }
        Outcome outcome = verify(player, typed);
        switch (outcome.kind()) {
            case NOTHING -> player.sendMessage(msg.comp("command.nothing"));
            case WRONG -> player.sendMessage(msg.comp("command.wrong", "%left%", String.valueOf(outcome.number())));
            case LOCKED -> player.sendMessage(msg.comp("command.locked", "%seconds%", String.valueOf(outcome.number())));
            default -> { // OK: TgAuth logs the player in; DENIED: TgAuth kicks the player
            }
        }
    }

    /** A button of the keypad was pressed. Main thread. */
    void keypadPress(Player player, String key) {
        UUID id = player.getUniqueId();
        if (!pending(id)) { // nothing to confirm any more (logged in, kicked, done, ...)
            KeypadDialog.close(player);
            return;
        }
        StringBuilder sb = entered.computeIfAbsent(id, k -> new StringBuilder());
        switch (key) {
            case KeypadDialog.BACK -> {
                if (sb.length() > 0) sb.setLength(sb.length() - 1);
            }
            case KeypadDialog.CLEAR -> sb.setLength(0);
            default -> {
                if (key.length() == 1 && Character.isDigit(key.charAt(0)) && sb.length() < DIGITS) sb.append(key);
            }
        }
        if (sb.length() < DIGITS) {
            showKeypad(player, null);
            return;
        }

        String code = sb.toString();
        sb.setLength(0);
        Outcome outcome = verify(player, code);
        Msg msg = plugin.msg();
        switch (outcome.kind()) {
            case WRONG -> showKeypad(player, msg.comp("command.wrong", "%left%", String.valueOf(outcome.number())));
            case LOCKED -> {
                KeypadDialog.close(player);
                player.sendMessage(msg.comp("command.locked", "%seconds%", String.valueOf(outcome.number())));
            }
            default -> KeypadDialog.close(player); // OK: logged in; DENIED: kicked; NOTHING: nothing to do
        }
    }

    /** Checks a code against the pending link or login and carries the result out. Main thread. */
    private Outcome verify(Player player, String typed) {
        UUID id = player.getUniqueId();
        PendingLink link = links.get(id);
        PendingConfirm confirm = confirms.get(id);
        Action action = link == null && confirm == null ? action(id) : null;
        if (link == null && confirm == null && action == null) return Outcome.of(Kind.NOTHING);

        long now = System.currentTimeMillis();
        Throttle throttle = throttles.computeIfAbsent(id, k -> new Throttle());
        if (throttle.lockedUntil > now) return new Outcome(Kind.LOCKED, (throttle.lockedUntil - now) / 1000 + 1);

        boolean newKey = action != null && action.verifyingNew; // a different key: its codes are not replays
        if (action != null && action.saving) return Outcome.of(Kind.NOTHING);
        String secret = link != null ? link.secret()
                : confirm != null ? confirm.secret()
                : newKey ? action.newSecret : action.secret;
        int window = Math.max(0, Math.min(3, plugin.getConfig().getInt("totp.window", 1)));
        long step = Totp.verify(secret, typed, now, window, newKey ? -1L : lastSteps.getOrDefault(id, -1L));
        if (step < 0) return wrong(id, throttle, now, confirm);

        throttles.remove(id);
        lastSteps.put(id, step);
        entered.remove(id);
        if (link != null) {
            finishLink(player, link);
        } else if (confirm != null) {
            confirms.remove(id);
            confirm.request().approve(); // TgAuth logs the player in
        } else {
            finishAction(player, action);
        }
        return Outcome.of(Kind.OK);
    }

    private Outcome wrong(UUID id, Throttle throttle, long now, PendingConfirm confirm) {
        int max = Math.max(1, plugin.getConfig().getInt("login.max-wrong-codes", 5));
        throttle.fails++;
        if (throttle.fails >= max) {
            throttle.fails = 0;
            if (confirm != null) {
                confirms.remove(id);
                entered.remove(id);
                confirm.request().deny(); // TgAuth kicks the player
                return Outcome.of(Kind.DENIED);
            }
            int lock = Math.max(1, plugin.getConfig().getInt("login.wrong-code-lockout-seconds", 60));
            throttle.lockedUntil = now + lock * 1000L;
            return new Outcome(Kind.LOCKED, lock);
        }
        return new Outcome(Kind.WRONG, max - throttle.fails);
    }

    // ------------------------------------------------------------------ /add-totp and /revoke-totp

    /**
     * {@code /add-totp} (show the key again, to set up another device with the SAME key) and {@code /revoke-totp}
     * (issue a new key; the old one stops working when the new one has been confirmed). Both first ask for a current
     * code of the authenticator, so a stolen session cannot read or replace the key. Main thread.
     */
    void beginAction(Player player, boolean revoke) {
        Msg msg = plugin.msg();
        UUID id = player.getUniqueId();
        if (!plugin.api().isAuthenticated(player)) {
            player.sendMessage(msg.comp("manage.not-logged-in"));
            return;
        }
        if (links.containsKey(id) || confirms.containsKey(id)) {
            player.sendMessage(msg.comp("manage.busy"));
            return;
        }
        actions.remove(id);
        plugin.api().getProviderData(plugin, ID, id).whenComplete((data, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline()) return;
                    if (error != null || data == null || data.isEmpty()) {
                        player.sendMessage(msg.comp("manage.no-totp"));
                        return;
                    }
                    boolean needCode = revoke || plugin.getConfig().getBoolean("manage.require-code", true);
                    Action action = new Action(revoke ? ActionType.REVOKE : ActionType.ADD, data.get());
                    actions.put(id, action);
                    scheduleExpiry(player, action);
                    if (!needCode) {
                        // no code asked: show the key at once; a code from the new device then removes the QR map
                        action.newSecret = action.secret;
                        action.verifyingNew = true;
                        showKey(player, action.secret, false);
                        return;
                    }
                    entered.remove(id);
                    String key = (revoke ? "manage.revoke-prompt" : "manage.add-prompt") + (keypadWanted() ? "-keypad" : "");
                    player.sendMessage(msg.comp(key));
                    if (keypadWanted()) showKeypad(player, null);
                }));
    }

    /** The current code was right (or the new key was confirmed). Main thread. */
    private void finishAction(Player player, Action action) {
        Msg msg = plugin.msg();
        UUID id = player.getUniqueId();
        if (action.type == ActionType.ADD) {
            if (!action.verifyingNew) {
                // step 1 done: the key is shown; a code from the new device confirms it and removes the QR map
                action.newSecret = action.secret;
                action.verifyingNew = true;
                action.expiresAt = System.currentTimeMillis() + 5 * 60_000L;
                showKey(player, action.secret, false);
                return;
            }
            actions.remove(id, action);
            plugin.qr().remove(player);
            player.sendMessage(msg.comp("manage.add-done"));
            return;
        }
        if (!action.verifyingNew) {
            // revoke, step 1 done: a new key is shown; the old one keeps working until the new one is confirmed
            action.newSecret = Totp.generateSecret();
            action.verifyingNew = true;
            action.expiresAt = System.currentTimeMillis() + 5 * 60_000L;
            showKey(player, action.newSecret, true);
            return;
        }
        // revoke, step 2: a code of the new key was right - store it (this is the moment the old key dies)
        action.saving = true;
        plugin.api().setProviderData(plugin, ID, id, action.newSecret).whenComplete((ok, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error == null && Boolean.TRUE.equals(ok)) {
                        actions.remove(id, action);
                        plugin.qr().remove(player);
                        if (player.isOnline()) player.sendMessage(msg.comp("manage.revoke-done"));
                        plugin.getLogger().info(player.getName() + " issued a new authenticator key (the old one is revoked).");
                        return;
                    }
                    action.saving = false;
                    if (player.isOnline()) player.sendMessage(msg.comp("manage.revoke-error"));
                }));
    }

    /** Shows a key in chat (text and QR map); chat on purpose: a dialog would cover the map. */
    private void showKey(Player player, String secret, boolean fresh) {
        Msg msg = plugin.msg();
        String grouped = Totp.group(secret);
        String[] pairs = {"%secret%", grouped, "%player%", player.getName(), "%issuer%", issuer()};
        player.sendMessage(msg.comp(fresh ? "manage.revoke-title" : "manage.add-title"));
        for (String line : msg.list(fresh ? "manage.revoke-lines" : "manage.add-lines", pairs)) {
            player.sendMessage(msg.withCopy(msg.fromRaw(line), grouped, secret));
        }
        if (plugin.qr().give(player, otpauthUri(player.getName(), secret))) {
            player.sendMessage(msg.comp("link.qr-hint"));
        }
        // the QR map stays until a code from the new device (or the new key) was entered, or the request expires
        player.sendMessage(msg.comp(fresh ? "manage.revoke-confirm" : "manage.add-confirm"));
    }

    /** The first code was right: TgAuth stores the link together with the secret and logs the player in. */
    private void finishLink(Player player, PendingLink link) {
        if (!link.busy().compareAndSet(false, true)) return;
        UUID id = player.getUniqueId();
        link.session().complete(id.toString(), null, 1, link.secret()).whenComplete((result, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error == null && result == LinkResult.LINKED) {
                        links.remove(id);
                        plugin.qr().remove(player);
                        return; // TgAuth tells the player and logs them in (or closes the add screen)
                    }
                    link.busy().set(false);
                    String key = switch (result == null ? LinkResult.ERROR : result) {
                        case LIMIT_REACHED -> "link.limit";
                        case ALREADY_LINKED -> "link.already";
                        case PLAYER_GONE -> "link.gone";
                        default -> "link.error";
                    };
                    if (player.isOnline()) player.sendMessage(plugin.msg().comp(key));
                }));
    }

    /** The URI an authenticator app reads from the QR code (the defaults SHA1, 6 digits, 30 s are left out). */
    private String otpauthUri(String playerName, String secret) {
        String issuer = issuer();
        return "otpauth://totp/" + enc(issuer) + ":" + enc(playerName) + "?secret=" + secret + "&issuer=" + enc(issuer);
    }

    private static String enc(String text) {
        return java.net.URLEncoder.encode(text, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String issuer() {
        String issuer = plugin.getConfig().getString("totp.issuer", "Minecraft");
        return issuer == null || issuer.isBlank() ? "Minecraft" : issuer.trim();
    }
}
