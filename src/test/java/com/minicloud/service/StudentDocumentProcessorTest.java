package com.minicloud.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

class StudentDocumentProcessorTest {

    private final StudentDocumentProcessor processor =
            new StudentDocumentProcessor();

    @Test
    void summarizesTextAndExtractsImportantKeywords() {
        String text = """
                Photosynthesis: Plants convert light into chemical energy.
                Chlorophyll absorbs sunlight in the leaves.
                Photosynthesis produces glucose and oxygen.
                """;

        Map<String, Object> result = processor.summarize(
                text.getBytes(StandardCharsets.UTF_8),
                "biology.md");

        assertTrue(((String) result.get("summary")).contains("Photosynthesis"));
        assertFalse(((List<?>) result.get("importantPoints")).isEmpty());
        assertTrue(((List<?>) result.get("keywords")).contains("photosynthesis"));
    }

    @Test
    void generatesDefinitionAndFallbackFlashcards() {
        String text = """
                Osmosis: The movement of water through a selectively permeable membrane.
                Cells use osmosis to balance water concentration.
                """;

        Map<String, Object> result = processor.generateFlashcards(
                text.getBytes(StandardCharsets.UTF_8),
                "biology.txt");
        List<?> cards = (List<?>) result.get("cards");

        assertFalse(cards.isEmpty());
        assertTrue(cards.toString().contains("Osmosis"));
        assertTrue(cards.toString().contains("question"));
        assertTrue(cards.toString().contains("answer"));
    }

    @Test
    void extractsTextFromPdf() throws Exception {
        byte[] pdf = textPdf("Cell theory describes the basic unit of life.");

        Map<String, Object> result = processor.summarize(pdf, "notes.pdf");

        assertTrue(((String) result.get("summary")).contains("Cell theory"));
    }

    @Test
    void extractsDocxForBothSummariesAndFlashcards() throws Exception {
        byte[] docx = wordDocument(
                "Mitosis: The process by which a cell divides into two "
                        + "genetically identical daughter cells.");

        Map<String, Object> summary = processor.summarize(docx, "biology.docx");
        Map<String, Object> flashcards =
                processor.generateFlashcards(docx, "biology.docx");

        assertTrue(((String) summary.get("summary")).contains("Mitosis"));
        assertTrue(flashcards.get("cards").toString().contains("Mitosis"));
    }

    @Test
    void rejectsScannedOrMalformedPdfAndInvalidUtf8() {
        assertThrows(
                IllegalArgumentException.class,
                () -> processor.summarize(
                        new byte[] {1, 2, 3},
                        "notes.pdf"));
        assertThrows(
                IllegalArgumentException.class,
                () -> processor.summarize(
                        new byte[] {(byte) 0xff},
                        "notes.txt"));
        IllegalArgumentException invalidDocx = assertThrows(
                IllegalArgumentException.class,
                () -> processor.summarize(
                        new byte[] {1, 2, 3},
                        "notes.docx"));
        assertTrue(invalidDocx.getMessage().contains("DOCX"));

        IllegalArgumentException invalidDoc = assertThrows(
                IllegalArgumentException.class,
                () -> processor.summarize(
                        new byte[] {1, 2, 3},
                        "notes.doc"));
        assertTrue(invalidDoc.getMessage().contains("DOC"));
    }

    private static byte[] wordDocument(String text) throws Exception {
        try (XWPFDocument document = new XWPFDocument();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText(text);
            document.write(output);
            return output.toByteArray();
        }
    }

    private static byte[] textPdf(String text) throws Exception {
        try (PDDocument document = new PDDocument();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream stream =
                    new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(
                        new PDType1Font(Standard14Fonts.FontName.HELVETICA),
                        12);
                stream.newLineAtOffset(40, 740);
                stream.showText(text);
                stream.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }
}
