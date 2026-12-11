package com.minicloud.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;

class PdfJobProcessorTest {

    private final PdfJobProcessor processor =
            new PdfJobProcessor(1024 * 1024);

    @Test
    void convertsOrderedImagesIntoA4LandscapePages() throws Exception {
        PdfJobProcessor.PdfOutput output = processor.imagesToPdf(
                List.of(pngImage(40, 20), pngImage(20, 40)),
                "LANDSCAPE");

        assertEquals(2, output.pageCount());
        try (PDDocument document = Loader.loadPDF(output.content())) {
            assertEquals(2, document.getNumberOfPages());
            assertEquals(
                    PDRectangle.A4.getHeight(),
                    document.getPage(0).getMediaBox().getWidth());
        }
    }

    @Test
    void mergesPdfInputsAndCountsPages() throws Exception {
        PdfJobProcessor.PdfOutput output = processor.mergePdfs(
                List.of(blankPdf(1), blankPdf(2)));

        assertEquals(3, output.pageCount());
        try (PDDocument document = Loader.loadPDF(output.content())) {
            assertEquals(3, document.getNumberOfPages());
        }
    }

    @Test
    void rejectsMalformedImagesAndPdfs() {
        assertThrows(
                IllegalArgumentException.class,
                () -> processor.imagesToPdf(
                        List.of(new byte[] {1, 2}),
                        "PORTRAIT"));
        assertThrows(
                IllegalArgumentException.class,
                () -> processor.mergePdfs(
                        List.of(new byte[] {1}, new byte[] {2})));
    }

    private static byte[] pngImage(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(
                width,
                height,
                BufferedImage.TYPE_INT_RGB);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    private static byte[] blankPdf(int pages) throws Exception {
        try (PDDocument document = new PDDocument();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                document.addPage(new PDPage());
            }
            document.save(output);
            return output.toByteArray();
        }
    }
}
