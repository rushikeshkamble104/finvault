package com.finvault.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.transactions.TransactionIngestionService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class EmailAlertParserTest {

    private final EmailAlertParserService parser = new EmailAlertParserService(
            mock(TransactionIngestionService.class),
            new ObjectMapper()
    );

    @Test
    void extractsMerchantFromPaymentSuccessfulForAndRejectsFooterBoilerplate() {
        Optional<EmailAlertParserService.ParsedAlert> ather = parser.parseAlertText(
                "Payment successful for Ather Energy Limited",
                "Dear customer, your payment of Rs. 799.00 was successful on 07-12-2026. Reach us at our Toll-Free number 1800 1033 817 or visit www.example.com.",
                LocalDate.of(2026, 12, 7)
        );
        assertThat(ather).isPresent();
        assertThat(ather.get().merchant()).isEqualTo("Ather Energy Limited");
        assertThat(ather.get().amount()).isEqualByComparingTo(new BigDecimal("799.00"));
        assertThat(ather.get().txnType()).isEqualTo("DEBIT");
    }

    @Test
    void neverExtractsCustomerOrEveryStepOrNavBoilerplateAsMerchant() {
        Optional<EmailAlertParserService.ParsedAlert> icici = parser.parseAlertText(
                "Transaction alert for your ICICI Bank Credit Card",
                "Dear customer, INR 1,871.00 spent on your card on 19-12-2026. With you at every step of the way.",
                LocalDate.of(2026, 12, 19)
        );
        assertThat(icici).isPresent();
        assertThat(icici.get().merchant()).isEqualTo("ICICI Bank Card");

        Optional<EmailAlertParserService.ParsedAlert> realUpi = parser.parseAlertText(
                "Transaction alert for your ICICI Bank Credit Card",
                "Dear customer, INR 540.00 spent on credit card no. XX4415 at SWIGGY BANGALORE on 20-12-2026. With you at every step of the way.",
                LocalDate.of(2026, 12, 20)
        );
        assertThat(realUpi).isPresent();
        assertThat(realUpi.get().merchant()).isEqualTo("SWIGGY BANGALORE");

        Optional<EmailAlertParserService.ParsedAlert> sbiMf = parser.parseAlertText(
                "SBI Mutual Fund - Purchase transaction confirmation",
                "Units allotted at NAV of 16.45 for Rs. 999.95 on 02-12-2026.",
                LocalDate.of(2026, 12, 2)
        );
        assertThat(sbiMf).isPresent();
        assertThat(sbiMf.get().merchant()).isEqualTo("SBI Mutual Fund");
    }

    @Test
    void skipsUpcomingStandingInstructionReminderEmails() {
        Optional<EmailAlertParserService.ParsedAlert> reminder = parser.parseAlertText(
                "Upcoming payment notification: Standing Instructions on your ICICI Bank Credit Card",
                "Dear customer, INR 499.00 will be debited from your card on 25-12-2026.",
                LocalDate.of(2026, 12, 22)
        );
        assertThat(reminder).isEmpty();
    }
}
