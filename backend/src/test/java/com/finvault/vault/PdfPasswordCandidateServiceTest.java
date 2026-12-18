package com.finvault.vault;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PdfPasswordCandidateServiceTest {

    @Test
    void generatesStandardIndianBankAndCasPasswordPermutations() {
        PdfPasswordCandidateService service = new PdfPasswordCandidateService(null, null, new ObjectMapper());
        String json = """
                {
                  "fullName": "Alex Verma",
                  "dob": "15081996",
                  "pan": "ABCDE1234F",
                  "cardLast4": "9876",
                  "customPasswords": ["myCustomPass"]
                }
                """;

        List<String> candidates = service.generatePermutationsFromJson(json);

        assertThat(candidates).contains(
                "myCustomPass",
                "ABCDE1234F",
                "15081996",
                "150896",
                "ALEX1508",
                "alex1508",
                "ALEX9876",
                "98761508"
        );
    }
}
