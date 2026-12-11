package com.minicloud.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Service;

@Service
public class StudentDocumentProcessor {

    private static final int MAX_SUMMARY_SENTENCES = 5;
    private static final int MAX_KEYWORDS = 8;
    private static final int MAX_FLASHCARDS = 30;
    private static final int MAX_PDF_PAGES = 500;
    private static final int MAX_DOCX_ENTRIES = 5000;
    private static final long MAX_DOCX_ENTRY_BYTES = 20L * 1024 * 1024;
    private static final long MAX_DOCX_EXPANDED_BYTES = 50L * 1024 * 1024;
    private static final Pattern WORD_PATTERN =
            Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}'-]*");
    private static final Pattern SENTENCE_PATTERN =
            Pattern.compile("(?<=[.!?])\\s+|\\R+");
    private static final Pattern DEFINITION_PATTERN = Pattern.compile(
            "^(.{2,80}?)\\s*[:=-]\\s*(.{10,})$");
    private static final Pattern IS_DEFINITION_PATTERN = Pattern.compile(
            "^(.{2,80}?)\\s+is\\s+(.{10,})$",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "about", "after", "all", "also", "am", "an", "and",
            "any", "are", "as", "at", "be", "because", "been", "before",
            "being", "between", "both", "but", "by", "can", "could",
            "did", "do", "does", "during", "each", "either", "for",
            "from", "further", "had", "has", "have", "he", "her", "here",
            "hers", "him", "his", "how", "i", "if", "in", "into", "is",
            "it", "its", "itself", "just", "may", "might", "more", "most",
            "must", "my", "no", "nor", "not", "of", "off", "on", "once",
            "only", "or", "other", "our", "out", "over", "own", "same",
            "she", "should", "so", "some", "such", "than", "that", "the",
            "their", "them", "then", "there", "these", "they", "this",
            "those", "through", "to", "too", "under", "until", "up", "very",
            "was", "we", "were", "what", "when", "where", "which", "while",
            "who", "whom", "why", "will", "with", "would", "you", "your");

    public Map<String, Object> summarize(byte[] content, String filename) {
        String text = extractText(content, filename);
        List<String> sentences = sentences(text);
        if (sentences.isEmpty()) {
            throw new IllegalArgumentException(
                    "The selected document contains no extractable text.");
        }

        Map<String, Integer> frequencies = wordFrequencies(text);
        List<String> summarySentences = rankedSentences(sentences, frequencies)
                .stream()
                .limit(MAX_SUMMARY_SENTENCES)
                .sorted(Comparator.comparingInt(sentences::indexOf))
                .toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sourceFilename", filename);
        result.put("summary", String.join(" ", summarySentences));
        result.put("importantPoints", summarySentences);
        result.put("keywords", keywords(frequencies));
        return result;
    }

    public Map<String, Object> generateFlashcards(
            byte[] content,
            String filename) {
        String text = extractText(content, filename);
        List<Map<String, String>> cards = definitionCards(text);
        if (cards.isEmpty()) {
            cards = keywordCards(text);
        }
        if (cards.isEmpty()) {
            throw new IllegalArgumentException(
                    "No useful terms or definitions could be extracted.");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sourceFilename", filename);
        result.put("cards", cards);
        result.put(
                "keywords",
                keywords(wordFrequencies(text)));
        return result;
    }

    private static String extractText(byte[] content, String filename) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("The selected file is empty.");
        }

        String extension = extension(filename);
        if ("pdf".equals(extension)) {
            try (PDDocument document = Loader.loadPDF(content)) {
                if (document.getNumberOfPages() > MAX_PDF_PAGES) {
                    throw new IllegalArgumentException(
                            "The PDF exceeds the supported page limit.");
                }
                return new PDFTextStripper().getText(document).trim();
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (IOException | RuntimeException ex) {
                throw new IllegalArgumentException(
                        "The selected PDF is invalid or could not be read.",
                        ex);
            }
        }
        if ("docx".equals(extension)) {
            return extractDocx(content);
        }
        if ("doc".equals(extension)) {
            return extractDoc(content);
        }
        if (!Set.of("txt", "md").contains(extension)) {
            throw new IllegalArgumentException(
                    "Only TXT, MD, DOC, DOCX, and text-based PDF files are supported.");
        }

        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString()
                    .trim();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException(
                    "The selected text file is not valid UTF-8.", ex);
        }
    }

    private static String extractDocx(byte[] content) {
        try {
            validateDocxArchive(content);
            try (XWPFWordExtractor extractor = new XWPFWordExtractor(
                    new XWPFDocument(new ByteArrayInputStream(content)))) {
                return extractor.getText().trim();
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException(
                    "The selected DOCX file is invalid or could not be read.",
                    ex);
        }
    }

    private static String extractDoc(byte[] content) {
        try (WordExtractor extractor = new WordExtractor(
                new HWPFDocument(new ByteArrayInputStream(content)))) {
            return extractor.getText().trim();
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException(
                    "The selected DOC file is invalid or could not be read.",
                    ex);
        }
    }

    private static void validateDocxArchive(byte[] content) throws IOException {
        int entries = 0;
        long expandedBytes = 0L;
        byte[] buffer = new byte[8192];
        try (ZipInputStream archive = new ZipInputStream(
                new ByteArrayInputStream(content))) {
            ZipEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_DOCX_ENTRIES) {
                    throw new IllegalArgumentException(
                            "The DOCX contains too many archive entries.");
                }

                long entryBytes = 0L;
                int bytesRead;
                while ((bytesRead = archive.read(buffer)) != -1) {
                    entryBytes += bytesRead;
                    expandedBytes += bytesRead;
                    if (entryBytes > MAX_DOCX_ENTRY_BYTES
                            || expandedBytes > MAX_DOCX_EXPANDED_BYTES) {
                        throw new IllegalArgumentException(
                                "The DOCX exceeds the expanded document size limit.");
                    }
                }
                archive.closeEntry();
            }
        }

        if (entries == 0) {
            throw new IllegalArgumentException(
                    "The selected DOCX file is not a valid Office document.");
        }
    }

    private static List<Map<String, String>> definitionCards(String text) {
        List<Map<String, String>> cards = new ArrayList<>();
        for (String line : text.split("\\R")) {
            String value = line.trim();
            Matcher definition = DEFINITION_PATTERN.matcher(value);
            Matcher isDefinition = IS_DEFINITION_PATTERN.matcher(value);
            if (definition.matches()) {
                addCard(cards, definition.group(1), definition.group(2));
            } else if (isDefinition.matches()) {
                addCard(cards, isDefinition.group(1), isDefinition.group(2));
            }
            if (cards.size() == MAX_FLASHCARDS) {
                break;
            }
        }
        return cards;
    }

    private static List<Map<String, String>> keywordCards(String text) {
        List<String> sourceSentences = sentences(text);
        Map<String, Integer> frequencies = wordFrequencies(text);
        List<Map<String, String>> cards = new ArrayList<>();
        Set<String> usedTerms = new LinkedHashSet<>();
        for (String keyword : keywords(frequencies)) {
            for (String sentence : sourceSentences) {
                if (sentence.toLowerCase(Locale.ROOT)
                        .contains(keyword.toLowerCase(Locale.ROOT))) {
                    if (usedTerms.add(keyword.toLowerCase(Locale.ROOT))) {
                        Map<String, String> card = new LinkedHashMap<>();
                        card.put(
                                "question",
                                "What does the source say about "
                                        + keyword + "?");
                        card.put("answer", sentence);
                        cards.add(card);
                    }
                    break;
                }
            }
            if (cards.size() == MAX_FLASHCARDS) {
                break;
            }
        }
        return cards;
    }

    private static void addCard(
            List<Map<String, String>> cards,
            String term,
            String definition) {
        String cleanedTerm = term.trim();
        String cleanedDefinition = definition.trim();
        if (cleanedTerm.isBlank() || cleanedDefinition.isBlank()) {
            return;
        }
        Map<String, String> card = new LinkedHashMap<>();
        card.put("question", "What is " + cleanedTerm + "?");
        card.put("answer", cleanedDefinition);
        cards.add(card);
    }

    private static List<String> sentences(String text) {
        List<String> values = new ArrayList<>();
        for (String sentence : SENTENCE_PATTERN.split(text)) {
            String cleaned = sentence.trim();
            if (!cleaned.isBlank()) {
                values.add(cleaned);
            }
        }
        return values;
    }

    private static List<String> rankedSentences(
            List<String> sentences,
            Map<String, Integer> frequencies) {
        return sentences.stream()
                .sorted(Comparator
                        .comparingDouble(
                                (String sentence) -> sentenceScore(
                                        sentence, frequencies))
                        .reversed())
                .toList();
    }

    private static double sentenceScore(
            String sentence,
            Map<String, Integer> frequencies) {
        List<String> words = words(sentence);
        if (words.isEmpty()) {
            return 0.0;
        }
        double score = words.stream()
                .filter(word -> !STOP_WORDS.contains(word))
                .mapToInt(word -> frequencies.getOrDefault(word, 0))
                .sum();
        return score / Math.sqrt(words.size());
    }

    private static Map<String, Integer> wordFrequencies(String text) {
        Map<String, Integer> frequencies = new HashMap<>();
        for (String word : words(text)) {
            if (!STOP_WORDS.contains(word) && word.length() > 2) {
                frequencies.merge(word, 1, Integer::sum);
            }
        }
        return frequencies;
    }

    private static List<String> keywords(Map<String, Integer> frequencies) {
        return frequencies.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue()
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(MAX_KEYWORDS)
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    private static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        Matcher matcher = WORD_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            words.add(matcher.group());
        }
        return words;
    }

    private static String extension(String filename) {
        int separator = filename == null ? -1 : filename.lastIndexOf('.');
        return separator < 0
                ? ""
                : filename.substring(separator + 1).toLowerCase(Locale.ROOT);
    }
}
