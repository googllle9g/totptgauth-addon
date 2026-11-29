# TotpTgAuth

#### DISCORD SERVER: https://dsc.gg/tgauth

Authenticator app (TOTP) login for [TgAuth](https://github.com/googllle9g/TgAuth-plugin). Players scan nothing: they type the shown key into Google
Authenticator, Aegis, Authy or any other TOTP app and then enter the 6-digit code with `/totp <code>`.

It is a TgAuth *login provider* of the kind **NON_MESSENGER**:

- TgAuth keeps the link **and the secret** in its own database (SQLite/MySQL/MariaDB, `external_links.provider_data`).
  This addon writes no files.
- TgAuth checks the licence (FastLogin) and the trusted IP, applies the admin PIN rules and logs the player in.
  The addon only checks codes (RFC 6238: HMAC-SHA1, 6 digits, 30 s steps, a code cannot be used twice).
- With TgAuth's `auth.require-messenger-auth` (on by default) a TOTP-only account is not enough: new players see the
  authenticator with a lock ("link a messenger first") instead of being able to pick it, can be added later with `/add-auth-method`, and a player who has only an authenticator must link
  Telegram (or a messenger addon) right after they log in.

## Requirements

TgAuth with API version 6 (Paper 1.21.x, Java 21).

## Install

1. Build TgAuth and copy its jar to `libs/TgAuth.jar` (see `libs/README.txt`), then `mvn package`.
2. Put `target/TotpTgAuth-addon-1.0.0.jar` into `plugins/` (next to TgAuth) and restart.
3. Optionally edit `plugins/TotpTgAuth/config.yml` (`totp.issuer`, `login.*`) and `lang/`.

## Use

- New player (with `auth.require-messenger-auth: false`; otherwise link Telegram/Discord first): choose *[Authenticator]*, add the shown key in the app, type `/totp <code>`.
- Returning player: after joining, a vanilla dialog with a **keypad** opens (`login.keypad.enabled`, Minecraft 1.21.6+): press the 6 digits of the current code. `/totp <code>` works too, and `/totp` alone opens the keypad again if it was closed. `login.keypad.hide-digits` shows dots instead of the typed digits.
- Lost the phone: an admin runs `/tgauth unlink <player>`; the player links again (the old secret is deleted with the link).

## Another device and a new key

- `/add-totp`: set up **another device with the same key**. After a current code (`manage.require-code`) the key is shown again (text and QR map). Both devices then show the same codes. Enter a code from the new device (`/totp <code>` or the keypad) to finish: the QR map is removed then (or on its own after 5 minutes).
- `/revoke-totp`: **issue a new key**. After a current code a new key is shown; enter a code of the new key to confirm. Only then the old key stops working, so a failed scan never locks you out.
- Both need a logged-in player who has an authenticator linked (the key is the one TgAuth stores in its database). Permission `totpauth.manage` (default: everyone).

## Notes

- The secret is stored in plain text in TgAuth's database like the other link data, so protect that database.
- `/totp` is one of the few commands usable before login (TgAuth allows it through `LoginProvider#getAllowedCommands`).
- The key is also drawn as a **QR code on a map** (`qr.enabled`): the player gets a map in an empty hotbar slot and scans
  it with the app. Nothing of the player is replaced (no free slot = no map), the map is removed when linking ends, and
  a map left over after a crash is removed when the player joins. All players share one map id (`qr.map-id`, created
  automatically) because it is drawn per viewer. With a QR map the instructions are always sent to chat (also with TgAuth's `ui.vanilla-dialog` on, also in
  `/add-auth-method`), because a dialog would cover the map; the key in chat has a click-to-copy.
