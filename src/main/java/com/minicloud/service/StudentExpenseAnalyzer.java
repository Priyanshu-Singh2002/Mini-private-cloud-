package com.minicloud.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

@Service
public class StudentExpenseAnalyzer {

    private static final List<String> REQUIRED_HEADERS =
            List.of("date", "category", "description", "amount");
    private static final int MAX_REPORTED_ERRORS = 50;

    public Map<String, Object> analyze(byte[] content) {
        String csv = decodeUtf8(content);
        List<CsvRecord> records = parseCsv(csv);
        if (records.isEmpty()) {
            throw new IllegalArgumentException("The CSV file is empty.");
        }

        List<String> headers = records.get(0).fields().stream()
                .map(String::trim)
                .map(value -> value.toLowerCase(Locale.ROOT))
                .toList();
        if (headers.size() != REQUIRED_HEADERS.size()
                || !new HashSet<>(headers).equals(Set.copyOf(REQUIRED_HEADERS))) {
            throw new IllegalArgumentException(
                    "CSV must contain exactly the Date, Category, "
                            + "Description, and Amount headers.");
        }

        int dateIndex = headers.indexOf("date");
        int categoryIndex = headers.indexOf("category");
        int descriptionIndex = headers.indexOf("description");
        int amountIndex = headers.indexOf("amount");

        BigDecimal total = BigDecimal.ZERO;
        Map<String, BigDecimal> categoryTotals = new TreeMap<>(
                String.CASE_INSENSITIVE_ORDER);
        Map<YearMonth, BigDecimal> monthlyTotals = new TreeMap<>();
        List<Map<String, Object>> invalidRecords = new ArrayList<>();
        List<Expense> expenses = new ArrayList<>();

        for (int i = 1; i < records.size(); i++) {
            CsvRecord record = records.get(i);
            if (record.fields().size() == 1
                    && record.fields().get(0).isBlank()) {
                continue;
            }
            try {
                if (record.fields().size() != headers.size()) {
                    throw new IllegalArgumentException(
                            "Expected four columns.");
                }
                LocalDate date = LocalDate.parse(
                        record.fields().get(dateIndex).trim());
                String category = record.fields().get(categoryIndex).trim();
                String description =
                        record.fields().get(descriptionIndex).trim();
                BigDecimal amount = new BigDecimal(
                        record.fields().get(amountIndex).trim());
                if (category.isBlank()) {
                    throw new IllegalArgumentException(
                            "Category must not be blank.");
                }
                if (description.isBlank()) {
                    throw new IllegalArgumentException(
                            "Description must not be blank.");
                }
                if (amount.signum() <= 0) {
                    throw new IllegalArgumentException(
                            "Amount must be greater than zero.");
                }

                Expense expense = new Expense(date, category, amount);
                expenses.add(expense);
                total = total.add(amount);
                categoryTotals.merge(category, amount, BigDecimal::add);
                monthlyTotals.merge(
                        YearMonth.from(date),
                        amount,
                        BigDecimal::add);
            } catch (RuntimeException ex) {
                if (invalidRecords.size() < MAX_REPORTED_ERRORS) {
                    Map<String, Object> error = new LinkedHashMap<>();
                    error.put("row", record.lineNumber());
                    error.put("message", safeReason(ex));
                    invalidRecords.add(error);
                }
            }
        }

        if (expenses.isEmpty()) {
            String examples = invalidRecords.stream()
                    .limit(5)
                    .map(error -> "row " + error.get("row") + ": "
                            + error.get("message"))
                    .reduce((left, right) -> left + "; " + right)
                    .orElse("");
            throw new IllegalArgumentException(
                    "No valid expense records were found. Check the date, "
                            + "category, description, and positive amount "
                            + "values."
                            + (examples.isBlank() ? "" : " " + examples));
        }

        Map.Entry<String, BigDecimal> highestCategory = categoryTotals
                .entrySet()
                .stream()
                .max(Map.Entry.<String, BigDecimal>comparingByValue()
                        .thenComparing(
                                entry -> entry.getKey().toLowerCase(Locale.ROOT),
                                Comparator.reverseOrder()))
                .orElseThrow();

        LocalDate earliest = expenses.stream()
                .map(Expense::date)
                .min(LocalDate::compareTo)
                .orElseThrow();
        LocalDate latest = expenses.stream()
                .map(Expense::date)
                .max(LocalDate::compareTo)
                .orElseThrow();
        long coveredDays = ChronoUnit.DAYS.between(earliest, latest) + 1;
        BigDecimal dailyAverage = total.divide(
                BigDecimal.valueOf(coveredDays),
                2,
                RoundingMode.HALF_UP);

        Map<String, String> monthly = new LinkedHashMap<>();
        monthlyTotals.forEach(
                (month, amount) -> monthly.put(month.toString(), amount.toPlainString()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalExpenses", total.toPlainString());
        result.put("categoryExpenses", decimalMap(categoryTotals));
        result.put("monthlyTotals", monthly);
        result.put("dailyAverage", dailyAverage.toPlainString());
        result.put("dailyAverageBasis", "calendar days in the covered date range");
        result.put("highestSpendingCategory", highestCategory.getKey());
        result.put("highestSpendingAmount", highestCategory.getValue().toPlainString());
        result.put("validRecordCount", expenses.size());
        result.put("invalidRecordCount", countInvalidRecords(records, expenses));
        result.put("invalidRecords", invalidRecords);
        return result;
    }

    private static Map<String, String> decimalMap(
            Map<String, BigDecimal> values) {
        Map<String, String> result = new LinkedHashMap<>();
        values.forEach((key, value) -> result.put(key, value.toPlainString()));
        return result;
    }

    private static int countInvalidRecords(
            List<CsvRecord> records,
            List<Expense> expenses) {
        int nonBlankRecords = 0;
        for (int i = 1; i < records.size(); i++) {
            CsvRecord record = records.get(i);
            if (!(record.fields().size() == 1
                    && record.fields().get(0).isBlank())) {
                nonBlankRecords++;
            }
        }
        return nonBlankRecords - expenses.size();
    }

    private static String decodeUtf8(byte[] content) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("The CSV file is empty.");
        }
        try {
            String csv = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
            return csv.startsWith("\uFEFF") ? csv.substring(1) : csv;
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException(
                    "The CSV file must use UTF-8 encoding.", ex);
        }
    }

