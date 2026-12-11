package com.minicloud.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;

class StudentExpenseAnalyzerTest {

    private final StudentExpenseAnalyzer analyzer =
            new StudentExpenseAnalyzer();

    @Test
    void calculatesTotalsAndReportsInvalidRows() {
        String csv = """
                Description,Amount,Date,Category
                "Coffee, bagel",8.50,2026-01-01,Food
                Workbook,12.00,2026-01-03,Books
                Invalid,not-a-number,2026-01-03,Food
                """;

        Map<String, Object> result = analyzer.analyze(
                csv.getBytes(StandardCharsets.UTF_8));

        assertEquals("20.50", result.get("totalExpenses"));
        assertEquals("6.83", result.get("dailyAverage"));
        assertEquals(2, result.get("validRecordCount"));
        assertEquals(1, result.get("invalidRecordCount"));
        assertEquals("Books", result.get("highestSpendingCategory"));
        assertTrue(result.get("invalidRecords").toString().contains("row=4"));
        assertEquals(
                "8.50",
                ((Map<?, ?>) result.get("categoryExpenses")).get("Food"));
    }

    @Test
    void rejectsMissingHeadersAndReportsBadRowsWhenNoneAreUsable() {
        assertThrows(
                IllegalArgumentException.class,
                () -> analyzer.analyze(
                        "Date,Category,Amount\n2026-01-01,Food,2\n"
                                .getBytes(StandardCharsets.UTF_8)));

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> analyzer.analyze(
                        ("Date,Category,Description,Amount\n"
                                + "bad,Food,Meal,2\n")
                                .getBytes(StandardCharsets.UTF_8)));
        assertTrue(exception.getMessage().contains("row 2"));
    }

    @Test
    void rejectsMalformedQuotedCsvAndNonUtf8Content() {
        assertThrows(
                IllegalArgumentException.class,
                () -> analyzer.analyze(
                        ("Date,Category,Description,Amount\n"
                                + "2026-01-01,Food,\"unfinished,2\n")
                                .getBytes(StandardCharsets.UTF_8)));
        assertThrows(
                IllegalArgumentException.class,
                () -> analyzer.analyze(new byte[] {(byte) 0xff}));
    }
}
