package com.finvault.documents;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentControllerTest {

    @Test
    void detectsEncryptedPdfDictionaries() {
        assertTrue(DocumentController.isPdfEncrypted("%PDF-1.5\ntrailer << /Size 10 /Encrypt 12 0 R >>".getBytes(StandardCharsets.ISO_8859_1)));
        assertTrue(DocumentController.isPdfEncrypted("%PDF-1.7\n<< /Encrypt << /Filter /Standard /V 4 >> >>".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    void allowsUnencryptedAndEmptyPayloads() {
        assertFalse(DocumentController.isPdfEncrypted("%PDF-1.5\ntrailer << /Size 10 /Root 1 0 R >>\n%%EOF".getBytes(StandardCharsets.ISO_8859_1)));
        assertFalse(DocumentController.isPdfEncrypted("".getBytes(StandardCharsets.ISO_8859_1)));
        assertFalse(DocumentController.isPdfEncrypted(null));
    }
}
