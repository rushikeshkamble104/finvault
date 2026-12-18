package com.finvault.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StatementParsersTest {

    @Test
    void parsesHdfcTataNeuAndAxisCreditCardStatements() {
        GenericCreditCardParserStrategy strategy = new GenericCreditCardParserStrategy();

        Map<String, Object> hdfcRaw = Map.of(
                "pages", List.of(Map.of(
                        "page", 1,
                        "text", """
                                Tata Neu Plus HDFC Bank Credit Card Statement
                                AARAV VERMA Credit Card No. 652900XXXXXX1234
                                TOTAL AMOUNT DUE
                                _ C11,975.00
                                TOTAL CREDIT LIMIT
                                C50,000 C38,025 C20,000
                                03/07/2026| 16:32 UPI-HungerBox C 34.00 l
                                """
                ))
        );

        var parsed = strategy.parse(hdfcRaw, "HDFC_Bank", "Credit_Card", "2026_08");
        assertThat(parsed.productName()).isEqualTo("Tata Neu Card **1234");
        assertThat(parsed.transactions()).hasSize(1);
        assertThat(parsed.transactions().get(0).amount()).isEqualByComparingTo("34.00");
        assertThat(parsed.creditCycle()).isNotNull();
        assertThat(parsed.creditCycle().creditLimit()).isEqualByComparingTo("50000");
        assertThat(parsed.creditCycle().statementDue()).isEqualByComparingTo("11975.00");
    }

    @Test
    void parsesCdslCasSummaryWithoutPercentageConfusion() {
        CasPortfolioParserStrategy strategy = new CasPortfolioParserStrategy();

        Map<String, Object> raw = Map.of(
                "pages", List.of(Map.of(
                        "page", 1,
                        "text", """
                                CDSL Demat Accounts 26.00
                                NSDL Demat Accounts* N.A
                                Aarav Verma Mutual Fund Folios 125,000.50 Click Here
                                Total Portfolio Value 125,026.50
                                """
                ))
        );

        var parsed = strategy.parse(raw, "CDSL_NSDL", "CAS_Portfolio", "2026_10");
        assertThat(parsed.holdings()).hasSize(2);
        assertThat(parsed.holdings().get(0).assetType()).isEqualTo("STOCK");
        assertThat(parsed.holdings().get(0).currentValue()).isEqualByComparingTo("26.00");
        assertThat(parsed.holdings().get(1).assetType()).isEqualTo("MF");
        assertThat(parsed.holdings().get(1).currentValue()).isEqualByComparingTo("125000.50");
    }

    @Test
    void filtersOutPromoAndFailedEmailsWhileParsingRealAlerts() {
        EmailAlertParserService emailParser = new EmailAlertParserService(null, new ObjectMapper());

        assertThat(emailParser.parseAlertText(
                "Your VIP entry to Thailand awaits!",
                "Win Rs. 25,000 today",
                LocalDate.of(2026, 12, 11)
        )).isEmpty();

        assertThat(emailParser.parseAlertText(
                "Payment failed for Ather Energy Limited",
                "Rs. 799.00 payment failed",
                LocalDate.of(2026, 12, 6)
        )).isEmpty();

        var realAlert = emailParser.parseAlertText(
                "AU Bank Credit Card Transaction Alert",
                "INR 559.30 has been debited on your AU Card at YOUSTA on 29-11-2026.",
                LocalDate.of(2026, 11, 29)
        );
        assertThat(realAlert).isPresent();
        assertThat(realAlert.get().amount()).isEqualByComparingTo(new BigDecimal("559.30"));
        assertThat(realAlert.get().merchant()).isEqualTo("YOUSTA");
        assertThat(realAlert.get().txnType()).isEqualTo("DEBIT");
    }

    @Test
    void parsesMultiLineIciciBankStatementUsingRunningBalanceDirection() {
        GenericBankStatementParserStrategy bankParser = new GenericBankStatementParserStrategy();
        Map<String, Object> raw = Map.of(
                "pages", List.of(Map.of(
                        "page", 1,
                        "text", """
                                Statement of Transactions in Savings Account XXXXXXXX9001
                                DATE MODE PARTICULARS DEPOSITS WITHDRAWALS BALANCE
                                01-08-2026 B/F 996.70
                                NEHA SHARMA
                                UPI/NEHA SH/9900000001@axi/Paid via C/ICICI
                                11-08-2026 500.00 1,496.70
                                ROHAN MEHTA
                                UPI/ROHAN ME/rohanm001@o/Paid via C/Punjab
                                12-08-2026 40.00 1,456.70
                                """
                ))
        );

        var parsed = bankParser.parse(raw, "ICICI_Bank", "Bank_Account", "2026_08");
        assertThat(parsed.transactions()).hasSize(2);
        assertThat(parsed.transactions().get(0).amount()).isEqualByComparingTo("500.00");
        assertThat(parsed.transactions().get(0).txnType()).isEqualTo("CREDIT");
        assertThat(parsed.transactions().get(0).merchant()).isEqualTo("UPI: NEHA SH");
        assertThat(parsed.transactions().get(1).amount()).isEqualByComparingTo("40.00");
        assertThat(parsed.transactions().get(1).txnType()).isEqualTo("DEBIT");
    }

    @Test
    void extractsIdfcConsolidatedAndBomBalances() throws Exception {
        GenericBankStatementParserStrategy bankParser = new GenericBankStatementParserStrategy();
        Map<String, Object> idfcRaw = Map.of(
                "pages", List.of(Map.of(
                        "page", 1,
                        "text", """
                                CONSOLIDATED STATEMENT
                                SUMMARY OF YOUR RELATIONSHIP WITH US AS OF 30-NOV-2026
                                Account Type Currency Balance Account Type Currency Balance
                                Savings INR 50,000.50 CR Loans NA NA
                                Fixed Deposit INR 75,000.00 CR
                                Recurring Deposit INR 25,000.00 CR
                                SAVINGS ACCOUNT DETAILS FOR A/C : 10200000001
                                """
                ))
        );
        var idfcParsed = bankParser.parse(idfcRaw, "Other_Bank", "Bank_Account", "2026_12");
        assertThat(idfcParsed.holdings()).hasSize(3);
        assertThat(idfcParsed.holdings().get(0).currentValue()).isEqualByComparingTo("50000.50");
        assertThat(idfcParsed.holdings().get(1).currentValue()).isEqualByComparingTo("75000.00");
        assertThat(idfcParsed.holdings().get(2).currentValue()).isEqualByComparingTo("25000.00");

        Map<String, Object> bomRaw = Map.of(
                "pages", List.of(Map.of(
                        "page", 1,
                        "text", """
                                Account Details
                                Account No 60180000001 Account Open Date 23/09/2014
                                Mode of Operation OPERATING SINGLY Total Balance 12,345.67Available Balance 12,345.67
                                """
                ))
        );
        var bomParsed = bankParser.parse(bomRaw, "Other_Bank", "Bank_Account", "2026_12");
        assertThat(bomParsed.holdings()).hasSize(1);
        assertThat(bomParsed.holdings().get(0).currentValue()).isEqualByComparingTo("12345.67");
    }
}
