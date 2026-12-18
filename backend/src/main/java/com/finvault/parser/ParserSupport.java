package com.finvault.parser;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ParserSupport {

    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("dd-MM-yyyy"),
            DateTimeFormatter.ofPattern("dd/MM/yy"),
            DateTimeFormatter.ofPattern("dd-MM-yy"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd"),
            DateTimeFormatter.ofPattern("dd MMM yyyy")
    );

    private ParserSupport() {}

    @SuppressWarnings("unchecked")
    static String joinPagesText(Map<String, Object> rawExtractedJson) {
        if (rawExtractedJson == null) return "";
        Object pagesObj = rawExtractedJson.get("pages");
        if (!(pagesObj instanceof List<?> pages)) return "";
        StringBuilder sb = new StringBuilder();
        for (Object p : pages) {
            if (p instanceof Map<?, ?> pageMap && pageMap.get("text") != null) {
                sb.append(pageMap.get("text").toString()).append("\n");
            }
        }
        return sb.toString();
    }

    static LocalDate parseFlexibleDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.trim().replaceAll("\\s+", " ");
        for (DateTimeFormatter fmt : DATE_FORMATS) {
            try {
                return LocalDate.parse(cleaned, fmt);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }

    static BigDecimal parseAmount(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String normalized = raw.replaceAll("[,₹RsINR\\s]", "").replaceAll("(?i)(CR|DR)$", "");
        if (normalized.isBlank()) return null;
        try {
            return new BigDecimal(normalized).abs();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static BigDecimal findLabeledAmount(String text, Pattern pattern) {
        Matcher m = pattern.matcher(text);
        if (m.find()) {
            return parseAmount(m.group(1));
        }
        return null;
    }
}
