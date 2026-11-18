package docagent.ingest;

import org.junit.Assume;
import org.junit.Test;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Optional;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class OcrCleanupTest {

    @Test
    public void leaderJunkBeforeAnAmountIsRemoved() {
        assertEquals("Total 1,462.50", OcrCleanup.dropLeaderJunk("Total eee ee cle. ee 1,462.50"));
        assertEquals("Total Fee 240,000.00", OcrCleanup.dropLeaderJunk("Total Fee , tebe eee ee aee 240,000.00"));
        assertEquals("Tax 212.50", OcrCleanup.dropLeaderJunk("Tax we ee ce eee 212.50\""));
    }

    @Test
    public void realContentIsNeverRemoved() {
        for (String keep : new String[]{
                "Industrial gloves (box) 20 1,000.00",       // quantity stops the scan
                "Safety goggles 10 250.00",
                "Payment due within 30 days. Thank you",       // no amount at the end
                "Notice Period: 60 days written notice.",
                "Tax 212.50",                                  // too short
                "Total ee 1,462.50"}) {                       // a single token is not enough evidence
            assertEquals(keep, OcrCleanup.dropLeaderJunk(keep));
        }
    }

    @Test
    public void normalizeFixesLeadersQuotesAndDashes() {
        assertEquals("Invoice Date: 2026-11-02\nContract ID: CTR-2001\nTAX INVOICE\nSubtotal 1,250.00",
                OcrCleanup.normalizeText("Invoice Date:..2026-11-02\nContract ID: CTR~2001\n“TAX INVOICE\nSubtotal ........ 1,250.00"));
        assertEquals("1,250.00 and 3.5", OcrCleanup.normalizeText("1,250.00 and 3.5"));
    }

    @Test
    public void binarizeRemovesSpecksButKeepsInk() {
        BufferedImage img = new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(240, 240, 235));
        g.fillRect(0, 0, 200, 100);
        g.setColor(Color.BLACK);
        g.fillRect(20, 20, 60, 10);                       // a stroke
        g.dispose();
        img.setRGB(150, 70, 0x101010);                    // an isolated speck
        BufferedImage bw = OcrCleanup.binarize(img);
        assertEquals(0xFF000000, bw.getRGB(40, 25));
        assertEquals(0xFFFFFFFF, bw.getRGB(150, 70));
        assertEquals(0xFFFFFFFF, bw.getRGB(5, 5));
    }

    /** Runs only where Tesseract is installed. */
    @Test
    public void realTesseractReadsAPrintedInvoiceLine() throws Exception {
        Optional<TesseractOcr> t = TesseractOcr.find(Optional.empty(), "eng");
        Assume.assumeTrue("Tesseract not installed", t.isPresent());
        BufferedImage img = new BufferedImage(1400, 400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 40));
        g.drawString("Invoice No: INV-1001", 60, 100);
        g.drawString("Total ................ 1,462.50", 60, 200);
        g.dispose();
        Random r = new Random(1);
        for (int i = 0; i < 3000; i++) {                  // scanner speckle
            img.setRGB(r.nextInt(img.getWidth()), r.nextInt(img.getHeight()), 0x505050);
        }
        String text = t.get().recognize(img);
        assertTrue(text, text.contains("INV-1001"));
        assertTrue(text, text.contains("Total 1,462.50"));
    }
}
