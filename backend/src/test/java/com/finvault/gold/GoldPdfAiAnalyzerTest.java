package com.finvault.gold;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoldPdfAiAnalyzerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final GoldExcelService excelService = new GoldExcelService(mapper);
    private final GoldSkillService skillService = new GoldSkillService(excelService);
    private final GoldPdfAiAnalyzerService analyzer = new GoldPdfAiAnalyzerService(excelService, skillService, mapper);

    @Test
    void skillBundleContainsUpdatedPdfAndImageGuidesAndTemplate() throws Exception {
        Map<String, Object> pack = skillService.getSkillPack();
        assertThat(String.valueOf(pack.get("skillMd"))).contains("PDF & Images").contains("FinVault");
        assertThat(String.valueOf(pack.get("geminiInstructions"))).contains("receipt photos");
        assertThat(String.valueOf(pack.get("chatGptInstructions"))).contains("photos (JPG, PNG, WEBP, HEIC)");
        byte[] zip = skillService.buildSkillZipBundle();
        assertThat(zip.length).isGreaterThan(5000);
    }

    @Test
    void validatesRealGoldPurchasesBuyAndSellRowsAndPreservesReceiptTaxFields() throws Exception {
        String json = """
                {
                  "rows": [
                    {
                      "transactionType": "BUY",
                      "personName": "Rushikesh Shravan Kamble",
                      "purchaseDate": "2024-11-16",
                      "weightGrams": 37.898,
                      "pricePerGramInr": 6883.00,
                      "purchaseAmountInr": 260851.93,
                      "purchaseAmountSource": "printedGoldValueInr",
                      "purchaseAmountCalculated": false,
                      "purchaseLocation": "PNG Jewellers",
                      "purity": "22K",
                      "purityAsPrinted": "92",
                      "goldType": "Jewellery",
                      "itemDescription": "G Gokak Mangalsutra / Black Beads / POTA0800",
                      "receiptNumber": "KHPGS-32404",
                      "grossWeightGrams": 40.378,
                      "makingChargesInr": 52225.00,
                      "cgstAmountInr": 5321.05,
                      "sgstAmountInr": 5321.05,
                      "gstAmountInr": 10642.10,
                      "discountAmountInr": 2878.00,
                      "taxableAmountInr": 354736.08,
                      "invoiceTotalInr": 362500.00,
                      "amountPaidInr": 362500.00,
                      "sourcePageNumber": 2,
                      "sourceLineNumber": 1,
                      "receiptArithmeticStatus": "reconciled"
                    },
                    {
                      "transactionType": "BUY",
                      "personName": "Rushikesh Shravan Kamble",
                      "purchaseDate": "2026-07-26",
                      "weightGrams": 12.460,
                      "pricePerGramInr": 13248.00,
                      "purchaseAmountInr": 165070.08,
                      "purchaseAmountSource": "printedGoldValueInr",
                      "purchaseAmountCalculated": false,
                      "purchaseLocation": "P. N. Gadgil & Sons Ltd.",
                      "purity": "22K",
                      "purityAsPrinted": "22K-916HM",
                      "goldType": "Jewellery",
                      "itemDescription": "Tokala Mani M.Sutra",
                      "receiptNumber": "MSISBG-2706969",
                      "sellerGstin": "27AAJCP5227G1ZB",
                      "grossWeightGrams": 12.460,
                      "makingChargesInr": 25114.00,
                      "cgstAmountInr": 3625.46,
                      "sgstAmountInr": 3625.46,
                      "gstAmountInr": 7250.92,
                      "discountAmountInr": 2884.00,
                      "taxableAmountInr": 241697.52,
                      "exchangeCreditInr": 142284.00,
                      "invoiceTotalInr": 248948.44,
                      "amountPaidInr": 106664.00,
                      "hsnCode": "711319",
                      "sourcePageNumber": 15,
                      "sourceLineNumber": 1,
                      "receiptArithmeticStatus": "reconciled"
                    },
                    {
                      "transactionType": "SELL",
                      "personName": "Rushikesh Shravan Kamble",
                      "purchaseDate": "2026-12-12",
                      "weightGrams": 1.1860,
                      "pricePerGramInr": 12435.00,
                      "purchaseAmountInr": 14747.91,
                      "purchaseAmountSource": "verifiedRateTimesNetWeight",
                      "purchaseAmountCalculated": true,
                      "purchaseLocation": "P. N. Gadgil & Sons Ltd.",
                      "purity": "21K",
                      "purityAsPrinted": "86.6%",
                      "goldType": "Old Gold Exchange",
                      "itemDescription": "Old Gold Lagad",
                      "receiptNumber": "MSIURD-2710899",
                      "grossWeightGrams": 1.3700,
                      "invoiceTotalInr": 30727.00,
                      "sourcePageNumber": 1,
                      "sourceLineNumber": 2,
                      "receiptArithmeticStatus": "reconciled"
                    }
                  ],
                  "excludedOrReview": [
                    { "page": 1, "reason": "Silver items only (KRA Jewellers)" },
                    { "page": 16, "reason": "Silver item only (S-65 Painjan)" }
                  ]
                }
                """;

        var audit = analyzer.auditJsonPayload(json, "Rushikesh Shravan Kamble");
        assertThat(audit.blockingErrors()).isEmpty();
        assertThat(audit.normalizedRows()).hasSize(3);

        byte[] xlsx = analyzer.buildValidatedExcelFromJson(json, "Rushikesh Shravan Kamble");
        List<GoldExcelService.ParsedGoldRow> parsed = excelService.parseBytes(xlsx, "gold_ai_verified.xlsx");
        assertThat(parsed).hasSize(3);
        assertThat(parsed).allMatch(GoldExcelService.ParsedGoldRow::isValid);

        // Verify tax/exchange/payment fields survive into Receipt Details JSON (not dropped!)
        JsonNode p15Details = mapper.readTree(parsed.get(1).request().getReceiptDetailsJson());
        assertThat(p15Details.get("cgstAmountInr").asDouble()).isEqualTo(3625.46);
        assertThat(p15Details.get("sgstAmountInr").asDouble()).isEqualTo(3625.46);
        assertThat(p15Details.get("exchangeCreditInr").asDouble()).isEqualTo(142284.00);
        assertThat(p15Details.get("amountPaidInr").asDouble()).isEqualTo(106664.00);
        assertThat(p15Details.get("sellerGstin").asText()).isEqualTo("27AAJCP5227G1ZB");
    }

    @Test
    void rejectsMathMismatchAndUnsupportedFileTypes() {
        String badMath = """
                {
                  "rows": [{
                    "transactionType": "BUY",
                    "personName": "Owner",
                    "purchaseDate": "2025-01-01",
                    "weightGrams": 2.0,
                    "pricePerGramInr": 7000.00,
                    "purchaseAmountInr": 14500.00,
                    "purity": "22K",
                    "goldType": "Coin",
                    "itemDescription": "Test",
                    "receiptNumber": "R-1",
                    "sourcePageNumber": 1,
                    "sourceLineNumber": 1
                  }]
                }
                """;
        var audit = analyzer.auditJsonPayload(badMath, "Owner");
        assertThat(audit.blockingErrors()).isNotEmpty();

        MockMultipartFile txt = new MockMultipartFile("files", "notes.txt", "text/plain", "hello".getBytes());
        assertThatThrownBy(() -> analyzer.analyzeUploads(List.of(txt), null, "Owner", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported file");
    }

    @Test
    void acceptsImagesAndRealGoldPurchasesPdfWhenPresent() throws Exception {
        MockMultipartFile png = new MockMultipartFile("files", "receipt.png", "image/png", new byte[]{1, 2, 3, 4});
        Map<String, Object> imgRes = analyzer.analyzeUploads(List.of(png), null, "Owner", null);
        assertThat(imgRes.get("pageCount")).isEqualTo(1);
        assertThat(imgRes.get("scannedPageCount")).isEqualTo(1L);
        assertThat(String.valueOf(imgRes.get("promptForExternalAi"))).contains("receipt.png");

        Path realPdf = Path.of("/Volumes/RK AED/Mac backup /gold_purchases.pdf");
        if (Files.exists(realPdf)) {
            MockMultipartFile pdf = new MockMultipartFile("files", "gold_purchases.pdf", "application/pdf", Files.readAllBytes(realPdf));
            Map<String, Object> res = analyzer.analyzeUploads(List.of(pdf), null, "Rushikesh Shravan Kamble", null);
            assertThat(res.get("pageCount")).isEqualTo(16);
            assertThat(res.get("scannedPageCount")).isEqualTo(16L);
            assertThat(res.get("warnings")).asList().isNotEmpty();
        }
    }

    @Test
    void buildsVerifiedWorkbookFromFull16PageGoldPurchasesJsonWithDocumentedRounding() throws Exception {
        Path jsonPath = Path.of("/Users/rushikeshkamble/.gemini/antigravity/brain/28dc8164-4a1a-4321-8f94-2ee9cdc170dd/scratch/gold_purchases_full_16p.json");
        if (!Files.exists(jsonPath)) return;
        String payload = Files.readString(jsonPath);
        var audit = analyzer.auditJsonPayload(payload, "Rushikesh Kamble");
        assertThat(audit.blockingErrors()).isEmpty();
        assertThat(audit.normalizedRows()).hasSize(14); // 12 BUY + 2 SELL across 16 pages (4 excluded)
        assertThat(audit.warnings()).hasSize(2); // -0.04 and +0.48 whole-rupee rounding on old gold SELL bills

        byte[] xlsx = analyzer.buildValidatedExcelFromJson(payload, "Rushikesh Kamble");
        List<GoldExcelService.ParsedGoldRow> parsed = excelService.parseBytes(xlsx, "gold_purchases_verified.xlsx");
        assertThat(parsed).hasSize(14);
        assertThat(parsed).allMatch(GoldExcelService.ParsedGoldRow::isValid);

        Path exportPath = Path.of("../exports/gold_purchases_verified_2026-12-29.xlsx");
        Files.createDirectories(exportPath.getParent());
        Files.write(exportPath, xlsx);
    }

    @Test
    void rejectsUnexplainedRoundingVarianceOverOnePaisa() {
        String bad = """
                {
                  "rows": [{
                    "transactionType": "SELL",
                    "personName": "Owner",
                    "purchaseDate": "2026-07-26",
                    "weightGrams": 10.740,
                    "pricePerGramInr": 13248.00,
                    "purchaseAmountInr": 142284.00,
                    "purity": "22K",
                    "goldType": "Old Gold Exchange",
                    "itemDescription": "LAGAD",
                    "receiptNumber": "R-9",
                    "sourcePageNumber": 1,
                    "sourceLineNumber": 1,
                    "receiptArithmeticStatus": "reconciled"
                  }]
                }
                """;
        var audit = analyzer.auditJsonPayload(bad, "Owner");
        assertThat(audit.blockingErrors()).isNotEmpty();
    }
}
