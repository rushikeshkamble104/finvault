package com.finvault.parser;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Strategy interface for deterministic bank/credit-card/CAS statement parsing.
 */
public interface StatementParserStrategy {
    boolean supports(String bankCode, String productType);
    ParsedStatement parse(Map<String, Object> rawExtractedJson, String bankName, String productName, String periodYm);

    record ParsedTransaction(
            LocalDate txnDate,
            String merchant,
            String description,
            BigDecimal amount,
            String txnType
    ) {
    }

    record ParsedCreditCycle(
            BigDecimal creditLimit,
            BigDecimal statementDue,
            BigDecimal minimumDue,
            LocalDate dueDate
    ) {
    }

    record ParsedHolding(
            String assetType,
            String institution,
            String name,
            String accountRef,
            BigDecimal currentValue,
            BigDecimal investedValue
    ) {
    }

    record ParsedStatement(
            String bankName,
            String productName,
            String periodYm,
            List<ParsedTransaction> transactions,
            ParsedCreditCycle creditCycle,
            List<ParsedHolding> holdings
    ) {
    }
}
