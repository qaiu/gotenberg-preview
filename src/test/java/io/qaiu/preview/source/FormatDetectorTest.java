package io.qaiu.preview.source;

import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FormatDetectorTest {

    @Test
    void detectsPdfByMagicInsteadOfDeclaredExtension() {
        FormatDetector.Result result = FormatDetector.detect(
                Buffer.buffer("%PDF-1.7 content"), "report.xls");

        assertEquals(FormatDetector.Kind.PDF_PASSTHROUGH, result.kind());
        assertEquals("pdf", result.ext());
    }

    @Test
    void disambiguatesOleContainerWithDeclaredExtension() {
        Buffer ole = Buffer.buffer(new byte[] {
                (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
                (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
        });

        assertEquals(FormatDetector.Kind.XLS,
                FormatDetector.detect(ole, "sheet.et").kind());
        assertEquals(FormatDetector.Kind.DOC,
                FormatDetector.detect(ole, "document.wps").kind());
    }

    @Test
    void rejectsZipContainerWithUnknownExtension() {
        Buffer zip = Buffer.buffer(new byte[] {0x50, 0x4B, 0x03, 0x04});

        assertThrows(FormatDetector.UnsupportedFormatException.class,
                () -> FormatDetector.detect(zip, "archive.zip"));
    }

    @Test
    void extractsCaseInsensitiveExtensionBeforeQueryString() {
        assertEquals("xlsx", FormatDetector.extOf("Report.XLSX?signature=abc"));
        assertEquals("", FormatDetector.extOf("no-extension"));
    }
}
