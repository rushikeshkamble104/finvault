package com.finvault.loans;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class LoanMailParserTest {

    @Test
    void parsesSbiLoanGooglePayBillAndFlagsForReviewWithoutInventingRateOrPrincipal() {
        String body = "New bill from SBI Loan Bill Amount: Rs. 681653.00 Bill Category: Loan Account Name: SBI Loan 1657 Due Date: Dec 17, 2026 Pay Now";
        Optional<LoanMailParser.ParsedLoanCandidate> parsed = LoanMailParser.parseEmail(
                35L,
                "Google Pay <google-pay-noreply@google.com>",
                "New bill from SBI Loan. Pay now on Google Pay",
                body,
                LocalDate.of(2026, 12, 17),
                LocalDate.of(2026, 12, 30)
        );
        assertTrue(parsed.isPresent());
        LoanMailParser.ParsedLoanCandidate c = parsed.get();
        assertEquals("SBI", c.lender());
        assertEquals("OTHER", c.loanType()); // never guess CAR/HOME from promo emails
        assertEquals("SBI Loan 1657", c.accountRef());
        assertEquals(new BigDecimal("681653.00"), c.outstandingBalance());
        assertNull(c.principalAmount());
        assertNull(c.interestRate());
        assertNull(c.emiAmount());
        assertNull(c.tenureMonths());
        assertEquals(LocalDate.of(2026, 12, 17), c.nextDueDate());
        assertEquals("ACTIVE", c.status());
        assertTrue(c.needsReview());
    }

    @Test
    void rejectsPromotionalLoanSpam() {
        LocalDate today = LocalDate.of(2026, 12, 30);
        assertTrue(LoanMailParser.isPromotionalEmail(
                "Mint Money <info@money.hindustantimes.com>",
                "Your ₹5 Lakh Loan Is One Tap Away",
                "Apply now"));
        assertTrue(LoanMailParser.isPromotionalEmail(
                "SBI <sbi@communications.sbi.co.in>",
                "Planning Another Car? Choose SBI Car Loan",
                "As a valued SBI Car Loan customer"));
        assertTrue(LoanMailParser.isPromotionalEmail(
                "HSBC Credit Cards <cmpadh423_8476@custcomm.hsbc.bank.in>",
                "Enjoy Lower Rates and 0% Processing fees on eligible cash on emi plans",
                "Turn your credit limit into more possibilities"));
        assertTrue(LoanMailParser.isPromotionalEmail(
                "Bajaj finserv <info@smt.plusoasis.com>",
                "Your application for Personal Loan is accepted",
                "Confirm KYC"));
        assertTrue(LoanMailParser.isPromotionalEmail(
                "Poonawala Fincorp <info@mailer.dellyranks.com>",
                "Update: ₹15 Lakh Loan Ready – Confirm KYC for Poonawalla Fincorp Disbursal",
                "Unsubscribe"));
        assertTrue(LoanMailParser.isPromotionalEmail(
                "Tata Neu Personal Loan <noreply@tataneuloan.tataneu.com>",
                "Personal Loan up to ₹10 Lakhs on Tata Neu — 100% digital, 0 hassle!",
                "Dear RUSHI"));

        assertTrue(LoanMailParser.parseEmail(
                1L, "SBI <sbi@communications.sbi.co.in>",
                "Planning Another Car? Choose SBI Car Loan",
                "up to 100% on-road finance", today, today).isEmpty());
    }

    @Test
    void parsesHsbcInstantEmiCompletedAsClosedWithoutInflatingLiabilities() {
        String body = "Dear Customer, We are glad to inform you that your request for Instant EMI has been processed on your HSBC Credit Card ending with 8549 as per the appended details. "
                + "Amount | Tenure | Rate of Interest | EMI [INR/] 49664.68 | 6 months | 15 % | [INR/] 8643.33";
        Optional<LoanMailParser.ParsedLoanCandidate> parsed = LoanMailParser.parseEmail(
                6738L,
                "alerts@customercomms.hsbc.co.in",
                "Application for Instant EMI facility on your HSBC Credit Card",
                body,
                LocalDate.of(2026, 3, 6),
                LocalDate.of(2026, 12, 30)
        );
        assertTrue(parsed.isPresent());
        LoanMailParser.ParsedLoanCandidate c = parsed.get();
        assertEquals("HSBC", c.lender());
        assertEquals("CREDIT_CARD_EMI", c.loanType());
        assertEquals(new BigDecimal("49664.68"), c.principalAmount());
        assertEquals(new BigDecimal("0.00"), c.outstandingBalance());
        assertEquals(new BigDecimal("15.000"), c.interestRate());
        assertEquals(new BigDecimal("8643.33"), c.emiAmount());
        assertEquals(6, c.tenureMonths());
        assertEquals("CLOSED", c.status());
        assertTrue(c.needsReview()); // ended ~Sep 2026, within 6 months
    }

    @Test
    void parsesHsbcInstantEmiActiveWithNullBalanceAndReviewFlag() {
        String body = "processed on your HSBC Credit Card ending with 8549. Amount | Tenure | Rate of Interest | EMI [INR/] 24000.00 | 6 months | 15 % | [INR/] 4176.00";
        Optional<LoanMailParser.ParsedLoanCandidate> parsed = LoanMailParser.parseEmail(
                9999L,
                "alerts@customercomms.hsbc.co.in",
                "Application for Instant EMI facility on your HSBC Credit Card",
                body,
                LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 12, 30)
        );
        assertTrue(parsed.isPresent());
        LoanMailParser.ParsedLoanCandidate c = parsed.get();
        assertEquals("ACTIVE", c.status());
        assertNull(c.outstandingBalance());
        assertTrue(c.needsReview());
    }

    @Test
    void flagsLockedAxisEmiLetterWithNullNumbers() {
        Optional<LoanMailParser.ParsedLoanCandidate> parsed = LoanMailParser.parseEmail(
                6391L,
                "noreply@axis.bank.in",
                "AXIS BANK : EMI Letter with Monthly EMI Details",
                "The EMI repayment schedule is attached with this mail. Password protected.",
                LocalDate.of(2026, 3, 25),
                LocalDate.of(2026, 12, 30)
        );
        assertTrue(parsed.isPresent());
        LoanMailParser.ParsedLoanCandidate c = parsed.get();
        assertEquals("Axis Bank", c.lender());
        assertEquals("REVIEW", c.status());
        assertNull(c.outstandingBalance());
        assertNull(c.emiAmount());
        assertNull(c.interestRate());
        assertTrue(c.needsReview());
    }

    @Test
    void parsesFinVaultSelfUpdateEmailJson() {
        String subject = "[FinVault Update] LOAN — SBI Loan 1657 (2026-12-30)";
        String body = "FinVault recorded a verified update:\n\n"
                + "FINVAULT_UPDATE_JSON:\n"
                + "{\"version\":1,\"entity\":\"LOAN\",\"updatedAt\":\"2026-12-30T18:00:00Z\",\"data\":{\"lender\":\"SBI\",\"loanType\":\"CAR\",\"accountRef\":\"SBI Loan 1657\",\"outstandingBalance\":681653.00,\"emiAmount\":20929.00,\"interestRate\":8.85,\"status\":\"ACTIVE\"}}";
        Optional<LoanMailParser.ParsedSelfUpdate> out = LoanMailParser.parseSelfUpdate(subject, body);
        assertTrue(out.isPresent());
        assertEquals("LOAN", out.get().entity());
        assertEquals("CAR", out.get().data().path("loanType").asText());
        assertEquals(8.85, out.get().data().path("interestRate").asDouble(), 0.001);
        assertEquals(681653.00, out.get().data().path("outstandingBalance").asDouble(), 0.01);
    }

    @Test
    void parsesIciciStatementEmiTableAndSolvesExactApr() {
        String rawJson = """
                {
                  "pages": [
                    {
                      "page": 2,
                      "text": "05/11/2026 14509259907 Interest Amount Amortization - 0 1,060.67\\n<2/12>RELIANCE DIGITAL\\n05/11/2026 14509259959 Principal Amount Amortization - 0 6,766.96\\n<2/12>RELIANCE DIGITAL",
                      "tables": [
                        [
                          ["Transaction/\\nLoanType", "Creation Date", "Finish Date", "No. of Installments", "EMI/Loan Amount", "Pending Installments", "Outstanding\\nInstalment Amount*", "Monthly Installment\\nAmount"],
                          ["Merchant EMI\\nconversions", "05/10/2026", "05/09/2027", "12", "86,277.62", "10", "78,276.35", "7,827.63"]
                        ]
                      ]
                    }
                  ]
                }
                """;
        var rows = LoanMailParser.parseIciciStatementEmiTable(713L, "2026_12", rawJson, LocalDate.of(2026, 12, 31));
        assertEquals(1, rows.size());
        LoanMailParser.ParsedLoanCandidate c = rows.get(0);
        assertEquals("ICICI Bank", c.lender());
        assertEquals("CREDIT_CARD_EMI", c.loanType());
        assertEquals("ICICI EMI RELIANCE DIGITAL · 12m (2026-10-05)", c.accountRef());
        assertEquals(new BigDecimal("86277.62"), c.principalAmount());
        assertEquals(new BigDecimal("78276.35"), c.outstandingBalance());
        assertEquals(new BigDecimal("7827.63"), c.emiAmount());
        assertEquals(12, c.tenureMonths());
        assertEquals(10, c.remainingMonths());
        assertEquals("ACTIVE", c.status());
        assertNotNull(c.interestRate());
        assertEquals(15.99, c.interestRate().doubleValue(), 0.05);
        assertNull(LoanMailParser.solveAnnualReducingRate(new BigDecimal("12000"), new BigDecimal("1000"), 12));
    }

    @Test
    void parsesSbiLoanStatementTable() {
        String rawJson = """
                {
                  "pages": [
                    {
                      "page": 3,
                      "tables": [
                        [
                          ["Account Type", "Account\\nNumber", "Currency", "Sanctioned\\nDate*", "Sanctioned\\nAmount", "Drawing Power", "Residual\\nTenure", "ROI\\n(%)**", "APR(%)", "Outstanding", "Arrear Amount"],
                          ["DL/TL ACCOUNT", "XXXXXXX1657", "INR", "20-02-25", "1000000.00", "702683.00", "03 Years 02\\nMonths 20\\nDays", "9.35", "0.0000", "-702583.00", "0.00"]
                        ],
                        [
                          ["Account Number", "EMI / Installment Amount", "Principal Recovered Till Date", "Interest Recovered Till Date", "Original Term (Months)"],
                          ["XXXXXXX1657", "20929.00", "302855.00", "136754.000", "60"]
                        ]
                      ]
                    }
                  ]
                }
                """;
        var rows = LoanMailParser.parseSbiLoanStatementTables(15L, "2026_12", rawJson, LocalDate.of(2026, 12, 31));
        assertEquals(1, rows.size());
        LoanMailParser.ParsedLoanCandidate c = rows.get(0);
        assertEquals("SBI", c.lender());
        assertEquals("SBI Loan 1657", c.accountRef());
        assertEquals(new BigDecimal("1000000.00"), c.principalAmount());
        assertEquals(new BigDecimal("702583.00"), c.outstandingBalance());
        assertEquals(new BigDecimal("9.350"), c.interestRate());
        assertEquals(new BigDecimal("20929.00"), c.emiAmount());
        assertEquals(60, c.tenureMonths());
        assertEquals(38, c.remainingMonths());
        assertEquals(LocalDate.of(2025, 2, 20), c.startDate());
        assertEquals("ACTIVE", c.status());
    }
}