    private static List<CsvRecord> parseCsv(String csv) {
        List<CsvRecord> records = new ArrayList<>();
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean closedQuote = false;
        int physicalLine = 1;
        int recordStartLine = 1;

        for (int i = 0; i < csv.length(); i++) {
            char current = csv.charAt(i);
            if (quoted) {
                if (current == '"') {
                    if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                        closedQuote = true;
                    }
                } else {
                    field.append(current);
                    if (current == '\n') {
                        physicalLine++;
                    }
                }
                continue;
            }

            if (closedQuote && current != ',' && current != '\r'
                    && current != '\n') {
                throw new IllegalArgumentException(
                        "Malformed CSV near row " + recordStartLine + ".");
            }
            if (current == '"') {
                if (field.length() > 0 || closedQuote) {
                    throw new IllegalArgumentException(
                            "Malformed CSV near row " + recordStartLine + ".");
                }
                quoted = true;
            } else if (current == ',') {
                fields.add(field.toString());
                field.setLength(0);
                closedQuote = false;
            } else if (current == '\r' || current == '\n') {
                fields.add(field.toString());
                records.add(new CsvRecord(recordStartLine, List.copyOf(fields)));
                fields.clear();
                field.setLength(0);
                closedQuote = false;
                if (current == '\r' && i + 1 < csv.length()
                        && csv.charAt(i + 1) == '\n') {
                    i++;
                }
                physicalLine++;
                recordStartLine = physicalLine;
            } else {
                field.append(current);
            }
        }
        if (quoted) {
            throw new IllegalArgumentException(
                    "Malformed CSV near row " + recordStartLine
                            + ": an escaped quote was not closed.");
        }
        if (field.length() > 0 || !fields.isEmpty() || closedQuote) {
            fields.add(field.toString());
            records.add(new CsvRecord(recordStartLine, List.copyOf(fields)));
        }
        return records;
    }

    private static String safeReason(RuntimeException ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank()
                ? "Invalid record."
                : message.substring(0, Math.min(message.length(), 160));
    }

    private record CsvRecord(int lineNumber, List<String> fields) {
    }

    private record Expense(LocalDate date, String category, BigDecimal amount) {
    }
}
