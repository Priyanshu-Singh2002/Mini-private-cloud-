package com.minicloud.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class PdfJobProcessor {

    private static final int MAX_PDF_PAGES = 500;
    private static final long MAX_IMAGE_PIXELS = 16_000_000L;

    private final long maxOutputBytes;

    public PdfJobProcessor(
            @Value("${app.jobs.max-generated-file-bytes:52428800}")
                    long maxOutputBytes) {
        this.maxOutputBytes = maxOutputBytes;
    }

    public PdfOutput imagesToPdf(
            List<byte[]> images,
            String orientation) {
        if (images == null || images.isEmpty()) {
            throw new IllegalArgumentException(
                    "Select at least one image to convert.");
        }
        if (images.size() > MAX_PDF_PAGES) {
            throw new IllegalArgumentException(
                    "The image selection exceeds the PDF page limit.");
        }

        String normalizedOrientation = orientation == null
                ? ""
                : orientation.toUpperCase(Locale.ROOT);
        if (!"PORTRAIT".equals(normalizedOrientation)
                && !"LANDSCAPE".equals(normalizedOrientation)) {
            throw new IllegalArgumentException(
                    "Orientation must be PORTRAIT or LANDSCAPE.");
        }

        try (PDDocument document = new PDDocument()) {
            PDRectangle pageSize = "LANDSCAPE".equals(normalizedOrientation)
                    ? new PDRectangle(
                            PDRectangle.A4.getHeight(),
                            PDRectangle.A4.getWidth())
                    : PDRectangle.A4;
            long totalImagePixels = 0L;

            for (byte[] bytes : images) {
                BufferedImage image = decodeImage(bytes);
                long imagePixels = (long) image.getWidth() * image.getHeight();
                if (imagePixels > MAX_IMAGE_PIXELS - totalImagePixels) {
                    throw new IllegalArgumentException(
                            "The selected images exceed the total pixel limit.");
                }
                totalImagePixels += imagePixels;
                PDPage page = new PDPage(pageSize);
                document.addPage(page);
                PDImageXObject pdfImage =
                        LosslessFactory.createFromImage(document, image);

                float margin = 24.0f;
                float availableWidth = pageSize.getWidth() - margin * 2;
                float availableHeight = pageSize.getHeight() - margin * 2;
                float scale = Math.min(
                        availableWidth / image.getWidth(),
                        availableHeight / image.getHeight());
                float width = image.getWidth() * scale;
                float height = image.getHeight() * scale;
                float x = (pageSize.getWidth() - width) / 2.0f;
                float y = (pageSize.getHeight() - height) / 2.0f;

                try (PDPageContentStream stream =
                        new PDPageContentStream(document, page)) {
                    stream.drawImage(pdfImage, x, y, width, height);
                }
            }

            return new PdfOutput(
                    saveBounded(document),
                    document.getNumberOfPages());
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof IllegalArgumentException argumentException) {
                throw argumentException;
            }
            throw new IllegalArgumentException(
                    "The selected images could not be converted to PDF.", ex);
        }
    }

    public PdfOutput mergePdfs(List<byte[]> inputs) {
        if (inputs == null || inputs.size() < 2) {
            throw new IllegalArgumentException(
                    "Select at least two PDF files to merge.");
        }

        try (PDDocument destination = new PDDocument()) {
            int totalPages = 0;
            for (byte[] input : inputs) {
                try (PDDocument source = Loader.loadPDF(input)) {
                    int sourcePageCount = source.getNumberOfPages();
                    if (sourcePageCount == 0) {
                        throw new IllegalArgumentException(
                                "A selected PDF contains no pages.");
                    }
                    totalPages += sourcePageCount;
                    if (totalPages > MAX_PDF_PAGES) {
                        throw new IllegalArgumentException(
                                "The merged PDF exceeds the page limit.");
                    }
                    new PDFMergerUtility().appendDocument(destination, source);
                }
            }

            return new PdfOutput(saveBounded(destination), totalPages);
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof IllegalArgumentException argumentException) {
                throw argumentException;
            }
            throw new IllegalArgumentException(
                    "The selected PDF files could not be merged.", ex);
        }
    }

    private byte[] saveBounded(PDDocument document) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (OutputStream limited = new LimitedOutputStream(
                bytes,
                maxOutputBytes)) {
            document.save(limited);
        }
        return bytes.toByteArray();
    }

    private static BufferedImage decodeImage(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("An image file is empty.");
        }

        try (ImageInputStream input = ImageIO.createImageInputStream(
                new ByteArrayInputStream(bytes))) {
            if (input == null) {
                throw new IllegalArgumentException(
                        "An image file could not be read.");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IllegalArgumentException(
                        "Only JPG, JPEG, and PNG images are supported.");
            }

            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0
                        || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw new IllegalArgumentException(
                            "An image exceeds the supported pixel dimensions.");
                }

                String format = reader.getFormatName()
                        .toLowerCase(Locale.ROOT);
                if (!format.equals("jpeg") && !format.equals("jpg")
                        && !format.equals("png")) {
                    throw new IllegalArgumentException(
                            "Only JPG, JPEG, and PNG images are supported.");
                }
                BufferedImage image = reader.read(0);
                if (image == null) {
                    throw new IllegalArgumentException(
                            "An image file could not be decoded.");
                }
                return image;
            } finally {
                reader.dispose();
            }
        }
    }

    public record PdfOutput(byte[] content, int pageCount) {
    }

    private static final class LimitedOutputStream extends OutputStream {

        private final OutputStream delegate;
        private final long limit;
        private long written;

        private LimitedOutputStream(OutputStream delegate, long limit) {
            this.delegate = delegate;
            this.limit = limit;
        }

        @Override
        public void write(int value) throws IOException {
            ensureCapacity(1);
            delegate.write(value);
            written++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length)
                throws IOException {
            ensureCapacity(length);
            delegate.write(bytes, offset, length);
            written += length;
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            delegate.flush();
        }

        private void ensureCapacity(int length) throws IOException {
            if (length < 0 || length > limit - written) {
                throw new IOException(
                        "Generated PDF exceeds the configured output size limit.");
            }
        }
    }
}
