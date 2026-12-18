package com.finvault.gmail;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FinanceEmailSupportTest {

    @Test
    void stripsStyleBlocksAndHtmlEntitiesWhenExtractingPasswordHint() {
        FinanceEmailSupport support = new FinanceEmailSupport(null);
        String raw = """
                <html><head><style>.hero { font-family: Arial, sans-serif; color: #111; }</style></head>
                <body>
                  <div>&#8202;&#8202;Find your statement password under card controls on the Scapia app or website &rarr; Repayments info.</div>
                </body></html>
                """;

        String hint = support.extractPasswordHint(raw);
        assertThat(hint).doesNotContain("font-family");
        assertThat(hint).doesNotContain("&#8202;");
        assertThat(hint).doesNotContain("&rarr;");
        assertThat(hint).contains("Find your statement password under card controls");
    }

    @Test
    void focusScopeSbiHsbcAcceptsBankAndCardWhileFilteringPromos() {
        FinanceEmailSupport support = new FinanceEmailSupport(null);
        assertThat(support.matchesFocusScope("SBI_HSBC", "cbssbi.cas@sbi.co.in", "E-account statement for your SBI account(s).", "")).isTrue();
        assertThat(support.matchesFocusScope("SBI_HSBC", "alerts@sbi.co.in", "CBSSBI ALERT", "Your A/c XX1234 debited by Rs. 500")).isTrue();
        assertThat(support.matchesFocusScope("SBI_HSBC", "hsbc@mail.hsbc.co.in", "Your HSBC Credit Card Statement", "")).isTrue();

        assertThat(support.matchesFocusScope("SBI_HSBC", "mf@sbimf.com", "Statement of Account for Folio No. XXXXX559 in SBI Mutual Fund", "")).isFalse();
        assertThat(support.matchesFocusScope("SBI_HSBC", "cards@sbicard.com", "Important information on your SBICard SimplyClick", "")).isFalse();
        assertThat(support.matchesFocusScope("SBI_HSBC", "newsletter@hsbc.co.in", "Investment Weekly 14 December 2026 | The quiet rotation", "")).isFalse();
        assertThat(support.matchesFocusScope("SBI_HSBC", "alerts@hdfcbank.net", "HDFC Credit Card Statement", "")).isFalse();
    }
}
