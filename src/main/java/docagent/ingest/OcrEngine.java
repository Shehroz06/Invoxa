package docagent.ingest;

import java.awt.image.BufferedImage;
import java.io.IOException;

/**
 * Turns a page image into text. Used for scanned PDFs and photographed documents, which have no
 * text layer.
 *
 * <p>Implementations must be safe to call from several agent threads at once.
 */
public interface OcrEngine {

    /** @return a short name for audit messages, e.g. "tesseract 5.4.0" */
    String name();

    /**
     * @param page a page image; not null
     * @return the recognized text, possibly empty; never null
     * @throws IOException if the engine fails or times out
     */
    String recognize(BufferedImage page) throws IOException;
}
