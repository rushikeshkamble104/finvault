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
    void parsesCdslCasMfValuationTablesWithProfitAndLoss() {
        CasPortfolioParserStrategy strategy = new CasPortfolioParserStrategy();

        Map<String, Object> raw = Map.of(
                "pages", List.of(
                        Map.of(
                                "page", 1,
                                "text", "CDSL Demat Accounts 26.00\nMutual Fund Folios 40,726.50"
                        ),
                        Map.of(
                                "page", 8,
                                "text", "MUTUAL FUND UNITS HELD",
                                "tables", List.of(List.of(
                                        List.of("MUTUAL FUND UNITS HELD AS ON 30-11-2026"),
                                        List.of("Scheme Name", "ISIN", "Folio No.", "Closing Bal", "NAV", "Cumulative\nAmount\nInvested (in\nINR)", "V a lu a tio n (₹)", "Unrealised\nProfit/Loss", "Profit/Loss(%)"),
                                        List.of("DED2 - BARODA BNP PARIBAS BALANCED ADVANTAGE FUND", "INF955L01HF7", "31012428822/0", "542.337", "30.0505", "15,000.00", "16,297.50", "1,297.50", "8.65"),
                                        List.of("D689G - SBI Silver ETF Fund of Fund", "INF200KB1233", "51433559", "117.909", "16.213", "2,500.00", "1,911.66", "-588.34", "-23.53")
                                ))
                        ),
                        Map.of(
                                "page", 9,
                                "text", "Grand Total",
                                "tables", List.of(List.of(
                                        List.of("Scheme Name", "ISIN", "Folio No.", "Closing Bal", "NAV", "Cumulative Amount Invested (INR)", "Valuation (₹)", "Unrealised Profit/Loss", "Profit/Loss(%)"),
                                        List.of("TPDG - quant ELSS Tax Saver Fund", "INF966L01986", "51049441401/0", "13.344", "473.0918", "5,500.00", "6,312.94", "812.94", "14.78"),
                                        List.of("Grand Total", "", "", "", "", "23,000.00", "24,522.10", "", "")
                                ))
                        )
                )
        );

        var parsed = strategy.parse(raw, "CDSL_NSDL", "CAS_Portfolio", "2026_12");
        assertThat(parsed.holdings()).hasSize(4); // 1 Demat + 3 MF folios
        var baroda = parsed.holdings().get(1);
        assertThat(baroda.assetType()).isEqualTo("MF");
        assertThat(baroda.accountRef()).isEqualTo("CAS_MF:31012428822/0");
        assertThat(baroda.investedValue()).isEqualByComparingTo("15000.00");
        assertThat(baroda.currentValue()).isEqualByComparingTo("16297.50");
        var silver = parsed.holdings().get(2);
        assertThat(silver.investedValue()).isEqualByComparingTo("2500.00");
        assertThat(silver.currentValue()).isEqualByComparingTo("1911.66");
        var quant = parsed.holdings().get(3);
        assertThat(quant.investedValue()).isEqualByComparingTo("5500.00");
        assertThat(quant.currentValue()).isEqualByComparingTo("6312.94");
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

        var hsbcAlert = emailParser.parseAlertText(
                "You have used your HSBC Credit Card ending with 8549 for a purchase transaction",
                "Dear Customer, We write to confirm that your Credit card no ending with 8549,has been used for INR 159.00 for payment to BUNDL TECHNOLOGIES PVT LT on 22 Jun 2026.",
                LocalDate.of(2026, 6, 22)
        );
        assertThat(hsbcAlert).isPresent();
        assertThat(hsbcAlert.get().amount()).isEqualByComparingTo(new BigDecimal("159.00"));
        assertThat(hsbcAlert.get().merchant()).isEqualTo("BUNDL TECHNOLOGIES PVT LT");
        assertThat(hsbcAlert.get().txnType()).isEqualTo("DEBIT");
        assertThat(hsbcAlert.get().txnDate()).isEqualTo(LocalDate.of(2026, 6, 22));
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
    void extractsIdfcIndividualDepositsWithoutConsolidatedRowsAndBomBalances() throws Exception {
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
                                Fixed Deposit A/c 109900112233 INR 50,000.00 CR
                                Recurring Deposit No. 109900445566 INR 25,000.00 CR
                                SAVINGS ACCOUNT DETAILS FOR A/C : 10200000001
                                """
                ))
        );
        var idfcParsed = bankParser.parse(idfcRaw, "Other_Bank", "Bank_Account", "2026_12");
        assertThat(idfcParsed.holdings()).hasSize(3);
        assertThat(idfcParsed.holdings().get(0).assetType()).isEqualTo("BANK");
        assertThat(idfcParsed.holdings().get(0).currentValue()).isEqualByComparingTo("50000.50");
        assertThat(idfcParsed.holdings().get(1).assetType()).isEqualTo("FD");
        assertThat(idfcParsed.holdings().get(1).accountRef()).isEqualTo("109900112233");
        assertThat(idfcParsed.holdings().get(1).currentValue()).isEqualByComparingTo("50000.00");
        assertThat(idfcParsed.holdings().get(2).assetType()).isEqualTo("RD");
        assertThat(idfcParsed.holdings().get(2).accountRef()).isEqualTo("109900445566");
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

    @Test
    void parsesSbiSavingsWithoutLoanBalanceInflationAndSkipsMitc() {
        SbiBankStatementParserStrategy sbiParser = new SbiBankStatementParserStrategy();
        Map<String, Object> sbiRaw = Map.of(
                "pages", List.of(
                        Map.of("page", 2, "text", "SAVINGS ACCOUNTS\nP SINGLE XXXXXXX9001 OPEN INR 1325.48 0.00 0.00 1325.48"),
                        Map.of("page", 4, "text", """
                                SAVING ACCOUNT
                                XXXXXXX9001
                                Available Balance 1325.48
                                Multi-Option Deposit Balance 0.00
                                TRANSACTION OVERVIEW
                                Date Transaction Reference Ref.No./Chq.No. Credit Debit Balance
                                Your Opening Balance on 01-05-25: 1918.00 null null null null
                                UPI/CR/549700000001/AARAV/HDFC/9900000001/Paid
                                11-05-25 - 200.00 - 2118.00
                                16-05-25 DIRECT DR - 0 20929.00 1325.48
                                Your Closing Balance on 30-11-26: 1325.48
                                """),
                        Map.of("page", 5, "text", """
                                DL/TL ACCOUNT
                                XXXXXXX1657
                                TRANSACTION OVERVIEW
                                Date Transaction Reference Ref.No./Chq.No. Credit Debit Balance
                                16-05-25 O.S. DEPOSIT TRANSFER - 20929.00 0 697145.00
                                """)
                )
        );
        var sbiParsed = sbiParser.parse(sbiRaw, "SBI", "Bank_Account", "2026_12");
        assertThat(sbiParsed.holdings()).hasSize(1);
        assertThat(sbiParsed.holdings().get(0).currentValue()).isEqualByComparingTo("1325.48");
        assertThat(sbiParsed.transactions()).hasSize(2);
        assertThat(sbiParsed.transactions().get(0).txnType()).isEqualTo("CREDIT");
        assertThat(sbiParsed.transactions().get(0).amount()).isEqualByComparingTo("200.00");
        assertThat(sbiParsed.transactions().get(0).merchant()).isEqualTo("UPI: AARAV");
        assertThat(sbiParsed.transactions().get(1).txnType()).isEqualTo("DEBIT");
        assertThat(sbiParsed.transactions().get(1).amount()).isEqualByComparingTo("20929.00");
        assertThat(sbiParsed.transactions().get(1).merchant()).isEqualTo("SBI Direct Debit / EMI");

        GenericCreditCardParserStrategy ccParser = new GenericCreditCardParserStrategy();
        Map<String, Object> mitcRaw = Map.of(
                "pages", List.of(Map.of(
                        "page", 1,
                        "text", "Key Fact Statement\nImportant Terms and Conditions\nTotal Amount due 21,500"
                ))
        );
        var mitcParsed = ccParser.parse(mitcRaw, "HSBC", "Credit_Card", "2026_10");
        assertThat(mitcParsed.creditCycle()).isNull();
        assertThat(mitcParsed.transactions()).isEmpty();
    }

    @Test
    void parsesHsbcPlatinumWithDecJanRolloverAndEmiDeduplication() {
        HsbcCreditCardParserStrategy hsbc = new HsbcCreditCardParserStrategy();
        Map<String, Object> raw = Map.of(
                "pages", List.of(
                        Map.of("page", 1, "text", """
                                10 FEB 2026 8,737.01
                                MR TEST USER
                                XXXXXXXXXXX 24 DEC 2025 To 23 JAN 2026 8,737.01
                                HSBC PLATINUM
                                48xx xxxx xxxx 8549 48xx xxxx xxxx 8549
                                150,000.00 30,000.00
                                OPENING BALANCE 2,938.49
                                24DEC BBPS PMT BBPSDP015358094114 739.41 CR
                                PURCHASES & INSTALLMENTS
                                28DEC SAMPLE TRAVEL IN 49,664.68
                                28DEC SAMPLE TRAVEL PVT 49,664.68 CR
                                30DEC Cashback on spends 1,500.00 CR
                                30DEC PRINCIPAL DEBIT ADJUSTMENT 1,500.00
                                30DEC PRINCIPAL CREDIT ADJUSTMENT 1,500.00 CR
                                23JAN SAMPLE TRAVEL CC26023401381 8,122.80 CR
                                2ND OF 6 INSTALLMENTS PRINCIPAL
                                23JAN SAMPLE TRAVEL CC26023401381 8,122.80
                                2ND OF 6 INSTALLMENTS PRINCIPAL
                                23JAN SAMPLE TRAVEL CC26023401381 520.53 CR
                                2ND OF 6 INSTALLMENTS INTEREST
                                23JAN SAMPLE TRAVEL CC26023401381 520.53
                                2ND OF 6 INSTALLMENTS INTEREST
                                23JAN CGST ASSESSMENT @09.00% CC26023401381 46.84
                                TOTAL PURCHASE OUTSTANDING 8,737.01
                                """),
                        Map.of("page", 2, "text", "TARIFF SHEET\nJoining fee NIL")
                )
        );
        var parsed = hsbc.parse(raw, "HSBC", "Credit_Card", "2026_01");
        assertThat(parsed.productName()).isEqualTo("HSBC Platinum **8549");
        assertThat(parsed.creditCycle()).isNotNull();
        assertThat(parsed.creditCycle().creditLimit()).isEqualByComparingTo("150000.00");
        assertThat(parsed.creditCycle().statementDue()).isEqualByComparingTo("8737.01");
        assertThat(parsed.creditCycle().dueDate()).isEqualTo(LocalDate.of(2026, 2, 10));

        assertThat(parsed.transactions()).hasSize(4);
        assertThat(parsed.transactions().get(0).txnDate()).isEqualTo(LocalDate.of(2025, 12, 30));
        assertThat(parsed.transactions().get(0).txnType()).isEqualTo("CREDIT");
        assertThat(parsed.transactions().get(0).amount()).isEqualByComparingTo("1500.00");

        assertThat(parsed.transactions().get(1).txnDate()).isEqualTo(LocalDate.of(2026, 1, 23));
        assertThat(parsed.transactions().get(1).txnType()).isEqualTo("DEBIT");
        assertThat(parsed.transactions().get(1).amount()).isEqualByComparingTo("8122.80");
        assertThat(parsed.transactions().get(2).amount()).isEqualByComparingTo("520.53");
        assertThat(parsed.transactions().get(3).amount()).isEqualByComparingTo("46.84");
    }
}
