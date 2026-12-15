package cfpacker;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Minimal lossless WebP (VP8L) encoder, so the packer stays dependency-free. No transforms,
 * no colour cache, no backward references: every pixel is four Huffman-coded literals. The
 * files are valid WebP that browsers and image tools read; they are bigger than what cwebp
 * would make.
 */
final class WebP {
    private WebP() {}

    /** Order in which code-length code lengths are stored (VP8L spec). */
    private static final int[] CODE_LENGTH_ORDER = {17, 18, 0, 1, 2, 3, 4, 5, 16, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};

    /** Centre-crops to a square and scales to {@code size} x {@code size}. */
    static BufferedImage squareResize(BufferedImage src, int size) {
        int side = Math.min(src.getWidth(), src.getHeight());
        BufferedImage img = copy(src.getSubimage((src.getWidth() - side) / 2, (src.getHeight() - side) / 2, side, side), side, side);
        // halve step by step while far above the target, for a smooth downscale
        while (img.getWidth() >= size * 2) img = copy(img, img.getWidth() / 2, img.getHeight() / 2);
        return copy(img, size, size);
    }

    private static BufferedImage copy(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setComposite(AlphaComposite.Src);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    static byte[] encodeLossless(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        if (w < 1 || h < 1 || w > 16384 || h > 16384) throw new IllegalArgumentException("WebP size out of range: " + w + "x" + h);
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);
        boolean alpha = false;
        for (int p : px) if ((p >>> 24) != 255) { alpha = true; break; }

        Bits bw = new Bits();
        bw.write(0x2f, 8);          // VP8L signature
        bw.write(w - 1, 14);
        bw.write(h - 1, 14);
        bw.write(alpha ? 1 : 0, 1);
        bw.write(0, 3);             // version

        // transform 1: subtract green (type 2, no data)
        int[] sg = subtractGreen(px);
        bw.write(1, 1);
        bw.write(2, 2);
        // transform 2: predictor (type 0), one mode for the whole image (block size 512)
        int mode = bestPredictor(sg, w, h);
        int sizeBits = 9;
        bw.write(1, 1);
        bw.write(0, 2);
        bw.write(sizeBits - 2, 3);
        int subW = (w + (1 << sizeBits) - 1) >> sizeBits, subH = (h + (1 << sizeBits) - 1) >> sizeBits;
        int[] modes = new int[subW * subH];
        Arrays.fill(modes, 0xff000000 | (mode << 8));
        writeImage(bw, modes, false);
        int[] residuals = predict(sg, w, h, mode);
        bw.write(0, 1);             // no more transforms

        writeImage(bw, residuals, true);
        byte[] data = bw.toBytes();

        int chunk = data.length + (data.length & 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream(chunk + 20);
        out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        le32(out, 4 + 8 + chunk);
        out.writeBytes("WEBPVP8L".getBytes(StandardCharsets.US_ASCII));
        le32(out, data.length);
        out.writeBytes(data);
        if ((data.length & 1) == 1) out.write(0);
        return out.toByteArray();
    }

    /** An entropy-coded image: colour cache bit, [meta bit], five prefix codes, literals. */
    private static void writeImage(Bits bw, int[] px, boolean main) {
        int[][] hist = new int[4][256]; // green, red, blue, alpha
        for (int p : px) {
            hist[0][(p >> 8) & 255]++;
            hist[1][(p >> 16) & 255]++;
            hist[2][p & 255]++;
            hist[3][p >>> 24]++;
        }
        bw.write(0, 1);             // no colour cache
        if (main) bw.write(0, 1);   // no meta prefix codes
        Code green = writeCode(bw, hist[0], 280);
        Code red = writeCode(bw, hist[1], 256);
        Code blue = writeCode(bw, hist[2], 256);
        Code alph = writeCode(bw, hist[3], 256);
        // distance code: simple code with the single symbol 0 (never used)
        bw.write(1, 1);
        bw.write(0, 1);
        bw.write(0, 1);
        bw.write(0, 1);
        for (int p : px) {
            green.put(bw, (p >> 8) & 255);
            red.put(bw, (p >> 16) & 255);
            blue.put(bw, p & 255);
            alph.put(bw, p >>> 24);
        }
    }

    static int[] subtractGreen(int[] px) {
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int p = px[i], g = (p >> 8) & 255;
            int r = (((p >> 16) & 255) - g) & 255, b = ((p & 255) - g) & 255;
            out[i] = (p & 0xff00ff00) | (r << 16) | b;
        }
        return out;
    }

