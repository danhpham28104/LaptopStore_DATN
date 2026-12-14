package com.laptopstore.laptopstore.Service;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * Bộ tạo mã QR SVG nội bộ (ISO/IEC 18004, Byte mode, ECC Level M, phiên bản 1..10)
 * phục vụ hiển thị mã QR tham chiếu đơn hàng trong chế độ thanh toán trực tuyến mô phỏng.
 *
 * <p>Không gọi dịch vụ ngoài, không chứa thông tin tài khoản ngân hàng, không chứa payload VietQR
 * hay đường dẫn tạo giao dịch ngân hàng thật.</p>
 */
@Service
public class ReferenceQrGenerator {

    private static final int QUIET_ZONE = 4;

    // Số byte dữ liệu tối đa cho ECC Level M (version 1..10)
    private static final int[] MAX_DATA_BYTES_M = {
            0, 14, 26, 42, 62, 84, 106, 122, 152, 180, 213
    };
    // Tổng số codeword (data + ecc) của từng version 1..10
    private static final int[] TOTAL_CODEWORDS = {
            0, 26, 44, 70, 100, 134, 172, 196, 242, 292, 346
    };
    // Tổng số data codeword cho ECC Level M (version 1..10)
    private static final int[] DATA_CODEWORDS_M = {
            0, 16, 28, 44, 64, 86, 108, 124, 154, 182, 216
    };
    // Số block cho ECC Level M (version 1..10)
    private static final int[] NUM_BLOCKS_M = {
            0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5
    };
    // Số ECC codeword trên mỗi block cho ECC Level M (version 1..10)
    private static final int[] ECC_PER_BLOCK_M = {
            0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26
    };
    // Vị trí alignment pattern (version 1..10)
    private static final int[][] ALIGNMENT_POSITIONS = {
            {},
            {},
            {6, 18},
            {6, 22},
            {6, 26},
            {6, 30},
            {6, 34},
            {6, 22, 38},
            {6, 24, 42},
            {6, 26, 46},
            {6, 28, 50}
    };

    /**
     * Dựng chuỗi tham chiếu đơn hàng an toàn cho QR mô phỏng:
     * chỉ chứa mã đơn và tổng tiền đã chốt, tuyệt đối không chứa STK ngân hàng hay chuẩn VietQR.
     */
    public String buildReferencePayload(String orderCode, BigDecimal lockedTotalAmount) {
        String safeCode = orderCode == null ? "" : orderCode.trim().replaceAll("[^A-Za-z0-9_-]", "");
        long amountVnd = lockedTotalAmount == null ? 0L : Math.max(0L, lockedTotalAmount.longValue());
        return "LAPTOPSTORE-REF|ORDER=" + safeCode + "|AMOUNT=" + amountVnd + "|CURRENCY=VND";
    }

    /**
     * Tạo Data URI dạng SVG (không cần mạng) để gắn trực tiếp vào thẻ {@code <img>}.
     */
    public String generateSvgDataUri(String payload) {
        String svg = generateSvg(payload);
        return "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
    }

    public String generateSvg(String payload) {
        boolean[][] matrix = encode(payload);
        int size = matrix.length;
        int full = size + QUIET_ZONE * 2;
        StringBuilder path = new StringBuilder(size * size * 8);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (matrix[y][x]) {
                    path.append('M').append(x + QUIET_ZONE).append(',').append(y + QUIET_ZONE)
                            .append("h1v1h-1z");
                }
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + full + " " + full
                + "\" width=\"220\" height=\"220\" shape-rendering=\"crispEdges\" role=\"img\" aria-label=\"Mã QR tham chiếu đơn hàng\">"
                + "<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>"
                + "<path d=\"" + path + "\" fill=\"#111827\"/>"
                + "</svg>";
    }

