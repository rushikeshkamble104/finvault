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
                  "mobileNumber": "+919876543210",
                  "cardLast4": "9876",
                  "customPasswords": ["myCustomPass"]
                }
                """;

        List<String> candidates = service.generatePermutationsFromJson(json);

        assertThat(candidates).contains(
                "myCustomPass",
                "ABCDE1234F",
                "ABCDE1234F1508",
                "ABCDE1234F150896",
                "15081996",
                "150896",
                "ALEX1508",
                "alex1508",
                "ALEX150896",
                "ALEX15081996",
                "ALEX9876",
                "98761508",
                "321015081996",
                "150819963210",
                "9876543210",
                "43210150896"
        );
    }
}