    /** The predictor mode (1-13) whose residuals have the lowest total entropy. */
    static int bestPredictor(int[] px, int w, int h) {
        int best = 1;
        double bestCost = Double.MAX_VALUE;
        for (int m = 1; m <= 13; m++) {
            double cost = entropy(predict(px, w, h, m));
            if (cost < bestCost) { bestCost = cost; best = m; }
        }
        return best;
    }

    private static double entropy(int[] px) {
        double total = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int[] hist = new int[256];
            for (int p : px) hist[(p >>> shift) & 255]++;
            for (int c : hist) if (c > 0) total -= c * Math.log((double) c / px.length);
        }
        return total;
    }

    /** Residuals (pixel minus prediction, per channel mod 256) for one predictor mode. */
    static int[] predict(int[] px, int w, int h, int mode) {
        int[] out = new int[px.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                int pred;
                if (y == 0 && x == 0) pred = 0xff000000;
                else if (y == 0) pred = px[i - 1];
                else if (x == 0) pred = px[i - w];
                else pred = predictor(mode, px[i - 1], px[i - w], px[i - w + 1], px[i - w - 1]);
                out[i] = sub(px[i], pred);
            }
        }
        return out;
    }

    private static int predictor(int mode, int l, int t, int tr, int tl) {
        return switch (mode) {
            case 0 -> 0xff000000;
            case 1 -> l;
            case 2 -> t;
            case 3 -> tr;
            case 4 -> tl;
            case 5 -> avg2(avg2(l, tr), t);
            case 6 -> avg2(l, tl);
            case 7 -> avg2(l, t);
            case 8 -> avg2(tl, t);
            case 9 -> avg2(t, tr);
            case 10 -> avg2(avg2(l, tl), avg2(t, tr));
            case 11 -> select(l, t, tl);
            case 12 -> clampAddSubtractFull(l, t, tl);
            case 13 -> clampAddSubtractHalf(avg2(l, t), tl);
            default -> throw new IllegalArgumentException("predictor " + mode);
        };
    }

    private static int ch(int p, int shift) {
        return (p >>> shift) & 255;
    }

    private static int avg2(int a, int b) {
        int out = 0;
        for (int s = 0; s < 32; s += 8) out |= ((ch(a, s) + ch(b, s)) >> 1) << s;
        return out;
    }

    private static int select(int l, int t, int tl) {
        int pl = 0, pt = 0;
        for (int s = 0; s < 32; s += 8) {
            int p = ch(l, s) + ch(t, s) - ch(tl, s);
            pl += Math.abs(p - ch(l, s));
            pt += Math.abs(p - ch(t, s));
        }
        return pl < pt ? l : t;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : Math.min(v, 255);
    }

    private static int clampAddSubtractFull(int a, int b, int c) {
        int out = 0;
        for (int s = 0; s < 32; s += 8) out |= clamp(ch(a, s) + ch(b, s) - ch(c, s)) << s;
        return out;
    }

    private static int clampAddSubtractHalf(int a, int b) {
        int out = 0;
        for (int s = 0; s < 32; s += 8) out |= clamp(ch(a, s) + (ch(a, s) - ch(b, s)) / 2) << s;
        return out;
    }

    private static int sub(int p, int q) {
        int out = 0;
        for (int s = 0; s < 32; s += 8) out |= ((ch(p, s) - ch(q, s)) & 255) << s;
        return out;
    }

    private static void le32(ByteArrayOutputStream o, int v) {
        o.write(v & 255);
        o.write((v >>> 8) & 255);
        o.write((v >>> 16) & 255);
        o.write((v >>> 24) & 255);
    }

    /** Writes the prefix code for one channel and returns it for coding the pixels. */
    private static Code writeCode(Bits bw, int[] hist, int alphabet) {
        List<Integer> used = new ArrayList<>();
        for (int s = 0; s < hist.length; s++) if (hist[s] > 0) used.add(s);
        if (used.size() <= 2) {
            // simple code: one symbol costs no bits, two cost one bit each
            bw.write(1, 1);
            bw.write(used.size() - 1, 1);
            bw.write(1, 1); // symbols are 8 bits
            bw.write(used.get(0), 8);
            if (used.size() == 2) bw.write(used.get(1), 8);
            int[] lengths = new int[alphabet];
            for (int s : used) lengths[s] = used.size() == 1 ? 0 : 1;
            return new Code(lengths, used.size() == 1);
        }
        int[] lengths = Arrays.copyOf(huffmanLengths(hist, 15), alphabet);

        int[] clHist = new int[19];
        for (int l : lengths) clHist[l]++;
        int[] clLengths = huffmanLengths(clHist, 7);
        int nonZero = 0;
        for (int l : clLengths) if (l > 0) nonZero++;
        boolean clSingle = nonZero == 1;
        if (clSingle) for (int i = 0; i < clLengths.length; i++) if (clLengths[i] > 0) clLengths[i] = 1;

        bw.write(0, 1);        // normal code
        bw.write(19 - 4, 4);   // all 19 code-length code lengths follow
        for (int i : CODE_LENGTH_ORDER) bw.write(clLengths[i], 3);
        bw.write(0, 1);        // max_symbol = alphabet size
        Code cl = new Code(clLengths, clSingle);
        for (int l : lengths) cl.put(bw, l);
        return new Code(lengths, false);
    }

    /** Huffman code lengths (at most {@code limit}) for the non-zero counts; needs 2+ symbols. */
    static int[] huffmanLengths(int[] counts, int limit) {
        int[] c = counts.clone();
        while (true) {
            int[] lengths = buildLengths(c);
            int max = 0;
            for (int l : lengths) max = Math.max(max, l);
            if (max <= limit) return lengths;
            // too deep: flatten the distribution and try again
            for (int i = 0; i < c.length; i++) if (c[i] > 0) c[i] = Math.max(1, c[i] >> 1);
        }
    }

    private static int[] buildLengths(int[] counts) {
        int n = counts.length;
        int[] lengths = new int[n];
        // nodes 0..n-1 are leaves, then internal nodes; parent[] links
        int[] parent = new int[2 * n];
        Arrays.fill(parent, -1);
        PriorityQueue<long[]> q = new PriorityQueue<>((x, y) -> x[0] != y[0] ? Long.compare(x[0], y[0]) : Long.compare(x[1], y[1]));
        for (int s = 0; s < n; s++) if (counts[s] > 0) q.add(new long[] {counts[s], s});
        if (q.size() == 1) {
            lengths[(int) q.peek()[1]] = 1;
            return lengths;
        }
        int next = n;
        while (q.size() > 1) {
            long[] a = q.poll(), b = q.poll();
            parent[(int) a[1]] = next;
            parent[(int) b[1]] = next;
            q.add(new long[] {a[0] + b[0], next});
            next++;
        }
        for (int s = 0; s < n; s++) {
            if (counts[s] == 0) continue;
            int d = 0;
            for (int x = s; parent[x] != -1; x = parent[x]) d++;
            lengths[s] = d;
        }
        return lengths;
    }

    /** A canonical prefix code; codes are written bit-reversed, LSB first (as in DEFLATE). */
    private static final class Code {
        final int[] lengths;
        final int[] codes;
        final boolean zeroBits;

        Code(int[] lengths, boolean zeroBits) {
            this.lengths = lengths;
            this.zeroBits = zeroBits;
            this.codes = new int[lengths.length];
            int[] blCount = new int[16];
            for (int l : lengths) if (l > 0) blCount[l]++;
            int[] nextCode = new int[16];
            int code = 0;
            for (int bits = 1; bits < 16; bits++) {
                code = (code + blCount[bits - 1]) << 1;
                nextCode[bits] = code;
            }
            for (int s = 0; s < lengths.length; s++) {
                int l = lengths[s];
                if (l > 0) codes[s] = Integer.reverse(nextCode[l]++) >>> (32 - l);
            }
        }

        void put(Bits bw, int symbol) {
            if (zeroBits) return;
            int l = lengths[symbol];
            if (l == 0) throw new IllegalStateException("symbol " + symbol + " has no code");
            bw.write(codes[symbol], l);
        }
    }

    /** LSB-first bit writer. */
    private static final class Bits {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private long acc;
        private int n;

        void write(int value, int bits) {
            acc |= ((long) value & ((1L << bits) - 1)) << n;
            n += bits;
            while (n >= 8) {
                out.write((int) (acc & 255));
                acc >>>= 8;
                n -= 8;
            }
        }

        byte[] toBytes() {
            if (n > 0) {
                out.write((int) (acc & 255));
                acc = 0;
                n = 0;
            }
            return out.toByteArray();
        }
    }
}
