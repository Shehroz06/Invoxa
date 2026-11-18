package docagent.ingest;

import java.awt.image.BufferedImage;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Prepares scans for OCR and tidies OCR output. Pure functions; thread safe.
 *
 * <ul>
 *   <li>{@link #binarize}: grey -> black/white with a local (Sauvola) threshold, then removes isolated dark
 *       specks (scanner noise), which otherwise turn into stray letters;</li>
 *   <li>{@link #normalizeText}: replaces dotted/underscored leader runs ("Total ....... 1,462.50")
 *       with a space and drops smart quotes Tesseract invents at line starts. Digits, decimal
 *       points inside numbers and words are never changed.</li>
 * </ul>
 */
public final class OcrCleanup {

    private static final Pattern LEADERS = Pattern.compile("(?<![0-9])[.·…_~]{2,}");
    private static final Pattern STRAY_QUOTE = Pattern.compile("(?m)^[“”\"'‘’]+(?=\\S)");
    private static final Pattern TILDE_DASH = Pattern.compile("(?<=[A-Za-z0-9])~(?=[0-9])");
    private static final Pattern AMOUNT = Pattern.compile("[$€£]?\\d[\\d,]*(\\.\\d{1,2})?[|\"'.,]?");
    private static final Pattern JUNK = Pattern.compile("[a-z.,'`\"\\-_~|:;=\\p{So}\\uFFFD*+^°]+");
    /** Leader dots misread with digits in them, e.g. ".200.." or "2.0.": never a real value. */
    private static final Pattern DOTTY = Pattern.compile(".*\\.[\\d.]*\\..*|.*\\.\\..*");
    private static final double SAUVOLA_K = 0.2;
    private static final Pattern SPACES = Pattern.compile("[ \\t]{2,}");

    private OcrCleanup() {
    }

    /**
     * @param page any image; not null
     * @return a new black-and-white image of the same size
     */
    /**
     * Black/white with one threshold for the whole page (Otsu) plus speck removal: best for flat,
     * evenly lit scans, where a local threshold can roughen thin strokes.
     *
     * @param page any image; not null
     * @return a new black-and-white image of the same size
     */
    public static BufferedImage binarizeGlobal(BufferedImage page) {
        int w = page.getWidth();
        int h = page.getHeight();
        int[] grey = new int[w * h];
        int[] hist = new int[256];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = page.getRGB(x, y);
                int g = (((rgb >> 16) & 0xFF) * 299 + ((rgb >> 8) & 0xFF) * 587 + (rgb & 0xFF) * 114) / 1000;
                grey[y * w + x] = g;
                hist[g]++;
            }
        }
        int t = otsu(hist, w * h);
        boolean[] dark = new boolean[w * h];
        for (int i = 0; i < dark.length; i++) {
            dark[i] = grey[i] <= t;
        }
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean ink = dark[y * w + x] && darkNeighbours(dark, w, h, x, y) >= 2;
                out.setRGB(x, y, ink ? 0xFF000000 : 0xFFFFFFFF);
            }
        }
        return out;
    }
    public static BufferedImage binarize(BufferedImage page) {
        Objects.requireNonNull(page, "page");
        int w = page.getWidth();
        int h = page.getHeight();
        int[] grey = new int[w * h];
        int[] hist = new int[256];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = page.getRGB(x, y);
                int g = (((rgb >> 16) & 0xFF) * 299 + ((rgb >> 8) & 0xFF) * 587 + (rgb & 0xFF) * 114) / 1000;
                grey[y * w + x] = g;
                hist[g]++;
            }
        }
        // Sauvola: each pixel is compared with the brightness of its own neighbourhood, so a shadow
        // over part of a phone photo does not turn that part black (one global threshold would).
        long[] sum = new long[(w + 1) * (h + 1)];
        long[] sq = new long[(w + 1) * (h + 1)];
        for (int y = 1; y <= h; y++) {
            long row = 0;
            long rowSq = 0;
            for (int x = 1; x <= w; x++) {
                int g = grey[(y - 1) * w + (x - 1)];
                row += g;
                rowSq += (long) g * g;
                sum[y * (w + 1) + x] = sum[(y - 1) * (w + 1) + x] + row;
                sq[y * (w + 1) + x] = sq[(y - 1) * (w + 1) + x] + rowSq;
            }
        }
        int r = Math.max(7, Math.min(w, h) / 60);
        int globalInk = otsu(hist, w * h);
        boolean[] dark = new boolean[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - r);
            int y1 = Math.min(h, y + r + 1);
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - r);
                int x1 = Math.min(w, x + r + 1);
                long n = (long) (x1 - x0) * (y1 - y0);
                long s = sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] - sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0];
                long s2 = sq[y1 * (w + 1) + x1] - sq[y0 * (w + 1) + x1] - sq[y1 * (w + 1) + x0] + sq[y0 * (w + 1) + x0];
                double mean = (double) s / n;
                double std = Math.sqrt(Math.max(0, (double) s2 / n - mean * mean));
                double t = mean * (1 + SAUVOLA_K * (std / 128.0 - 1));
                int g = grey[y * w + x];
                // in flat paper areas (tiny std) only clearly dark pixels count, which drops faint grain
                dark[y * w + x] = g <= t && (std > 12 || g <= globalInk);
            }
        }
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean ink = dark[y * w + x] && darkNeighbours(dark, w, h, x, y) >= 2;
                out.setRGB(x, y, ink ? 0xFF000000 : 0xFFFFFFFF);
            }
        }
        return out;
    }

    /**
     * Straightens a tilted scan or photo (up to +-5 degrees): picks the angle at which text rows
     * line up best, i.e. the row ink counts vary the most, and rotates by its negative.
     *
     * @param bw a black-and-white page from {@link #binarize}
     * @return the straightened page (the same image if it is already straight)
     */
    public static BufferedImage deskew(BufferedImage bw) {
        return rotate(bw, skewAngle(bw));
    }

    /**
     * @param img any image
     * @param degrees rotation; 0 returns img itself
     * @return img rotated about its centre on a white background, same size and type family
     */
    public static BufferedImage rotate(BufferedImage img, double degrees) {
        if (degrees == 0) {
            return img;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        BufferedImage out = new BufferedImage(w, h,
                img.getType() == BufferedImage.TYPE_BYTE_BINARY ? BufferedImage.TYPE_BYTE_BINARY : BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.rotate(Math.toRadians(degrees), w / 2.0, h / 2.0);
        g.drawImage(img, 0, 0, null);
        g.dispose();
        return out;
    }

    /**
     * @param bw a black-and-white page from {@link #binarize}
     * @return the rotation (degrees, within +-5) that straightens the text, or 0 if already straight
     */
    public static double skewAngle(BufferedImage bw) {
        int w = bw.getWidth();
        int h = bw.getHeight();
        int step = Math.max(1, Math.min(w, h) / 800);           // sample ink pixels on a grid
        java.util.List<int[]> ink = new java.util.ArrayList<>();
        for (int y = 0; y < h; y += step) {
            for (int x = 0; x < w; x += step) {
                if ((bw.getRGB(x, y) & 0xFFFFFF) == 0) {
                    ink.add(new int[]{x, y});
                }
            }
        }
        if (ink.size() < 200) {
            return 0;
        }
        double best = 0;
        double bestScore = -1;
        for (double deg = -5; deg <= 5.0001; deg += 0.2) {
            double rad = Math.toRadians(deg);
            double sin = Math.sin(rad);
            double cos = Math.cos(rad);
            int[] rows = new int[h * 2 + 4];
            for (int[] p : ink) {
                int ry = (int) Math.round(p[1] * cos - p[0] * sin) + h;
                if (ry >= 0 && ry < rows.length) {
                    rows[ry / 2]++;
                }
            }
            double score = 0;
            for (int i = 1; i < rows.length; i++) {
                double d = rows[i] - rows[i - 1];
                score += d * d;
            }
            if (score > bestScore) {
                bestScore = score;
                best = deg;
            }
        }
        return Math.abs(best) < 0.3 ? 0 : best;
    }


    static int otsu(int[] hist, int total) {
        long sumAll = 0;
        for (int i = 0; i < 256; i++) {
            sumAll += (long) i * hist[i];
        }
        long sumB = 0;
        int wB = 0;
        double best = -1;
        int threshold = 127;
        for (int i = 0; i < 256; i++) {
            wB += hist[i];
            if (wB == 0) {
                continue;
            }
            int wF = total - wB;
            if (wF == 0) {
                break;
            }
            sumB += (long) i * hist[i];
            double mB = (double) sumB / wB;
            double mF = (double) (sumAll - sumB) / wF;
            double between = (double) wB * wF * (mB - mF) * (mB - mF);
            if (between > best) {
                best = between;
                threshold = i;
            }
        }
        return threshold;
    }

    private static int darkNeighbours(boolean[] dark, int w, int h, int x, int y) {
        int n = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx;
                int ny = y + dy;
                if ((dx != 0 || dy != 0) && nx >= 0 && ny >= 0 && nx < w && ny < h && dark[ny * w + nx]) {
                    n++;
                }
            }
        }
        return n;
    }

    /**
     * @param text OCR output; not null
     * @return the text with leader dots and stray quotes removed
     */
    public static String normalizeText(String text) {
        String s = LEADERS.matcher(text).replaceAll(" ");
        s = STRAY_QUOTE.matcher(s).replaceAll("");
        s = TILDE_DASH.matcher(s).replaceAll("-");
        s = SPACES.matcher(s).replaceAll(" ");
        StringBuilder out = new StringBuilder();
        for (String line : s.split("\n", -1)) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(dropLeaderJunk(line));
        }
        return out.toString();
    }

    /**
     * Dotted leaders ("Total ........ 1,462.50") often come out of OCR as runs of short lowercase
     * "words" ("Total eee ce eee 1,462.50"). On a line that ends with an amount, two or more
     * lowercase/punctuation tokens directly before the amount are removed. A line keeps at least
     * its first token, and numbers are never removed.
     */
    static String dropLeaderJunk(String line) {
        String[] tok = line.strip().split(" ");
        int n = tok.length;
        if (n < 3 || !AMOUNT.matcher(tok[n - 1]).matches()) {
            return line;
        }
        int i = n - 2;
        int junk = 0;
        while (i >= 1 && (JUNK.matcher(tok[i]).matches() || DOTTY.matcher(tok[i]).matches())) {
            junk += DOTTY.matcher(tok[i]).matches() ? 2 : 1;
            i--;
        }
        if (junk < 2) {
            return line;
        }
        StringBuilder b = new StringBuilder();
        for (int k = 0; k <= i; k++) {
            b.append(tok[k]).append(' ');
        }
        return b.append(tok[n - 1].replaceAll("[|\"',.]+$", "")).toString();
    }
}
