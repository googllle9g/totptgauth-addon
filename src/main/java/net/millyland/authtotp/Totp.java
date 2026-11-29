package net.millyland.authtotp;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;

/**
 * Time-based one-time passwords, RFC 6238 / RFC 4226: HMAC-SHA1, 6 digits, 30 second steps. This is what Google
 * Authenticator, Aegis, Authy, Microsoft Authenticator and every other TOTP app compute.
 */
final class Totp {

    static final int DIGITS = 6;
    static final long PERIOD_MILLIS = 30_000L;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Totp() {
    }

    /** A new random 160 bit secret as Base32 (32 characters, no padding). */
    static String generateSecret() {
        byte[] bytes = new byte[20];
        RANDOM.nextBytes(bytes);
        return base32Encode(bytes);
    }

    static String base32Encode(byte[] data) {
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 5) {
                out.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) out.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        return out.toString();
    }

    /** @return the decoded bytes, or null if the text is not valid Base32 (spaces, dashes and case are ignored) */
    static byte[] base32Decode(String text) {
        String clean = text.replaceAll("[\\s=-]", "").toUpperCase(java.util.Locale.ROOT);
        byte[] out = new byte[clean.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int index = 0;
        for (int i = 0; i < clean.length(); i++) {
            int value = ALPHABET.indexOf(clean.charAt(i));
            if (value < 0) return null;
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                out[index++] = (byte) ((buffer >> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        return out;
    }

    /** The code of one time step (RFC 4226 dynamic truncation), zero padded to {@link #DIGITS}. */
    static String code(byte[] key, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24) | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8) | (hash[offset + 3] & 0xFF);
            int mod = 1;
            for (int i = 0; i < DIGITS; i++) mod *= 10;
            return String.format("%0" + DIGITS + "d", binary % mod);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 is not available", e);
        }
    }

    /**
     * Checks a code typed by the player.
     *
     * @param window      how many steps before and after the current one are accepted (clock drift)
     * @param lastUsedStep the last step that was accepted for this secret; that step and earlier ones are refused,
     *                     so a code cannot be used twice
     * @return the step the code belongs to, or -1 if it is wrong or already used
     */
    static long verify(String secret, String typed, long nowMillis, int window, long lastUsedStep) {
        byte[] key = base32Decode(secret);
        if (key == null || key.length == 0 || typed == null || typed.length() != DIGITS) return -1;
        for (int i = 0; i < typed.length(); i++) {
            if (typed.charAt(i) < '0' || typed.charAt(i) > '9') return -1;
        }
        long current = nowMillis / PERIOD_MILLIS;
        long found = -1;
        // check every step (no early exit) so the time does not depend on which one matched
        for (long step = current - window; step <= current + window; step++) {
            boolean equal = MessageDigest.isEqual(code(key, step).getBytes(StandardCharsets.US_ASCII),
                    typed.getBytes(StandardCharsets.US_ASCII));
            if (equal && step > lastUsedStep && step > found) found = step;
        }
        return found;
    }

    /** Groups a secret in blocks of four for display: {@code ABCD EFGH ...}. */
    static String group(String secret) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < secret.length(); i += 4) {
            if (i > 0) out.append(' ');
            out.append(secret, i, Math.min(secret.length(), i + 4));
        }
        return out.toString();
    }
}