    /** Mã hóa chuỗi UTF-8 thành ma trận QR vuông theo ISO/IEC 18004 (Byte mode, ECC Level M). */
    public boolean[][] encode(String text) {
        byte[] data = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        int version = selectVersion(data.length);
        int size = version * 4 + 17;

        byte[] dataCodewords = buildDataCodewords(data, version);
        byte[] finalCodewords = addEccAndInterleave(dataCodewords, version);

        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunction = new boolean[size][size];

        drawFunctionPatterns(modules, isFunction, version);
        drawCodewords(modules, isFunction, finalCodewords);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = copyMatrix(modules);
            applyMask(candidate, isFunction, mask);
            drawFormatBits(candidate, isFunction, mask);
            int penalty = computePenalty(candidate);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
            }
        }

        applyMask(modules, isFunction, bestMask);
        drawFormatBits(modules, isFunction, bestMask);
        return modules;
    }

    private static int selectVersion(int byteLength) {
        for (int v = 1; v <= 10; v++) {
            if (byteLength <= MAX_DATA_BYTES_M[v]) {
                return v;
            }
        }
        throw new IllegalArgumentException("QR payload exceeds supported length (" + byteLength + " bytes)");
    }

    private static byte[] buildDataCodewords(byte[] data, int version) {
        int capacityBits = DATA_CODEWORDS_M[version] * 8;
        BitBuffer bits = new BitBuffer(capacityBits);

        // Mode indicator: Byte mode = 0100
        bits.append(0b0100, 4);
        // Character count indicator: 8 bits for versions 1..9, 16 bits for version 10
        bits.append(data.length, version <= 9 ? 8 : 16);
        for (byte b : data) {
            bits.append(b & 0xFF, 8);
        }
        // Terminator (up to 4 zero bits)
        int terminator = Math.min(4, capacityBits - bits.length);
        bits.append(0, terminator);
        // Pad to byte boundary
        int rem = bits.length % 8;
        if (rem != 0) {
            bits.append(0, 8 - rem);
        }
        // Pad codewords alternating 0xEC, 0x11
        int padIdx = 0;
        while (bits.length < capacityBits) {
            bits.append((padIdx++ % 2 == 0) ? 0xEC : 0x11, 8);
        }
        return bits.toByteArray();
    }

    private static byte[] addEccAndInterleave(byte[] data, int version) {
        int numBlocks = NUM_BLOCKS_M[version];
        int totalCw = TOTAL_CODEWORDS[version];
        int eccLen = ECC_PER_BLOCK_M[version];
        int shortBlockLen = totalCw / numBlocks;
        int numShortBlocks = numBlocks - (totalCw % numBlocks);
        int shortDataLen = shortBlockLen - eccLen;

        byte[][] dataBlocks = new byte[numBlocks][];
        byte[][] eccBlocks = new byte[numBlocks][];
        byte[] gen = reedSolomonDivisor(eccLen);

        int offset = 0;
        for (int i = 0; i < numBlocks; i++) {
            int blockDataLen = shortDataLen + (i < numShortBlocks ? 0 : 1);
            byte[] block = Arrays.copyOfRange(data, offset, offset + blockDataLen);
            offset += blockDataLen;
            dataBlocks[i] = block;
            eccBlocks[i] = reedSolomonRemainder(block, gen);
        }

        byte[] result = new byte[totalCw];
        int out = 0;
        int maxDataLen = shortDataLen + (numShortBlocks < numBlocks ? 1 : 0);
        for (int i = 0; i < maxDataLen; i++) {
            for (int b = 0; b < numBlocks; b++) {
                if (i < dataBlocks[b].length) {
                    result[out++] = dataBlocks[b][i];
                }
            }
        }
        for (int i = 0; i < eccLen; i++) {
            for (int b = 0; b < numBlocks; b++) {
                result[out++] = eccBlocks[b][i];
            }
        }
        return result;
    }

    private static byte[] reedSolomonDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = (byte) gfMultiply(result[j] & 0xFF, root);
                if (j + 1 < degree) {
                    result[j] ^= result[j + 1];
                }
            }
            root = gfMultiply(root, 0x02);
        }
        return result;
    }

    private static byte[] reedSolomonRemainder(byte[] data, byte[] divisor) {
        byte[] rem = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ rem[0]) & 0xFF;
            System.arraycopy(rem, 1, rem, 0, rem.length - 1);
            rem[rem.length - 1] = 0;
            for (int i = 0; i < divisor.length; i++) {
                rem[i] ^= (byte) gfMultiply(divisor[i] & 0xFF, factor);
            }
        }
        return rem;
    }

    private static int gfMultiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static void drawFunctionPatterns(boolean[][] modules, boolean[][] isFunction, int version) {
        int size = modules.length;
        // Timing patterns
        for (int i = 0; i < size; i++) {
            setFunctionModule(modules, isFunction, 6, i, i % 2 == 0);
            setFunctionModule(modules, isFunction, i, 6, i % 2 == 0);
        }
        // Finder patterns + separators
        drawFinderPattern(modules, isFunction, 3, 3);
        drawFinderPattern(modules, isFunction, size - 4, 3);
        drawFinderPattern(modules, isFunction, 3, size - 4);

        // Alignment patterns
        int[] align = ALIGNMENT_POSITIONS[version];
        for (int i = 0; i < align.length; i++) {
            for (int j = 0; j < align.length; j++) {
                boolean topLeft = (i == 0 && j == 0);
                boolean topRight = (i == 0 && j == align.length - 1);
                boolean bottomLeft = (i == align.length - 1 && j == 0);
                if (!topLeft && !topRight && !bottomLeft) {
                    drawAlignmentPattern(modules, isFunction, align[j], align[i]);
                }
            }
        }

        // Reserve format bits (written after mask selection)
        drawFormatBits(modules, isFunction, 0);

        // Version info (version >= 7)
        if (version >= 7) {
            drawVersionBits(modules, isFunction, version);
        }
    }

    private static void drawFinderPattern(boolean[][] modules, boolean[][] isFunction, int cx, int cy) {
        int size = modules.length;
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx;
                int y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    boolean dark = dist != 2 && dist != 4;
                    setFunctionModule(modules, isFunction, x, y, dark);
                }
            }
        }
    }

    private static void drawAlignmentPattern(boolean[][] modules, boolean[][] isFunction, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunctionModule(modules, isFunction, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static void drawFormatBits(boolean[][] modules, boolean[][] isFunction, int mask) {
        int size = modules.length;
        // ECC Level M format bits = 00
        int data = (0b00 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        // First copy around top-left finder
        for (int i = 0; i <= 5; i++) setFunctionModule(modules, isFunction, 8, i, ((bits >>> i) & 1) != 0);
        setFunctionModule(modules, isFunction, 8, 7, ((bits >>> 6) & 1) != 0);
        setFunctionModule(modules, isFunction, 8, 8, ((bits >>> 7) & 1) != 0);
        setFunctionModule(modules, isFunction, 7, 8, ((bits >>> 8) & 1) != 0);
        for (int i = 9; i < 15; i++) setFunctionModule(modules, isFunction, 14 - i, 8, ((bits >>> i) & 1) != 0);

        // Second copy along right and bottom-left finders + dark module
        for (int i = 0; i < 8; i++) setFunctionModule(modules, isFunction, size - 1 - i, 8, ((bits >>> i) & 1) != 0);
        for (int i = 8; i < 15; i++) setFunctionModule(modules, isFunction, 8, size - 15 + i, ((bits >>> i) & 1) != 0);
        setFunctionModule(modules, isFunction, 8, size - 8, true);
    }

    private static void drawVersionBits(boolean[][] modules, boolean[][] isFunction, int version) {
        int size = modules.length;
        int rem = version;
        for (int i = 0; i < 12; i++) {
            rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        }
        int bits = (version << 12) | rem;
        for (int i = 0; i < 18; i++) {
            boolean bit = ((bits >>> i) & 1) != 0;
            int a = size - 11 + (i % 3);
            int b = i / 3;
            setFunctionModule(modules, isFunction, a, b, bit);
            setFunctionModule(modules, isFunction, b, a, bit);
        }
    }

    private static void drawCodewords(boolean[][] modules, boolean[][] isFunction, byte[] codewords) {
        int size = modules.length;
        int bitIndex = 0;
        int totalBits = codewords.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                boolean upward = (((right + 1) & 2) == 0);
                int y = upward ? size - 1 - vert : vert;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!isFunction[y][x]) {
                        boolean dark = false;
                        if (bitIndex < totalBits) {
                            dark = ((codewords[bitIndex >>> 3] >>> (7 - (bitIndex & 7))) & 1) != 0;
                            bitIndex++;
                        }
                        modules[y][x] = dark;
                    }
                }
            }
        }
    }

    private static void applyMask(boolean[][] modules, boolean[][] isFunction, int mask) {
        int size = modules.length;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (!isFunction[y][x] && maskBit(mask, x, y)) {
                    modules[y][x] = !modules[y][x];
                }
            }
        }
    }

    private static boolean maskBit(int mask, int x, int y) {
        return switch (mask) {
            case 0 -> (x + y) % 2 == 0;
            case 1 -> y % 2 == 0;
            case 2 -> x % 3 == 0;
            case 3 -> (x + y) % 3 == 0;
            case 4 -> ((y / 2) + (x / 3)) % 2 == 0;
            case 5 -> ((x * y) % 2 + (x * y) % 3) == 0;
            case 6 -> (((x * y) % 2 + (x * y) % 3) % 2) == 0;
            case 7 -> (((x + y) % 2 + (x * y) % 3) % 2) == 0;
            default -> false;
        };
    }

    private static int computePenalty(boolean[][] m) {
        int size = m.length;
        int penalty = 0;
        // Rule 1: adjacent modules in row/col with same color
        for (int y = 0; y < size; y++) {
            int runRow = 1;
            int runCol = 1;
            for (int x = 1; x < size; x++) {
                if (m[y][x] == m[y][x - 1]) {
                    runRow++;
                    if (runRow == 5) penalty += 3;
                    else if (runRow > 5) penalty += 1;
                } else {
                    runRow = 1;
                }
                if (m[x][y] == m[x - 1][y]) {
                    runCol++;
                    if (runCol == 5) penalty += 3;
                    else if (runCol > 5) penalty += 1;
                } else {
                    runCol = 1;
                }
            }
        }
        // Rule 2: 2x2 blocks of same color
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) {
                    penalty += 3;
                }
            }
        }
        // Rule 4: dark ratio balance
        int dark = 0;
        for (boolean[] row : m) {
            for (boolean cell : row) {
                if (cell) dark++;
            }
        }
        int total = size * size;
        int k = Math.abs(dark * 20 - total * 10) / total;
        penalty += k * 10;
        return penalty;
    }

    private static void setFunctionModule(boolean[][] modules, boolean[][] isFunction, int x, int y, boolean dark) {
        modules[y][x] = dark;
        isFunction[y][x] = true;
    }

    private static boolean[][] copyMatrix(boolean[][] src) {
        boolean[][] copy = new boolean[src.length][];
        for (int i = 0; i < src.length; i++) {
            copy[i] = Arrays.copyOf(src[i], src[i].length);
        }
        return copy;
    }

    private static final class BitBuffer {
        private final byte[] bytes;
        private int length = 0;

        BitBuffer(int capacityBits) {
            this.bytes = new byte[(capacityBits + 7) / 8];
        }

        void append(int val, int numBits) {
            for (int i = numBits - 1; i >= 0; i--) {
                if (((val >>> i) & 1) != 0) {
                    bytes[length >>> 3] |= (byte) (1 << (7 - (length & 7)));
                }
                length++;
            }
        }

        byte[] toByteArray() {
            return bytes;
        }
    }
}
