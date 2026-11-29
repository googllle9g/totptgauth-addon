package net.millyland.authtotp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A small QR code encoder (ISO 18004), byte mode only, versions 1 to 10, error correction L (M if it does not fit).
 * That is enough for an {@code otpauth://} URI (about 100 bytes). The layout follows the standard; the dark
 * modules are available through {@link #get(int, int)}.
 */
final class QrCode {

    private enum Ecc {
        L(1), M(0);
        final int formatBits;

        Ecc(int formatBits) {
            this.formatBits = formatBits;
        }
    }

    /** Block structure per version (index 1-10): {ecc codewords per block, blocks of the first size, data per first block,
     *  blocks of the second size (data + 1), }. */
    private static final int[][] L_BLOCKS = {null,
            {7, 1, 19, 0}, {10, 1, 34, 0}, {15, 1, 55, 0}, {20, 1, 80, 0}, {26, 1, 108, 0},
            {18, 2, 68, 0}, {20, 2, 78, 0}, {24, 2, 97, 0}, {30, 2, 116, 0}, {18, 2, 68, 2}};
    private static final int[][] M_BLOCKS = {null,
            {10, 1, 16, 0}, {16, 1, 28, 0}, {26, 1, 44, 0}, {18, 2, 32, 0}, {24, 2, 43, 0},
            {16, 4, 27, 0}, {18, 4, 31, 0}, {22, 2, 38, 2}, {22, 3, 36, 2}, {26, 4, 43, 1}};
    private static final int[][] ALIGNMENT = {null, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
            {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}};

    final int version;
    final int size;
    private final boolean[][] modules;
    private final boolean[][] isFunction;

    private QrCode(int version, byte[] dataAndEcc, Ecc ecc) {
        this.version = version;
        this.size = version * 4 + 17;
        this.modules = new boolean[size][size];
        this.isFunction = new boolean[size][size];
        drawFunctionPatterns();
        drawCodewords(dataAndEcc);

        int best = 0;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            applyMask(mask);
            drawFormatBits(ecc, mask);
            int penalty = penalty();
            if (penalty < bestPenalty) {
                best = mask;
                bestPenalty = penalty;
            }
            applyMask(mask); // XOR again = undo
        }
        applyMask(best);
        drawFormatBits(ecc, best);
    }

    /** @throws IllegalArgumentException if the text does not fit into version 10 */
    static QrCode encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (Ecc ecc : new Ecc[]{Ecc.L, Ecc.M}) { // L first: the smallest version, so the biggest modules on a map
            int[][] table = ecc == Ecc.M ? M_BLOCKS : L_BLOCKS;
            for (int version = 1; version <= 10; version++) {
                int capacity = dataCodewords(table[version]);
                int countBits = version <= 9 ? 8 : 16;
                if (4 + countBits + bytes.length * 8 <= capacity * 8) {
                    return new QrCode(version, addEcc(buildData(bytes, version, capacity), table[version]), ecc);
                }
            }
        }
        throw new IllegalArgumentException("text too long for a QR code (" + bytes.length + " bytes)");
    }

    /** @return true for a dark module; (0,0) is the top left corner */
    boolean get(int x, int y) {
        return x >= 0 && x < size && y >= 0 && y < size && modules[y][x];
    }

    // ------------------------------------------------------------------ data

    private static int dataCodewords(int[] b) {
        return b[1] * b[2] + b[3] * (b[2] + 1);
    }

    private static byte[] buildData(byte[] text, int version, int capacity) {
        List<Boolean> bits = new ArrayList<>();
        appendBits(bits, 0b0100, 4);
        appendBits(bits, text.length, version <= 9 ? 8 : 16);
        for (byte b : text) appendBits(bits, b & 0xFF, 8);
        int limit = capacity * 8;
        appendBits(bits, 0, Math.min(4, limit - bits.size()));
        while (bits.size() % 8 != 0) bits.add(false);
        for (int pad = 0xEC; bits.size() < limit; pad ^= 0xEC ^ 0x11) appendBits(bits, pad, 8);

        byte[] out = new byte[capacity];
        for (int i = 0; i < bits.size(); i++) {
            if (bits.get(i)) out[i >>> 3] |= (byte) (0x80 >>> (i & 7));
        }
        return out;
    }

    private static void appendBits(List<Boolean> bits, int value, int count) {
        for (int i = count - 1; i >= 0; i--) bits.add(((value >>> i) & 1) != 0);
    }

    /** Splits into blocks, appends Reed-Solomon codewords to each and interleaves them. */
    private static byte[] addEcc(byte[] data, int[] b) {
        int ecLen = b[0];
        List<byte[]> dataBlocks = new ArrayList<>();
        int pos = 0;
        for (int i = 0; i < b[1]; i++) {
            dataBlocks.add(java.util.Arrays.copyOfRange(data, pos, pos + b[2]));
            pos += b[2];
        }
        for (int i = 0; i < b[3]; i++) {
            dataBlocks.add(java.util.Arrays.copyOfRange(data, pos, pos + b[2] + 1));
            pos += b[2] + 1;
        }
        byte[] divisor = rsDivisor(ecLen);
        List<byte[]> eccBlocks = new ArrayList<>();
        for (byte[] block : dataBlocks) eccBlocks.add(rsRemainder(block, divisor));

        int longest = b[3] > 0 ? b[2] + 1 : b[2];
        byte[] out = new byte[data.length + ecLen * dataBlocks.size()];
        int o = 0;
        for (int i = 0; i < longest; i++) {
            for (byte[] block : dataBlocks) {
                if (i < block.length) out[o++] = block[i];
            }
        }
        for (int i = 0; i < ecLen; i++) {
            for (byte[] block : eccBlocks) out[o++] = block[i];
        }
        return out;
    }

    private static byte[] rsDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = (byte) mul(result[j] & 0xFF, root);
                if (j + 1 < degree) result[j] ^= result[j + 1];
            }
            root = mul(root, 0x02);
        }
        return result;
    }

    private static byte[] rsRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 0xFF;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) result[i] ^= (byte) mul(divisor[i] & 0xFF, factor);
        }
        return result;
    }

    /** Multiplication in GF(256) with the QR polynomial 0x11D. */
    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    // ------------------------------------------------------------------ drawing

    private void setFunction(int x, int y, boolean dark) {
        modules[y][x] = dark;
        isFunction[y][x] = true;
    }

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) {
            setFunction(6, i, i % 2 == 0);
            setFunction(i, 6, i % 2 == 0);
        }
        drawFinder(3, 3);
        drawFinder(size - 4, 3);
        drawFinder(3, size - 4);

        int[] pos = ALIGNMENT[version];
        int n = pos.length;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue;
                drawAlignment(pos[i], pos[j]);
            }
        }
        drawFormatBits(Ecc.M, 0); // reserves the area; redrawn with the real mask later
        drawVersion();
    }

    private void drawFinder(int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                int x = cx + dx;
                int y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) setFunction(x, y, dist != 2 && dist != 4);
            }
        }
    }

    private void drawAlignment(int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) setFunction(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
        }
    }

    private void drawFormatBits(Ecc ecc, int mask) {
        int data = ecc.formatBits << 3 | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;

        for (int i = 0; i <= 5; i++) setFunction(8, i, bit(bits, i));
        setFunction(8, 7, bit(bits, 6));
        setFunction(8, 8, bit(bits, 7));
        setFunction(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) setFunction(14 - i, 8, bit(bits, i));

        for (int i = 0; i < 8; i++) setFunction(size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) setFunction(8, size - 15 + i, bit(bits, i));
        setFunction(8, size - 8, true);
    }

    private void drawVersion() {
        if (version < 7) return;
        int rem = version;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        int bits = version << 12 | rem;
        for (int i = 0; i < 18; i++) {
            boolean dark = bit(bits, i);
            int a = size - 11 + i % 3;
            int b = i / 3;
            setFunction(a, b, dark);
            setFunction(b, a, dark);
        }
    }

    private static boolean bit(int value, int i) {
        return ((value >>> i) & 1) != 0;
    }

    private void drawCodewords(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!isFunction[y][x] && i < data.length * 8) {
                        modules[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private void applyMask(int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (isFunction[y][x]) continue;
                boolean invert = switch (mask) {
                    case 0 -> (x + y) % 2 == 0;
                    case 1 -> y % 2 == 0;
                    case 2 -> x % 3 == 0;
                    case 3 -> (x + y) % 3 == 0;
                    case 4 -> (x / 3 + y / 2) % 2 == 0;
                    case 5 -> x * y % 2 + x * y % 3 == 0;
                    case 6 -> (x * y % 2 + x * y % 3) % 2 == 0;
                    default -> ((x + y) % 2 + x * y % 3) % 2 == 0;
                };
                modules[y][x] ^= invert;
            }
        }
    }

    /** The standard's four penalty rules (runs, 2x2 blocks, finder-like patterns, dark/light balance). */
    private int penalty() {
        int result = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int a = 0; a < size; a++) {
                int run = 1;
                StringBuilder line = new StringBuilder();
                for (int b = 0; b < size; b++) {
                    boolean cur = pass == 0 ? modules[a][b] : modules[b][a];
                    line.append(cur ? '1' : '0');
                    if (b > 0) {
                        boolean prev = pass == 0 ? modules[a][b - 1] : modules[b - 1][a];
                        if (cur == prev) {
                            run++;
                            if (run == 5) result += 3;
                            else if (run > 5) result++;
                        } else {
                            run = 1;
                        }
                    }
                }
                String s = line.toString();
                for (String pattern : new String[]{"10111010000", "00001011101"}) {
                    for (int i = s.indexOf(pattern); i >= 0; i = s.indexOf(pattern, i + 1)) result += 40;
                }
            }
        }
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = modules[y][x];
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) result += 3;
            }
        }
        int dark = 0;
        for (boolean[] row : modules) for (boolean m : row) if (m) dark++;
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        return result + Math.max(0, k) * 10;
    }
}
